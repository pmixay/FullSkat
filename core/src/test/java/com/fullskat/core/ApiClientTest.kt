package com.fullskat.core

import com.fullskat.core.net.ApiClient
import com.fullskat.core.net.ApiException
import com.fullskat.core.net.ChatEvent
import com.fullskat.core.net.ChatRequest
import com.fullskat.core.net.JsonModels
import com.fullskat.core.net.LiveEvent
import com.fullskat.core.net.Prefs
import com.fullskat.core.net.UsageWindow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The v2 client against a scripted server: request shapes and parsing (docs/PROTOCOL.md). */
class ApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ApiClient

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        api = ApiClient(server.url("").toString().trimEnd('/'))
    }

    @After fun tearDown() = server.close()

    private fun json(code: Int, body: String, headers: Map<String, String> = emptyMap()) {
        val b = MockResponse.Builder().code(code).body(body).addHeader("Content-Type", "application/json")
        headers.forEach { (k, v) -> b.addHeader(k, v) }
        server.enqueue(b.build())
    }

    private fun sse(body: String) =
        server.enqueue(MockResponse.Builder().code(200).body(body).addHeader("Content-Type", "text/event-stream").build())

    private val modelInfo = """"model":"claude-haiku-5-5","models":["claude-haiku-5-5","k3.1-pro"],"effort":"medium",
        "model_efforts":{"claude-haiku-5-5":{"efforts":["low","medium","high"],"default":"medium"},"k3.1-pro":{"efforts":[],"default":""}},
        "providers":{"anthropic":{"ok":true,"reason":"","models":["claude-haiku-5-5"],"usage":{"remaining":0.4,"label":"$4",
                     "windows":[{"seconds":604800,"remaining":0.9,"resets_at":1795996800},{"seconds":18000,"remaining":0.4,"resets_at":null}]}},
                     "kimi":{"ok":false,"reason":"upstream_auth","models":[],"usage":null}},
        "web_search":true,"figures":false"""

    @Test fun registerSendsTheAccountAndParsesTheSession() = runBlocking {
        json(201, """{"token":"tok","first_setup":true,"server_name":"FullSkat","user":{"id":"u_1","name":"Миша"},
            "device":{"id":"dev","kind":"phone","name":"Pixel"},$modelInfo}""")
        val s = api.register("1234", "Миша", "dev", "Pixel", "phone")
        val req = server.takeRequest()
        assertEquals("/v1/register", req.url.encodedPath)
        val body = JSONObject(req.body!!.utf8())
        assertEquals("1234", body.getString("passcode"))
        assertEquals("phone", body.getString("device_kind"))
        assertEquals("tok", s.token)
        assertTrue(s.firstSetup)
        assertEquals("Миша", s.user.name)
        assertEquals(listOf("claude-haiku-5-5", "k3.1-pro"), s.info.models)
        assertEquals(listOf("anthropic"), s.info.providers.map { it.id }) // only working providers
        assertEquals(0.4f, s.info.providers[0].usageRemaining)
        assertEquals(listOf(UsageWindow(18000, 0.4f, 0), UsageWindow(604800, 0.9f, 1795996800)), s.info.providers[0].usageWindows)
        assertEquals(s.info.providers, JsonModels.modelInfo(JSONObject(JsonModels.modelInfoJson(s.info))).providers) // the cached copy keeps them
        assertEquals(emptyList<String>(), s.info.modelEfforts["k3.1-pro"]!!.efforts)
        assertFalse(s.info.figures)
    }

    @Test fun errorsMapToExceptions() = runBlocking {
        json(401, """{"error":"invalid_passcode","message":"no"}""")
        assertTrue(runCatching { api.register("1", "a", "d", "n", "phone") }.exceptionOrNull() is ApiException.WrongPasscode)
        json(429, """{"error":"locked","message":"wait"}""", mapOf("Retry-After" to "900"))
        val locked = runCatching { api.register("1", "a", "d", "n", "phone") }.exceptionOrNull()
        assertTrue(locked is ApiException.Locked && locked.retryAfterSec == 900)
        json(404, """{"error":"not_found","message":"gone"}""")
        val gone = runCatching { api.unlink("tok", "w") }.exceptionOrNull()
        assertTrue(gone is ApiException.NotFound && gone.code == "not_found")
        json(403, """{"error":"forbidden","message":"owner only"}""")
        assertTrue(runCatching { api.gateway("tok") }.exceptionOrNull() is ApiException.Forbidden)
        json(401, """{"error":"invalid_token","message":"gone"}""")
        assertTrue(runCatching { api.me("tok") }.exceptionOrNull() is ApiException.Unauthorized)
        json(429, """{"error":"daily_limit","message":"enough"}""", mapOf("Retry-After" to "3600"))
        val daily = runCatching { api.sync("tok", 0) }.exceptionOrNull()
        assertTrue(daily is ApiException.RateLimited && daily.code == "daily_limit" && daily.retryAfterSec == 3600)
    }

    @Test fun aLinkingCodeSignsInToTheSameAccount() = runBlocking {
        json(201, """{"code":"48207316","expires_in":600}""")
        val code = api.createLinkCode("ptok")
        assertEquals("48207316", code.code)
        assertEquals(600, code.expiresInSec)
        val issue = server.takeRequest()
        assertEquals("/v1/link-codes", issue.url.encodedPath)
        assertEquals("Bearer ptok", issue.headers["Authorization"])

        json(201, """{"token":"t2","first_setup":false,"server_name":"FullSkat","user":{"id":"u_1","name":"u-1"},
            "device":{"id":"tab","kind":"phone","name":"Tablet"},$modelInfo}""")
        val s = api.redeemLinkCode("48207316", "tab", "Tablet", "phone")
        assertEquals("t2", s.token)
        assertEquals("u_1", s.user.id)
        assertFalse(s.firstSetup)
        val req = server.takeRequest()
        assertEquals("/v1/link-codes/redeem", req.url.encodedPath)
        assertEquals(null, req.headers["Authorization"])
        val body = JSONObject(req.body!!.utf8())
        assertEquals("48207316", body.getString("code"))
        assertEquals("tab", body.getString("device_id"))

        json(401, """{"error":"invalid_code","message":"no"}""")
        assertTrue(runCatching { api.redeemLinkCode("1", "d", "n", "phone") }.exceptionOrNull() is ApiException.WrongCode)
        json(400, """{"error":"invalid_code_format","message":"8 digits"}""")
        assertTrue(runCatching { api.redeemLinkCode("1", "d", "n", "phone") }.exceptionOrNull() is ApiException.WrongCode)
        json(429, """{"error":"locked","message":"wait"}""", mapOf("Retry-After" to "900"))
        assertTrue(runCatching { api.redeemLinkCode("1", "d", "n", "phone") }.exceptionOrNull() is ApiException.Locked)
    }

    @Test fun addingAWatchReturnsItsSession() = runBlocking {
        json(201, """{"token":"wtok","server_name":"FullSkat","user":{"id":"u_1","name":"u-1"},"device":{"id":"w","kind":"watch","name":"Watch"},$modelInfo}""")
        val watch = api.addDevice("ptok", "w", "Watch", "watch")
        assertEquals("wtok", watch.token)
        assertEquals("watch", watch.device.kind)
        assertEquals(listOf("claude-haiku-5-5", "k3.1-pro"), watch.info.models)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/devices", req.url.encodedPath)
        assertEquals("Bearer ptok", req.headers["Authorization"])
        val body = JSONObject(req.body!!.utf8())
        assertEquals("w", body.getString("device_id"))
        assertEquals("watch", body.getString("device_kind"))
    }

    @Test fun theOwnerManagesCodexLbAccounts() = runBlocking {
        json(200, """{"owner":true,"user":{"id":"u_1","name":"u"},"device":{"id":"p","kind":"phone","name":"P"},$modelInfo}""")
        assertTrue(api.me("tok").owner)
        server.takeRequest()
        json(200, """{"accounts":[{"id":"acc_1","email":"me@example.com","name":"me@example.com","plan":"plus","status":"rate_limited",
            "reason":"","windows":[{"seconds":604800,"remaining":0.125,"resets_at":1797067800},{"seconds":18000,"remaining":0.0,"resets_at":1796742000}],"requests":3}]}""")
        val account = api.codexAccounts("tok").single()
        assertEquals("rate_limited", account.status)
        assertEquals(listOf(UsageWindow(18000, 0f, 1796742000), UsageWindow(604800, 0.125f, 1797067800)), account.windows)
        server.takeRequest()
        json(200, """{"flow_id":"f1","method":"device","verification_url":"https://auth.openai.com/codex/device","user_code":"ABCD-1234",
            "authorization_url":"","expires_in":900,"interval":5}""")
        val signIn = api.codexSignIn("tok", "device")
        assertEquals("ABCD-1234", signIn.userCode)
        assertEquals("device", JSONObject(server.takeRequest().body!!.utf8()).getString("method"))
        json(200, """{"status":"success","error":""}""")
        assertEquals("success" to "", api.codexSignInStatus("tok", "f1"))
        assertEquals("/v1/admin/codex/sign-ins/f1", server.takeRequest().url.encodedPath)
        server.enqueue(MockResponse.Builder().code(204).build())
        api.codexAccountAction("tok", "acc_1", "pause")
        assertEquals("/v1/admin/codex/accounts/acc_1/pause", server.takeRequest().url.encodedPath)
        server.enqueue(MockResponse.Builder().code(204).build())
        api.codexAccountAction("tok", "acc_1", "delete")
        assertEquals("DELETE", server.takeRequest().method)
        json(200, """{"source":"app","base_url":"https://lb.example.com/v1","has_key":true,"models":"","managed":true,
            "provider":{"ok":false,"reason":"upstream_auth","models":[],"usage":null}}""")
        val gateway = api.putGateway("tok", "https://lb.example.com/v1", null, "")
        assertEquals(false, gateway.providerOk)
        assertTrue(gateway.managed)
        assertFalse(JSONObject(server.takeRequest().body!!.utf8()).has("api_key")) // null keeps the stored key
    }

    @Test fun addressesAreNormalized() {
        assertEquals("https://skat.example.com", ServerEndpoint.normalize(" skat.example.com/ "))
        assertEquals("https://1.2.3.4:8443", ServerEndpoint.normalize("https://1.2.3.4:8443/v1"))
        assertNull(ServerEndpoint.normalize("http://1.2.3.4"))
        assertNull(ServerEndpoint.normalize("a b"))
        assertNull(ServerEndpoint.normalize(""))
    }

    @Test fun noServerMeansNoNetwork() = runBlocking {
        val none = ApiClient(null as ServerEndpoint?)
        assertTrue(runCatching { none.me("tok") }.exceptionOrNull() is ApiException.Network)
        none.setEndpoint(ServerEndpoint(server.url("").toString().trimEnd('/')))
        json(401, """{"error":"invalid_token","message":"gone"}""")
        assertTrue(runCatching { none.me("tok") }.exceptionOrNull() is ApiException.Unauthorized)
    }

    @Test fun syncParsesDialogsMessagesAndPrefs() = runBlocking {
        json(200, """{"dialogs":[{"id":"d1","title":"Погода","created_at":1,"updated_at":2,"deleted":false,"seq":5}],
            "messages":[{"id":"m1","dialog_id":"d1","role":"assistant","content":"Солнечно","thinking":"",
              "sources":[{"url":"https://ya.ru/x","title":"Яндекс"},{"url":"javascript:alert(1)","title":"bad"}],
              "attachments":[{"id":"a_1","mime":"image/jpeg","width":10,"height":20}],"model":"claude-haiku-5-5",
              "status":"done","created_at":3,"updated_at":4,"deleted":false,"seq":6}],
            "prefs":{"model":null,"effort":"high","web_search":false,"figures":true,"brief":true},"seq":6,"more":true}""")
        val page = api.sync("tok", 4)
        assertEquals("/v1/sync", server.takeRequest().url.encodedPath)
        assertEquals("Погода", page.dialogs.single().title)
        val m = page.messages.single()
        assertEquals(listOf("https://ya.ru/x"), m.sources.map { it.url }) // only http(s)
        assertEquals("a_1", m.attachments.single().id)
        assertEquals(Prefs(model = null, effort = "high", webSearch = false, figures = true, brief = true), page.prefs)
        assertEquals(6L, page.seq)
        assertTrue(page.more)
    }

    @Test fun putPrefsSendsChangesAndNullsForCleared() = runBlocking {
        json(200, """{"prefs":{"model":"claude-opus-5-5","effort":null,"web_search":true,"figures":true},"updated_at":1}""")
        val saved = api.putPrefs("tok", Prefs(model = "claude-opus-5-5", brief = false), clear = setOf("effort"))
        val body = JSONObject(server.takeRequest().body!!.utf8())
        assertEquals("claude-opus-5-5", body.getString("model"))
        assertFalse(body.getBoolean("brief"))
        assertTrue(body.isNull("effort"))
        assertFalse(body.has("web_search"))
        assertEquals("claude-opus-5-5", saved.model)
        assertNull(saved.effort)
    }

    @Test fun chatStreamsEventsAndEndsAtDone() = runBlocking {
        sse(
            "event: thinking\ndata: {\"text\":\"Хм. \"}\n\n" +
                "event: delta\ndata: {\"text\":\"При\"}\n\n" +
                ": keep-alive\n\n" +
                "event: delta\ndata: {\"text\":\"вет\"}\n\n" +
                "event: done\ndata: {\"text\":\"Привет\",\"model\":\"m\",\"thinking\":\"Хм. \",\"sources\":[],\"seq\":9," +
                "\"message\":{\"id\":\"ans\",\"dialog_id\":\"d\",\"role\":\"assistant\",\"content\":\"Привет\",\"status\":\"done\",\"seq\":9}}\n\n" +
                "event: delta\ndata: {\"text\":\"never read\"}\n\n",
        )
        val events = api.chat("tok", ChatRequest("d", "q", "Привет?", listOf("a_1"), 5, "ans", "ru-RU", webSearch = false)).toList()
        assertEquals(listOf(ChatEvent.Accepted, ChatEvent.Thinking("Хм. "), ChatEvent.Delta("При"), ChatEvent.Delta("вет")), events.dropLast(1))
        val done = events.last() as ChatEvent.Done
        assertEquals("ans", done.message!!.id)
        assertEquals(9L, done.seq)
        val body = JSONObject(server.takeRequest().body!!.utf8())
        assertEquals("ans", body.getString("answer_id"))
        assertEquals("q", body.getJSONObject("message").getString("id"))
        assertEquals("a_1", body.getJSONObject("message").getJSONArray("attachments").getString(0))
        assertFalse(body.getBoolean("web_search"))
        assertFalse(body.has("model")) // null = the user's prefs on the server
    }

    @Test fun eventsStreamReportsChangesAndRevocation() = runBlocking {
        sse("event: ping\ndata: {}\n\nevent: changed\ndata: {\"seq\":42}\n\nevent: revoked\ndata: {}\n\nevent: changed\ndata: {\"seq\":43}\n\n")
        assertEquals(listOf(LiveEvent.Changed(42), LiveEvent.Revoked), api.events("tok").toList())
    }
}
