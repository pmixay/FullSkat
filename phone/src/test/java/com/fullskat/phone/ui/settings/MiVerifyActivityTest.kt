package com.fullskat.phone.ui.settings

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.fullskat.phone.ScreenshotApp
import com.fullskat.phone.xiaomi.MiAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class MiVerifyActivityTest {

    private val start = "https://account.xiaomi.com/fe/service/identity/authStart?sid=miothealth"

    private fun open(): Pair<Activity, WebView> {
        val intent = MiVerifyActivity.Contract.createIntent(
            ApplicationProvider.getApplicationContext(),
            MiVerifyActivity.Request(start, listOf("identity_session=abc; Path=/")),
        )
        val activity = Robolectric.buildActivity(MiVerifyActivity::class.java, intent).setup().get()
        return activity to findWeb(activity.window.decorView)!!
    }

    private fun findWeb(view: View): WebView? = when (view) {
        is WebView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findWeb(view.getChildAt(it)) }
        else -> null
    }

    @Test
    fun opensXiaomisPageAsTheSignInDid() {
        val (_, web) = open()
        assertEquals(start, shadowOf(web).lastLoadedUrl)
        assertEquals(MiAccount.WEB_AGENT, web.settings.userAgentString)
        assertTrue(web.settings.javaScriptEnabled)
    }

    @Test
    fun endOfTheSignInFinishesWithItsAddress() {
        val (activity, web) = open()
        val end = "https://account.xiaomi.com/pass/serviceLoginAuth2/end?_dc=1"
        CookieManager.getInstance().setCookie("https://account.xiaomi.com", "passToken=pt")
        shadowOf(web).webViewClient.onPageStarted(web, end, null)
        assertTrue(activity.isFinishing)
        val result = MiVerifyActivity.Contract.parseResult(shadowOf(activity).resultCode, shadowOf(activity).resultIntent)!!
        assertEquals(end, result.endUrl)
    }

    @Test
    fun tokenServiceOrDoneFinishWithoutAnAddress() {
        val (activity, web) = open()
        shadowOf(web).webViewClient.onPageStarted(web, "https://sts-hlth.io.mi.com/healthapp/sts?d=x", null)
        val result = MiVerifyActivity.Contract.parseResult(shadowOf(activity).resultCode, shadowOf(activity).resultIntent)!!
        assertNull(result.endUrl)
    }

    @Test
    fun backOnTheFirstPageCancels() {
        val (activity, _) = open()
        (activity as MiVerifyActivity).onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing)
        assertNull(MiVerifyActivity.Contract.parseResult(shadowOf(activity).resultCode, shadowOf(activity).resultIntent))
    }

    @Test
    fun resultCheckIsCaughtBeforeTheBrowserTakesIt() {
        val (activity, web) = open()
        val check = "https://account.xiaomi.com/identity/result/check?sid=miothealth&context=c1"
        CookieManager.getInstance().setCookie("https://account.xiaomi.com/identity", "identity_session=IS; Path=/identity")
        val request = object : WebResourceRequest {
            override fun getUrl() = Uri.parse(check)
            override fun isForMainFrame() = false
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        val answer = shadowOf(web).webViewClient.shouldInterceptRequest(web, request)
        assertEquals(0, answer!!.data.available())
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val result = MiVerifyActivity.Contract.parseResult(shadowOf(activity).resultCode, shadowOf(activity).resultIntent)!!
        assertEquals(check, result.endUrl)
        assertTrue(result.cookies, "identity_session=IS" in result.cookies)
    }
}
