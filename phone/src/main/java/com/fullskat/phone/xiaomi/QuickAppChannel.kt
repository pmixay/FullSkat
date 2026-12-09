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

    /** FullSkat Lite runs on the watch: it asked for the phone app's status, or sent a message. */
    val isOpen: Boolean get() = open

    /**
     * What the quick app sends, decoded to its JSON message, plus [STARTED] when it opens on the watch. That
     * REQUEST_PHONE_APP_STATUS is answered here at once with CONNECTED: until then the quick app's `interconnect`
     * refuses every send on the watch ("status is not connected"), so nothing of it would ever reach the phone.
     */
    val messages: Flow<JSONObject> = link.commands.mapNotNull { c ->
        onCommand(c)
        val asked = XiaomiCommands.appStatusRequest(c, appId)
        if (asked != null) {
            val fingerprint = asked.takeIf { it.isNotEmpty() } ?: sha ?: ByteArray(0)
            if (asked.isNotEmpty()) sha = asked
            link.send(XiaomiCommands.phoneAppStatus(appId, fingerprint, XiaomiCommands.APP_CONNECTED))
            open = true
            log("watch ${c.type}/${c.subtype}: FullSkat Lite started, answered connected")
            return@mapNotNull JSONObject().put("t", STARTED)
        }
        val message = XiaomiCommands.appPayload(c, appId)?.let(::decode)
        if (message != null) open = true // it runs: it just said something
        when {
            message != null -> log("watch ${c.type}/${c.subtype}: ${message.optString("t")}")
            // Anything else the watch says about quick apps goes to Details: how a firmware that differs shows up.
            c.type == Command.RPK && c.subtype !in QUIET -> log("quick app ${c.type}/${c.subtype}: ${c.body.toString().take(300)}")
        }
        message
    }

    private fun onCommand(c: Command) {
        if (c.type == Command.RPK && c.subtype == XiaomiCommands.REPORT_INSTALL_RESULT) {
            sha = null // (re)installed: a new fingerprint, and the app is not running
            open = false
        }
    }

    suspend fun installed(): List<XiaomiCommands.InstalledApp> =
        XiaomiCommands.installedApps(link.request(XiaomiCommands.rpkList(), Command.RPK, XiaomiCommands.GET_INSTALLED_LIST, 10_000))

    /** The installed FullSkat Lite, or null. */
    suspend fun find(): XiaomiCommands.InstalledApp? = installed().firstOrNull { it.id == appId }?.also { sha = it.sha }

    /**
     * Tells the watch the phone side is there (SYNC_PHONE_APP_STATUS CONNECTED), as Mi Fitness does when it connects:
     * a FullSkat Lite that was already open (the phone reconnected) can send again. False when it is not installed.
     */
    suspend fun announce(): Boolean {
        val s = sha ?: find()?.sha ?: return false
        link.send(XiaomiCommands.phoneAppStatus(appId, s, XiaomiCommands.APP_CONNECTED))
        return true
    }

    /**
     * Sends one message; false when the quick app is not installed. It never launches the app (LAUNCH_APP would bring it
     * up on the watch's screen): a closed app is told everything again when it starts.
     */
    suspend fun send(message: JSONObject): Boolean {
        val s = sha ?: find()?.sha ?: return false
        link.send(XiaomiCommands.rpkMessage(appId, s, message.toString().toByteArray(Charsets.UTF_8)))
        val t = message.optString("t")
        if (t != "level" && t != "delta" && t != "heard") log("to watch: $t" + if (t == "state") " linked=${message.opt("linked")}" else "")
        return true
    }

    /** The phone side goes away (SYNC_PHONE_APP_STATUS DISCONNECTED): the watch app's sends fail at once again. */
    suspend fun end() {
        val s = sha ?: return
        if (open) runCatching { link.send(XiaomiCommands.phoneAppStatus(appId, s, XiaomiCommands.APP_DISCONNECTED)) }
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
         * Not a message of the app's own: FullSkat Lite opened on the watch (its REQUEST_PHONE_APP_STATUS). The phone
         * answers it as it answers `hello`, without waiting for the app to ask.
         */
        const val STARTED = "started"

        /** Replies to what the phone asked (the app list, install answers) and the phone's own commands. */
        private val QUIET = setOf(
            XiaomiCommands.GET_INSTALLED_LIST, XiaomiCommands.PREPARE_INSTALL_APP, XiaomiCommands.REPORT_INSTALL_RESULT,
            XiaomiCommands.REMOVE_APP,
        )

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
