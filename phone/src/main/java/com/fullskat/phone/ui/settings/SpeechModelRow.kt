package com.fullskat.phone.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R
import com.fullskat.phone.speech.ModelState
import com.fullskat.phone.ui.ConfirmDialog

/** Settings → Speech recognition: GigaAM-v4, the phone's only recogniser, with its download, progress and delete. */
@Composable
internal fun SpeechModelRow(vm: SettingsViewModel) {
    val state by vm.speechModel.collectAsStateWithLifecycle()
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    var confirmDelete by remember { mutableStateOf(false) }

    val description = when (val s = state) {
        is ModelState.Absent -> s.bytes?.let { stringResource(R.string.speech_model_absent_size, size(it)) } ?: stringResource(R.string.speech_model_absent)
        is ModelState.Downloading -> stringResource(R.string.speech_model_downloading, size(s.done), if (s.total > 0) size(s.total) else "…")
        is ModelState.Ready -> stringResource(R.string.speech_model_ready, size(s.bytes))
        is ModelState.Failed -> when (s.reason) {
            ModelState.Reason.NETWORK -> stringResource(R.string.speech_model_failed_network)
            ModelState.Reason.NOT_PUBLISHED -> stringResource(R.string.speech_model_failed_missing)
            ModelState.Reason.NO_SPACE -> stringResource(R.string.speech_model_failed_space, s.bytes?.let(::size) ?: "250 MB")
            ModelState.Reason.CORRUPT -> stringResource(R.string.speech_model_failed_corrupt)
        }
    }
    ListItem(
        leadingContent = { RowIcon(painterResource(R.drawable.ic_mic)) },
        headlineContent = { Text(stringResource(R.string.speech_model)) },
        supportingContent = {
            Column {
                Text(description, color = if (state is ModelState.Failed) Ember.error else Ember.label)
                val s = state
                if (s is ModelState.Downloading) {
                    Spacer(Modifier.height(6.dp))
                    if (s.total > 0) LinearProgressIndicator(progress = { s.fraction }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        trailingContent = {
            when (state) {
                is ModelState.Absent -> TextButton(onClick = vm::downloadSpeechModel) { Text(stringResource(R.string.speech_download)) }
                is ModelState.Downloading -> TextButton(onClick = vm::cancelSpeechModel) { Text(stringResource(R.string.speech_cancel)) }
                is ModelState.Ready -> TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.speech_delete), color = Ember.error) }
                is ModelState.Failed -> TextButton(onClick = vm::downloadSpeechModel) { Text(stringResource(R.string.speech_retry)) }
            }
        },
        colors = listColors(),
    )
    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.speech_delete_q),
            text = stringResource(R.string.speech_delete_desc),
            confirm = stringResource(R.string.speech_delete),
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                vm.deleteSpeechModel()
            },
        )
    }
}
