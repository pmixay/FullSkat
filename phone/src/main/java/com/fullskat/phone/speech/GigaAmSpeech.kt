package com.fullskat.phone.speech

import android.util.Log
import com.fullskat.core.speech.ListenEvent
import com.fullskat.core.speech.SpeechEngine
import com.fullskat.core.speech.SpeechText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The phone's speech recognition: GigaAM-v4 streaming (Russian and English, with punctuation), from [store] once it
 * is downloaded. It serves the phone's mic button, a Xiaomi watch's headset microphone and a Wear OS watch with
 * "Better transcription" on. Audio never leaves the phone. Words arrive while the user speaks, one 320 ms chunk at a
 * time. The model (~300 MB in memory) is loaded on first use and closed after [idleMs] without one, or when it is
 * deleted.
 */
class GigaAmSpeech(
    private val store: GigaAmStore,
    private val scope: CoroutineScope,
    private val idleMs: Long = 5 * 60_000L,
    /** How long loading and recognising took: the only way to see on a phone why words come late. */
    private val log: (String) -> Unit = {},
) : SpeechEngine {
    private val lock = Any()
    @Volatile private var model: GigaAmModel? = null
    private var users = 0
    private var idle: Job? = null

    /** Models taken out of service (deleted) while streams still used them: closed once the last one ends. */
    private val retiring = mutableListOf<GigaAmModel>()

    init {
        store.beforeDelete = { unload(force = true) }
    }

    /** The model is downloaded (it may still have to be loaded). */
    override val available: Boolean get() = store.installedDir() != null

    override val loaded: Boolean get() = model != null

    override suspend fun warmUp() {
        withContext(Dispatchers.Default) {
            runCatching { acquire(); release() }.onFailure { if (it !is NoModel) Log.w(TAG, "warm-up failed", it) }
        }
    }

    private fun acquire(): GigaAmModel = synchronized(lock) {
        idle?.cancel()
        val m = model ?: run {
            val started = System.nanoTime()
            GigaAmModel.load(store.installedDir() ?: throw NoModel()).also {
                model = it
                log("speech: model loaded in ${seconds(System.nanoTime() - started)} s")
            }
        }
        users++
        m
    }

    private fun release() = synchronized(lock) {
        users--
        if (users == 0) {
            retiring.forEach { it.close() }
            retiring.clear()
            idle?.cancel()
            idle = scope.launch {
                delay(idleMs)
                unload(force = false)
            }
        }
    }

    private fun unload(force: Boolean) = synchronized(lock) {
        if (users > 0 && !force) return@synchronized
        idle?.cancel()
        val m = model ?: return@synchronized
        model = null
        // A stream still running holds it: it is closed when that stream ends.
        if (users == 0) m.close() else retiring += m
    }

    override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = channelFlow {
        val m = try {
            acquire()
        } catch (e: NoModel) {
            send(ListenEvent.Error(NO_MODEL, "GigaAM is not downloaded"))
            return@channelFlow
        } catch (e: Throwable) {
            Log.e(TAG, "cannot load GigaAM", e)
            send(ListenEvent.Error("model", e.message ?: "speech model failed to load"))
            return@channelFlow
        }
        val stream = m.newStream()
        try {
            send(ListenEvent.Ready)
            var last = ""
            var bytes = 0L
            var busy = 0L
            val capture = launch {
                audio.collect { pcm ->
                    val started = System.nanoTime()
                    stream.accept(toFloats(pcm))
                    busy += System.nanoTime() - started
                    bytes += pcm.size
                    val text = SpeechText.normalize(stream.text)
                    if (text != last) {
                        last = text
                        send(ListenEvent.Partial(text))
                    }
                }
            }
            val stopper = launch {
                stopSignal.first()
                capture.cancel()
            }
            capture.join()
            stopper.cancel()
            stream.finish()
            log("speech: ${seconds(bytes * 1_000_000_000 / (16_000 * 2))} s of sound took ${seconds(busy)} s to recognise")
            send(ListenEvent.Final(SpeechText.normalize(stream.text)))
        } finally {
            stream.close()
            release()
        }
    }.flowOn(Dispatchers.Default)

    private class NoModel : Exception("GigaAM is not downloaded")

    companion object {
        private const val TAG = "GigaAmSpeech"

        /** [ListenEvent.Error.code] when the model is not on the phone. */
        const val NO_MODEL = "no_model"

        private fun seconds(nanos: Long) = String.format(java.util.Locale.US, "%.1f", nanos / 1e9)

        fun toFloats(pcm: ByteArray): FloatArray {
            val out = FloatArray(pcm.size / 2)
            var i = 0
            for (n in out.indices) {
                val sample = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xff)).toShort()
                out[n] = sample / 32768f
                i += 2
            }
            return out
        }
    }
}
