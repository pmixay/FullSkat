package com.fullskat.phone.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** gigaam-v4.json, the manifest tools/gigaam/export.py writes next to the model files. */
data class GigaAmSpec(
    val sampleRate: Int,
    val nFft: Int,
    val hop: Int,
    val nMels: Int,
    val fMin: Double,
    val fMax: Double,
    val chunkMelFrames: Int,
    val encoderDim: Int,
    val blank: Int,
    val predHidden: Int,
    val predLayers: Int,
    val maxSymbolsPerStep: Int,
    val frontendStates: List<LongArray>,
    val caches: List<LongArray>,
    val files: List<ModelFile>,
) {
    data class ModelFile(val name: String, val size: Long, val sha256: String)

    val totalBytes: Long get() = files.sumOf { it.size }

    companion object {
        const val FILE = "gigaam-v4.json"

        fun parse(text: String): GigaAmSpec {
            val o = JSONObject(text)
            require(o.getInt("format") == 1) { "unknown model format ${o.getInt("format")}" }
            fun shapes(a: JSONArray) = List(a.length()) { i -> a.getJSONArray(i).let { s -> LongArray(s.length()) { s.getLong(it) } } }
            val files = o.getJSONArray("files")
            return GigaAmSpec(
                sampleRate = o.getInt("sample_rate"),
                nFft = o.getInt("n_fft"),
                hop = o.getInt("hop_length"),
                nMels = o.getInt("n_mels"),
                fMin = o.getDouble("f_min"),
                fMax = o.getDouble("f_max"),
                chunkMelFrames = o.getInt("chunk_mel_frames"),
                encoderDim = o.getInt("encoder_dim"),
                blank = o.getInt("blank"),
                predHidden = o.getInt("pred_hidden"),
                predLayers = o.getInt("pred_rnn_layers"),
                maxSymbolsPerStep = o.getInt("max_symbols_per_step"),
                frontendStates = shapes(o.getJSONArray("frontend_states")),
                caches = shapes(o.getJSONArray("caches")),
                files = List(files.length()) { i ->
                    files.getJSONObject(i).let { ModelFile(it.getString("name"), it.getLong("size"), it.getString("sha256")) }
                },
            )
        }
    }
}

/**
 * GigaAM-v4 loaded into ONNX Runtime: the streaming frontend and encoder step, and the e2e head's RNN-T decoder and
 * joint (text with punctuation and capitals). Sessions are thread-safe, so one model serves several [GigaAmStream]s
 * at once (the phone's dictation and a watch). [close] frees the ~300 MB it holds.
 */
class GigaAmModel private constructor(
    val spec: GigaAmSpec,
    internal val env: OrtEnvironment,
    internal val frontend: OrtSession,
    internal val step: OrtSession,
    internal val decoder: OrtSession,
    internal val joint: OrtSession,
    internal val pieces: List<String>,
) : AutoCloseable {
    fun newStream(): GigaAmStream = GigaAmStream(this)

    override fun close() {
        listOf(frontend, step, decoder, joint).forEach { runCatching { it.close() } }
    }

    companion object {
        fun load(dir: File, threads: Int = defaultThreads()): GigaAmModel {
            val spec = GigaAmSpec.parse(File(dir, GigaAmSpec.FILE).readText())
            val env = OrtEnvironment.getEnvironment()
            val opened = mutableListOf<OrtSession>()
            fun open(name: String, intra: Int): OrtSession {
                val options = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(intra)
                    setInterOpNumThreads(1)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                return env.createSession(File(dir, name).absolutePath, options).also { opened += it }
            }
            try {
                val pieces = File(dir, "tokens.txt").readLines(Charsets.UTF_8).take(spec.blank)
                require(pieces.size == spec.blank) { "tokens.txt has ${pieces.size} pieces, expected ${spec.blank}" }
                return GigaAmModel(
                    spec, env,
                    frontend = open("frontend.onnx", 1),
                    step = open("step.int8.onnx", threads),
                    decoder = open("decoder.onnx", 1),
                    joint = open("joint.onnx", 1),
                    pieces = pieces,
                )
            } catch (e: Throwable) {
                opened.forEach { runCatching { it.close() } }
                throw e
            }
        }

        /** The encoder step uses up to four cores: phones have four fast ones or more, and the rest stay free. */
        fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }
}

