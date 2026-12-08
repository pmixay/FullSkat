package com.fullskat.phone.ui.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.fullskat.phone.R
import com.fullskat.phone.xiaomi.MiAccount
import java.io.ByteArrayInputStream

/**
 * Xiaomi's own pages for a sign-in that needs verifying (a code by SMS or email), on a screen of their own: a plain
 * browser view that starts with the sign-in's cookies and presents itself as the sign-in request did. It ends when
 * the pages take the last step of the verification (caught before the browser takes it), reach Xiaomi's token
 * service, or when the user taps Done after verifying: the step's address and the cookies the verification left
 * finish the sign-in in [MiAccount.finishVerification].
 *
 * Plain views on purpose: a browser view inside a Compose dialog drew nothing but black on some phones.
 */
class MiVerifyActivity : ComponentActivity() {

    data class Request(val url: String, val cookies: List<String>)

    /** What the verification left: the cookies of Xiaomi's account site, and the end address if the pages reached it. */
    data class Result(val cookies: String, val endUrl: String?)

    object Contract : ActivityResultContract<Request, Result?>() {
        override fun createIntent(context: Context, input: Request): Intent =
            Intent(context, MiVerifyActivity::class.java)
                .putExtra(EXTRA_URL, input.url)
                .putStringArrayListExtra(EXTRA_COOKIES, ArrayList(input.cookies))

        override fun parseResult(resultCode: Int, intent: Intent?): Result? =
            if (resultCode == Activity.RESULT_OK && intent != null) {
                Result(intent.getStringExtra(EXTRA_COOKIES).orEmpty(), intent.getStringExtra(EXTRA_END))
            } else {
                null
            }
    }

    private lateinit var web: WebView
    private lateinit var origin: String
    private var finished = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        if (url.isNullOrBlank()) {
            finish()
            return
        }
        origin = Uri.parse(url).let { "${it.scheme}://${it.host}" }
        val cookies = intent.getStringArrayListExtra(EXTRA_COOKIES).orEmpty()

        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)
        if (savedInstanceState == null) {
            // Start from the sign-in's cookies only: an older session in the browser's jar would confuse Xiaomi's pages.
            manager.removeAllCookies(null)
            cookies.forEach { manager.setCookie(origin, it) }
            manager.flush()
        }

        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt() }
        val title = TextView(this).apply {
            text = getString(R.string.xm_account_verify_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        val cancel = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.cancel)
            setTextColor(getColor(R.color.ember_accent))
            setOnClickListener { cancel() }
        }
        val done = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.done)
            setTextColor(getColor(R.color.ember_accent))
            setOnClickListener { complete(null) }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(4), dp(4))
            addView(title)
            addView(cancel)
            addView(done)
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = false
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(3))
        }
        web = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = MiAccount.WEB_AGENT
            manager.setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    progress.progress = newProgress
                    progress.visibility = if (newProgress >= 100) View.INVISIBLE else View.VISIBLE
                }
            }
            webViewClient = object : WebViewClient() {
                // Every request, the page's own scripts' included: the end of the verification is caught before the
                // browser takes it (it works once), and the phone takes it instead.
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val address = request.url.toString()
                    if (!isFinish(address)) return null
                    val cookies = cookiesFor(address)
                    runOnUiThread { complete(address, cookies) }
                    return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (check(request.url.toString())) return true
                    // Links to apps (intent:, market:) have nowhere to go here.
                    return request.url.scheme != "https" && request.url.scheme != "http"
                }

                override fun onPageStarted(view: WebView, address: String?, favicon: Bitmap?) {
                    if (check(address)) view.stopLoading() else super.onPageStarted(view, address, favicon)
                }

                override fun onPageFinished(view: WebView, address: String?) {
                    check(address)
                }
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.ember_background))
            addView(bar)
            addView(progress)
            addView(web)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else cancel()
            }
        })

        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) web.loadUrl(url)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::web.isInitialized) web.saveState(outState)
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    /** The last steps of a verification: the result check, and the end of the sign-in it redirects to. */
    private fun isFinish(address: String): Boolean {
        val path = Uri.parse(address).path.orEmpty()
        return "identity/result/check" in path || "serviceLoginAuth2/end" in path
    }

    /** Past the verification: its last steps, or Xiaomi's token service after them. */
    private fun check(address: String?): Boolean {
        val u = address?.let(Uri::parse) ?: return false
        val finish = isFinish(address)
        if (!finish && !u.host.orEmpty().startsWith("sts")) return false
        complete(if (finish) address else null, cookiesFor(address))
        return true
    }

    /**
     * The browser's cookies for the account site, the ones kept for its deeper paths (`/identity`, `/pass`)
     * included: one `Cookie` header, the most specific value of each name first.
     */
    private fun cookiesFor(address: String?): String {
        val manager = CookieManager.getInstance()
        val seen = LinkedHashMap<String, String>()
        listOfNotNull(address, "$origin/identity/result/check", "$origin/pass/serviceLoginAuth2/end", "$origin/fe/service/", "$origin/")
            .forEach { url ->
                manager.getCookie(url).orEmpty().split(';').map { it.trim() }.filter { '=' in it }
                    .forEach { pair -> seen.putIfAbsent(pair.substringBefore('='), pair) }
            }
        return seen.values.joinToString("; ")
    }

    private fun complete(finishUrl: String?, cookies: String = cookiesFor(null)) {
        if (finished) return
        finished = true
        setResult(RESULT_OK, Intent().putExtra(EXTRA_COOKIES, cookies).putExtra(EXTRA_END, finishUrl))
        finish()
    }

    private fun cancel() {
        if (finished) return
        finished = true
        setResult(RESULT_CANCELED)
        finish()
    }

    private companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_COOKIES = "cookies"
        const val EXTRA_END = "end"
    }
}
