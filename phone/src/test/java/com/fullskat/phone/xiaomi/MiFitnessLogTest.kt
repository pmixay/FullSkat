package com.fullskat.phone.xiaomi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class MiFitnessLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = "7f3a9c210b8e44d1a6c23e905b7d18f4"
    private val other = "00112233445566778899aabbccddeeff"

    // Shaped like the lines reported from Mi Fitness 3.43–3.55 (getCurrentDeviceModelFromNative), keys replaced.
    private val mainLog = """
        2026-07-07 10:00:00.123 I/DeviceManager: getCurrentDeviceModelFromNative {"did":"123","model":"redmi.watch.p65","detail":{"authKey":null,"beaconKey":"aabbccddeeff00112233445566778899","encryptKey":"$key","mac":"D4:3B:04:A1:7C:2E"}}
        2026-07-07 10:00:01.000 I/Sync: start sync
        2026-07-07 10:05:00.000 I/DeviceManager: getCurrentDeviceModelFromNative {"deviceInfo":{"mac":"5C:E5:0C:12:34:56","token":"$other"}}
    """.trimIndent()

    @Test fun parsesKeysWithAddresses() {
        val keys = MiFitnessLog.parse(mainLog)
        assertEquals(listOf(key, other), keys.map { it.key })
        assertEquals("D4:3B:04:A1:7C:2E", keys[0].mac)
        assertEquals("5C:E5:0C:12:34:56", keys[1].mac)
    }

    @Test fun namedKeysComeBeforeTokensAndNewestFirst() {
        val text = """
            "token":"$other"
            encryptKey=$key
            "token":"$other"
            "encryptKey": "ffffffffffffffffffffffffffffffff"
            authKey: 0x11111111111111111111111111111111
        """.trimIndent()
        assertEquals(listOf("11111111111111111111111111111111", key, other), MiFitnessLog.parse(text).map { it.key })
    }

    @Test fun ignoresLongerHexAndOtherFields() {
        assertTrue(MiFitnessLog.parse(""""encryptKey":"${key}00" "beaconKey":"$key" "token":"abc"""").isEmpty())
    }

    /** The command FullSkat runs in the phone's shell, run here on a folder laid out like Android/data. */
    @Test fun shellCommandFindsTheLogLines() {
        assumeTrue(File("/bin/sh").exists())
        val root = tmp.newFolder("sdcard")
        File(root, "Android/data/com.xiaomi.wearable/files/log").apply { mkdirs() }.let { dir ->
            File(dir, "XiaomiFit.main.log").writeText(mainLog + "\n")
            File(dir, "XiaomiFit.device.log").writeText("nothing here\n")
            File(dir, "old.log.gz").writeText("encryptKey=$other\n")
        }
        val out = run(MiFitnessLog.FILES_COMMAND.replace("/sdcard", root.path))
        assertEquals(listOf(key, other), MiFitnessLog.parse(out).map { it.key })
        assertTrue(MiFitnessLog.NO_LOGS !in out)

        val none = run(MiFitnessLog.FILES_COMMAND.replace("/sdcard", tmp.newFolder("empty").path))
        assertTrue(MiFitnessLog.NO_LOGS in none)
    }

    private fun run(command: String): String {
        val p = ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(20, TimeUnit.SECONDS)
        return out
    }
}
