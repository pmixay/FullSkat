package com.fullskat.phone.xiaomi

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * FullSkat Lite's side of an authenticated [XiaomiLink]: installing the quick app and exchanging its messages
 * (what `system.interconnect` sends and receives on the watch). Messages are small JSON objects (docs/XIAOMI.md).
 */
class QuickAppChannel(private val link: XiaomiLink, val appId: String, private val log: (String) -> Unit = {}) {
    @Volatile private var sha: ByteArray? = null
    @Volatile private var open = false

    /** The quick app's channel is up: the app runs on the watch (it said so with 20/6, or answered our 20/4). */
    val isOpen: Boolean get() = open

    /** What the quick app sends, decoded to its JSON message. */
    val messages: Flow<JSONObject> = link.commands.mapNotNull { c ->
        onCommand(c)
        val message = XiaomiCommands.appPayload(c, appId)?.let(::decode)
            ?: if (XiaomiCommands.appStarted(c, appId)) JSONObject().put("t", STARTED) else null
        when {
            message != null -> log("watch ${c.type}/${c.subtype}: ${message.optString("t")}")
            // Anything else the watch says about quick apps goes to Details: the format the firmware uses for app
            // messages is not documented, and this is how a different one shows up.
            c.type == Command.RPK && c.subtype !in setOf(0, 1, 2, 3) -> log("quick app ${c.type}/${c.subtype}: ${c.body.toString().take(300)}")
        }
        message
    }

    private fun onCommand(c: Command) {
        if (c.type != Command.RPK) return
        when (c.subtype) {
            6 -> open = true
            2 -> { sha = null; open = false } // (re)installed: a new package hash
            7 -> open = false
        }
    }

    suspend fun installed(): List<XiaomiCommands.InstalledApp> =
        XiaomiCommands.installedApps(link.request(XiaomiCommands.rpkList(), Command.RPK, 0, 10_000))

    /** The installed FullSkat Lite, or null. */
    suspend fun find(): XiaomiCommands.InstalledApp? = installed().firstOrNull { it.id == appId }?.also { sha = it.sha }

    /** Sends one message; false when the quick app is not installed. */
    suspend fun send(message: JSONObject): Boolean {
        val s = sha ?: find()?.sha ?: return false
        if (!open) {
            val launched = link.expect(Command.RPK, 6)
            link.send(XiaomiCommands.rpkOpen(appId, s))
            open = withTimeoutOrNull(5_000) { launched.await() } != null
            if (open) log("app channel open")
            if (!open) {
                launched.cancel()
                log("no launch answer; sending anyway")
                open = true
            }
        }
        link.send(XiaomiCommands.rpkMessage(appId, s, message.toString().toByteArray(Charsets.UTF_8)))
        val t = message.optString("t")
        if (t != "level" && t != "delta" && t != "heard") log("to watch: $t" + if (t == "state") " linked=${message.opt("linked")}" else "")
        return true
    }

    suspend fun end() {
        val s = sha ?: return
        if (open) link.send(XiaomiCommands.rpkSessionEnd(appId, s))
        open = false
    }

    /** Installs [rpk] (also over an older version); [progress] runs from 0 to 1. Throws [XiaomiException]. */
    suspend fun install(rpk: RpkPackage, progress: (Float) -> Unit) {
        progress(0f)
        val start = link.request(XiaomiCommands.rpkInstall(rpk.id, rpk.versionCode, rpk.bytes.size), Command.RPK, 1, 20_000)
        val status = start.body.message(22)?.message(3)?.int(1) ?: start.body.int(100) ?: 0
        if (status != 0) throw XiaomiException(XiaomiException.INSTALL_REFUSED, "install refused ($status)")
        val ack = link.request(XiaomiCommands.uploadRequest(XiaomiCommands.UPLOAD_RPK, rpk.md5, rpk.bytes.size), Command.DATA_UPLOAD, 0, 20_000)
            .body.message(24)?.message(2)
        val errno = ack?.int(2) ?: 0
        if (errno != 0) throw XiaomiException(XiaomiException.INSTALL_REFUSED, "upload refused ($errno)")
        val chunk = ack?.int(5)?.takeIf { it > 64 } ?: 2048
        val resume = ack?.int(4)?.takeIf { it in 0 until rpk.bytes.size } ?: 0
        val parts = RpkPackage.parts(rpk.uploadBlob(resume = resume), chunk)
        log("uploading ${rpk.bytes.size} bytes in ${parts.size} parts of $chunk")
        val installed = link.expect(Command.RPK, 2)
        parts.forEachIndexed { i, part ->
            link.sendData(SppV2.CHANNEL_DATA, SppV2.OPCODE_PLAIN, part)
            progress(0.9f * (i + 1) / parts.size)
        }
        val done = withTimeoutOrNull(90_000) { installed.await() }
        if (done == null) {
            installed.cancel()
            log("no install confirmation; checking the app list")
            if (installed().none { it.id == rpk.id }) throw XiaomiException(XiaomiException.TIMEOUT, "the watch did not confirm the install")
        }
        sha = null
        open = false
        progress(1f)
    }

    companion object {
        /**
         * Not a message of the app's own: the watch's 20/6 for FullSkat Lite, which it sends whenever the app starts
         * (and in answer to 20/4). The app's own messages (`hello`) do not reach the phone on every firmware, so the
         * phone answers this one as it answers `hello`.
         */
        const val STARTED = "started"

        /** The watch sends `{m: "<json>"}` (system.interconnect's data object); plain JSON is accepted too. */
        fun decode(payload: ByteArray): JSONObject? {
            val o = runCatching { JSONObject(payload.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
            if (o.has("t")) return o
            val inner = o.opt("m") ?: o.optJSONObject("data")?.opt("m") ?: return null
            return when (inner) {
                is JSONObject -> inner
                is String -> runCatching { JSONObject(inner) }.getOrNull()
                else -> null
            }?.takeIf { it.has("t") }
        }
    }
}
