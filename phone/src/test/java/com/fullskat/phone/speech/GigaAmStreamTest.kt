package com.fullskat.phone.speech

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The whole streaming pipeline on the real model: ./gradlew :phone:testDebugUnitTest -Pgigaam=<dir> with <dir> made by
 * tools/gigaam/export.py plus GigaAM's sample example.wav (16 kHz mono PCM16). Skipped without the property (the model
 * is 250 MB and not in the repository); the export itself checks the same transcript in numpy.
 */
class GigaAmStreamTest {
    @Test
    fun transcribesGigaAmsSample() {
        val dir = System.getProperty("fullskat.gigaam.dir")?.let(::File)
        assumeTrue("set -Pgigaam=<model dir>", dir != null && File(dir, GigaAmSpec.FILE).isFile)
        val samples = readWav(File(dir!!, "example.wav"))
        GigaAmModel.load(dir).use { model ->
            model.newStream().use { stream ->
                val started = System.nanoTime()
                var i = 0
                while (i < samples.size) {
                    val n = minOf(1600, samples.size - i)
                    stream.accept(samples, i, n)
                    i += n
                }
                stream.finish()
                println("GigaAM: ${(System.nanoTime() - started) / 1e9} s for ${samples.size / 16000.0} s: ${stream.text}")
                assertEquals(
                    "Ничьих не требуя похвал, счастлив уж я надеждой сладкой, Что дева с трепетом любви Посмотрит, может быть, " +
                        "украдкой На песне грешные мои У Лукоморья дуб зелёный",
                    stream.text,
                )
            }
        }
    }

    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = buf.getInt(pos + 4)
            if (id == "data") return GigaAmSpeech.toFloats(bytes.copyOfRange(pos + 8, pos + 8 + size))
            pos += 8 + size + (size and 1)
        }
        error("no data chunk in $file")
    }
}
