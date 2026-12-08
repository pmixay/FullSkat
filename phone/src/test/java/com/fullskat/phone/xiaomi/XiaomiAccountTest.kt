package com.fullskat.phone.xiaomi

import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder

class XiaomiAccountTest {
    // Captured Mi Fitness traffic, published with huami-token's tests (MIT).
    private val capturedSecurity = "YrTdzxpoL2f5MVGlER9E8w=="

    @Test fun decryptsCapturedResponse() {
        val body = "DPGjfdGeLhOcEauyRBJHKM845nz2j9E2TTStMnWkp4bRnqLLUVfXnpEn7jHaRzCqyjNaNaKWbETueJbGRFA="
        assertEquals(
            """{"code":0,"message":"ok","result":{"datas":null,"last_id":-1}}""",
            MiCloudCrypto.decryptBody(body, "R42d+0k3e1wBv42r", capturedSecurity),
        )
    }

    @Test fun encryptsLikeCapturedRequest() {
        val fields = MiCloudCrypto.encryptParams(
            "POST", "/setting/get_user_device_settings",
            mapOf("data" to """{"did":"xiaomiwear_app","last_id":0,"limit":20,"module":"device_setting","update_time":0}"""),
            "R42d+0k3e1wBv42r", capturedSecurity,
        )
        assertEquals(
            "DPGke9HZNgvUVOiwTAhDLMkvmyekkJg4Q3q+JHKOopbRnunFF1rKkotx9mWdG3CkhTBfM7qsJxruJt6BUE5lyIr+qsjYUDgvkGZinSG8hS97q4Y6VMZso+A=",
            fields["data"],
        )
        assertEquals("QPhJ2ehekyhADdflTzZv3o7f0qeW0+RdOZSFjA==", fields["rc4_hash__"])
        assertEquals("R42d+0k3e1wBv42r", fields["_nonce"])
    }

    @Test fun capturedSourceListRequestRoundTrips() {
        val nonce = "WJLZldGzqgEBv42r"
        val captured = mapOf("data" to "13wc21mXVNlEBm1V6377FO82qjYB0rMbnvH/", "rc4_hash__" to "iEb0n3F4yHV8uK5wr8PlxmaMwhKqVO+++pa8Sg==")
        val plain = MiCloudCrypto.decryptParams(captured, nonce, capturedSecurity)
        val again = MiCloudCrypto.encryptParams("POST", "/app/v1/source/get_source_list", mapOf("data" to plain.getValue("data")), nonce, capturedSecurity)
        assertEquals(captured["data"], again["data"])
        assertEquals(captured["rc4_hash__"], again["rc4_hash__"])
    }

    @Test fun nonceCarriesTheMinute() {
        val n = java.util.Base64.getDecoder().decode(MiCloudCrypto.nonce(nowMs = 60_000L * 29_000_000))
        assertEquals(12, n.size)
        assertEquals(29_000_000, java.nio.ByteBuffer.wrap(n, 8, 4).int)
    }

    @Test fun readsWatchesFromSourceList() {
        val json = JSONObject(
            """{"code":0,"result":{"list":[
                {"name":"Redmi Watch 6 ","detail":"{\"mac\":\"D4:3B:04:A1:7C:2E\",\"auth_key\":\"0123456789ABCDEF0123456789abcdef\"}"},
                {"name":"Scale","detail":{"mac":"AA:BB:CC:DD:EE:FF"}},
                {"name":"Band","detail":{"mac":"11:22:33:44:55:66","encrypt_key":"ffffffffffffffffffffffffffffffff"}}
            ]}}""",
        )
        val watches = MiAccount.parseWatches(json)
        assertEquals(listOf("Redmi Watch 6", "Band"), watches.map { it.name })
        assertEquals("0123456789abcdef0123456789abcdef", watches[0].key)
        assertTrue(MiAccount.sameAddress("d43b04a17c2e", watches[0].mac))
        assertFalse(MiAccount.sameAddress("", ""))
    }

    // The whole flow against a fake account site and health cloud.