/**
 * One utterance through GigaAM-v4's streaming encoder (tools/gigaam/reference.py is the same in numpy). [accept] takes
 * 16 kHz samples in any packet size; the encoder runs on whole chunks of [GigaAmSpec.chunkMelFrames] mel frames
 * (320 ms of audio), carrying its state from chunk to chunk, and the RNN-T decoder emits tokens frame by frame.
 * [finish] encodes the last partial chunk. Not thread-safe; [close] when done.
 */
class GigaAmStream internal constructor(private val model: GigaAmModel) : AutoCloseable {
    private val spec = model.spec
    private val env = model.env
    private val mel = LogMel(spec.sampleRate, spec.nFft, spec.hop, spec.nMels, spec.fMin, spec.fMax)
    private val size = spec.chunkMelFrames

    /** Samples not yet turned into frames. */
    private var wave = FloatArray(spec.sampleRate)
    private var waveLength = 0

    /** Mel frames waiting for a whole chunk: [nMels] rows of [size] columns. */
    private val pending = FloatArray(spec.nMels * size)
    private var pendingFrames = 0

    // Encoder state: the zero tensors at the start, then the outputs of the last run (kept open until the next one).
    private val zeros = mutableListOf<OnnxTensor>()
    private var frontState: List<OnnxTensor> = spec.frontendStates.map { zero(it) }
    private var caches: List<OnnxTensor> = spec.caches.map { zero(it) }
    private var lastFront: OrtSession.Result? = null
    private var lastStep: OrtSession.Result? = null
    private var position = 0L
    private var cacheValid = 0L

    // Decoder state.
    private var h = FloatArray(spec.predLayers * spec.predHidden)
    private var c = FloatArray(spec.predLayers * spec.predHidden)
    private var lastToken = spec.blank.toLong()
    private var prediction: Prediction? = null
    private val tokens = ArrayList<Int>()

    private class Prediction(val g: FloatArray, val h: FloatArray, val c: FloatArray)

    /** The text so far: raw pieces joined, word marks as spaces. */
    val text: String
        get() = buildString { tokens.forEach { append(model.pieces[it]) } }.replace('▁', ' ').trim()

    fun accept(samples: FloatArray, offset: Int = 0, length: Int = samples.size) {
        if (waveLength + length > wave.size) wave = wave.copyOf(maxOf(wave.size * 2, waveLength + length))
        System.arraycopy(samples, offset, wave, waveLength, length)
        waveLength += length
        var start = 0
        while (true) {
            val room = size - pendingFrames
            val frames = minOf(mel.frameCount(waveLength - start), room)
            if (frames == 0) break
            mel.compute(wave, start, (frames - 1) * spec.hop + spec.nFft, pending, size, pendingFrames)
            pendingFrames += frames
            start += mel.advance(frames)
            if (pendingFrames == size) encodePending()
        }
        System.arraycopy(wave, start, wave, 0, waveLength - start)
        waveLength -= start
    }

    /** End of the utterance: the last frames go through as a padded chunk. */
    fun finish() {
        if (pendingFrames > 0) encodePending()
    }

