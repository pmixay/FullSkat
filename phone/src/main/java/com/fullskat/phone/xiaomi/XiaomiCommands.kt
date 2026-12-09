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
    // Names and numbers as the watch firmware has them (`wear_thirdparty_app.proto`, read from the debug symbols of
    // Xiaomi's Vela watch image; docs/XIAOMI.md): the subtype is a ThirdpartyAppID, field 22 a ThirdpartyApp.

    const val GET_INSTALLED_LIST = 0
    const val PREPARE_INSTALL_APP = 1
    const val REPORT_INSTALL_RESULT = 2
    const val REMOVE_APP = 3
    const val LAUNCH_APP = 4
    /** Watch -> phone, whenever a quick app opens `system.interconnect`: is your app there? (`basic_info`) */
    const val REQUEST_PHONE_APP_STATUS = 6
    /** Phone -> watch: the answer (`app_status`). Until CONNECTED, the quick app's every send fails on the watch. */
    const val SYNC_PHONE_APP_STATUS = 7
    /** Phone -> quick app message (`message_content`). */
    const val SEND_PHONE_MESSAGE = 8
    /** Quick app -> phone message (`message_content`). */
    const val SEND_WEAR_MESSAGE = 9

    /** PhoneAppStatus.Status. */
    const val APP_CONNECTED = 1
    const val APP_DISCONNECTED = 2
    const val APP_UNINSTALLED = 3

    fun rpkList(): ByteArray = command(Command.RPK, GET_INSTALLED_LIST)

    fun rpkInstall(id: String, versionCode: Int, size: Int): ByteArray =
        command(Command.RPK, PREPARE_INSTALL_APP) { message(22) { message(2) { string(1, id); varint(2, versionCode); varint(3, size) } } }

    /** BasicInfo {package_name = 1, fingerprint = 2}. */
    private fun ProtoWriter.basicInfo(field: Int, id: String, fingerprint: ByteArray) =
        message(field) { string(1, id); bytes(2, fingerprint) }

    fun rpkDelete(id: String, fingerprint: ByteArray): ByteArray =
        command(Command.RPK, REMOVE_APP) { message(22) { basicInfo(5, id, fingerprint) } }

    /** Starts the quick app on the watch (LaunchInfo {basic_info, uri}): it comes up on the screen. */
    fun rpkLaunch(id: String, fingerprint: ByteArray, uri: String = id): ByteArray =
        command(Command.RPK, LAUNCH_APP) { message(22) { message(6) { basicInfo(1, id, fingerprint); string(2, uri) } } }

    /** Tells the watch whether the phone side of [id] is there (PhoneAppStatus {basic_info, status}). */
    fun phoneAppStatus(id: String, fingerprint: ByteArray, status: Int): ByteArray =
        command(Command.RPK, SYNC_PHONE_APP_STATUS) { message(22) { message(8) { basicInfo(1, id, fingerprint); varint(2, status) } } }

    /** One message for the quick app (MessageContent {basic_info, content}): its `onmessage` gets [payload] as data. */
    fun rpkMessage(id: String, fingerprint: ByteArray, payload: ByteArray): ByteArray =
        command(Command.RPK, SEND_PHONE_MESSAGE) { message(22) { message(9) { basicInfo(1, id, fingerprint); bytes(2, payload) } } }

    // --- Data upload (type 22) ---

    const val UPLOAD_RPK = 64

    fun uploadRequest(fileType: Int, md5: ByteArray, size: Int): ByteArray =
        command(Command.DATA_UPLOAD, 0) { message(24) { message(1) { varint(1, fileType); bytes(2, md5); varint(3, size) } } }

    /** An installed quick app as the watch lists it (AppItem {package_name, fingerprint, version_code, …, app_name}). */
    data class InstalledApp(val id: String, val sha: ByteArray, val name: String)

    fun installedApps(reply: Command): List<InstalledApp> =
        reply.body.message(22)?.message(1)?.messages(1).orEmpty().mapNotNull { a ->
            val id = a.string(1) ?: return@mapNotNull null
            InstalledApp(id, a.bytes(2) ?: ByteArray(0), a.string(5).orEmpty())
        }

    /**
     * The content of a quick app's message to the phone (SEND_WEAR_MESSAGE, MessageContent in field 9), if [c] is one
     * from [appId]. Any type-20 command with a message content counts, should a firmware use another subtype.
     */
    fun appPayload(c: Command, appId: String): ByteArray? {
        if (c.type != Command.RPK) return null
        val msg = c.body.message(22)?.message(9) ?: return null
        val from = msg.message(1)?.string(1)
        if (from != null && from != appId) return null
        return msg.bytes(2)
    }

    /**
     * When [c] is the watch's REQUEST_PHONE_APP_STATUS for [appId] (`{22: {5: {1: id, 2: fingerprint}}}`), the
     * fingerprint it names (empty when it names none), else null. The watch sends it whenever the quick app starts.
     */
    fun appStatusRequest(c: Command, appId: String): ByteArray? {
        if (c.type != Command.RPK || c.subtype != REQUEST_PHONE_APP_STATUS) return null
        val info = c.body.message(22)?.message(5)
        val id = info?.string(1)
        if (id != null && id != appId) return null
        return info?.bytes(2) ?: ByteArray(0)
    }
}
