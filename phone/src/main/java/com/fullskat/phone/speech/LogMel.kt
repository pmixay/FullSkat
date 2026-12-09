package com.fullskat.phone.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * GigaAM's features, as torchaudio's MelSpectrogram computes them for it (center = false, power 2, HTK mel scale,
 * no filter normalisation) followed by GigaAM's SpecScaler (natural log clamped to 1e-9...1e9): frames of [nFft]
 * samples every [hop] samples, periodic Hann window, |DFT|², [nMels] triangular filters from [fMin] to [fMax].
 * tools/gigaam/reference.py is the same in numpy.
 *
 * The DFT is a direct sum over precomputed tables (320 points is not a power of two): about 100 k multiply-adds per
 * 10 ms frame, a fraction of a millisecond.
 */
class LogMel(
    sampleRate: Int = 16_000,
    private val nFft: Int = 320,
    private val hop: Int = 160,
    val nMels: Int = 64,
    fMin: Double = 0.0,
    fMax: Double = 8_000.0,
) {
    private val bins = nFft / 2 + 1
    private val window = FloatArray(nFft) { n -> (0.5 - 0.5 * cos(2 * PI * n / nFft)).toFloat() }
    private val cosTable = FloatArray(bins * nFft)
    private val sinTable = FloatArray(bins * nFft)

    /** Each filter as its first bin and weights, so the bank is applied without the zeros. */
    private val filterStart = IntArray(nMels)
    private val filterWeights = arrayOfNulls<FloatArray>(nMels)

    init {
        for (k in 0 until bins) for (n in 0 until nFft) {
            val angle = 2 * PI * ((k.toLong() * n) % nFft) / nFft
            cosTable[k * nFft + n] = cos(angle).toFloat()
            sinTable[k * nFft + n] = sin(angle).toFloat()
        }
        fun mel(f: Double) = 2595.0 * log10(1.0 + f / 700.0)
        fun hz(m: Double) = 700.0 * (10.0.pow(m / 2595.0) - 1.0)
        val lowMel = mel(fMin)
        val highMel = mel(fMax)
        val edges = DoubleArray(nMels + 2) { i -> hz(lowMel + (highMel - lowMel) * i / (nMels + 1)) }
        val freqs = DoubleArray(bins) { k -> sampleRate / 2.0 * k / (bins - 1) }
        for (m in 0 until nMels) {
            val lo = edges[m]
            val mid = edges[m + 1]
            val hi = edges[m + 2]
            val weights = DoubleArray(bins) { k -> max(0.0, min((freqs[k] - lo) / (mid - lo), (hi - freqs[k]) / (hi - mid))) }
            val first = weights.indexOfFirst { it > 0 }.coerceAtLeast(0)
            val last = weights.indexOfLast { it > 0 }.coerceAtLeast(first)
            filterStart[m] = first
            filterWeights[m] = FloatArray(last - first + 1) { weights[first + it].toFloat() }
        }
    }

    /** Frames that [samples] samples make. */
    fun frameCount(samples: Int): Int = if (samples < nFft) 0 else (samples - nFft) / hop + 1

    /** Samples consumed by [frames] frames (the start of the next frame). */
    fun advance(frames: Int): Int = frames * hop

    /**
     * Features of the frames that fit in [wave] (from [offset], [length] samples): written to [out] as [nMels] rows of
     * [stride] values, frame t of this call at column [column] + t. Returns the number of frames.
     */
    fun compute(wave: FloatArray, offset: Int, length: Int, out: FloatArray, stride: Int, column: Int): Int {
        val frames = frameCount(length)
        val x = FloatArray(nFft)
        val power = FloatArray(bins)
        for (t in 0 until frames) {
            val start = offset + t * hop
            for (n in 0 until nFft) x[n] = wave[start + n] * window[n]
            for (k in 0 until bins) {
                var re = 0f
                var im = 0f
                val base = k * nFft
                for (n in 0 until nFft) {
                    re += x[n] * cosTable[base + n]
                    im += x[n] * sinTable[base + n]
                }
                power[k] = re * re + im * im
            }
            for (m in 0 until nMels) {
                val w = filterWeights[m]!!
                val first = filterStart[m]
                var sum = 0f
                for (i in w.indices) sum += w[i] * power[first + i]
                out[m * stride + column + t] = ln(sum.coerceIn(1e-9f, 1e9f))
            }
        }
        return frames
    }
}
