package com.fullskat.phone.xiaomi

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Signs in to a Mi account and reads the auth keys of the watches bound to it in Mi Fitness, so the user does not
 * have to dig the key out of logs. The flow follows the MIT-licensed huami-token and Xiaomi-cloud-tokens-extractor
 * projects:
 *
 * 1. GET `pass/serviceLogin` (sid `miothealth`, JSON): `_sign`, `qs`, `callback`; or, when the account cookies
 *    already hold a pass token, `ssecurity`, `nonce` and `location` straight away.
 * 2. POST `pass/serviceLoginAuth2` with the user and the upper-case MD5 of the password: `ssecurity`, `nonce`,
 *    `location`. It may ask for a captcha (`captchaUrl`, solved and posted again as `captCode`) or for a verification
 *    (`notificationUrl`: two-step verification, done by the user on Xiaomi's own pages in a browser view).
 * 3. GET `location` with `clientSign`: the `serviceToken` cookie.
 * 4. POST `app/v1/source/get_source_list` on the health cloud, encrypted with [MiCloudCrypto]: the bound watches,
 *    each with `detail.mac` and `detail.auth_key`.
 *
 * Nothing is stored: the password is only hashed for step 2, and the session lives as long as this object.
 */
class MiAccount(
    private val deviceId: String,
    private val accountBase: String = "https://account.xiaomi.com",
    private val healthBase: String = "https://hlth.io.mi.com",
    client: OkHttpClient = OkHttpClient(),
    private val webAgent: String = WEB_AGENT,
    private val apiAgent: String = API_AGENT,
) {
    sealed interface SignIn {
        data object Done : SignIn
        /** Type the characters of [image]; [wrong] when the previous answer was not accepted. */
        class Captcha(val image: ByteArray, val wrong: Boolean) : SignIn
        /** The account asks for a verification: open [url] in a browser view, then call [finishVerification]. */
        data class Verify(val url: String) : SignIn
        data class Failed(val code: String, val detail: String? = null) : SignIn
    }

    data class AccountWatch(val name: String, val mac: String, val key: String)

    class MiAccountException(val code: String, message: String) : IOException(message)

    private val jar = Jar()
    private val http = client.newBuilder().cookieJar(jar).connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val noRedirects = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    // The health cloud gets exactly the cookies set by hand: OkHttp would replace that header with the jar's.
    private val cloud = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()

    private var user = ""
    private var passwordHash = ""
    private var sign: String? = null
    private var qs: String? = null
    private var callback: String? = null

    private var ssecurity: String? = null
    private var userId: String? = null
    private var cUserId: String? = null
    private var serviceToken: String? = null

    val signedIn: Boolean get() = ssecurity != null && serviceToken != null

    /**
     * Signs in. After [SignIn.Captcha], call again with the same user and password and the [captcha] text; after
     * [SignIn.Verify], call [finishVerification] instead.
     */
    suspend fun signIn(user: String, password: String, captcha: String? = null): SignIn = withContext(Dispatchers.IO) {
        try {
            if (captcha == null || sign == null || user != this@MiAccount.user) {
                reset(user.trim(), password)
                val first = serviceLogin()
                if (first.has("ssecurity")) return@withContext complete(first)
                sign = first.optString("_sign").ifEmpty { null }
                qs = first.optString("qs").ifEmpty { null }
                callback = first.optString("callback").ifEmpty { null }
                if (sign == null) return@withContext SignIn.Failed("server", first.optString("description").ifEmpty { null })
            }
            val answer = auth(captcha)
            val captchaUrl = answer.optString("captchaUrl").takeUnless { it.isEmpty() || it == "null" }
            when {
                answer.optString("ssecurity").length > 4 -> complete(answer)
                captchaUrl != null -> SignIn.Captcha(get(absolute(captchaUrl)).use { it.body.bytes() }, wrong = captcha != null)
                answer.optInt("code") == CODE_WRONG_CAPTCHA && captcha != null -> SignIn.Failed("wrong_captcha")
                answer.has("notificationUrl") -> SignIn.Verify(absolute(answer.getString("notificationUrl")))
                answer.optInt("code") == CODE_WRONG_PASSWORD -> SignIn.Failed("wrong_password")
                else -> SignIn.Failed("server", "${answer.optInt("code")} ${answer.optString("description")}".trim())
            }
        } catch (e: MiAccountException) {
            SignIn.Failed(e.code, e.message)
        } catch (e: IOException) {
            SignIn.Failed("network", e.message)
        } catch (e: org.json.JSONException) {
            SignIn.Failed("server", e.message)
        }
    }

    /**
     * Ends a sign-in after the user verified it in the browser view. [cookies] are the browser's cookies for the
     * account site (a `Cookie` header). [finishUrl] is the step the browser was about to take at the end, caught
     * before it did: `identity/result/check`, which redirects to `serviceLoginAuth2/end`, whose answer carries
     * `ssecurity` in a header the browser cannot show us and redirects to the `sts` address that sets `serviceToken`.
     * When that chain fails, or was not caught, the pass token the verification left in the cookies signs in again.
     * A failure says, in its detail, what each way got.
     */
    suspend fun finishVerification(cookies: String, finishUrl: String?): SignIn = withContext(Dispatchers.IO) {
        try {
            val account = accountBase.toHttpUrl()
            cookies.split(';').map { it.trim() }.filter { '=' in it }.forEach { pair ->
                jar.put(cookie(pair.substringBefore('='), pair.substringAfter('='), account.topDomain()))
            }
            val failures = mutableListOf<String>()
            if (finishUrl != null) {
                when (val chain = finishChain(finishUrl)) {
                    null -> return@withContext SignIn.Done
                    else -> failures += chain
                }
            }
            val again = serviceLogin()
            if (again.has("ssecurity")) {
                when (val done = complete(again)) {
                    SignIn.Done -> return@withContext done
                    is SignIn.Failed -> failures += "pass token: ${done.detail ?: done.code}"
                    else -> failures += "pass token: $done"
                }
            } else if (again.has("notificationUrl")) {
                failures += "pass token: Xiaomi asks to verify again"
            } else {
                failures += "pass token: " + (if (jar.find("passToken") == null) "none in the cookies, " else "") +
                    "code ${again.optInt("code")} ${again.optString("description")}".trim()
            }
            SignIn.Failed("verify", failures.joinToString("; "))
        } catch (e: IOException) {
            SignIn.Failed("network", e.message)
        } catch (e: org.json.JSONException) {
            SignIn.Failed("verify", e.message)
        }
    }

    /**
     * Follows the end of a verification (`identity/result/check` → `serviceLoginAuth2/end` → `sts`) one hop at a
     * time, taking `ssecurity` from the hop that carries it. Null when signed in, else what went wrong.
     */
    private fun finishChain(start: String): String? {
        var next = start.toHttpUrlOrNull() ?: return "end: bad address"
        var tipsSeen = false
        repeat(MAX_HOPS) {
            val r = get(next.toString(), follow = false)
            val body = r.use { it.body.string() }
            val security = r.header("extension-pragma")
                ?.let { runCatching { JSONObject(it).optString("ssecurity") }.getOrNull() }?.ifEmpty { null }
            if (security != null) {
                val sts = r.header("Location")?.let { next.resolve(it) }?.toString() ?: STS_URL.find(body)?.value
                    ?: return "end: no sts address"
                return finishSts(security, sts)
            }
            // The end of the sign-in may answer once with a "Tips" page, then with the redirect.
            if (r.code == 200 && "Tips" in body && !tipsSeen) {
                tipsSeen = true
                return@repeat
            }
            next = r.header("Location")?.let { next.resolve(it) } ?: return "end: HTTP ${r.code} at ${next.encodedPath}"
        }
        return "end: too many redirects"
    }

    /** Visits the `sts` address that sets `serviceToken`, as given, then with `clientSign` if it lacked one. */
    private fun finishSts(security: String, sts: String): String? {
        ssecurity = security
        get(sts).close()
        if (jar.find("serviceToken") == null) {
            val url = sts.toHttpUrlOrNull()
            val nonce = url?.queryParameter("nonce")
            if (url != null && nonce != null && url.queryParameter("clientSign") == null) {
                get(url.newBuilder().addQueryParameter("clientSign", MiCloudCrypto.clientSign(nonce, security)).build().toString()).close()
            }
        }
        serviceToken = jar.find("serviceToken") ?: return "sts: no service token".also { ssecurity = null }
        userId = userId ?: jar.all().lastOrNull { it.name == "userId" && it.value.isNotEmpty() && it.value.all(Char::isDigit) }?.value
        cUserId = cUserId ?: jar.find("cUserId")
        return null
    }

    /** The cookies the browser view needs to carry on the verification, as `Set-Cookie` values for [accountBase]. */
    fun browserCookies(): List<String> {
        val account = accountBase.toHttpUrl()
        return jar.all().filter { it.matches(account) }.map { "${it.name}=${it.value}; domain=${it.domain}; path=${it.path}" }
    }

    /** The watches bound to the account in Mi Fitness, with their keys. Throws [MiAccountException] or IOException. */
    suspend fun watches(region: String = "ru"): List<AccountWatch> = withContext(Dispatchers.IO) {
        val security = ssecurity ?: throw MiAccountException("signed_out", "not signed in")
        val token = serviceToken ?: throw MiAccountException("signed_out", "not signed in")
        val path = "/app/v1/source/get_source_list"
        val nonce = MiCloudCrypto.nonce()
        val fields = MiCloudCrypto.encryptParams("POST", path, mapOf("data" to """{"page_size":50,"status":1}"""), nonce, security)
        val form = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        val request = Request.Builder()
            .url(healthBase.trimEnd('/') + path)
            .post(form)
            .header("User-Agent", apiAgent)
            .header("region_tag", region)
            .header("Cookie", "cUserId=${cUserId ?: userId.orEmpty()}; serviceToken=$token; locale=en_us")
            .build()
        val text = cloud.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw MiAccountException("cloud_http_${r.code}", "HTTP ${r.code}")
            r.body.string()
        }
        val json = runCatching { JSONObject(MiCloudCrypto.decryptBody(text, nonce, security)) }
            .getOrElse { runCatching { JSONObject(text) }.getOrNull() ?: throw MiAccountException("server", "unreadable answer") }
        val code = json.optInt("code", -1)
        if (code != 0) throw MiAccountException("cloud_$code", json.optString("message"))
        parseWatches(json)
    }

    private fun reset(user: String, password: String) {
        this.user = user
        passwordHash = md5Upper(password)
        sign = null; qs = null; callback = null
        ssecurity = null; userId = null; cUserId = null; serviceToken = null
        val account = accountBase.toHttpUrl()
        for (domain in listOf(account.topDomain(), "mi.com").distinct()) {
            jar.put(cookie("deviceId", deviceId, domain))
            jar.put(cookie("sdkVersion", SDK_VERSION, domain))
        }
        jar.put(cookie("userId", user, account.topDomain()))
    }

    private fun serviceLogin(): JSONObject {
        val url = accountBase.toHttpUrl().newBuilder().addPathSegments("pass/serviceLogin")
            .addQueryParameter("sid", SID).addQueryParameter("_json", "true").addQueryParameter("_locale", "en_US").build()
        return get(url.toString()).use { r ->
            if (!r.isSuccessful) throw MiAccountException("server", "serviceLogin HTTP ${r.code}")
            xiaomiJson(r.body.string())
        }
    }

    private fun auth(captcha: String?): JSONObject {
        val form = FormBody.Builder()
            .add("qs", qs ?: "%3Fsid%3D$SID%26_json%3Dtrue")
            .add("callback", callback.orEmpty())
            .add("_json", "true")
            .add("_sign", sign.orEmpty())
            .add("user", user)
            .add("hash", passwordHash)
            .add("sid", SID)
            .add("_locale", "en_US")
            .apply { if (captcha != null) add("captCode", captcha.trim()) }
            .build()
        val request = Request.Builder().url("${accountBase.trimEnd('/')}/pass/serviceLoginAuth2").post(form).header("User-Agent", webAgent).build()
        return noRedirects.newCall(request).execute().use { r ->
            if (r.code != 200) throw MiAccountException("server", "serviceLoginAuth2 HTTP ${r.code}")
            xiaomiJson(r.body.string())
        }
    }

    /** Takes `ssecurity` and the rest from a sign-in answer, then fetches the service token (step 3). */
    private fun complete(answer: JSONObject): SignIn {
        val security = answer.getString("ssecurity")
        val location = answer.optString("location").ifEmpty { return SignIn.Failed("server", "no location") }
        val nonce = answer.opt("nonce")?.toString().orEmpty()
        ssecurity = security
        userId = answer.opt("userId")?.toString()?.ifEmpty { null }
        cUserId = answer.optString("cUserId").ifEmpty { null }
        val signed = location + (if ('?' in location) "&" else "?") + "clientSign=" +
            URLEncoder.encode(MiCloudCrypto.clientSign(nonce, security), "UTF-8")
        get(signed, follow = false).close()
        if (jar.find("serviceToken") == null) get(signed).close()
        serviceToken = jar.find("serviceToken") ?: return SignIn.Failed("server", "no service token")
        cUserId = cUserId ?: jar.find("cUserId")
        return SignIn.Done
    }

    private fun get(url: String, follow: Boolean = true): Response {
        val request = Request.Builder().url(url).header("User-Agent", webAgent).build()
        return (if (follow) http else noRedirects).newCall(request).execute()
    }

    private fun absolute(url: String) = if (url.startsWith("/")) accountBase.trimEnd('/') + url else url

    /** Cookies by name, domain and path; enough for the account site's redirects. */
    private class Jar : CookieJar {
        private val cookies = mutableListOf<Cookie>()

        @Synchronized fun put(c: Cookie) {
            cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
            if (c.expiresAt > System.currentTimeMillis()) cookies += c
        }

        @Synchronized fun all(): List<Cookie> = cookies.toList()

        @Synchronized fun find(name: String): String? = cookies.lastOrNull { it.name == name && it.value.isNotEmpty() }?.value

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = cookies.forEach(::put)

        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookies.filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
    }

    companion object {
        const val SID = "miothealth"
        const val CODE_WRONG_PASSWORD = 70016
        const val CODE_WRONG_CAPTCHA = 87001
        private const val SDK_VERSION = "accountsdk-18.8.15"
        const val WEB_AGENT = "Mozilla/5.0 (Linux; Android 14; Mobile; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0 Mobile Safari/537.36"
        const val API_AGENT = "Android-12-9.8.348i-google-Pixel 4"
        private val STS_URL = Regex("""https://sts[^"'\s<>]+""")
        private const val MAX_HOPS = 6

        /** A stable per-install device id in the form Xiaomi's apps use. */
        fun newDeviceId(): String = "an_" + ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }.hex()

        fun xiaomiJson(text: String): JSONObject = JSONObject(text.removePrefix("&&&START&&&"))

        fun md5Upper(text: String): String = MessageDigest.getInstance("MD5").digest(text.toByteArray()).hex().uppercase()

        fun parseWatches(json: JSONObject): List<AccountWatch> {
            val list = json.optJSONObject("result")?.optJSONArray("list") ?: return emptyList()
            return (0 until list.length()).mapNotNull { i ->
                val source = list.optJSONObject(i) ?: return@mapNotNull null
                val detail = when (val d = source.opt("detail")) {
                    is JSONObject -> d
                    is String -> runCatching { JSONObject(d) }.getOrNull()
                    else -> null
                } ?: JSONObject()
                val key = sequenceOf("auth_key", "authKey", "encrypt_key", "encryptKey")
                    .map { detail.optString(it) }.firstOrNull { XiaomiStore.parseKey(it) != null } ?: return@mapNotNull null
                val mac = detail.optString("mac").ifEmpty { source.optString("mac") }
                AccountWatch(source.optString("name").trim().ifEmpty { mac }, mac, XiaomiStore.parseKey(key)!!.hex())
            }
        }

        /** Two Bluetooth addresses are the same whatever their case and separators. */
        fun sameAddress(a: String, b: String): Boolean {
            val x = a.filter { Character.digit(it, 16) >= 0 }.uppercase()
            return x.length == 12 && x == b.filter { Character.digit(it, 16) >= 0 }.uppercase()
        }

        private fun cookie(name: String, value: String, domain: String) =
            Cookie.Builder().name(name).value(value).domain(domain).path("/").build()

        /** "account.xiaomi.com" → "xiaomi.com"; a bare host (a test server) stays as it is. */
        private fun HttpUrl.topDomain(): String {
            val parts = host.split('.')
            return if (parts.size > 2 && parts.last().any { it.isLetter() }) parts.takeLast(2).joinToString(".") else host
        }
    }
}
