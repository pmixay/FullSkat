package com.fullskat.phone.xiaomi

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * The phone's protocol against a scripted watch written from docs/XIAOMI.md: version probe, session, auth,
 * encrypted commands, the quick-app list, the app's REQUEST_PHONE_APP_STATUS answered with CONNECTED (the firmware's
 * interconnect refuses the app's sends until then), messages both ways, and an rpk upload.
 */
class FakeWatchTest {
    private val authKey = "00112233445566778899aabbccddeeff".unhex()
    private val appId = "com.fullskat.phone"
    private val sha = ByteArray(20) { it.toByte() }

    private class FakeWatch(val input: PipedInputStream, val output: PipedOutputStream, val key: ByteArray, val appId: String, val sha: ByteArray) {
        var keys: SessionKeys? = null
        var pn = ByteArray(0)
        val wn = ByteArray(16) { (0x40 + it).toByte() }
        var seq = 0
        val received = mutableListOf<String>()
        val uploaded = java.io.ByteArrayOutputStream()
        var expectedParts = -1
        var dropFirstData = true
        /** What the firmware's interconnect keeps: the phone app said CONNECTED (SYNC_PHONE_APP_STATUS). */
        @Volatile var phoneAppConnected = false

        fun send(frame: ByteArray) = synchronized(output) { output.write(frame); output.flush() }

        /** FullSkat Lite opens on the watch: its interconnect asks for the phone app (REQUEST_PHONE_APP_STATUS). */
        fun startApp() = sendCommand(ProtoWriter().varint(1, 20).varint(2, 6).message(22) {
            message(5) { string(1, appId); bytes(2, sha) }
        }.toByteArray())

        @Synchronized fun sendCommand(c: ByteArray) {
            val k = keys
            val isAuth = c[1] == 0x01.toByte()
            val frame = if (isAuth || k == null) SppV2.data(seq, 1, 1, c) else SppV2.data(seq, 1, 2, XiaomiCrypto.ctr(k.watchKey, k.watchKey, c))
            seq = (seq + 1) and 0xFF
            send(frame)
        }

        fun run() {
            val buf = ByteArray(4096)
            val parser = SppV2.Parser()
            var expected = 0
            while (true) {
                val n = try { input.read(buf) } catch (e: Exception) { return }
                if (n < 0) return
                if (buf[0] == 0xBA.toByte()) {
                    send("badcfe00c00400000000" .unhex() + byteArrayOf(2, 0xEF.toByte()))
                    continue
                }
                for (p in parser.feed(buf, n)) {
                    when (p.type) {
                        SppV2.SESSION -> send(SppV2.frame(SppV2.SESSION, 0, byteArrayOf(2)))
                        SppV2.DATA -> {
                            // Go-back-N: the first data frame after auth is "lost" once, to exercise the NACK path.
                            if (dropFirstData && keys != null && p.seq == expected) { dropFirstData = false; continue }
                            if (p.seq != expected) { send(SppV2.frame(SppV2.NACK, expected)); continue }
                            expected = (expected + 1) and 0xFF
                            send(SppV2.frame(SppV2.ACK, p.seq))
                            onData(p.payload)
                        }
                    }
                }
            }
        }

