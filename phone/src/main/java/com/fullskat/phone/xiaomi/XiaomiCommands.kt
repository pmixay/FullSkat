package com.fullskat.phone.xiaomi

import java.util.Calendar
import java.util.TimeZone

/** A protobuf `Command` (docs/XIAOMI.md): service [type], operation [subtype] and the whole message. */
class Command(val type: Int, val subtype: Int, val body: ProtoMessage) {
    override fun toString() = "$type/$subtype $body"

    companion object {
        const val AUTH = 1
        const val SYSTEM = 2
        const val RPK = 20
        const val DATA_UPLOAD = 22

        fun parse(bytes: ByteArray): Command {
            val m = ProtoMessage.parse(bytes)
            return Command(m.int(1) ?: -1, m.int(2) ?: -1, m)
        }
    }
}

/** The phone's side of the messages FullSkat uses, field numbers per docs/XIAOMI.md. */
object XiaomiCommands {
    private fun command(type: Int, subtype: Int, body: ProtoWriter.() -> Unit = {}): ByteArray =
        ProtoWriter().varint(1, type).varint(2, subtype).apply(body).toByteArray()

    // --- Authentication (type 1, plaintext) ---

    fun authStart(phoneNonce: ByteArray): ByteArray =
        command(Command.AUTH, 26) { message(3) { message(30) { bytes(1, phoneNonce) } } }

    /** The phone's device info (encrypted in the confirm step): Android, API level, model name, region. */
    fun companionDevice(apiLevel: Int, model: String, region: String): ByteArray =
        ProtoWriter().varint(1, 0).float(2, apiLevel.toFloat()).string(3, model).varint(4, 224).string(5, region).toByteArray()

    fun authConfirm(keys: SessionKeys, phoneNonce: ByteArray, watchNonce: ByteArray, deviceInfo: ByteArray): ByteArray {
        val proof = XiaomiCrypto.hmacSha256(keys.appKey, phoneNonce, watchNonce)
        val nonce = keys.appNonce + ByteArray(8)
        val info = XiaomiCrypto.ccmEncrypt(keys.appKey, nonce, deviceInfo, 4)
        return command(Command.AUTH, 27) { message(3) { message(32) { bytes(1, proof); bytes(2, info) } } }
    }

    // --- System (type 2) ---

    fun battery(): ByteArray = command(Command.SYSTEM, 1)
    fun deviceInfo(): ByteArray = command(Command.SYSTEM, 2)

    /** The phone's clock and time zone (offsets in 15-minute units). */
    fun clock(nowMs: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault(), is24h: Boolean = true): ByteArray {
        val c = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
        val dst = if (zone.inDaylightTime(c.time)) zone.dstSavings else 0
        return command(Command.SYSTEM, 3) {
            message(4) {
                message(4) {
                    message(1) { varint(1, c.get(Calendar.YEAR)); varint(2, c.get(Calendar.MONTH) + 1); varint(3, c.get(Calendar.DAY_OF_MONTH)) }
                    message(2) {
                        varint(1, c.get(Calendar.HOUR_OF_DAY)); varint(2, c.get(Calendar.MINUTE))
                        varint(3, c.get(Calendar.SECOND)); varint(4, c.get(Calendar.MILLISECOND))
                    }
                    message(3) { sint32(1, zone.rawOffset / 900_000); sint32(2, dst / 900_000); string(3, zone.id) }
                    bool(4, !is24h)
                }
            }
        }
    }

    // --- Quick apps (type 20) ---

    fun rpkList(): ByteArray = command(Command.RPK, 0)

    fun rpkInstall(id: String, versionCode: Int, size: Int): ByteArray =
        command(Command.RPK, 1) { message(22) { message(2) { string(1, id); varint(2, versionCode); varint(3, size) } } }

    private fun ProtoWriter.app(id: String, sha: ByteArray) = message(1) { string(1, id); bytes(2, sha) }

    fun rpkDelete(id: String, sha: ByteArray): ByteArray =
        command(Command.RPK, 3) { message(22) { message(5) { string(1, id); bytes(2, sha) } } }

    /** Opens the phone <-> quick app channel ("launch"); the watch answers 20/6. */
    fun rpkOpen(id: String, sha: ByteArray, wearPackage: String = id): ByteArray =
        command(Command.RPK, 4) { message(22) { message(6) { app(id, sha); string(2, wearPackage) } } }

    fun rpkSessionEnd(id: String, sha: ByteArray): ByteArray =
        command(Command.RPK, 7) { message(22) { message(8) { app(id, sha); varint(2, 1) } } }

    fun rpkMessage(id: String, sha: ByteArray, payload: ByteArray): ByteArray =
        command(Command.RPK, 8) { message(22) { message(9) { app(id, sha); bytes(2, payload) } } }

    // --- Data upload (type 22) ---

    const val UPLOAD_RPK = 64

    fun uploadRequest(fileType: Int, md5: ByteArray, size: Int): ByteArray =
        command(Command.DATA_UPLOAD, 0) { message(24) { message(1) { varint(1, fileType); bytes(2, md5); varint(3, size) } } }

    /** An installed quick app as the watch lists it. */
    data class InstalledApp(val id: String, val sha: ByteArray, val name: String)

    fun installedApps(reply: Command): List<InstalledApp> =
        reply.body.message(22)?.message(1)?.messages(1).orEmpty().mapNotNull { a ->
            val id = a.string(1) ?: return@mapNotNull null
            InstalledApp(id, a.bytes(2) ?: ByteArray(0), a.string(5).orEmpty())
        }

    /**
     * The bytes a quick app sent to the phone, if [c] carries any. Which subtype and field the watch uses for that is
     * not documented anywhere: the message part of `RpkMessage` (22.9.2) is read first, then any value anywhere in a
     * type-20 command that reads as a FullSkat Lite message (`{"t"}`, `{"m"}` or `{"data":{"m"}}`). A message part
     * addressed to another app is never read.
     */
    fun appPayload(c: Command, appId: String): ByteArray? {
        if (c.type != Command.RPK) return null
        val msg = c.body.message(22)?.message(9)
        val from = msg?.message(1)?.string(1)
        if (from != null && from != appId) return null
        msg?.bytes(2)?.let { return it }
        if (c.subtype in QUIET_RPK) return null // replies the phone asked for: app lists, install answers
        return c.body.allBytes().firstOrNull { QuickAppChannel.decode(it) != null }
    }

    /**
     * Whether [c] is the watch's 20/6 for [appId]: `{22: {5: {1: id, 2: sha}}}`, sent when the quick app starts and in
     * answer to [rpkOpen]. Without an app id it is taken as ours (the phone opened no other app).
     */
    fun appStarted(c: Command, appId: String): Boolean {
        if (c.type != Command.RPK || c.subtype != 6) return false
        val rpk = c.body.message(22)
        val id = rpk?.message(5)?.string(1) ?: rpk?.message(6)?.message(1)?.string(1)
        return id == null || id == appId
    }

    /** Type-20 replies that never carry a quick app's message. */
    private val QUIET_RPK = setOf(0, 1, 2, 3)
}
