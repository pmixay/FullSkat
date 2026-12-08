package com.fullskat.phone.ui.admin

import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.fullskat.core.net.CodexAccount
import com.fullskat.core.net.UsageWindow
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R
import com.fullskat.phone.ui.ConfirmDialog
import com.fullskat.phone.ui.copyToClipboard
import java.util.Date
import kotlin.math.roundToInt

@Composable
fun CodexAccountsScreen(vm: CodexAccountsViewModel, firstRun: Boolean, onBack: () -> Unit) {
    CodexAccountsContent(
        state = vm.state,
        signIn = vm.signIn,
        actionFailed = vm.actionFailed,
        firstRun = firstRun,
        onBack = onBack,
        onRefresh = { vm.load() },
        onStart = vm::start,
        onCallback = vm::submitCallback,
        onCloseSignIn = vm::closeSignIn,
        onAction = { a, action -> vm.act(a, action) },
        onDismissError = vm::dismissError,
    )
}

/** The accounts of the server's Codex LB with their limits; adding one with a code or a link. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodexAccountsContent(
    state: AccountsState,
    signIn: SignInState?,
    actionFailed: String?,
    firstRun: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onStart: (String) -> Unit,
    onCallback: (String) -> Unit,
    onCloseSignIn: () -> Unit,
    onAction: (CodexAccount, String) -> Unit,
    onDismissError: () -> Unit,
) {
    var removing by remember { mutableStateOf<CodexAccount?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.codex_title)) },
                navigationIcon = {
                    if (!firstRun) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) }
                },
                actions = {
                    IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh)) }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (firstRun) item { Intro(stringResource(R.string.codex_first_intro)) }
            if (signIn != null) item { SignInCard(signIn, onCallback, onCloseSignIn, onStart) }
            when (state) {
                AccountsState.Loading -> item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ember.accent) } }
                AccountsState.NotManaged -> item { Intro(stringResource(R.string.codex_not_managed)) }
                AccountsState.NotOwner -> item { Intro(stringResource(R.string.admin_not_owner)) }
                AccountsState.Offline -> item { Intro(stringResource(R.string.err_network)) }
                is AccountsState.Failed -> item { Intro(stringResource(R.string.codex_failed, state.message)) }
                is AccountsState.Loaded -> {
                    if (state.accounts.isEmpty()) item {
                        Text(
                            stringResource(R.string.codex_empty),
                            color = Ember.label,
                            style = MaterialTheme.typography.bodyLarge,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        )
                    }
                    items(state.accounts, key = { it.id }) { a -> AccountCard(a, onAction = { action -> if (action == "delete") removing = a else onAction(a, action) }) }
                }
            }
            val canAdd = state is AccountsState.Loaded && (signIn == null || signIn is SignInState.Done || signIn is SignInState.Failed)
            if (canAdd) item {
                Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onStart("device") }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.codex_add_code)) }
                    OutlinedButton(onClick = { onStart("browser") }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.codex_add_link)) }
                }
            }
            if (firstRun) item {
                TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (state is AccountsState.Loaded && state.accounts.isNotEmpty()) R.string.done else R.string.codex_later))
                }
            }
        }
    }
    removing?.let { a ->
        ConfirmDialog(
            title = stringResource(R.string.codex_remove_q),
            text = stringResource(R.string.codex_remove_desc, a.email.ifBlank { a.name }),
            confirm = stringResource(R.string.codex_remove),
            onDismiss = { removing = null },
            onConfirm = {
                removing = null
                onAction(a, "delete")
            },
        )
    }
    if (actionFailed != null) {
        ConfirmDialog(
            title = stringResource(R.string.codex_action_failed),
            text = actionFailed.ifBlank { null },
            confirm = stringResource(R.string.ok),
            onDismiss = onDismissError,
            onConfirm = onDismissError,
            destructive = false,
        )
    }
}

@Composable
private fun Intro(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp)).padding(16.dp),
    )
}

@Composable
private fun SignInCard(state: SignInState, onCallback: (String) -> Unit, onClose: () -> Unit, onStart: (String) -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().background(Ember.surface, RoundedCornerShape(20.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (state) {
            SignInState.Starting -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ember.accent)
                Text(stringResource(R.string.codex_starting))
            }
            is SignInState.Waiting -> {
                val s = state.signIn
                if (s.method == "device") {
                    Text(stringResource(R.string.codex_device_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.codex_device_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        s.userCode,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.headlineMedium,
                        color = Ember.accent,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                            .background(Ember.surfaceHigh, RoundedCornerShape(12.dp))
                            .clickable { copyToClipboard(context, s.userCode) }
                            .padding(vertical = 14.dp),
                    )
                    Text(s.verificationUrl, style = MaterialTheme.typography.bodySmall, color = Ember.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            copyToClipboard(context, s.userCode)
                            open(context, s.verificationUrl)
                        }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.codex_open_page)) }
                        OutlinedButton(onClick = { copyToClipboard(context, s.userCode) }) { Text(stringResource(R.string.copy)) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Ember.label)
                        Text(stringResource(R.string.codex_waiting), style = MaterialTheme.typography.bodySmall, color = Ember.label)
                    }
                } else {
                    var pasted by rememberSaveable { mutableStateOf("") }
                    Text(stringResource(R.string.codex_link_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.codex_link_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { open(context, s.authorizationUrl) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.codex_open_link)) }
                    OutlinedTextField(
                        value = pasted,
                        onValueChange = { pasted = it },
                        label = { Text(stringResource(R.string.codex_link_paste)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(onClick = { onCallback(pasted) }, enabled = pasted.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.codex_link_finish)) }
                }
                TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) }
            }
            SignInState.Done -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(32.dp).background(Ember.accent, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = Ember.onAccent, modifier = Modifier.size(20.dp))
                    }
                    Text(stringResource(R.string.codex_added), style = MaterialTheme.typography.titleMedium)
                }
                TextButton(onClick = onClose) { Text(stringResource(R.string.ok)) }
            }
            is SignInState.Failed -> {
                Text(
                    if (state.message.isBlank()) stringResource(R.string.codex_sign_in_expired) else stringResource(R.string.codex_sign_in_failed, state.message),
                    color = MaterialTheme.colorScheme.error,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onStart("device") }) { Text(stringResource(R.string.setup_retry)) }
                    TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) }
                }
            }
        }
    }
}

@Composable
private fun AccountCard(a: CodexAccount, onAction: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(Ember.surface, RoundedCornerShape(20.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(a.email.ifBlank { a.name }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    if (a.plan.isNotBlank()) Chip(a.plan.replaceFirstChar { it.uppercase() }, Ember.label)
                    Chip(statusName(a.status), statusColor(a.status))
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (a.status == "paused") DropdownMenuItem(text = { Text(stringResource(R.string.codex_resume)) }, onClick = { menu = false; onAction("resume") })
                    else DropdownMenuItem(text = { Text(stringResource(R.string.codex_pause)) }, onClick = { menu = false; onAction("pause") })
                    DropdownMenuItem(text = { Text(stringResource(R.string.codex_remove), color = Ember.error) }, onClick = { menu = false; onAction("delete") })
                }
            }
        }
        if (a.windows.isEmpty()) Text(stringResource(R.string.codex_no_limits), style = MaterialTheme.typography.bodySmall, color = Ember.label)
        a.windows.forEach { LimitRow(it) }
        if (a.reason.isNotBlank()) Text(a.reason, style = MaterialTheme.typography.bodySmall, color = Ember.error)
    }
}

@Composable
private fun Chip(text: String, color: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = Modifier.background(color.copy(alpha = 0.14f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** "5 hours · 64 % left · resets 15:00" with a bar. */
@Composable
private fun LimitRow(w: UsageWindow) {
    val context = LocalContext.current
    val left = w.remaining
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text(windowName(w.seconds), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text(
                if (left != null) stringResource(R.string.codex_left, (left * 100).roundToInt()) else stringResource(R.string.codex_unknown),
                style = MaterialTheme.typography.labelLarge,
                color = if (left != null && left < 0.15f) Ember.error else Ember.accent,
            )
        }
        LinearProgressIndicator(
            progress = { (left ?: 0f).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(6.dp),
            color = if (left != null && left < 0.15f) Ember.error else Ember.accent,
            trackColor = Ember.surfaceHigh,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
        if (w.resetsAt > 0) Text(stringResource(R.string.codex_resets, resetTime(context, w.resetsAt)), style = MaterialTheme.typography.bodySmall, color = Ember.label)
    }
}

@Composable
private fun windowName(seconds: Long): String = when {
    seconds == 18_000L -> stringResource(R.string.codex_window_5h)
    seconds in 590_000L..620_000L -> stringResource(R.string.codex_window_week)
    seconds >= 2_400_000L -> stringResource(R.string.codex_window_month)
    seconds % 86_400L == 0L -> pluralStringResource(R.plurals.codex_window_days, (seconds / 86_400L).toInt(), (seconds / 86_400L).toInt())
    else -> pluralStringResource(R.plurals.codex_window_hours, (seconds / 3600L).toInt().coerceAtLeast(1), (seconds / 3600L).toInt().coerceAtLeast(1))
}

/** "15:00" today, "Fri 09:30" within a week, else the date. */
private fun resetTime(context: Context, unixSeconds: Long): String {
    val at = unixSeconds * 1000
    val now = System.currentTimeMillis()
    val time = DateFormat.getTimeFormat(context).format(Date(at))
    return when {
        at - now < 20 * 3_600_000L -> time
        at - now < 6 * 86_400_000L -> android.text.format.DateFormat.format("EEE", at).toString() + " " + time
        else -> DateFormat.getMediumDateFormat(context).format(Date(at))
    }
}

@Composable
private fun statusName(status: String): String = stringResource(
    when (status) {
        "active" -> R.string.codex_status_active
        "rate_limited" -> R.string.codex_status_rate_limited
        "quota_exceeded" -> R.string.codex_status_quota
        "paused" -> R.string.codex_status_paused
        "reauth_required" -> R.string.codex_status_reauth
        "deactivated" -> R.string.codex_status_deactivated
        else -> R.string.codex_status_active
    },
)

private fun statusColor(status: String): Color = when (status) {
    "active" -> Color(0xFF8FD694)
    "rate_limited", "paused" -> Ember.accent
    else -> Ember.error
}

private fun open(context: Context, url: String) {
    if (url.isBlank()) return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