    private val server = MockWebServer()
    private val security = "c2VjdXJpdHlzZWN1cml0eQ=="
    private val captchaImage = byteArrayOf(1, 2, 3)
    private val watchList = """{"code":0,"message":"ok","result":{"list":[{"name":"Redmi Watch 6","detail":"{\"mac\":\"D4:3B:04:A1:7C:2E\",\"auth_key\":\"7f3a9c210b8e44d1a6c23e905b7d18f4\"}"}]}}"""

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = fake(request)
        }
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun base() = server.url("").toString().trimEnd('/')

    private fun account() = MiAccount("an_test", accountBase = base(), healthBase = base())

    private fun form(request: RecordedRequest): Map<String, String> =
        request.body?.utf8().orEmpty().split('&').filter { '=' in it }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }

    private fun json(text: String) = MockResponse.Builder().code(200).body("&&&START&&&$text").build()

    private fun fake(request: RecordedRequest): MockResponse {
        val cookies = request.headers["Cookie"].orEmpty()
        return when (request.url.encodedPath) {
            "/pass/serviceLogin" ->
                if ("passToken=P" in cookies) json("""{"code":0,"ssecurity":"$security","nonce":555,"location":"${base()}/sts?d=2","userId":42,"cUserId":"c42"}""")
                else json("""{"_sign":"S1","qs":"%3Fsid%3Dmiothealth","callback":"${base()}/sts"}""")
            "/pass/serviceLoginAuth2" -> {
                val f = form(request)
                check(f["_sign"] == "S1" && "deviceId=an_test" in cookies) { "bad login request $f" }
                when {
                    f["hash"] != MiAccount.md5Upper("secret") -> json("""{"code":70016,"description":"wrong"}""")
                    f["user"] == "captcha@x" && f["captCode"] != "ab12" ->
                        json("""{"code":${if (f["captCode"] == null) 0 else 87001},"captchaUrl":"/captcha"}""")
                    f["user"] == "verify@x" -> json("""{"code":0,"notificationUrl":"/identity/authStart?context=c1"}""")
                    else -> json("""{"code":0,"ssecurity":"$security","nonce":123,"location":"${base()}/sts?d=1","userId":42,"cUserId":"c42"}""")
                }
            }
            "/captcha" -> MockResponse.Builder().code(200).body(okio.Buffer().write(captchaImage)).addHeader("Set-Cookie", "ick=I1; Path=/").build()
            "/identity/result/check" ->
                if ("identity_session=IS" !in cookies) MockResponse.Builder().code(403).build()
                else MockResponse.Builder().code(302).addHeader("Location", "/pass/serviceLoginAuth2/end?d=1")
                    .addHeader("Set-Cookie", "passToken=P; Path=/").build()
            "/pass/serviceLoginAuth2/end" ->
                if ("passToken=P" !in cookies) MockResponse.Builder().code(403).build()
                else MockResponse.Builder().code(302)
                    .addHeader("extension-pragma", """{"ssecurity":"$security","psecurity":"x"}""")
                    .addHeader("Set-Cookie", "cUserId=c42; Path=/")
                    .addHeader("Location", "${base()}/sts?d=3&nonce=777").build()
            "/sts" -> {
                val nonce = request.url.queryParameter("nonce") ?: when (request.url.queryParameter("d")) { "1" -> "123"; else -> "555" }
                if (request.url.queryParameter("clientSign") != MiCloudCrypto.clientSign(nonce, security)) MockResponse.Builder().code(401).build()
                else MockResponse.Builder().code(200).body("ok").addHeader("Set-Cookie", "serviceToken=TOK; Path=/").build()
            }
            "/app/v1/source/get_source_list" -> {
                val f = form(request)
                val nonce = f.getValue("_nonce")
                val path = "/app/v1/source/get_source_list"
                val encrypted = f.filterKeys { it != "signature" && it != "_nonce" }
                val key = MiCloudCrypto.requestKey(security, nonce)
                val plain = MiCloudCrypto.decryptParams(f, nonce, security)
                val ok = "serviceToken=TOK" in cookies && "cUserId=c42" in cookies &&
                    f["signature"] == MiCloudCrypto.sign("POST", path, encrypted, key) &&
                    plain["rc4_hash__"] == MiCloudCrypto.sign("POST", path, plain - "rc4_hash__", key) &&
                    JSONObject(plain.getValue("data")).getInt("status") == 1
                if (!ok) MockResponse.Builder().code(200).body(MiCloudCrypto.encryptBody("""{"code":401,"message":"bad"}""", nonce, security)).build()
                else MockResponse.Builder().code(200).body(MiCloudCrypto.encryptBody(watchList, nonce, security)).build()
            }
            else -> MockResponse.Builder().code(404).build()
        }
    }

    @Test fun signsInAndListsWatches() = runBlocking {
        val account = account()
        assertEquals(MiAccount.SignIn.Done, account.signIn("me@x", "secret"))
        assertTrue(account.signedIn)
        val watches = account.watches()
        assertEquals(1, watches.size)
        assertEquals("7f3a9c210b8e44d1a6c23e905b7d18f4", watches[0].key)
        assertTrue(MiAccount.sameAddress("D4:3B:04:A1:7C:2E", watches[0].mac))
    }

    @Test fun wrongPassword() = runBlocking {
        assertEquals(MiAccount.SignIn.Failed("wrong_password"), account().signIn("me@x", "nope"))
    }

    @Test fun captchaThenSignIn() = runBlocking {
        val account = account()
        val first = account.signIn("captcha@x", "secret")
        assertTrue(first is MiAccount.SignIn.Captcha)
        assertArrayEquals(captchaImage, (first as MiAccount.SignIn.Captcha).image)
        assertFalse(first.wrong)
        val wrong = account.signIn("captcha@x", "secret", "zz")
        assertTrue(wrong is MiAccount.SignIn.Captcha && wrong.wrong)
        assertEquals(MiAccount.SignIn.Done, account.signIn("captcha@x", "secret", "ab12"))
    }

    @Test fun verificationEndingCaught() = runBlocking {
        val account = account()
        val first = account.signIn("verify@x", "secret")
        assertEquals(MiAccount.SignIn.Verify("${base()}/identity/authStart?context=c1"), first)
        assertTrue(account.browserCookies().any { it.startsWith("deviceId=an_test;") })
        assertEquals(MiAccount.SignIn.Done, account.finishVerification("passToken=P; userId=42", "${base()}/pass/serviceLoginAuth2/end"))
        assertEquals(1, account.watches().size)
    }

    @Test fun verificationThenPassToken() = runBlocking {
        val account = account()
        assertTrue(account.signIn("verify@x", "secret") is MiAccount.SignIn.Verify)
        assertEquals(MiAccount.SignIn.Done, account.finishVerification("passToken=P", null))
        assertEquals(1, account.watches().size)
    }

    @Test fun verificationResultCheckCaught() = runBlocking {
        val account = account()
        assertTrue(account.signIn("verify@x", "secret") is MiAccount.SignIn.Verify)
        // The browser's identity cookie leads through the result check (which sets the pass token) to the end.
        assertEquals(MiAccount.SignIn.Done, account.finishVerification("identity_session=IS", "${base()}/identity/result/check?context=c1"))
        assertEquals(1, account.watches().size)
    }

    @Test fun verificationChainFailingFallsBackToPassToken() = runBlocking {
        val account = account()
        assertTrue(account.signIn("verify@x", "secret") is MiAccount.SignIn.Verify)
        assertEquals(MiAccount.SignIn.Done, account.finishVerification("passToken=P", "${base()}/identity/result/check?context=c1"))
        assertEquals(1, account.watches().size)
    }

    @Test fun verificationFailureSaysWhatEachWayGot() = runBlocking {
        val account = account()
        assertTrue(account.signIn("verify@x", "secret") is MiAccount.SignIn.Verify)
        val failed = account.finishVerification("other=1", "${base()}/identity/result/check?context=c1") as MiAccount.SignIn.Failed
        assertEquals("verify", failed.code)
        assertTrue(failed.detail!!, "end: HTTP 403 at /identity/result/check" in failed.detail!!)
        assertTrue(failed.detail!!, "pass token: none in the cookies" in failed.detail!!)
    }
}
