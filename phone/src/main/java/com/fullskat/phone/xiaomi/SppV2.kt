package com.fullskat.phone.xiaomi

import java.io.ByteArrayOutputStream

/**
 * The Bluetooth Classic (RFCOMM) framing of current Xiaomi watches ("SPP V2", docs/XIAOMI.md): a 8-byte header
 * (A5 A5, packet type, sequence number, payload length and CRC-16/ARC of the payload, all little endian) and the
 * payload. Plus the one V1 frame the phone sends first to ask which version the watch speaks.
 */
object SppV2 {
    const val NACK = 0
    const val ACK = 1
    const val SESSION = 2
    const val DATA = 3

    const val CHANNEL_PROTO = 1
    const val CHANNEL_DATA = 2
    const val OPCODE_PLAIN = 1
    const val OPCODE_ENCRYPTED = 2

    /** "Which protocol version?" in V1 framing: channel 0, read, no body. */
    val VERSION_PROBE: ByteArray = "badcfe00c00300000000ef".unhex()

    data class Packet(val type: Int, val seq: Int, val payload: ByteArray)

    fun crc16(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var crc = 0
        for (i in from until to) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc and 0xFFFF
    }

    fun frame(type: Int, seq: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val crc = crc16(payload)
        val out = ByteArray(8 + payload.size)
        out[0] = 0xA5.toByte()
        out[1] = 0xA5.toByte()
        out[2] = (type and 0x0F).toByte()
        out[3] = seq.toByte()
        out[4] = payload.size.toByte()
        out[5] = (payload.size ushr 8).toByte()
        out[6] = crc.toByte()
        out[7] = (crc ushr 8).toByte()
        payload.copyInto(out, 8)
        return out
    }

    fun data(seq: Int, channel: Int, opcode: Int, body: ByteArray): ByteArray =
        frame(DATA, seq, byteArrayOf(channel.toByte(), opcode.toByte()) + body)

    /** START_SESSION_REQUEST with the values the official app sends: version 1.0.0, frames up to 64512, window 32, 10 s. */
    fun sessionRequest(): ByteArray {
        val p = ByteArrayOutputStream()
        p.write(1)
        fun tlv(key: Int, vararg value: Int) {
            p.write(key); p.write(value.size); p.write(0); value.forEach { p.write(it) }
        }
        tlv(1, 0x01, 0x00, 0x00)
        tlv(2, 0x00, 0xFC)
        tlv(3, 0x20, 0x00)
        tlv(4, 0x10, 0x27)
        return frame(SESSION, 0, p.toByteArray())
    }

    /** Collects stream bytes into V2 packets, re-synchronising on A5 A5; frames with a wrong CRC are dropped. */
    class Parser(private val maxPayload: Int = 0x10000) {
        private var buf = ByteArray(4096)
        private var len = 0

        fun feed(data: ByteArray, count: Int = data.size): List<Packet> {
            if (len + count > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, len + count))
            data.copyInto(buf, len, 0, count)
            len += count
            val out = mutableListOf<Packet>()
            var start = 0
            while (true) {
                while (start + 1 < len && !(buf[start] == 0xA5.toByte() && buf[start + 1] == 0xA5.toByte())) start++
                if (len - start < 8) break
                val n = (buf[start + 4].toInt() and 0xFF) or ((buf[start + 5].toInt() and 0xFF) shl 8)
                if (n > maxPayload) { start++; continue }
                if (len - start < 8 + n) break
                val crc = (buf[start + 6].toInt() and 0xFF) or ((buf[start + 7].toInt() and 0xFF) shl 8)
                if (crc16(buf, start + 8, start + 8 + n) != crc) { start++; continue }
                out += Packet(buf[start + 2].toInt() and 0x0F, buf[start + 3].toInt() and 0xFF, buf.copyOfRange(start + 8, start + 8 + n))
                start += 8 + n
            }
            if (start > 0) {
                buf.copyInto(buf, 0, start, len)
                len -= start
            }
            return out
        }
    }

    /** Finds one V1 frame (BA DC FE ... EF) in [data] and returns (channel, body), or null. */
    fun parseV1(data: ByteArray, count: Int = data.size): Pair<Int, ByteArray>? {
        var i = 0
        while (i + 10 <= count) {
            if (data[i] == 0xBA.toByte() && data[i + 1] == 0xDC.toByte() && data[i + 2] == 0xFE.toByte()) {
                val l = (data[i + 5].toInt() and 0xFF) or ((data[i + 6].toInt() and 0xFF) shl 8)
                if (l >= 3 && i + 8 + l <= count && data[i + 7 + l] == 0xEF.toByte()) {
                    return (data[i + 3].toInt() and 0x0F) to data.copyOfRange(i + 10, i + 7 + l)
                }
            }
            i++
        }
        return null
    }
}
