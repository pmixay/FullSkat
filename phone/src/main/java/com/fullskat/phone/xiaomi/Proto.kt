package com.fullskat.phone.xiaomi

import java.io.ByteArrayOutputStream

/**
 * Just enough protocol buffers (proto2 wire format) for the Xiaomi wear protocol: a writer that serializes every
 * field it is given (zeros and empty strings included, as proto2 does for set fields) and a reader that keeps all
 * fields by number and skips nothing it does not understand. See docs/XIAOMI.md.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun raw(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun tag(field: Int, wire: Int) = raw(((field shl 3) or wire).toLong())

    fun varint(field: Int, value: Long) = apply { tag(field, 0); raw(value) }
    fun varint(field: Int, value: Int) = varint(field, value.toLong())
    fun bool(field: Int, value: Boolean) = varint(field, if (value) 1L else 0L)

    /** Zig-zag signed 32-bit. */
    fun sint32(field: Int, value: Int) = varint(field, ((value shl 1) xor (value shr 31)).toLong() and 0xFFFFFFFFL)

    fun bytes(field: Int, value: ByteArray) = apply {
        tag(field, 2)
        raw(value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))
    fun message(field: Int, build: ProtoWriter.() -> Unit) = bytes(field, ProtoWriter().apply(build).toByteArray())

    fun float(field: Int, value: Float) = apply {
        tag(field, 5)
        val bits = value.toRawBits()
        for (i in 0 until 4) out.write((bits ushr (8 * i)) and 0xFF)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** A parsed message: field number -> values in order (Long for varint/fixed, ByteArray for length-delimited). */
class ProtoMessage private constructor(private val fields: Map<Int, List<Any>>) {
    fun has(field: Int): Boolean = fields.containsKey(field)
    fun long(field: Int): Long? = fields[field]?.lastOrNull() as? Long
    fun int(field: Int): Int? = long(field)?.toInt()
    fun bool(field: Int): Boolean? = long(field)?.let { it != 0L }
    fun bytes(field: Int): ByteArray? = fields[field]?.lastOrNull() as? ByteArray
    fun string(field: Int): String? = bytes(field)?.toString(Charsets.UTF_8)
    fun message(field: Int): ProtoMessage? = bytes(field)?.let { runCatching { parse(it) }.getOrNull() }
    fun messages(field: Int): List<ProtoMessage> =
        fields[field].orEmpty().mapNotNull { (it as? ByteArray)?.let { b -> runCatching { parse(b) }.getOrNull() } }

    /**
     * Every length-delimited value in this message and, depth first, in the messages nested in it (at most [depth]
     * levels): where an undocumented command may carry its payload.
     */
    fun allBytes(depth: Int = 6): List<ByteArray> = fields.values.flatten().filterIsInstance<ByteArray>().flatMap { b ->
        val nested = if (depth > 0) runCatching { parse(b) }.getOrNull()?.allBytes(depth - 1).orEmpty() else emptyList()
        listOf(b) + nested
    }

    override fun toString(): String = fields.entries.joinToString(", ", "{", "}") { (k, v) ->
        "$k=" + v.joinToString("|") { if (it is ByteArray) it.hex() else it.toString() }
    }

    companion object {
        /** Throws [IllegalArgumentException] on malformed input. */
        fun parse(data: ByteArray): ProtoMessage {
            val fields = LinkedHashMap<Int, MutableList<Any>>()
            var i = 0
            fun varint(): Long {
                var shift = 0
                var result = 0L
                while (true) {
                    require(i < data.size && shift < 64) { "truncated varint" }
                    val b = data[i++].toInt() and 0xFF
                    result = result or ((b and 0x7F).toLong() shl shift)
                    if (b and 0x80 == 0) return result
                    shift += 7
                }
            }
            while (i < data.size) {
                val key = varint()
                val field = (key ushr 3).toInt()
                val value: Any = when ((key and 7).toInt()) {
                    0 -> varint()
                    1 -> { require(i + 8 <= data.size) { "truncated fixed64" }; var v = 0L; for (k in 0 until 8) v = v or ((data[i + k].toLong() and 0xFF) shl (8 * k)); i += 8; v }
                    2 -> { val n = varint().toInt(); require(n >= 0 && i + n <= data.size) { "truncated bytes" }; data.copyOfRange(i, i + n).also { i += n } }
                    5 -> { require(i + 4 <= data.size) { "truncated fixed32" }; var v = 0L; for (k in 0 until 4) v = v or ((data[i + k].toLong() and 0xFF) shl (8 * k)); i += 4; v }
                    else -> throw IllegalArgumentException("wire type ${key and 7}")
                }
                fields.getOrPut(field) { mutableListOf() }.add(value)
            }
            return ProtoMessage(fields)
        }
    }
}

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

internal fun String.unhex(): ByteArray {
    val s = filter { !it.isWhitespace() }
    require(s.length % 2 == 0) { "odd hex" }
    return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
