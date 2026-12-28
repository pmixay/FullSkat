package com.fullskat.core.link

import com.fullskat.core.ServerEndpoint
import com.fullskat.core.net.JsonModels
import com.fullskat.core.net.Session
import org.json.JSONObject

/**
 * How the phone links its watch, over the Wear OS data layer (Bluetooth, or Wi-Fi and the cloud when the watch is
 * away from the phone). There is no code to type: the phone, signed in, asks its server for a token for the watch
 * (`POST /v1/devices`) and sends it with the server's address. From then on the watch talks to the server on its
 * own; the phone is not needed again.
 *
 * Messages (paths), all JSON:
 *
 * * phone → watch [OFFER] `{}`: "I can link you" (Settings → Link the watch). The watch answers with a [REQUEST].
 * * watch → phone [REQUEST] `{"device_id", "device_name"}`: "link me" (also sent by the watch's own link screen).
 * * phone → watch [LINK] [Grant]: the server, its certificate pin and the watch's session.
 * * phone → watch [ERROR] `{"error": code}`: it could not ([Errors]).
 * * watch → phone [LINKED] `{"device_name"}`: the watch took the session.
 *
 * Code typed on a computer from the watch uses paths of its own: [KeyboardLink].
 *
 * Both apps carry the same application id and signing key, which the data layer requires, and advertise the
 * capabilities [PHONE_CAPABILITY] / [WATCH_CAPABILITY].
 */
object WatchLink {
    const val PREFIX = "/fullskat/"
    const val OFFER = "/fullskat/link-offer"
    const val REQUEST = "/fullskat/link-request"
    const val LINK = "/fullskat/link"
    const val ERROR = "/fullskat/link-error"
    const val LINKED = "/fullskat/linked"

    const val PHONE_CAPABILITY = "fullskat_phone"
    const val WATCH_CAPABILITY = "fullskat_watch"

    object Errors {
        /** The phone app has no account (or no server) yet. */
        const val SIGNED_OUT = "signed_out"

        /** The phone could not reach its server. */
        const val OFFLINE = "offline"

        /** The server refused (rate limit, an error). */
        const val SERVER = "server"

        /**
         * Local, never sent: a connected watch was told but no FullSkat answered (not installed, an old version, or
         * signed with another key: the data layer only joins apps with the same package and signing key).
         */
        const val NO_ANSWER = "no_answer"
    }

    /** Why no device could be told (local to each app, for its screen). */
    object Reach {
        /** This device has no Wear OS data layer (Google Play services, or the Wear OS / Galaxy Wearable app). */
        const val NO_WEAR_API = "no_wear_api"

        /** The data layer works but no watch / phone is connected right now. */
        const val NOT_CONNECTED = "not_connected"
    }

    /**
     * A watch asks to be linked. [signedIn] is false from watches that only ask while unlinked (this build); null from
     * older builds, which also asked while already linked: the phone then skips a watch already on its account.
     */
    data class Request(val deviceId: String, val deviceName: String, val signedIn: Boolean? = null)

    /** What the watch needs to be linked: where the server is and the session made for it. */
    data class Grant(val endpoint: ServerEndpoint, val session: Session)

    fun requestBytes(r: Request): ByteArray =
        JSONObject().put("device_id", r.deviceId).put("device_name", r.deviceName)
            .apply { if (r.signedIn != null) put("signed_in", r.signedIn) }.toString().toByteArray()

    fun request(bytes: ByteArray): Request? = runCatching {
        val o = JSONObject(String(bytes))
        Request(
            o.getString("device_id").takeIf { it.isNotBlank() } ?: return null,
            o.optString("device_name"),
            if (o.has("signed_in")) o.getBoolean("signed_in") else null,
        )
    }.getOrNull()

    fun grantBytes(g: Grant): ByteArray {
        val s = g.session
        val o = JSONObject()
            .put("url", g.endpoint.url)
            .put("token", s.token)
            .put("server_name", s.serverName.orEmpty())
            .put("user", JSONObject(JsonModels.userJson(s.user)))
            .put("device", JSONObject(JsonModels.deviceJson(s.device)))
            .put("info", JSONObject(JsonModels.modelInfoJson(s.info)))
        g.endpoint.pin?.let { o.put("pin", it) }
        return o.toString().toByteArray()
    }

    fun grant(bytes: ByteArray): Grant? = runCatching {
        val o = JSONObject(String(bytes))
        val url = ServerEndpoint.normalize(o.getString("url")) ?: return null
        val token = o.getString("token").takeIf { it.isNotBlank() } ?: return null
        Grant(
            ServerEndpoint(url, o.optString("pin").takeIf { it.isNotBlank() }),
            Session(
                token = token,
                serverName = o.optString("server_name").ifBlank { null },
                user = JsonModels.user(o.getJSONObject("user")),
                device = JsonModels.device(o.getJSONObject("device")),
                info = o.optJSONObject("info")?.let(JsonModels::modelInfo) ?: com.fullskat.core.net.ModelInfo(),
            ),
        )
    }.getOrNull()

    fun errorBytes(code: String): ByteArray = JSONObject().put("error", code).toString().toByteArray()

    fun error(bytes: ByteArray): String = runCatching { JSONObject(String(bytes)).optString("error") }.getOrDefault("").ifBlank { Errors.SERVER }

    fun linkedBytes(deviceName: String): ByteArray = JSONObject().put("device_name", deviceName).toString().toByteArray()

    fun linked(bytes: ByteArray): String = runCatching { JSONObject(String(bytes)).optString("device_name") }.getOrDefault("")
}
