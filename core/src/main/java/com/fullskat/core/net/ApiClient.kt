package com.fullskat.core.net

import android.util.Log
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject
import com.fullskat.core.ServerEndpoint
import java.io.IOException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.util.concurrent.TimeUnit

/**
 * HTTP client for the FullSkat server, protocol v2 (docs/PROTOCOL.md): accounts, devices, prefs, sync, live
 * events, attachments, chat and the owner's server settings. One shared OkHttpClient keeps the TLS session warm
 * between calls, which is the single biggest network power saver on a watch. The server is whatever [endpoint]
 * says (set on first launch, see [ServerEndpoint]); with a pinned certificate only that certificate is trusted.
 */
class ApiClient(initial: ServerEndpoint?) {
    constructor(baseUrl: String) : this(ServerEndpoint(baseUrl))

    private class Clients(val endpoint: ServerEndpoint, val http: OkHttpClient, val streaming: OkHttpClient)

    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Volatile private var clients: Clients? = initial?.let(::clientsFor)

    /** The server in use, null before one is chosen. */
    val endpoint: ServerEndpoint? get() = clients?.endpoint

    /** Switches to another server (or none); calls already running finish on the old one. */
    fun setEndpoint(endpoint: ServerEndpoint?) {
        if (endpoint == clients?.endpoint) return
        clients = endpoint?.let(::clientsFor)
    }

    val http: OkHttpClient get() = current().http

    /** Long-lived streams (live events) must not time out between pings. */
    private val streaming: OkHttpClient get() = current().streaming

    private val baseUrl: String get() = current().endpoint.url

    private fun current(): Clients = clients ?: throw ApiException.Network("no server chosen")

    private fun clientsFor(endpoint: ServerEndpoint): Clients {
        val http = endpoint.pin?.let { pinned(base, it) } ?: base
        return Clients(endpoint, http, http.newBuilder().readTimeout(70, TimeUnit.SECONDS).build())
    }

    private val json = "application/json; charset=utf-8".toMediaType()

    // ---------------------------------------------------------------- accounts

    suspend fun register(passcode: String, name: String, deviceId: String, deviceName: String, kind: String): Session = io {
        val body = JSONObject().put("passcode", passcode).put("name", name).put("device_id", deviceId)
            .put("device_name", deviceName).put("device_kind", kind)
        call(post("/v1/register", body, token = null)) { code, text ->
            when (code) {
                200, 201 -> JsonModels.session(JSONObject(text), firstSetupDefault = code == 201)
                401 -> throw ApiException.WrongPasscode()
                else -> throw error(code, text)
            }
        }
    }

    /**
     * Sign-in with a linking code another signed-in device showed ([createLinkCode]) instead of the passcode: this
     * device joins that account, its dialogs included. Throws WrongCode, Locked, RateLimited, Network...
     */
    suspend fun redeemLinkCode(code: String, deviceId: String, deviceName: String, kind: String): Session = io {
        val body = JSONObject().put("code", code).put("device_id", deviceId).put("device_name", deviceName)
            .put("device_kind", kind)
        call(post("/v1/link-codes/redeem", body, token = null)) { status, text ->
            when (status) {
                200, 201 -> JsonModels.session(JSONObject(text), firstSetupDefault = false)
                401 -> throw ApiException.WrongCode()
                400 -> {
                    val e = error(status, text)
                    throw if ((e as? ApiException.Server)?.code == "invalid_code_format") ApiException.WrongCode() else e
                }
                else -> throw error(status, text)
            }
        }
    }

    /** A short-lived code ([LinkCode]) with which another device signs in to this account. */
    suspend fun createLinkCode(token: String): LinkCode = io {
        call(post("/v1/link-codes", JSONObject(), token)) { status, text ->
            if (status != 200 && status != 201) throw error(status, text)
            val o = JSONObject(text)
            LinkCode(o.getString("code"), o.optInt("expires_in", 600))
        }
    }