    private fun encodePending() {
        val count = pendingFrames
        // Columns past [count] are padding: zero them (they may hold the previous chunk).
        if (count < size) for (m in 0 until spec.nMels) java.util.Arrays.fill(pending, m * size + count, (m + 1) * size, 0f)
        pendingFrames = 0
        val features = OnnxTensor.createTensor(env, FloatBuffer.wrap(pending), longArrayOf(1, spec.nMels.toLong(), size.toLong()))
        val lengths = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(count.toLong())), longArrayOf(1))
        val front: OrtSession.Result
        try {
            val inputs = HashMap<String, OnnxTensor>()
            inputs["features"] = features
            inputs["feature_lengths"] = lengths
            frontState.forEachIndexed { i, t -> inputs["front_$i"] = t }
            front = model.frontend.run(inputs)
        } finally {
            features.close()
            lengths.close()
        }
        val pos = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(position)), longArrayOf(1))
        val valid = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(cacheValid)), longArrayOf(1))
        val step: OrtSession.Result
        try {
            val inputs = HashMap<String, OnnxTensor>()
            inputs["features"] = front.get("pre_encoded").get() as OnnxTensor
            inputs["feature_lengths"] = front.get("encoded_lengths").get() as OnnxTensor
            inputs["position"] = pos
            inputs["cache_valid"] = valid
            caches.forEachIndexed { i, t -> inputs["cache_$i"] = t }
            step = model.step.run(inputs)
        } finally {
            pos.close()
            valid.close()
        }
        // The new state is these outputs; the previous runs' outputs (the state just used) can go.
        frontState = spec.frontendStates.indices.map { front.get("next_front_$it").get() as OnnxTensor }
        caches = spec.caches.indices.map { step.get("next_cache_$it").get() as OnnxTensor }
        lastFront?.close()
        lastStep?.close()
        lastFront = front
        lastStep = step
        position = (step.get("next_position").get() as OnnxTensor).longBuffer.get(0)
        cacheValid = (step.get("next_cache_valid").get() as OnnxTensor).longBuffer.get(0)

        val encoded = step.get("encoded").get() as OnnxTensor
        val frames = (step.get("encoded_lengths").get() as OnnxTensor).longBuffer.get(0).toInt()
        val shape = encoded.info.shape // [1, encoderDim, framesPadded]
        val total = shape[2].toInt()
        val data = FloatArray(shape[1].toInt() * total)
        encoded.floatBuffer.get(data)
        decode(data, total, frames.coerceAtMost(total))
    }

    private fun decode(encoded: FloatArray, stride: Int, frames: Int) {
        val dim = spec.encoderDim
        val frame = FloatArray(dim)
        for (t in 0 until frames) {
            for (d in 0 until dim) frame[d] = encoded[d * stride + t]
            var symbols = 0
            while (symbols < spec.maxSymbolsPerStep) {
                val p = prediction ?: predict().also { prediction = it }
                val token = joint(frame, p.g)
                if (token == spec.blank) break
                tokens += token
                lastToken = token.toLong()
                h = p.h
                c = p.c
                prediction = null
                symbols++
            }
        }
    }

    private fun predict(): Prediction {
        val shape = longArrayOf(spec.predLayers.toLong(), 1, spec.predHidden.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(lastToken)), longArrayOf(1, 1)).use { x ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(h), shape).use { hi ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(c), shape).use { ci ->
                    model.decoder.run(mapOf("x" to x, "hi" to hi, "ci" to ci)).use { r ->
                        fun floats(name: String): FloatArray {
                            val b = (r.get(name).get() as OnnxTensor).floatBuffer
                            return FloatArray(b.remaining()).also { b.get(it) }
                        }
                        return Prediction(floats("dec"), floats("ho"), floats("co"))
                    }
                }
            }
        }
    }

    private fun joint(frame: FloatArray, g: FloatArray): Int {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(frame), longArrayOf(1, spec.encoderDim.toLong(), 1)).use { enc ->
            // dec [1, 1, H] from the decoder is [1, H, 1] for the joint: the same values, one axis of size 1 moved.
            OnnxTensor.createTensor(env, FloatBuffer.wrap(g), longArrayOf(1, spec.predHidden.toLong(), 1)).use { dec ->
                model.joint.run(mapOf("enc" to enc, "dec" to dec)).use { r ->
                    val logits = (r.get("joint").get() as OnnxTensor).floatBuffer
                    var best = 0
                    var bestValue = Float.NEGATIVE_INFINITY
                    for (i in 0 until logits.remaining()) {
                        val v = logits.get(i)
                        if (v > bestValue) {
                            bestValue = v
                            best = i
                        }
                    }
                    return best
                }
            }
        }
    }

    private fun zero(shape: LongArray): OnnxTensor {
        val n = shape.fold(1L) { a, b -> a * b }.toInt()
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(n)), shape).also { zeros += it }
    }

    override fun close() {
        lastFront?.close()
        lastStep?.close()
        lastFront = null
        lastStep = null
        zeros.forEach { it.close() }
        zeros.clear()
    }
}
