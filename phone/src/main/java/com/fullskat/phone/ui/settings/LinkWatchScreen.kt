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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fullskat.core.link.WatchLink
import com.fullskat.core.net.DeviceKind
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R

@Composable
fun LinkWatchScreen(vm: LinkViewModel, onBack: () -> Unit, onInstallWatch: () -> Unit) {
    LinkWatchContent(vm.state, onAgain = vm::link, onBack = onBack, onInstallWatch = onInstallWatch)
}

/**
 * Linking the watch without a code: the phone finds the watch with the FullSkat app over the Wear OS data layer
 * (Bluetooth, or Wi-Fi and the cloud), gets a token for it from the server and sends it. Afterwards the watch works
 * on its own, without the phone nearby.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkWatchContent(state: LinkState, onAgain: () -> Unit, onBack: () -> Unit, onInstallWatch: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.link_watch)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(24.dp))
            val linked = state is LinkState.Linked
            Box(
                Modifier.size(96.dp).background(if (linked) Ember.accent else Ember.accent.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (linked) Icon(Icons.Default.Check, contentDescription = null, tint = Ember.onAccent, modifier = Modifier.size(52.dp))
                else Icon(painterResource(R.drawable.ic_watch), contentDescription = null, tint = Ember.accent, modifier = Modifier.size(46.dp))
            }
            Spacer(Modifier.height(24.dp))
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
            Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(28.dp))
            when (state) {
                is LinkState.Waiting -> CircularProgressIndicator(color = Ember.accent)
                is LinkState.Searching -> {
                    CircularProgressIndicator(color = Ember.accent)
                    if (state.noAnswer) {
                        Spacer(Modifier.height(28.dp))
                        OutlinedButton(onClick = onInstallWatch, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.iw_title)) }
                    }
                }
                is LinkState.Linked -> {
                    Row(
                        Modifier.background(Ember.surface, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_watch), contentDescription = null, tint = Ember.accent)
                        Text(state.name.ifBlank { stringResource(R.string.link_your_watch) }, style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(28.dp))
                    Button(onClick = onBack, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.done)) }
                }
                is LinkState.NoWatch -> {
                    // Still searching: the watch is found as soon as it connects.
                    CircularProgressIndicator(color = Ember.label)
                    Spacer(Modifier.height(28.dp))
                    OutlinedButton(onClick = onInstallWatch, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.iw_title)) }
                }
                is LinkState.Failed -> {
                    Button(onClick = onAgain, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.link_try_again)) }
                }
            }
            Spacer(Modifier.height(28.dp))
            Text(stringResource(R.string.link_how), style = MaterialTheme.typography.bodySmall, color = Ember.label, textAlign = TextAlign.Center)
        }
    }
}

fun deviceIcon(kind: String): Int = when (kind) {
    DeviceKind.WATCH -> R.drawable.ic_watch
    DeviceKind.PHONE -> R.drawable.ic_phone
    else -> R.drawable.ic_devices
}
