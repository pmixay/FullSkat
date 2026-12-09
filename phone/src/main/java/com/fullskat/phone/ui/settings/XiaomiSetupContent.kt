package com.fullskat.phone.ui.settings

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalContext
import java.util.Date
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R
import com.fullskat.phone.xiaomi.XiaomiBridge.Phase

/**
 * Xiaomi HyperOS (Redmi Watch 6 and other Vela watches): four steps like the Wear OS installer. 1 the paired watch and
 * its auth key, 2 the Bluetooth link (kept by the phone in the background), 3 FullSkat Lite onto the watch, 4 link.
 */
@Composable
fun ColumnScope.XiaomiSetupContent(
    state: XiaomiSetupState,
    actions: XiaomiActions,
    onAllowPermissions: () -> Unit,
) {
    val saved = state.saved
    val phase = state.bridge.phase
    val connected = phase == Phase.CONNECTED
    if (state.missingPermissions.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().background(Ember.userBubble, RoundedCornerShape(20.dp)).padding(16.dp)) {
            Text(stringResource(R.string.xm_permissions), style = MaterialTheme.typography.bodyMedium, color = Ember.onUserBubble)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onAllowPermissions) { Text(stringResource(R.string.iw_allow)) }
        }
    }

    // 1: the watch and its key
    StepCard(
        number = 1,
        title = stringResource(R.string.xm_step_watch),
        step = if (saved != null) StepState.DONE else StepState.ACTIVE,
        expanded = saved == null,
        summary = saved?.name,
    ) {
        Bullet(stringResource(R.string.xm_watch_b1))
        Bullet(stringResource(R.string.xm_watch_b2))
        Bullet(stringResource(R.string.xm_watch_b3))
        Spacer(Modifier.height(8.dp))
        if (state.watches.isEmpty()) {
            Note(stringResource(R.string.xm_no_paired))
        } else {
            state.watches.forEach { w ->
                val selected = w.address == state.selected
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) Ember.userBubble else Ember.surfaceLow)
                        .clickable { actions.select(w.address) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Spacer(Modifier.size(10.dp).background(if (selected) Ember.accent else Ember.outline, CircleShape))
                    Column(Modifier.weight(1f)) {
                        Text(w.name, style = MaterialTheme.typography.bodyLarge, color = if (selected) Ember.onUserBubble else MaterialTheme.colorScheme.onSurface)
                        Text(w.address, style = MaterialTheme.typography.bodySmall, color = Ember.label, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = state.key,
            onValueChange = actions::setKey,
            label = { Text(stringResource(R.string.xm_key)) },
            placeholder = { Text("0123456789abcdef0123456789abcdef", fontFamily = FontFamily.Monospace) },
            singleLine = true,
            isError = state.key.isNotBlank() && !state.keyValid,
            supportingText = { Text(stringResource(if (state.key.isNotBlank() && !state.keyValid) R.string.xm_key_invalid else R.string.xm_key_hint)) },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            modifier = Modifier.fillMaxWidth(),
        )
        MiLogSection(state, actions)
        MiAccountSection(state, actions)
        Spacer(Modifier.height(6.dp))
        Fold(stringResource(R.string.xm_key_where), openByDefault = false) {
            Text(stringResource(R.string.xm_key_where_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Bullet(stringResource(R.string.xm_key_from_log))
            Bullet(stringResource(R.string.xm_key_from_account))
            Bullet(stringResource(R.string.xm_key_from_root))
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.xm_key_keep), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = actions::connect,
            enabled = state.selected != null && state.keyValid && state.missingPermissions.isEmpty(),
        ) { Text(stringResource(R.string.xm_connect)) }
    }

    // 2: the link
    StepCard(
        number = 2,
        title = stringResource(R.string.xm_step_connect),
        step = when {
            saved == null -> StepState.WAITING
            connected -> StepState.DONE
            else -> StepState.ACTIVE
        },
        expanded = saved != null && !connected,
        summary = if (connected) stringResource(R.string.xm_connected_summary) + (state.bridge.battery?.let { ", $it%" } ?: "") else null,
    ) {
        when (phase) {
            Phase.CONNECTING, Phase.OFF -> Searching(stringResource(R.string.xm_connecting))
            Phase.AUTHENTICATING -> Searching(stringResource(R.string.xm_authenticating))
            Phase.CONNECTED -> Unit
            Phase.WAITING, Phase.FAILED -> {
                ErrorText(stringResource(failureText(state.bridge.code)))
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = actions::retry) { Text(stringResource(R.string.xm_retry)) }
                    if (state.bridge.code == "wrong_key") OutlinedButton(onClick = actions::forget) { Text(stringResource(R.string.xm_change_key)) }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Note(stringResource(R.string.xm_one_app))
    }

    // 3: FullSkat Lite on the watch
    val installed = state.bridge.appInstalled == true
    StepCard(
        number = 3,
        title = stringResource(R.string.xm_step_install),
        step = when {
            !connected -> if (installed) StepState.DONE else StepState.WAITING
            installed && !state.bridge.appOutdated && state.bridge.installProgress == null -> StepState.DONE
            else -> StepState.ACTIVE
        },
        expanded = connected && (!installed || state.bridge.appOutdated || state.bridge.installProgress != null || state.installError != null),
        summary = if (installed) stringResource(if (state.bridge.appOutdated) R.string.xm_outdated else R.string.xm_installed) else null,
    ) {
        if (!state.bundled) {
            Note(stringResource(R.string.xm_not_bundled))
            return@StepCard
        }
        val progress = state.bridge.installProgress
        if (progress != null) {
            Text(stringResource(R.string.xm_installing, (progress * 100).toInt()), style = MaterialTheme.typography.bodyMedium, color = Ember.label)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Ember.accent, trackColor = Ember.surfaceHigh)
        } else {
            Text(stringResource(if (installed && state.bridge.appOutdated) R.string.xm_update_body else R.string.xm_install_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.installError?.let {
                Spacer(Modifier.height(6.dp))
                ErrorText(stringResource(R.string.xm_install_failed), it)
            }
            Spacer(Modifier.height(10.dp))
            Button(onClick = actions::install) {
                Text(stringResource(when {
                    installed && state.bridge.appOutdated -> R.string.xm_update
                    installed -> R.string.xm_reinstall
                    else -> R.string.xm_install
                }))
            }
        }
    }

    // 4: link
    StepCard(
        number = 4,
        title = stringResource(R.string.xm_step_link),
        step = when {
            state.linked -> StepState.DONE
            installed -> StepState.ACTIVE
            else -> StepState.WAITING
        },
        expanded = installed && !state.linked,
        summary = if (state.linked) stringResource(R.string.xm_linked) else null,
    ) {
        if (!state.signedIn) {
            Note(stringResource(R.string.xm_sign_in_first))
            return@StepCard
        }
        Text(stringResource(R.string.xm_link_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Button(onClick = actions::link) { Text(stringResource(R.string.xm_link)) }
    }

    if (saved != null) {
        // How questions reach the phone, and why the app stays in the notifications.
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ember.surface).padding(16.dp)) {
            Text(stringResource(R.string.xm_mic_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.xm_mic_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.xm_background_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.xm_background_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.linked) TextButton(onClick = actions::unlink) { Text(stringResource(R.string.xm_unlink)) }
            TextButton(onClick = actions::forget) { Text(stringResource(R.string.xm_forget), color = MaterialTheme.colorScheme.error) }
        }
        if (state.log.isNotEmpty()) {
            Fold(stringResource(R.string.xm_details), openByDefault = false) {
                Text(
                    state.log.takeLast(40).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = Ember.label,
                )
            }
        }
    }
}

internal fun failureText(code: String?): Int = when (code) {
    "wrong_key" -> R.string.xm_err_wrong_key
    "bluetooth_off" -> R.string.xm_err_bluetooth_off
    "permission" -> R.string.xm_err_permission
    "no_answer", "timeout" -> R.string.xm_err_no_answer
    "old_protocol" -> R.string.xm_err_old_protocol
    "closed" -> R.string.xm_err_closed
    else -> R.string.xm_err_io
}

/**
 * The Xiaomi or Redmi watch on the Link a device page: once set up, whether it works, one line per part (the Bluetooth
 * connection, FullSkat Lite on the watch, the app answering this phone, the account), with the fix next to what is
 * missing; before that, the button that opens the setup.
 */
@Composable
fun ColumnScope.XiaomiSection(state: XiaomiSetupState, actions: XiaomiActions, setupOpen: Boolean, onToggleSetup: () -> Unit) {
    Text(stringResource(R.string.link_xiaomi), style = MaterialTheme.typography.labelLarge, color = Ember.label, modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(6.dp))
    val saved = state.saved
    if (saved == null) {
        OutlinedButton(onClick = onToggleSetup, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (setupOpen) R.string.link_xiaomi_hide else R.string.link_xiaomi_setup))
        }
        return
    }
    val b = state.bridge
    val connected = b.phase == Phase.CONNECTED
    val working = b.working && state.linked
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(saved.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Text(
            stringResource(if (working) R.string.xm_status_working else R.string.xm_status_not_ready),
            style = MaterialTheme.typography.labelLarge,
            color = if (working) Ember.onAccent else Ember.label,
            modifier = Modifier
                .background(if (working) Ember.accent else Ember.surfaceHigh, RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
    // Bluetooth
    StatusLine(
        mark = when (b.phase) {
            Phase.CONNECTED -> Mark.OK
            Phase.FAILED, Phase.WAITING -> Mark.PROBLEM
            else -> Mark.BUSY
        },
        label = stringResource(R.string.xm_row_connection),
        value = when (b.phase) {
            Phase.CONNECTED -> stringResource(R.string.xm_row_connected) + (b.battery?.let { ", " + stringResource(R.string.xm_row_battery, it) } ?: "")
            Phase.AUTHENTICATING -> stringResource(R.string.xm_authenticating)
            Phase.CONNECTING, Phase.OFF -> stringResource(R.string.xm_connecting)
            Phase.FAILED, Phase.WAITING -> stringResource(failureText(b.code))
        },
        action = if (b.phase == Phase.FAILED || b.phase == Phase.WAITING) stringResource(R.string.xm_retry) to actions::retry else null,
    )
    // FullSkat Lite on the watch
    val installed = b.appInstalled == true
    val progress = b.installProgress
    StatusLine(
        mark = when {
            progress != null -> Mark.BUSY
            installed && !b.appOutdated -> Mark.OK
            !connected && b.appInstalled == null -> Mark.WAIT
            else -> Mark.PROBLEM
        },
        label = stringResource(R.string.xm_row_app),
        value = when {
            progress != null -> stringResource(R.string.xm_installing, (progress * 100).toInt())
            installed && b.appOutdated -> stringResource(R.string.xm_outdated)
            installed -> stringResource(R.string.xm_installed)
            b.appInstalled == false -> stringResource(R.string.xm_row_not_installed)
            else -> stringResource(R.string.xm_row_unknown)
        },
        action = if (connected && progress == null && state.bundled && (!installed || b.appOutdated) && b.appInstalled != null)
            stringResource(if (installed) R.string.xm_update else R.string.xm_install) to actions::install else null,
    )
    // The app on the watch speaks to this phone
    val heard = b.appHeardAt
    StatusLine(
        mark = if (heard != null) Mark.OK else Mark.WAIT,
        label = stringResource(R.string.xm_row_talk),
        value = if (heard != null) stringResource(R.string.xm_row_heard, DateFormat.getTimeFormat(LocalContext.current).format(Date(heard)))
        else stringResource(
            when {
                !connected -> R.string.xm_row_unknown
                installed -> R.string.xm_row_open_app
                else -> R.string.xm_row_after_install
            },
        ),
    )
    // The account
    StatusLine(
        mark = if (state.linked) Mark.OK else Mark.WAIT,
        label = stringResource(R.string.xm_row_account),
        value = stringResource(
            when {
                state.linked -> R.string.xm_linked
                !state.signedIn -> R.string.xm_row_sign_in
                else -> R.string.xm_row_not_linked
            },
        ),
        action = if (!state.linked && state.signedIn && installed) stringResource(R.string.xm_link) to actions::link else null,
    )
    Spacer(Modifier.height(4.dp))
    TextButton(onClick = onToggleSetup, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (setupOpen) R.string.link_xiaomi_hide else R.string.link_xiaomi_details))
    }
}

private enum class Mark { OK, BUSY, WAIT, PROBLEM }

@Composable
private fun StatusLine(mark: Mark, label: String, value: String, action: Pair<String, () -> Unit>? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            when (mark) {
                Mark.OK -> Icon(Icons.Default.Check, contentDescription = null, tint = Ember.accent, modifier = Modifier.size(20.dp))
                Mark.BUSY -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Ember.accent)
                Mark.WAIT -> Box(Modifier.size(8.dp).background(Ember.label, CircleShape))
                Mark.PROBLEM -> Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(value, style = MaterialTheme.typography.bodySmall, color = if (mark == Mark.PROBLEM) MaterialTheme.colorScheme.error else Ember.label)
        }
        if (action != null) TextButton(onClick = action.second) { Text(action.first) }
    }
}
