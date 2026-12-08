package com.fullskat.watch.ui.link

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.fullskat.core.link.WatchLink
import com.fullskat.watch.R
import com.fullskat.watch.link.PhoneLinkState
import com.fullskat.watch.ui.AppViewModel
import com.fullskat.watch.ui.theme.Tokens
import kotlinx.coroutines.delay

/**
 * The watch's only setup: it asks FullSkat on the phone (over Bluetooth, or Wi-Fi and the cloud) and the phone sends
 * the server and a session for this watch. No code to type; afterwards the watch works on its own. While no phone
 * answers it asks again every little while, and the phone's Link a watch button reaches it here too.
 */
@Composable
fun LinkScreen(vm: AppViewModel, onLinked: () -> Unit) {
    val state by vm.link.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.askPhone() }
    LaunchedEffect(state) {
        when (state) {
            PhoneLinkState.Linked -> {
                delay(900)
                onLinked()
            }
            PhoneLinkState.NoPhone -> {
                delay(15_000)
                vm.askPhone()
            }
            else -> Unit
        }
    }
    LinkContent(state, onRetry = vm::askPhone)
}

@Composable
fun LinkContent(state: PhoneLinkState, onRetry: () -> Unit) {
    ScreenScaffold(timeText = {}) {
        Box(Modifier.fillMaxSize().background(Tokens.background), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 28.dp)) {
                val linked = state == PhoneLinkState.Linked
                when (state) {
                    PhoneLinkState.Asking -> CircularProgressIndicator(modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                    else -> Icon(
                        painterResource(if (linked) R.drawable.ic_check else R.drawable.ic_phone),
                        contentDescription = null,
                        tint = if (state is PhoneLinkState.Failed) Tokens.label else Tokens.accent,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(if (linked) R.string.link_done else R.string.link_title),
                    color = if (linked) Tokens.accent else Tokens.userText,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
                if (!linked) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when (state) {
                            PhoneLinkState.NoPhone -> stringResource(R.string.link_no_phone)
                            is PhoneLinkState.Failed -> when (state.code) {
                                WatchLink.Errors.SIGNED_OUT -> stringResource(R.string.link_phone_signed_out)
                                WatchLink.Errors.OFFLINE -> stringResource(R.string.link_phone_offline)
                                else -> stringResource(R.string.link_phone_error)
                            }
                            else -> stringResource(R.string.link_hint)
                        },
                        color = Tokens.label,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                if (state == PhoneLinkState.NoPhone || state is PhoneLinkState.Failed) {
                    Spacer(Modifier.height(6.dp))
                    CompactButton(onClick = onRetry, label = { Text(stringResource(R.string.link_retry)) })
                }
            }
        }
    }
}