        fun onData(payload: ByteArray) {
            val channel = payload[0].toInt()
            var body = payload.copyOfRange(2, payload.size)
            if (channel == 2) {
                val total = (body[0].toInt() and 0xFF) or ((body[1].toInt() and 0xFF) shl 8)
                val index = (body[2].toInt() and 0xFF) or ((body[3].toInt() and 0xFF) shl 8)
                uploaded.write(body, 4, body.size - 4)
                if (index == total) {
                    received += "uploaded ${uploaded.size()}"
                    sendCommand(ProtoWriter().varint(1, 20).varint(2, 2).toByteArray())
                }
                return
            }
            if (payload[1].toInt() == 2) { val k = keys!!; body = XiaomiCrypto.ctr(k.appKey, k.appKey, body) }
            val c = Command.parse(body)
            received += "${c.type}/${c.subtype}"
            when {
                c.type == 1 && c.subtype == 26 -> {
                    pn = c.body.message(3)!!.message(30)!!.bytes(1)!!
                    val k = XiaomiCrypto.deriveKeys(key, pn, wn)
                    keys = k
                    sendCommand(ProtoWriter().varint(1, 1).varint(2, 26).message(3) {
                        message(31) { bytes(1, wn); bytes(2, XiaomiCrypto.hmacSha256(k.watchKey, wn, pn)) }
                    }.toByteArray())
                }
                c.type == 1 && c.subtype == 27 -> {
                    val confirm = c.body.message(3)!!.message(32)!!
                    check(confirm.bytes(1)!!.contentEquals(XiaomiCrypto.hmacSha256(keys!!.appKey, pn, wn))) { "bad proof" }
                    // Auth replies are plaintext even though keys exist.
                    val k = keys; keys = null
                    sendCommand(ProtoWriter().varint(1, 1).varint(2, 27).message(3) { message(33) { bool(1, true) } }.toByteArray())
                    keys = k
                }
                c.type == 20 && c.subtype == 0 -> sendCommand(ProtoWriter().varint(1, 20).varint(2, 0).message(22) {
                    message(1) { message(1) { string(1, appId); bytes(2, sha); string(5, "FullSkat") } }
                }.toByteArray())
                c.type == 20 && c.subtype == 7 -> {
                    val status = c.body.message(22)!!.message(8)!!
                    check(status.message(1)!!.string(1) == appId) { "status for another app" }
                    phoneAppConnected = status.int(2) == XiaomiCommands.APP_CONNECTED
                    received += "status ${status.int(2)}"
                }
                c.type == 20 && c.subtype == 8 -> {
                    val text = c.body.message(22)!!.message(9)!!.bytes(2)!!.toString(Charsets.UTF_8)
                    received += "msg $text"
                    // The quick app answers through interconnect ({m: "<json>"}) as SEND_WEAR_MESSAGE, which the
                    // firmware only lets out once the phone app is connected (fail code 1006 otherwise).
                    if (!phoneAppConnected) { received += "refused: not connected"; return }
                    val reply = JSONObject().put("m", JSONObject().put("t", "list").toString()).toString()
                    sendCommand(ProtoWriter().varint(1, 20).varint(2, 9).message(22) {
                        message(9) { message(1) { string(1, appId); bytes(2, sha) }; bytes(2, reply.toByteArray()) }
                    }.toByteArray())
                }
                c.type == 20 && c.subtype == 1 -> sendCommand(ProtoWriter().varint(1, 20).varint(2, 1).message(22) { message(3) { varint(1, 0) } }.toByteArray())
                c.type == 22 && c.subtype == 0 -> sendCommand(ProtoWriter().varint(1, 22).varint(2, 0).message(24) {
                    message(2) { bytes(1, ByteArray(16)); varint(2, 0); varint(4, 0); varint(5, 300) }
                }.toByteArray())
            }
        }
    }

    @Test(timeout = 60_000) fun handshakeMessagesAndInstall() = runBlocking {
        val phoneOut = PipedOutputStream()
        val watchIn = PipedInputStream(phoneOut, 1 shl 16)
        val watchOut = PipedOutputStream()
        val phoneIn = PipedInputStream(watchOut, 1 shl 16)
        val watch = FakeWatch(watchIn, watchOut, authKey, appId, sha)
        thread(isDaemon = true) { watch.run() }

        val log = mutableListOf<String>()
        val link = XiaomiLink(phoneIn, phoneOut, authKey, XiaomiLink.PhoneInfo(34, "Pixel 8", "EN"), { synchronized(log) { log += it } }, SecureRandom(), resendAfterMs = 300)
        val running = launch(Dispatchers.IO) { runCatching { link.run() }.onFailure { synchronized(log) { log += "run: $it" } } }
        try {
            withTimeout(10_000) { link.state.first { it == XiaomiLink.State.READY } }
        } catch (e: Exception) {
            phoneOut.close(); watchOut.close()
            throw AssertionError("not ready: $log / ${watch.received}", e)
        }

        val app = QuickAppChannel(link, appId)
        val incoming = Channel<String>(Channel.UNLIMITED)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { app.messages.collect { incoming.send(it.getString("t")) } }
        // The app opens: the phone answers CONNECTED and reads it as "started"; then the app can answer messages.
        watch.startApp()
        assertEquals(QuickAppChannel.STARTED, withTimeout(10_000) { incoming.receive() })
        assertTrue(app.isOpen)
        assertTrue(app.send(JSONObject().put("t", "state").put("linked", true)))
        assertEquals("list", withTimeout(10_000) { incoming.receive() })
        collector.cancelAndJoin()

        val zip = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("manifest.json"))
                z.write("""{"package":"com.fullskat.phone","versionCode":1}""".toByteArray())
                z.closeEntry()
                z.putNextEntry(java.util.zip.ZipEntry("app.js"))
                z.write(ByteArray(3000) { (it * 7).toByte() })
                z.closeEntry()
            }
        }.toByteArray()
        val progress = mutableListOf<Float>()
        withTimeout(15_000) { app.install(RpkPackage(zip)) { progress += it } }
        assertEquals(1f, progress.last())

        running.cancelAndJoin()
        phoneOut.close(); watchOut.close()
        val r = watch.received
        assertTrue(r.toString(), r.containsAll(listOf("1/26", "1/27", "2/3", "20/7", "status 1", "20/1", "22/0")))
        assertTrue(r.toString(), r.none { it == "20/4" || it.startsWith("refused") }) // never launched, never refused
        assertTrue(r.toString(), r.any { it.startsWith("msg ") && it.contains("\"linked\":true") })
        assertTrue(r.toString(), r.contains("uploaded ${RpkPackage(zip).uploadBlob().size}"))
    }
}
