package com.fullskat.phone.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R
import com.fullskat.phone.xiaomi.MiFitnessLog
import com.fullskat.phone.xiaomi.MiPairingOverlay
import androidx.lifecycle.compose.LifecycleResumeEffect

/** "Read the key from Mi Fitness": the key from Mi Fitness's own log, through this phone's wireless debugging. */
@Composable
internal fun ColumnScope.MiLogSection(state: XiaomiSetupState, actions: XiaomiActions) {
    if (state.keyFromLog) {
        Spacer(Modifier.height(4.dp))
        Done(stringResource(R.string.xm_log_found))
    }
    if (!state.miLogOpen) {
        Spacer(Modifier.height(6.dp))
        // The main way to a key; once one is in the field, Connect is the next step and this steps back.
        if (state.keyValid) {
            OutlinedButton(onClick = { actions.openMiLog(true) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.xm_log_open)) }
        } else {
            Button(onClick = { actions.openMiLog(true) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.xm_log_open)) }
        }
        return
    }
    val log = state.miLog
    val context = LocalContext.current
    Spacer(Modifier.height(6.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ember.surfaceLow).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.xm_log_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            TextButton(onClick = { actions.openMiLog(false) }) { Text(stringResource(R.string.close)) }
        }
        Text(stringResource(R.string.xm_log_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        Bullet(stringResource(R.string.xm_log_step1))
        Bullet(stringResource(R.string.xm_log_step2))
        Bullet(stringResource(R.string.xm_log_step3))
        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = { openWirelessDebugging(context) }) { Text(stringResource(R.string.xm_log_dev_options)) }
        FloatingBoxRow(actions)
        Spacer(Modifier.height(8.dp))

        val busy = log.phase in listOf(MiFitnessLog.Phase.LOOKING, MiFitnessLog.Phase.PAIRING, MiFitnessLog.Phase.READING)
        val status = when (log.phase) {
            MiFitnessLog.Phase.LOOKING -> stringResource(R.string.xm_log_looking)
            MiFitnessLog.Phase.NEEDS_PAIRING -> stringResource(if (log.pairingOpen) R.string.xm_log_pair_open else R.string.xm_log_pair)
            MiFitnessLog.Phase.PAIRING -> stringResource(R.string.xm_log_pairing)
            MiFitnessLog.Phase.READING -> stringResource(R.string.xm_log_reading)
            else -> null
        }
        if (status != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ember.accent)
                Text(status, style = MaterialTheme.typography.bodyMedium, color = Ember.label, modifier = Modifier.weight(1f))
            }
        }
        if (log.phase == MiFitnessLog.Phase.NEEDS_PAIRING || log.phase == MiFitnessLog.Phase.PAIRING) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = state.pairCode,
                    onValueChange = actions::setPairCode,
                    label = { Text(stringResource(R.string.xm_log_code)) },
                    singleLine = true,
                    enabled = log.phase == MiFitnessLog.Phase.NEEDS_PAIRING,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { actions.pairWithCode() }),
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = actions::pairWithCode, enabled = state.pairCode.length == 6 && log.phase == MiFitnessLog.Phase.NEEDS_PAIRING) {
                    Text(stringResource(R.string.xm_log_pair_button))
                }
            }
            Text(
                stringResource(if (log.pairingOpen) R.string.xm_log_code_ready else R.string.xm_log_code_hint),
                style = MaterialTheme.typography.bodySmall,
                color = if (log.pairingOpen) Ember.accent else Ember.label,
            )
        }
        if (log.phase == MiFitnessLog.Phase.NEEDS_PAIRING && log.error == "pairing") {
            Spacer(Modifier.height(4.dp))
            ErrorText(stringResource(R.string.xm_log_err_pairing), log.detail)
        }
        if (log.phase == MiFitnessLog.Phase.FAILED) {
            ErrorText(
                when (log.error) {
                    "no_logs" -> stringResource(R.string.xm_log_err_no_logs)
                    "denied" -> stringResource(R.string.xm_log_err_denied)
                    "no_key" -> stringResource(R.string.xm_log_err_no_key)
                    else -> stringResource(R.string.xm_log_err_adb)
                },
                log.detail.takeIf { log.error == "adb" },
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = actions::readMiLog) { Text(stringResource(R.string.xm_log_try_again)) }
        }
        if (log.phase == MiFitnessLog.Phase.DONE && !state.keyFromLog) {
            Text(stringResource(R.string.xm_log_pick), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            log.keys.forEach { k ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(Ember.surfaceHigh)
                        .clickable { actions.useLogKey(k) }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(k.key, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace)
                        k.mac?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Ember.label, fontFamily = FontFamily.Monospace) }
                    }
                    Text(stringResource(R.string.xm_account_use), color = Ember.accent, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/**
 * The floating code box over Settings (for phones whose notification shows no text field): on once "Display over
 * other apps" is allowed. Checked again each time FullSkat comes back to the front.
 */
@Composable
private fun FloatingBoxRow(actions: XiaomiActions) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(MiPairingOverlay.allowed(context)) }
    LifecycleResumeEffect(Unit) {
        val now = MiPairingOverlay.allowed(context)
        if (now != allowed) {
            allowed = now
            actions.overlayPermissionChanged()
        }
        onPauseOrDispose { }
    }
    Spacer(Modifier.height(6.dp))
    if (allowed) {
        Text(stringResource(R.string.xm_log_float_on), style = MaterialTheme.typography.bodySmall, color = Ember.label)
    } else {
        Text(stringResource(R.string.xm_log_float_body), style = MaterialTheme.typography.bodySmall, color = Ember.label)
        TextButton(onClick = {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }) { Text(stringResource(R.string.xm_log_float_allow)) }
    }
}

/**
 * Developer options with Wireless debugging highlighted, beside FullSkat when the phone is in split screen (its pairing
 * dialog stays open while it is visible, so its code can be typed into FullSkat).
 */
private fun openWirelessDebugging(context: android.content.Context) {
    val highlight = Bundle().apply { putString(":settings:fragment_args_key", "toggle_adb_wireless") }
    val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        .putExtra(":settings:show_fragment_args", highlight)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
    runCatching { context.startActivity(intent) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

@Composable
internal fun Done(text: String) {
    Row(
        Modifier.fillMaxWidth().background(Ember.surfaceHigh, RoundedCornerShape(12.dp)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Ember.accent, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
