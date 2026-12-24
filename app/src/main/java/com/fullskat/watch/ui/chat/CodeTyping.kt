package com.fullskat.watch.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Text
import com.fullskat.core.link.KeyboardError
import com.fullskat.watch.R
import com.fullskat.watch.link.PhoneKeyboard
import com.fullskat.watch.ui.components.ErrorChip
import com.fullskat.watch.ui.theme.Tokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A block of code on its way from this watch, over the phone, to the ESP32 keyboard: what the chat shows of it. */
class CodeTyping(private val scope: CoroutineScope, private val send: suspend (String, String) -> KeyboardError?) {
    constructor(scope: CoroutineScope, keyboard: PhoneKeyboard) : this(scope, keyboard::type)

    sealed interface Note {
        data object Sending : Note
        data object Typing : Note
        data class Failed(val error: KeyboardError) : Note
    }

    var note by mutableStateOf<Note?>(null)
        private set

    fun type(code: String, language: String) {
        if (note == Note.Sending) return
        note = Note.Sending
        scope.launch {
            val shown = send(code, language)?.let { Note.Failed(it) } ?: Note.Typing
            note = shown
            delay(if (shown is Note.Failed) 6_000 else 2_500)
            if (note === shown) note = null
        }
    }

    fun dismiss() {
        if (note != Note.Sending) note = null
    }
}

@Composable
fun CodeTypingNote(note: CodeTyping.Note, modifier: Modifier = Modifier) {
    if (note is CodeTyping.Note.Failed) {
        ErrorChip(stringResource(note.error.text), modifier, maxLines = 5)
        return
    }
    Box(
        modifier.padding(horizontal = 28.dp).fillMaxWidth().background(Tokens.surfaceHigh, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(if (note == CodeTyping.Note.Sending) R.string.code_sending else R.string.code_typing),
            color = Tokens.accent,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
        )
    }
}
