package com.fullskat.phone.xiaomi

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Byte-exact checks against the test vectors of docs/XIAOMI.md. */
class XiaomiProtocolTest {
    private val pn = "000102030405060708090a0b0c0d0e0f".unhex()
    private val wn = "101112131415161718191a1b1c1d1e1f".unhex()
    private val authKey = "00112233445566778899aabbccddeeff".unhex()

    @Test fun authKeyFromTypedTextOrPastedLines() {
        val key = "0123456789abcdef0123456789abcdef"
        fun parsed(text: String) = XiaomiStore.parseKey(text)?.hex()
        assertEquals(key, parsed(key))
        assertEquals(key, parsed("0x0123 4567 89AB CDEF 0123:4567-89ab-cdef")?.lowercase())
        assertEquals(key, parsed("""2026-01-02 10:00:01 I/Device: bind ok, "encryptKey":"$key", "mac":"AA:BB""""))
        assertEquals(key, parsed("""detail = {\"auth_key\":\"$key\",\"sn\":\"x\"}"""))
        assertEquals(key, parsed("token=ffffffffffffffffffffffffffffffff\nauthKey: $key"))
        assertNull(parsed("0123456789abcdef"))
        assertNull(parsed("encryptKey: ${key}00"))
        assertNull(parsed("hello"))
    }

    @Test fun crc16Arc() {
        assertEquals(0xBB3D, SppV2.crc16("123456789".toByteArray()))
        assertEquals(0, SppV2.crc16(ByteArray(0)))
    }

    @Test fun framing() {
        assertEquals("a5a5020016001d4d0101030001000002020000fc03020020000402001027", SppV2.sessionRequest().hex())
        assertEquals("a5a5010500000000", SppV2.frame(SppV2.ACK, 5).hex())
        assertEquals("badcfe00c00300000000ef", SppV2.VERSION_PROBE.hex())
    }

    @Test fun authStartCommandAndFrame() {
        val c = XiaomiCommands.authStart(pn)
        assertEquals("0801101a1a15f201120a10000102030405060708090a0b0c0d0e0f", c.hex())
        assertEquals("a5a503001d00d7f701010801101a1a15f201120a10000102030405060708090a0b0c0d0e0f", SppV2.data(0, 1, 1, c).hex())
    }

    @Test fun keyDerivationAndConfirm() {
        val k = XiaomiCrypto.deriveKeys(authKey, pn, wn)
        assertEquals("a2cf6c33c13b444edf33b4d1a3b3a4c1", k.watchKey.hex())
        assertEquals("644de586a875a5817a40ba4a92361a46", k.appKey.hex())
        assertEquals("4f584e38", k.watchNonce.hex())
        assertEquals("f35dd40a", k.appNonce.hex())
        assertEquals("1e256c28d3cf6309487c499ff2b7381f3f67298718a8336dbddaa486e4f9333e", XiaomiCrypto.hmacSha256(k.watchKey, wn, pn).hex())
        assertEquals("a42538060b853135c3366dbc790a777cff061c5475f2c7cb08e42da2b6f95b4b", XiaomiCrypto.hmacSha256(k.appKey, pn, wn).hex())
        val info = XiaomiCommands.companionDevice(34, "Pixel 8", "EN")
        assertEquals("080015000008421a07506978656c203820e0012a02454e", info.hex())
        assertEquals("67803e0ef91cdecc99975917d84963cb484b0335efd03eeb70e7c4", XiaomiCrypto.ccmEncrypt(k.appKey, k.appNonce + ByteArray(8), info, 4).hex())
    }

    @Test fun encryptedCommandFrame() {
        val k = XiaomiCrypto.deriveKeys(authKey, pn, wn)
        assertEquals("08021001", XiaomiCommands.battery().hex())
        val body = XiaomiCrypto.ctr(k.appKey, k.appKey, XiaomiCommands.battery())
        assertEquals("d0c51c44", body.hex())
        assertEquals("a5a503010600581f0102d0c51c44", SppV2.data(1, 1, 2, body).hex())
    }

    @Test fun capturedQuickAppCommands() {
        val id = "com.thatguysservice.huami_xdrip"
        val sha = "515e6fbbaae846a3945ffb938f3694ee0b8d2639".unhex()
        assertEquals(
            "08141004b2015c325a0a370a1f636f6d2e7468617467757973736572766963652e6875616d695f78647269701214515e6fbbaae846a3945ffb938f3694ee0b8d2639121f636f6d2e6170706c69636174696f6e2e77617463682e776174636864726970",
            XiaomiCommands.rpkLaunch(id, sha, "com.application.watch.watchdrip").hex(),
        )
        assertEquals(
            "08141007b2013d423b0a370a1f636f6d2e7468617467757973736572766963652e6875616d695f78647269701214515e6fbbaae846a3945ffb938f3694ee0b8d26391001",
            // What an official client sends after its messages: SYNC_PHONE_APP_STATUS {app_status {basic_info, CONNECTED}}.
            XiaomiCommands.phoneAppStatus(id, sha, XiaomiCommands.APP_CONNECTED).hex(),
        )
        val launched = Command.parse("08141006b201392a370a1f636f6d2e7468617467757973736572766963652e6875616d695f78647269701214515e6fbbaae846a3945ffb938f3694ee0b8d2639".unhex())
        assertEquals(20, launched.type)
        assertEquals(6, launched.subtype)
        assertEquals(id, launched.body.message(22)!!.message(5)!!.string(1))
    }

    @Test fun parserResynchronises() {
        val a = SppV2.frame(SppV2.DATA, 7, byteArrayOf(1, 2, 3))
        val b = SppV2.frame(SppV2.ACK, 9)
        val bad = SppV2.frame(SppV2.DATA, 8, byteArrayOf(4, 5)).also { it[9] = 0 } // CRC no longer matches
        val stream = byteArrayOf(0x00, 0xA5.toByte(), 0x13) + a + bad + b
        val parser = SppV2.Parser()
        val first = parser.feed(stream.copyOfRange(0, 10))
        val rest = parser.feed(stream.copyOfRange(10, stream.size))
        val packets = first + rest
        assertEquals(listOf(SppV2.DATA to 7, SppV2.ACK to 9), packets.map { it.type to it.seq })
        assertArrayEquals(byteArrayOf(1, 2, 3), packets[0].payload)
    }

    @Test fun v1VersionAnswer() {
        val answer = "badcfe00c00400000000" + "02" + "ef"
        val (channel, body) = SppV2.parseV1(answer.unhex())!!
        assertEquals(0, channel)
        assertEquals(2, body[0].toInt())
        assertNull(SppV2.parseV1("a5a5010500000000".unhex()))
    }

    @Test fun protoRoundTrip() {
        val bytes = ProtoWriter().varint(1, 20).varint(2, 0).sint32(5, -12).string(7, "ü").message(9) { bool(1, true) }.varint(100, 0).toByteArray()
        val m = ProtoMessage.parse(bytes)
        assertEquals(20, m.int(1))
        assertEquals(0, m.int(2))
        assertEquals(23L, m.long(5)) // zig-zag of -12
        assertEquals("ü", m.string(7))
        assertEquals(true, m.message(9)!!.bool(1))
        assertEquals(0, m.int(100))
    }

    @Test fun rpkUploadBlob() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("manifest.json"))
                z.write("""{"package":"com.fullskat.phone","name":"FullSkat","versionName":"1.0.0","versionCode":3}""".toByteArray())
                z.closeEntry()
            }
        }.toByteArray()
        val rpk = RpkPackage(zip)
        assertEquals("com.fullskat.phone", rpk.id)
        assertEquals(3, rpk.versionCode)
        val blob = rpk.uploadBlob()
        assertEquals(0, blob[0].toInt())
        assertEquals(64, blob[1].toInt())
        assertArrayEquals(rpk.md5, blob.copyOfRange(2, 18))
        assertEquals(zip.size, (blob[18].toInt() and 0xFF) or ((blob[19].toInt() and 0xFF) shl 8) or ((blob[20].toInt() and 0xFF) shl 16))
        val crc = CRC32().apply { update(blob, 0, blob.size - 4) }.value.toInt()
        val stored = (blob[blob.size - 4].toInt() and 0xFF) or ((blob[blob.size - 3].toInt() and 0xFF) shl 8) or
            ((blob[blob.size - 2].toInt() and 0xFF) shl 16) or ((blob[blob.size - 1].toInt() and 0xFF) shl 24)
        assertEquals(crc, stored)
        val parts = RpkPackage.parts(blob, 100)
        assertEquals((blob.size + 95) / 96, parts.size)
        assertTrue(parts.all { it.size <= 100 })
        assertEquals(parts.size, parts[0][0].toInt() and 0xFF)
        assertEquals(1, parts[0][2].toInt())
        assertArrayEquals(blob, parts.fold(ByteArray(0)) { acc, p -> acc + p.copyOfRange(4, p.size) })
    }

    @Test fun watchMessagesDecode() {
        assertEquals("hello", QuickAppChannel.decode("""{"m":"{\"t\":\"hello\",\"v\":1}"}""".toByteArray())!!.getString("t"))
        assertEquals("list", QuickAppChannel.decode("""{"t":"list"}""".toByteArray())!!.getString("t"))
        assertEquals("new", QuickAppChannel.decode("""{"data":{"m":"{\"t\":\"new\"}"}}""".toByteArray())!!.getString("t"))
        assertNull(QuickAppChannel.decode("nope".toByteArray()))
    }

    private fun rpk(subtype: Int, body: ProtoWriter.() -> Unit) =
        Command.parse(ProtoWriter().varint(1, Command.RPK).varint(2, subtype).apply(body).toByteArray())

    @Test fun watchMessagesAreSendWearMessages() {
        val hello = """{"m":"{\"t\":\"hello\",\"v\":1}"}""".toByteArray()
        val app = "com.fullskat.phone"
        // SEND_WEAR_MESSAGE (20/9): MessageContent {basic_info {id, fingerprint}, content} in field 9.
        val wear = rpk(XiaomiCommands.SEND_WEAR_MESSAGE) { message(22) { message(9) { message(1) { string(1, app); bytes(2, ByteArray(20)) }; bytes(2, hello) } } }
        assertArrayEquals(hello, XiaomiCommands.appPayload(wear, app))
        assertEquals("hello", QuickAppChannel.decode(XiaomiCommands.appPayload(wear, app)!!)!!.getString("t"))
        // Another app's message and commands without a message content are never read as FullSkat Lite's.
        val foreign = rpk(XiaomiCommands.SEND_WEAR_MESSAGE) { message(22) { message(9) { message(1) { string(1, "com.other") }; bytes(2, hello) } } }
        assertNull(XiaomiCommands.appPayload(foreign, app))
        assertNull(XiaomiCommands.appPayload(rpk(0) { message(22) { message(1) { bytes(9, hello) } } }, app))
    }

    @Test fun theWatchAsksForThePhoneAppAndGetsConnected() {
        // As a Redmi Watch sent it whenever FullSkat Lite was opened: REQUEST_PHONE_APP_STATUS {basic_info {id, fingerprint}}.
        val body = "2a2a0a12636f6d2e66756c6c736b61742e70686f6e651214383e40c4a180876d76b830b9e358bda92322c487".unhex()
        val asked = Command.parse(ProtoWriter().varint(1, Command.RPK).varint(2, 6).bytes(22, body).toByteArray())
        val fingerprint = "383e40c4a180876d76b830b9e358bda92322c487".unhex()
        assertArrayEquals(fingerprint, XiaomiCommands.appStatusRequest(asked, "com.fullskat.phone"))
        assertNull(XiaomiCommands.appStatusRequest(asked, "com.other"))
        assertNull(XiaomiCommands.appPayload(asked, "com.fullskat.phone"))
        // The answer: SYNC_PHONE_APP_STATUS {8: {1: {1: id, 2: fingerprint}, 2: CONNECTED}}.
        val answer = Command.parse(XiaomiCommands.phoneAppStatus("com.fullskat.phone", fingerprint, XiaomiCommands.APP_CONNECTED))
        assertEquals(20 to 7, answer.type to answer.subtype)
        val status = answer.body.message(22)!!.message(8)!!
        assertEquals("com.fullskat.phone", status.message(1)!!.string(1))
        assertArrayEquals(fingerprint, status.message(1)!!.bytes(2))
        assertEquals(1, status.int(2))
    }
}
