package com.fullskat.phone.ui.settings

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fullskat.phone.R
import com.fullskat.core.ui.theme.Ember

/** "Get the key from my Mi account": sign in to the account Mi Fitness uses, and the watch's key is filled in. */
@Composable
internal fun ColumnScope.MiAccountSection(state: XiaomiSetupState, actions: XiaomiActions) {
    val a = state.account
    a.used?.let { name ->
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth().background(Ember.surfaceHigh, RoundedCornerShape(12.dp)).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Ember.accent, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.xm_account_found, name), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (!a.open) {
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = { actions.openAccount(true) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (a.used != null) R.string.xm_account_again else R.string.xm_account_open))
        }
        return
    }
    Spacer(Modifier.height(6.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ember.surfaceLow).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.xm_account_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            TextButton(onClick = { actions.openAccount(false) }) { Text(stringResource(R.string.close)) }
        }
        Text(stringResource(R.string.xm_account_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = a.user,
            onValueChange = actions::setAccountUser,
            label = { Text(stringResource(R.string.xm_account_user)) },
            singleLine = true,
            enabled = !a.busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = a.password,
            onValueChange = actions::setAccountPassword,
            label = { Text(stringResource(R.string.xm_account_password)) },
            singleLine = true,
            enabled = !a.busy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { actions.signInToAccount() }),
            modifier = Modifier.fillMaxWidth(),
        )
        a.captcha?.let { bytes ->
            val bitmap = remember(bytes) { runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull() }
            Spacer(Modifier.height(8.dp))
            if (a.captchaWrong) ErrorText(stringResource(R.string.xm_account_captcha_wrong))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (bitmap != null) {
                    Image(
                        bitmap, contentDescription = stringResource(R.string.xm_account_captcha),
                        filterQuality = FilterQuality.None,
                        modifier = Modifier.width(132.dp).height(48.dp).clip(RoundedCornerShape(8.dp)).background(androidx.compose.ui.graphics.Color.White),
                    )
                }
                OutlinedTextField(
                    value = a.captchaText,
                    onValueChange = actions::setAccountCaptcha,
                    label = { Text(stringResource(R.string.xm_account_captcha)) },
                    singleLine = true,
                    enabled = !a.busy,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { actions.signInToAccount() }),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        a.error?.let { code ->
            Spacer(Modifier.height(6.dp))
            ErrorText(
                when (code) {
                    "wrong_password" -> stringResource(R.string.xm_account_err_password)
                    "wrong_captcha" -> stringResource(R.string.xm_account_captcha_wrong)
                    "network" -> stringResource(R.string.xm_account_err_network)
                    "verify" -> stringResource(R.string.xm_account_err_verify)
                    "no_watches" -> stringResource(R.string.xm_account_none)
                    else -> stringResource(R.string.xm_account_err_other, code)
                },
                a.errorDetail.takeUnless { code == "wrong_password" || code == "no_watches" },
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = actions::signInToAccount, enabled = !a.busy && a.user.isNotBlank() && a.password.isNotEmpty()) {
                Text(stringResource(R.string.xm_account_sign_in))
            }
            if (a.busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Ember.accent)
        }
        val found = a.found.orEmpty()
        if (found.size > 1 || (found.isNotEmpty() && a.used == null)) {
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.xm_account_pick), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            found.forEach { w ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(Ember.surfaceHigh)
                        .clickable { actions.useAccountWatch(w) }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(w.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                        Text(w.mac, style = MaterialTheme.typography.bodySmall, color = Ember.label, fontFamily = FontFamily.Monospace)
                    }
                    Text(stringResource(R.string.xm_account_use), color = Ember.accent, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    a.verifyUrl?.let { url ->
        MiVerifyDialog(url, a.verifyCookies, onDone = actions::accountVerified, onCancel = actions::cancelAccountVerification)
    }
}

/**
 * Xiaomi's own pages for a sign-in that needs verifying (a code by SMS or email), in a browser view that starts
 * with the sign-in's cookies. It ends when the pages send the browser to the end of the sign-in: that address, and
 * the cookies the verification left, finish the sign-in in [com.fullskat.phone.xiaomi.MiAccount.finishVerification].
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun MiVerifyDialog(url: String, cookies: List<String>, onDone: (String, String?) -> Unit, onCancel: () -> Unit) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.xm_account_verify_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                }
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { context ->
                        val origin = Uri.parse(url).let { "${it.scheme}://${it.host}" }
                        val manager = CookieManager.getInstance().apply { setAcceptCookie(true) }
                        cookies.forEach { manager.setCookie(origin, it) }
                        manager.flush()
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            var finished = false
                            fun check(view: WebView, address: String?): Boolean {
                                val u = address?.let(Uri::parse) ?: return false
                                val end = u.path.orEmpty().contains("serviceLoginAuth2/end")
                                val sts = u.host.orEmpty().startsWith("sts")
                                if (!end && !sts) return false
                                if (!finished) {
                                    finished = true
                                    view.stopLoading()
                                    onDone(manager.getCookie(origin).orEmpty(), if (end) address else null)
                                }
                                return true
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                    check(view, request.url.toString())

                                override fun onPageStarted(view: WebView, address: String?, favicon: Bitmap?) {
                                    if (!check(view, address)) super.onPageStarted(view, address, favicon)
                                }
                            }
                            loadUrl(url)
                        }
                    },
                )
            }
        }
    }
}