    /** `GET /healthz` of a server that is not (yet) the one in use: true when a FullSkat server answers there. */
    suspend fun check(endpoint: ServerEndpoint): Boolean = io {
        val client = clientsFor(endpoint).http.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(endpoint.url + "/healthz").get().build()
        withCall(client, req) { resp ->
            val text = resp.body.string()
            resp.code == 200 && runCatching { JSONObject(text).optBoolean("ok") }.getOrDefault(false)
        }
    }

    /**
     * The certificate a server shows, without trusting it: for an address whose certificate no CA signed (the
     * installer's self-signed one), so the user can compare its fingerprint and pin it. Null when there is none.
     */
    suspend fun peekCertificate(url: String): X509Certificate? = io {
        var seen: X509Certificate? = null
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                seen = chain.firstOrNull()
                throw CertificateException("only looking") // never trusted: the handshake stops here
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(tm), null) }
        val client = base.newBuilder().sslSocketFactory(ctx.socketFactory, tm).connectTimeout(8, TimeUnit.SECONDS).build()
        runCatching { client.newCall(Request.Builder().url("$url/healthz").get().build()).execute().close() }
        seen
    }

    /** The signed-in user adds another device (its watch) and gets that device's session, token included. */
    suspend fun addDevice(token: String, deviceId: String, deviceName: String, kind: String): Session = io {
        val body = JSONObject().put("device_id", deviceId).put("device_name", deviceName).put("device_kind", kind)
        call(post("/v1/devices", body, token)) { code, text ->
            if (code != 200 && code != 201) throw error(code, text)
            JsonModels.session(JSONObject(text), firstSetupDefault = false)
        }
    }

    suspend fun me(token: String): Session = io {
        call(get("/v1/me", token)) { code, text ->
            if (code != 200) throw error(code, text)
            JsonModels.session(JSONObject(text), firstSetupDefault = false, token = token)
        }
    }

    suspend fun rename(token: String, name: String): User = io {
        val req = Request.Builder().url("$baseUrl/v1/me").header("Authorization", "Bearer $token")
            .patch(JSONObject().put("name", name).toString().toRequestBody(json)).build()
        call(req) { code, text ->
            if (code != 200) throw error(code, text)
            val o = JSONObject(text)
            JsonModels.user(o.optJSONObject("user") ?: o)
        }
    }

    suspend fun devices(token: String): List<Device> = io {
        call(get("/v1/devices", token)) { code, text ->
            if (code != 200) throw error(code, text)
            JsonModels.list(JSONObject(text).optJSONArray("devices"), JsonModels::device)
        }
    }

    suspend fun unlink(token: String, deviceId: String) = io {
        call(delete("/v1/devices/${enc(deviceId)}", token)) { code, text -> if (code !in 200..299) throw error(code, text) }
    }

    // ---------------------------------------------------------------- prefs, dialogs, sync

    suspend fun prefs(token: String): Prefs = io {
        call(get("/v1/prefs", token)) { code, text ->
            if (code != 200) throw error(code, text)
            JsonModels.prefs(JSONObject(text).optJSONObject("prefs"))
        }
    }

    /** Sends the given keys only; [clear] lists keys to reset to the server default (sent as null). */
    suspend fun putPrefs(token: String, prefs: Prefs, clear: Set<String> = emptySet()): Prefs = io {
        val body = JsonModels.prefsJson(prefs)
        for (key in clear) body.put(key, JSONObject.NULL)
        val req = Request.Builder().url("$baseUrl/v1/prefs").header("Authorization", "Bearer $token")
            .put(body.toString().toRequestBody(json)).build()
        call(req) { code, text ->
            if (code != 200) throw error(code, text)
            JsonModels.prefs(JSONObject(text).optJSONObject("prefs"))
        }
    }

    suspend fun createDialog(token: String, id: String, title: String, createdAt: Long) = io {
        val body = JSONObject().put("id", id).put("title", title).put("created_at", createdAt)
        call(post("/v1/dialogs", body, token)) { code, text -> if (code !in 200..299) throw error(code, text) }
    }

    suspend fun renameDialog(token: String, id: String, title: String) = io {
        val req = Request.Builder().url("$baseUrl/v1/dialogs/${enc(id)}").header("Authorization", "Bearer $token")
            .patch(JSONObject().put("title", title).toString().toRequestBody(json)).build()
        call(req) { code, text -> if (code !in 200..299 && code != 404) throw error(code, text) }
    }

    suspend fun deleteDialog(token: String, id: String) = io {
        call(delete("/v1/dialogs/${enc(id)}", token)) { code, text -> if (code !in 200..299 && code != 404) throw error(code, text) }
    }

    suspend fun deleteMessage(token: String, id: String) = io {
        call(delete("/v1/messages/${enc(id)}", token)) { code, text -> if (code !in 200..299 && code != 404) throw error(code, text) }
    }

    suspend fun sync(token: String, since: Long, limit: Int = 500): SyncPage = io {
        call(get("/v1/sync?since=$since&limit=$limit", token)) { code, text ->
            if (code != 200) throw error(code, text)
            JsonModels.syncPage(JSONObject(text), since)
        }
    }

    // ---------------------------------------------------------------- attachments

    suspend fun uploadAttachment(token: String, bytes: ByteArray, mime: String): AttachmentRef = io {
        val req = Request.Builder().url("$baseUrl/v1/attachments").header("Authorization", "Bearer $token")
            .post(bytes.toRequestBody(mime.toMediaType())).build()
        call(req) { code, text ->
            if (code != 201 && code != 200) throw error(code, text)
            JsonModels.attachment(JSONObject(text))
        }
    }

    /** The JPEG of an attachment ([thumb]: at most 320 px), or null when it is gone. */
    suspend fun downloadAttachment(token: String, id: String, thumb: Boolean): ByteArray? = io {
        val req = Request.Builder().url("$baseUrl/v1/attachments/${enc(id)}" + if (thumb) "?size=thumb" else "")
            .header("Authorization", "Bearer $token").get().build()
        withCall(http, req) { resp ->
            when (resp.code) {
                200 -> resp.body.bytes()
                404 -> null
                else -> throw error(resp.code, resp.body.string())
            }
        }
    }

    // ---------------------------------------------------------------- chat and events

    /** One chat turn as server-sent events. Closing the flow does not stop the answer on the server; [stop] does. */
    fun chat(token: String, request: ChatRequest): Flow<ChatEvent> = flow {
        val message = JSONObject().put("id", request.messageId).put("content", request.content)
            .put("attachments", JSONArray(request.attachments)).put("created_at", request.createdAt)
        val body = JSONObject().put("dialog_id", request.dialogId).put("message", message)
            .put("answer_id", request.answerId).put("locale", request.locale)
        request.model?.let { body.put("model", it) }
        request.effort?.let { body.put("effort", it) }
        request.webSearch?.let { body.put("web_search", it) }
        request.figures?.let { body.put("figures", it) }
        val req = post("/v1/chat", body, token).newBuilder().header("Accept", "text/event-stream").build()
        withCall(http, req) { resp ->
            if (resp.code != 200) throw error(resp.code, resp.body.string(), resp.header("Retry-After")?.toIntOrNull())
            // A 200 means the question is saved (the server saves it before it answers): the model may still be
            // silent for a long while (thinking, searching) before the first event.
            emit(ChatEvent.Accepted)
            readEvents(resp.body.source()) { event, data ->
                val ev = JsonModels.chatEvent(event, data) ?: return@readEvents true
                emit(ev)
                ev !is ChatEvent.Done && ev !is ChatEvent.Error
            }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun stop(token: String, answerId: String) = io {
        call(post("/v1/messages/${enc(answerId)}/stop", JSONObject(), token)) { code, text ->
            if (code !in 200..299 && code != 404) throw error(code, text)
        }
    }

    /** `GET /v1/events` until the server closes it or the collector stops; reconnecting is up to the caller. */
    fun events(token: String): Flow<LiveEvent> = flow {
        val req = get("/v1/events", token).newBuilder().header("Accept", "text/event-stream").build()
        withCall(streaming, req) { resp ->
            if (resp.code != 200) throw error(resp.code, resp.body.string())
            readEvents(resp.body.source()) { event, data ->
                when (event) {
                    "changed" -> emit(LiveEvent.Changed(runCatching { JSONObject(data).optLong("seq") }.getOrDefault(0L)))
                    "revoked" -> { emit(LiveEvent.Revoked); return@readEvents false }
                }
                true
            }
        }
    }.flowOn(Dispatchers.IO)

    // ---------------------------------------------------------------- the owner's server settings

    suspend fun gateway(token: String): Gateway = io {
        call(get("/v1/admin/gateway", token)) { code, text ->
            if (code != 200) throw error(code, text)
            JsonModels.gateway(JSONObject(text))
        }
    }

    /** [apiKey] null keeps the stored key; an empty [baseUrl] goes back to the server's own configuration. */
    suspend fun putGateway(token: String, baseUrl: String, apiKey: String?, models: String): Gateway = io {
        val body = JSONObject().put("base_url", baseUrl).put("models", models)
        if (apiKey != null) body.put("api_key", apiKey)
        val req = Request.Builder().url("${this.baseUrl}/v1/admin/gateway").header("Authorization", "Bearer $token")
            .put(body.toString().toRequestBody(json)).build()
        call(req) { code, text ->
            if (code != 200) throw error(code, text)
            JsonModels.gateway(JSONObject(text))
        }
    }

    suspend fun codexAccounts(token: String): List<CodexAccount> = io {
        call(get("/v1/admin/codex/accounts", token)) { code, text ->
            if (code != 200) throw error(code, text)
            JsonModels.list(JSONObject(text).optJSONArray("accounts"), JsonModels::codexAccount)
        }
    }

    /** Starts adding a ChatGPT account to the server's Codex LB: [method] "device" (a code) or "browser" (a link). */
    suspend fun codexSignIn(token: String, method: String): CodexSignIn = io {
        call(post("/v1/admin/codex/accounts", JSONObject().put("method", method), token)) { code, text ->
            if (code != 200) throw error(code, text)
            JsonModels.codexSignIn(JSONObject(text))
        }
    }

    /** "pending", "success" or "error" (with the reason) of a sign-in. */
    suspend fun codexSignInStatus(token: String, flowId: String): Pair<String, String> = io {
        call(get("/v1/admin/codex/sign-ins/${enc(flowId)}", token)) { code, text ->
            if (code != 200) throw error(code, text)
            val o = JSONObject(text)
            o.optString("status", "pending") to o.optString("error")
        }
    }

    suspend fun codexSignInCallback(token: String, flowId: String, callbackUrl: String): Pair<String, String> = io {
        call(post("/v1/admin/codex/sign-ins/${enc(flowId)}/callback", JSONObject().put("callback_url", callbackUrl), token)) { code, text ->
            if (code != 200) throw error(code, text)
            val o = JSONObject(text)
            o.optString("status", "error") to o.optString("error")
        }
    }

    /** [action]: "pause", "resume" or "delete". */
    suspend fun codexAccountAction(token: String, accountId: String, action: String) = io {
        val req = if (action == "delete") delete("/v1/admin/codex/accounts/${enc(accountId)}", token)
        else post("/v1/admin/codex/accounts/${enc(accountId)}/$action", JSONObject(), token)
        call(req) { code, text -> if (code !in 200..299) throw error(code, text) }
    }

    // ---------------------------------------------------------------- plumbing

    /** Reads SSE frames, calling [onEvent] for each until it returns false or the stream ends. */
    private suspend fun readEvents(source: BufferedSource, onEvent: suspend (String, String) -> Boolean) {
        var event = "message"
        val data = StringBuilder()
        while (true) {
            currentCoroutineContext().ensureActive()
            val line = try {
                source.readUtf8Line()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive() // cancelled: the call was closed under the read
                throw ApiException.Network(e.message ?: "stream")
            } ?: break
            when {
                line.isEmpty() -> {
                    if (data.isNotEmpty() && !onEvent(event, data.toString())) return
                    event = "message"
                    data.setLength(0)
                }
                line.startsWith(":") -> Unit
                line.startsWith("event:") -> event = line.substring(6).trim()
                line.startsWith("data:") -> {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.substring(5).trimStart())
                }
            }
        }
    }

    private fun get(path: String, token: String) =
        Request.Builder().url(baseUrl + path).header("Authorization", "Bearer $token").get().build()

    private fun delete(path: String, token: String) =
        Request.Builder().url(baseUrl + path).header("Authorization", "Bearer $token").delete().build()

    private fun post(path: String, body: JSONObject, token: String?): Request {
        val b = Request.Builder().url(baseUrl + path).post(body.toString().toRequestBody(json) as RequestBody)
        if (token != null) b.header("Authorization", "Bearer $token")
        return b.build()
    }

    private suspend fun <T> call(req: Request, handle: (Int, String) -> T): T = callWith(http, req, handle)

    private suspend fun <T> callWith(client: OkHttpClient, req: Request, handle: (Int, String) -> T): T =
        withCall(client, req) { resp ->
            val text = resp.body.string()
            if (resp.code == 429) throw error(429, text, resp.header("Retry-After")?.toIntOrNull())
            handle(resp.code, text)
        }

    /**
     * Runs the call on this thread and hands the open response to [block]. The call is tied to the coroutine: a
     * watcher child closes it as soon as the coroutine is cancelled, which also unblocks a read of its body that
     * is waiting on the network (a long-poll, an event stream, a streaming answer).
     */
    private suspend fun <T> withCall(client: OkHttpClient, req: Request, block: suspend (Response) -> T): T = coroutineScope {
        val call = client.newCall(req)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            val response = try {
                call.execute()
            } catch (e: IOException) {
                ensureActive()
                throw ApiException.Network(e.message ?: "network")
            }
            response.use { block(it) }
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** The exception for a failed response: 401 → Unauthorized, 429 → RateLimited/Locked, 404 → NotFound. */
    private fun error(status: Int, text: String, retryAfterHeader: Int? = null): ApiException {
        val (code, message, bodyRetry) = runCatching {
            val o = JSONObject(text)
            Triple(o.optString("error"), o.optString("message").ifBlank { o.optString("error") }, o.optInt("retry_after", 0))
        }.getOrDefault(Triple("", text.take(120), 0))
        val retry = retryAfterHeader ?: bodyRetry
        return when (status) {
            401 -> if (code == "invalid_passcode") ApiException.WrongPasscode() else ApiException.Unauthorized(message)
            403 -> ApiException.Forbidden(message)
            404 -> ApiException.NotFound(code, message)
            429 -> if (code == "locked") ApiException.Locked(retry.takeIf { it > 0 } ?: 60)
            else ApiException.RateLimited(retry.takeIf { it > 0 } ?: 30, code.ifBlank { "rate_limited" })
            else -> ApiException.Server(status, message, code, retry)
        }
    }

    companion object {
        private const val TAG = "ApiClient"

        /** A client that trusts exactly the certificate with this pin, for this server only (any host name it is reached by). */
        internal fun pinned(base: OkHttpClient, pin: String): OkHttpClient {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    val leaf = chain.firstOrNull() ?: throw CertificateException("no certificate")
                    if (ServerEndpoint.pinOf(leaf) != pin) throw CertificateException("the server's certificate changed")
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(tm), null) }
            return base.newBuilder()
                .sslSocketFactory(ctx.socketFactory, tm)
                // The pin is the identity; the self-signed certificate names an IP address the host may differ from.
                .hostnameVerifier { _, session ->
                    (session.peerCertificates.firstOrNull() as? X509Certificate)?.let { ServerEndpoint.pinOf(it) == pin } == true
                }
                .build()
        }

        internal fun warn(message: String) {
            runCatching { Log.w(TAG, message) }
        }
    }
}
