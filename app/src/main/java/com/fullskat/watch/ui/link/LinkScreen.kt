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
import androidx.wear.compose.material3.FilledTonalButton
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
 * The watch's setup, two ways at once. It waits for the phone: on the phone, Settings → Link a device searches for
 * the watch over the Wear OS data layer (Bluetooth, or Wi-Fi and the cloud) and sends the server and a session for
 * this watch, with nothing to tap here. Or "Enter code" ([CodeLinkScreen]): the server's address and the linking code
 * that screen shows, for a watch the phone cannot reach. Afterwards the watch works on its own.
 */
@Composable
fun LinkScreen(vm: AppViewModel, onLinked: () -> Unit, onEnterCode: () -> Unit) {
    val state by vm.link.collectAsStateWithLifecycle()
    LaunchedEffect(state) {
        if (state == PhoneLinkState.Linked) {
            delay(900)
            onLinked()
        }
    }
    LinkContent(state, onEnterCode)
}

@Composable
fun LinkContent(state: PhoneLinkState, onEnterCode: () -> Unit = {}) {
    ScreenScaffold(timeText = {}) {
        Box(Modifier.fillMaxSize().background(Tokens.background), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 28.dp)) {
                val linked = state == PhoneLinkState.Linked
                when (state) {
                    PhoneLinkState.Linking -> CircularProgressIndicator(modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                    else -> Icon(
                        painterResource(if (linked) R.drawable.ic_check else R.drawable.ic_phone),
                        contentDescription = null,
                        tint = if (state is PhoneLinkState.Failed) Tokens.label else Tokens.accent,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(
                        when (state) {
                            PhoneLinkState.Linked -> R.string.link_done
                            PhoneLinkState.Linking -> R.string.link_linking
                            else -> R.string.link_title
                        },
                    ),
                    color = if (linked) Tokens.accent else Tokens.userText,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
                if (!linked) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when (state) {
                            is PhoneLinkState.Failed -> when (state.code) {
                                WatchLink.Errors.SIGNED_OUT -> stringResource(R.string.link_phone_signed_out)
                                WatchLink.Errors.OFFLINE -> stringResource(R.string.link_phone_offline)
                                else -> stringResource(R.string.link_phone_error)
                            }
                            PhoneLinkState.Linking -> ""
                            else -> stringResource(R.string.link_hint)
                        },
                        color = Tokens.label,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                    if (state != PhoneLinkState.Linking) {
                        Spacer(Modifier.height(8.dp))
                        FilledTonalButton(onClick = onEnterCode, modifier = Modifier.height(34.dp)) {
                            Text(stringResource(R.string.link_enter_code), fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
