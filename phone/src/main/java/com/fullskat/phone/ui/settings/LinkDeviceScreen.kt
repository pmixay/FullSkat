package com.fullskat.phone.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fullskat.core.ServerProbe
import com.fullskat.core.link.WatchLink
import com.fullskat.core.net.Device
import com.fullskat.core.net.DeviceKind
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R
import kotlinx.coroutines.delay

@Composable
fun LinkDeviceScreen(vm: LinkViewModel, onBack: () -> Unit, onInstallWatch: () -> Unit) {
    LinkDeviceContent(
        state = vm.state,
        code = vm.code,
        joined = vm.joined,
        serverUrl = vm.serverUrl,
        serverPin = vm.serverPin,
        onNewCode = vm::newCode,
        onAgain = vm::link,
        onBack = onBack,
        onInstallWatch = onInstallWatch,
    )
}

/**
 * Linking a device to this account. Any device with the app (another phone, a tablet) signs in with a linking code
 * shown here; the Wear OS watch nearby is found without a code over the data layer (Bluetooth, or Wi-Fi and the
 * cloud): the phone gets a token for it from the server and sends it. Afterwards each device works on its own.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkDeviceContent(
    state: LinkState,
    code: CodeState,
    joined: Device?,
    serverUrl: String,
    serverPin: String? = null,
    onNewCode: () -> Unit,
    onAgain: () -> Unit,
    onBack: () -> Unit,
    onInstallWatch: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.link_device)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when {
                joined != null -> Done(joined.name.ifBlank { stringResource(R.string.device_unnamed) }, joined.kind, stringResource(R.string.link_joined_body), onBack)
                state is LinkState.Linked -> Done(state.name.ifBlank { stringResource(R.string.link_your_watch) }, DeviceKind.WATCH, stringResource(R.string.link_done_body), onBack)
                else -> {
                    CodeCard(code, serverUrl, serverPin, onNewCode)
                    Spacer(Modifier.height(16.dp))
                    WatchCard(state, onAgain, onInstallWatch)
                    Spacer(Modifier.height(24.dp))
                    Text(stringResource(R.string.link_how), style = MaterialTheme.typography.bodySmall, color = Ember.label, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Ember.surface, RoundedCornerShape(20.dp)).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

@Composable
private fun CardTitle(icon: Int, text: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(painterResource(icon), contentDescription = null, tint = Ember.accent, modifier = Modifier.size(22.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** The code in large digits, how long it stays valid, and what to do with it on the new device. */
@Composable
private fun CodeCard(code: CodeState, serverUrl: String, serverPin: String?, onNewCode: () -> Unit) {
    Card {
        CardTitle(R.drawable.ic_phone, stringResource(R.string.link_code_title))
        Spacer(Modifier.height(20.dp))
        when (code) {
            CodeState.Loading -> Box(Modifier.height(56.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ember.accent) }
            is CodeState.Shown -> {
                Text(
                    code.code.chunked(4).joinToString(" "),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 40.sp,
                    letterSpacing = 4.sp,
                    color = Ember.accent,
                )
                Spacer(Modifier.height(6.dp))
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(code) {
                    while (true) {
                        now = System.currentTimeMillis()
                        delay(1_000)
                    }
                }
                val left = ((code.expiresAt - now) / 1000).coerceAtLeast(0)
                Text(
                    stringResource(R.string.link_code_valid, "%d:%02d".format(left / 60, left % 60)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ember.label,
                )
            }
            CodeState.Expired -> Text(stringResource(R.string.link_code_expired), style = MaterialTheme.typography.bodyLarge, color = Ember.label)
            is CodeState.Failed -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                Text(
                    if (code.offline) stringResource(R.string.link_failed_offline) else stringResource(R.string.link_code_failed, code.message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.link_code_steps, serverUrl.removePrefix("https://")),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (serverPin != null) {
            // A self-signed server: the new device asks to trust its certificate; these are the digits to compare.
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.link_code_certificate), style = MaterialTheme.typography.labelMedium, color = Ember.label)
            Text(
                ServerProbe.shortFingerprint(serverPin),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }
        if (code !is CodeState.Loading) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onNewCode) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                Text(stringResource(R.string.link_code_new))
            }
        }
    }
}

/** The Wear OS watch, found without a code: what the search is doing. */
@Composable
private fun WatchCard(state: LinkState, onAgain: () -> Unit, onInstallWatch: () -> Unit) {
    Card {
        CardTitle(R.drawable.ic_watch, stringResource(R.string.link_watch_section))
        Spacer(Modifier.height(16.dp))
        val (title, body) = when (state) {
            is LinkState.Searching -> stringResource(R.string.link_searching) to
                stringResource(if (state.noAnswer) R.string.link_no_answer else R.string.link_searching_body)
            is LinkState.Waiting -> stringResource(R.string.link_waiting, state.watchName.ifBlank { stringResource(R.string.link_your_watch) }) to
                stringResource(R.string.link_waiting_body)
            is LinkState.NoWatch -> stringResource(R.string.link_no_watch) to stringResource(
                if (state.reason == WatchLink.Reach.NO_WEAR_API) R.string.link_no_wear_api else R.string.link_no_watch_body,
            )
            is LinkState.Linked -> stringResource(R.string.link_done_title) to stringResource(R.string.link_done_body)
            is LinkState.Failed -> stringResource(R.string.link_failed_title) to when (state.code) {
                WatchLink.Errors.SIGNED_OUT -> stringResource(R.string.err_signed_out)
                WatchLink.Errors.OFFLINE -> stringResource(R.string.link_failed_offline)
                else -> stringResource(R.string.link_failed, state.message)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                when (state) {
                    is LinkState.Failed -> Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    is LinkState.Linked -> Icon(Icons.Default.Check, contentDescription = null, tint = Ember.accent)
                    else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = if (state is LinkState.NoWatch) Ember.label else Ember.accent)
                }
            }
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        when {
            state is LinkState.Failed -> {
                Spacer(Modifier.height(16.dp))
                Button(onClick = onAgain, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text(stringResource(R.string.link_try_again)) }
            }
            state is LinkState.NoWatch || (state is LinkState.Searching && state.noAnswer) -> {
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onInstallWatch, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text(stringResource(R.string.iw_title)) }
            }
        }
    }
}

@Composable
private fun Done(name: String, kind: String, body: String, onBack: () -> Unit) {
    Spacer(Modifier.height(24.dp))
    Box(Modifier.size(96.dp).background(Ember.accent, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Check, contentDescription = null, tint = Ember.onAccent, modifier = Modifier.size(52.dp))
    }
    Spacer(Modifier.height(24.dp))
    Text(stringResource(R.string.link_done_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    Spacer(Modifier.height(12.dp))
    Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    Spacer(Modifier.height(28.dp))
    Row(
        Modifier.background(Ember.surface, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(deviceIcon(kind)), contentDescription = null, tint = Ember.accent)
        Text(name, style = MaterialTheme.typography.titleMedium)
    }
    Spacer(Modifier.height(28.dp))
    Button(onClick = onBack, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.done)) }
}

fun deviceIcon(kind: String): Int = when (kind) {
    DeviceKind.WATCH -> R.drawable.ic_watch
    DeviceKind.PHONE -> R.drawable.ic_phone
    else -> R.drawable.ic_devices
}
