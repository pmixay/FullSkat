package com.fullskat.watch.ui.link

import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.input.RemoteInputIntentHelper
import com.fullskat.core.ServerProbe
import com.fullskat.watch.R
import com.fullskat.watch.link.PhoneLinkState
import com.fullskat.watch.ui.AppViewModel
import com.fullskat.watch.ui.theme.Tokens
import kotlinx.coroutines.delay

/**
 * Linking this watch with a code, for when the phone cannot find it over Bluetooth (another phone, no Wear OS
 * companion, or no phone at all): the server's address, then the 8-digit code from a signed-in device's Link a
 * device screen. The phone's search stays active meanwhile: if it links the watch first, that is fine too.
 */
@Composable
fun CodeLinkScreen(vm: CodeLinkViewModel, app: AppViewModel, onLinked: () -> Unit, onLeave: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val phone by app.link.collectAsStateWithLifecycle()
    LaunchedEffect(state, phone) {
        if (state == CodeLinkState.Linked || phone == PhoneLinkState.Linked) {
            delay(900)
            onLinked()
        }
    }
    BackHandler { if (!vm.back()) onLeave() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val typed = result.data?.let { RemoteInput.getResultsFromIntent(it) }?.getCharSequence(ADDRESS_KEY)?.toString()
        if (typed != null) vm.onAddress(typed)
    }
    val label = stringResource(R.string.link_code_address)
    CodeLinkContent(
        state = if (phone == PhoneLinkState.Linked) CodeLinkState.Linked else state,
        onEditAddress = {
            val intent: Intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
            RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(RemoteInput.Builder(ADDRESS_KEY).setLabel(label).build()))
            runCatching { launcher.launch(intent) }
        },
        onNext = vm::checkAddress,
        onTrust = vm::trust,
        onBack = { if (!vm.back()) onLeave() },
        onDigit = vm::digit,
        onDelete = { if ((state as? CodeLinkState.Code)?.digits.isNullOrEmpty()) vm.back() else vm.deleteDigit() },
        onJoin = vm::join,
    )
}

private const val ADDRESS_KEY = "address"

@Composable
fun CodeLinkContent(
    state: CodeLinkState,
    onEditAddress: () -> Unit = {},
    onNext: () -> Unit = {},
    onTrust: () -> Unit = {},
    onBack: () -> Unit = {},
    onDigit: (Char) -> Unit = {},
    onDelete: () -> Unit = {},
    onJoin: () -> Unit = {},
) {
    ScreenScaffold(timeText = {}) {
        Box(Modifier.fillMaxSize().background(Tokens.background), contentAlignment = Alignment.Center) {
            when (state) {
                is CodeLinkState.Address -> AddressStep(state, onEditAddress, onNext)
                is CodeLinkState.Trust -> TrustStep(state, onTrust, onBack)
                is CodeLinkState.Code -> CodeStep(state, onDigit, onDelete, onJoin)
                CodeLinkState.Linked -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = Tokens.accent, modifier = Modifier.size(34.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.link_done), color = Tokens.accent, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun AddressStep(state: CodeLinkState.Address, onEdit: () -> Unit, onNext: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
        Text(stringResource(R.string.link_code_address), color = Tokens.userText, fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().background(Tokens.surface, RoundedCornerShape(14.dp)).clickable(enabled = !state.checking, onClick = onEdit)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                state.text.ifBlank { stringResource(R.string.link_code_address_tap) },
                color = if (state.text.isBlank()) Tokens.label else Tokens.userText,
                fontSize = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(
                when (state.error) {
                    AddressError.INVALID -> R.string.link_code_address_invalid
                    AddressError.UNREACHABLE -> R.string.link_code_address_unreachable
                    AddressError.NOT_FULLSKAT -> R.string.link_code_address_not_fullskat
                    null -> R.string.link_code_address_hint
                },
            ),
            color = if (state.error != null) Tokens.error else Tokens.label,
            fontSize = 10.sp,
            lineHeight = 13.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        if (state.checking) CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
        else Button(onClick = onNext, enabled = state.text.isNotBlank(), modifier = Modifier.height(36.dp)) {
            Text(stringResource(R.string.link_code_next), fontSize = 13.sp)
        }
    }
}

@Composable
private fun TrustStep(state: CodeLinkState.Trust, onTrust: () -> Unit, onBack: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 26.dp)) {
        Text(stringResource(R.string.link_code_trust_title), color = Tokens.userText, fontSize = 13.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            ServerProbe.shortFingerprint(state.pin),
            color = Tokens.accent,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.link_code_trust_hint), color = Tokens.label, fontSize = 10.sp, lineHeight = 13.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        if (state.checking) CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
        else Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.link_code_back),
                color = Tokens.label,
                fontSize = 12.sp,
                modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 8.dp, vertical = 8.dp),
            )
            Button(onClick = onTrust, modifier = Modifier.height(36.dp)) { Text(stringResource(R.string.link_code_trust), fontSize = 13.sp) }
        }
    }
}

/** The code as typed ("4820 73··") over a phone-style keypad; ✓ links, ⌫ on an empty code goes back. */
@Composable
private fun CodeStep(state: CodeLinkState.Code, onDigit: (Char) -> Unit, onDelete: () -> Unit, onJoin: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val shown = state.digits.padEnd(CodeLinkViewModel.DIGITS, '·').chunked(4).joinToString(" ")
        Text(shown, color = Tokens.accent, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, letterSpacing = 1.sp)
        Text(
            when (val e = state.error) {
                CodeError.Wrong -> stringResource(R.string.link_code_wrong)
                CodeError.Offline -> stringResource(R.string.link_code_offline)
                is CodeError.Locked -> stringResource(R.string.link_code_locked, (e.retryAfterSec + 59) / 60)
                CodeError.Server -> stringResource(R.string.link_code_server)
                null -> stringResource(R.string.link_code_hint)
            },
            color = if (state.error != null) Tokens.error else Tokens.label,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 40.dp),
        )
        Spacer(Modifier.height(4.dp))
        val rows = listOf("123", "456", "789")
        rows.forEach { row ->
            KeyRow { row.forEach { d -> Key(enabled = !state.joining, onClick = { onDigit(d) }) { KeyText(d.toString()) } } }
        }
        KeyRow {
            Key(enabled = !state.joining, description = stringResource(R.string.link_code_delete), onClick = onDelete) {
                Icon(painterResource(R.drawable.ic_backspace), contentDescription = null, tint = Tokens.label, modifier = Modifier.size(16.dp))
            }
            Key(enabled = !state.joining, onClick = { onDigit('0') }) { KeyText("0") }
            val ready = state.digits.length == CodeLinkViewModel.DIGITS
            Key(enabled = ready && !state.joining, accent = ready, description = stringResource(R.string.link_code_link), onClick = onJoin) {
                if (state.joining) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                else Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = if (ready) Tokens.onAccent else Tokens.label, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun KeyRow(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 2.dp)) { content() }
}

@Composable
private fun Key(enabled: Boolean, accent: Boolean = false, description: String? = null, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(width = 40.dp, height = 28.dp)
            .background(if (accent) Tokens.accent else Tokens.surface, CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun KeyText(text: String) {
    Text(text, color = Tokens.userText, fontSize = 15.sp)
}
