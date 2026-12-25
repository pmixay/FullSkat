package com.fullskat.phone.ui.keyboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.keyboard.BoardException
import com.fullskat.core.link.KeyboardError
import com.fullskat.phone.keyboard.KeyboardStore
import com.fullskat.phone.keyboard.TypingPattern
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Finding a board, before one is set up. */
sealed interface BoardSearch {
    data object Off : BoardSearch
    data class Looking(val found: List<KeyboardStore.Board> = emptyList()) : BoardSearch
    data class Pairing(val board: KeyboardStore.Board) : BoardSearch
    data class Failed(val error: KeyboardError) : BoardSearch
}

/** Settings → Keyboard (ESP32): the board and how it types. */
class KeyboardViewModel(app: PhoneContainer) : ViewModel() {
    val keyboard = app.keyboard
    private val store = app.keyboardStore
    val board: StateFlow<KeyboardStore.Board?> = keyboard.board
    val pattern: StateFlow<TypingPattern> = keyboard.pattern
    val pcScreen: StateFlow<Boolean> = store.pcScreen

    fun setPcScreen(on: Boolean) = store.setPcScreen(on)

    private val _search = MutableStateFlow<BoardSearch>(BoardSearch.Off)
    val search: StateFlow<BoardSearch> = _search.asStateFlow()
    private var job: Job? = null

    fun setPattern(p: TypingPattern) = keyboard.setPattern(p)

    fun look() {
        job?.cancel()
        _search.value = BoardSearch.Looking()
        job = viewModelScope.launch {
            try {
                withTimeoutOrNull(SCAN_MS) {
                    keyboard.scan().collect { b ->
                        val found = (_search.value as? BoardSearch.Looking)?.found ?: return@collect
                        if (found.none { it.address == b.address }) _search.value = BoardSearch.Looking(found + b)
                    }
                }
                // Boards that were found stay on the list to be tapped.
                if ((_search.value as? BoardSearch.Looking)?.found.isNullOrEmpty()) _search.value = BoardSearch.Failed(KeyboardError.NOT_FOUND)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BoardException) {
                _search.value = BoardSearch.Failed(e.error)
            }
        }
    }

    fun denied() {
        _search.value = BoardSearch.Failed(KeyboardError.NO_PERMISSION)
    }

    fun pair(b: KeyboardStore.Board) {
        job?.cancel()
        _search.value = BoardSearch.Pairing(b)
        job = viewModelScope.launch {
            val e = keyboard.pair(b)
            _search.value = if (e == null) BoardSearch.Off else BoardSearch.Failed(e)
        }
    }

    fun forget() = keyboard.forget()

    fun test(text: String) = keyboard.start(text)

    private companion object {
        const val SCAN_MS = 20_000L
    }
}
