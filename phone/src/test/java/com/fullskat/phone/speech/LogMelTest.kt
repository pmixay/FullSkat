package com.fullskat.phone.speech

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The Kotlin features against tools/gigaam/reference.py (numpy, itself checked against GigaAM's torchaudio features). */
class LogMelTest {
    @Test
    fun matchesTheReference() {
        val signal = FloatArray(1120) { n ->
            (0.3 * sin(2 * PI * 440 * n / 16000) + 0.1 * sin(2 * PI * 3000 * n / 16000 + 0.5) + 0.05 * cos(2 * PI * 7000 * n / 16000)).toFloat()
        }
        val expected = javaClass.getResource("/speech/logmel.txt")!!.readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line -> line.trim().split(' ').map(String::toFloat) }
        val mel = LogMel()
        assertEquals(6, mel.frameCount(signal.size))
        val out = FloatArray(64 * 6)
        assertEquals(6, mel.compute(signal, 0, signal.size, out, 6, 0))
        for (m in 0 until 64) for (t in 0 until 6) {
            val want = expected[m][t]
            // Bins with almost no energy (pure test tones) are where float and double sums part most.
            val tolerance = if (want > -12f) 0.01f else 0.5f
            val got = out[m * 6 + t]
            assert(abs(got - want) <= tolerance) { "bin $m frame $t: $got, expected $want" }
        }
    }

    @Test
    fun framesStartEveryHop() {
        val mel = LogMel()
        assertEquals(0, mel.frameCount(319))
        assertEquals(1, mel.frameCount(320))
        assertEquals(2, mel.frameCount(480))
        assertEquals(160, mel.advance(1))
    }
}
