package com.fullskat.phone.ui.keyboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R
import com.fullskat.phone.keyboard.CodeKeyboard
import kotlinx.coroutines.delay

/** What the board is doing with the last block of code: a line with Stop while it types, then how it ended. */
@Composable
fun TypingBar(keyboard: CodeKeyboard, modifier: Modifier = Modifier) {
    val state by keyboard.state.collectAsStateWithLifecycle()
    LaunchedEffect(state) {
        val s = state
        if (s is CodeKeyboard.State.Done) {
            delay(if (s.skipped > 0) 8_000 else 2_500)
            keyboard.dismiss()
        }
    }
    TypingBarContent(state, onStop = keyboard::stop, onDismiss = keyboard::dismiss, modifier = modifier)
}

@Composable
fun TypingBarContent(state: CodeKeyboard.State, onStop: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    if (state is CodeKeyboard.State.Idle) return
    val failed = state is CodeKeyboard.State.Failed
    val container = if (failed) MaterialTheme.colorScheme.errorContainer else Ember.surfaceHigh
    val onCard = if (failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
    Row(
        modifier.fillMaxWidth().background(container, RoundedCornerShape(16.dp)).padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(com.fullskat.core.R.drawable.ic_keyboard),
            contentDescription = null,
            tint = if (failed) onCard else Ember.accent,
            modifier = Modifier.size(22.dp),
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            val text = when (state) {
                is CodeKeyboard.State.Typing -> stringResource(R.string.kb_typing, if (state.total > 0) state.done * 100 / state.total else 0)
                is CodeKeyboard.State.Done ->
                    if (state.skipped == 0) stringResource(R.string.kb_done)
                    else pluralStringResource(R.plurals.kb_done_skipped, state.skipped, state.skipped)
                is CodeKeyboard.State.Failed -> stringResource(state.error.text)
                else -> stringResource(R.string.kb_connecting)
            }
            Text(text, color = onCard, style = MaterialTheme.typography.bodyMedium)
            if (state is CodeKeyboard.State.Typing) {
                LinearProgressIndicator(
                    progress = { if (state.total > 0) state.done / state.total.toFloat() else 0f },
                    color = Ember.accent,
                    trackColor = Ember.surface,
                    drawStopIndicator = {},
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
            }
        }
        if (state is CodeKeyboard.State.Typing || state is CodeKeyboard.State.Connecting) {
            TextButton(onClick = onStop) { Text(stringResource(R.string.kb_stop)) }
        } else {
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = stringResource(R.string.dismiss), tint = onCard) }
        }
    }
}
