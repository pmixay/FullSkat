package com.fullskat.phone.keyboard

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** The board's Bluetooth service: firmware/esp32-keyboard/README.md, Protocol. */
object BoardProtocol {
    val SERVICE: UUID = UUID.fromString("f5ca0001-6b65-7962-6f61-7264466c5374")
    val KEYS: UUID = UUID.fromString("f5ca0002-6b65-7962-6f61-7264466c5374")
    val CONTROL: UUID = UUID.fromString("f5ca0003-6b65-7962-6f61-7264466c5374")
    val STATUS: UUID = UUID.fromString("f5ca0004-6b65-7962-6f61-7264466c5374")

    const val VERSION = 1

    fun start(strokes: Int, holdMs: Int): ByteArray =
        ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN).put(1).putInt(strokes).putShort(holdMs.toShort()).array()

    val STOP = byteArrayOf(2)
    val FORGET = byteArrayOf(3)
}

/** What the board says about itself: read on connecting and sent whenever it changes. */
data class BoardStatus(
    val protocol: Int,
    /** A computer is on its USB port and awake. */
    val computer: Boolean,
    val typing: Boolean,
    val capsLock: Boolean,
    /** Goes up with every job started. */
    val job: Int,
    val stop: Stop,
    val received: Long,
    val done: Long,
    /** Strokes the board can hold. */
    val capacity: Long,
    val firmware: Long,
) {
    /** Why the last job ended before its last stroke. */
    enum class Stop { NONE, PHONE, BUTTON, USB, LINK }

    companion object {
        fun parse(b: ByteArray): BoardStatus? {
            if (b.size < 20) return null
            val n = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            fun u32(at: Int) = n.getInt(at).toLong() and 0xFFFFFFFFL
            val flags = b[1].toInt()
            return BoardStatus(
                protocol = b[0].toInt() and 0xFF,
                computer = flags and 1 != 0,
                typing = flags and 2 != 0,
                capsLock = flags and 4 != 0,
                job = b[2].toInt() and 0xFF,
                stop = Stop.entries.getOrElse(b[3].toInt()) { Stop.LINK },
                received = u32(4),
                done = u32(8),
                capacity = u32(12),
                firmware = u32(16),
            )
        }
    }
}
