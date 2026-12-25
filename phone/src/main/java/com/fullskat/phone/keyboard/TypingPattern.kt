package com.fullskat.phone.keyboard

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The keys that switch the computer between its English and Russian layouts. */
enum class LayoutKeys {
    /** The computer stays on the English layout: Russian letters are typed in Latin ones. */
    NONE,
    ALT_SHIFT,
    CTRL_SHIFT,
    WIN_SPACE,
    CTRL_SPACE,
    CAPS_LOCK,
}

/** How the board types: its rhythm and what it does for the program it types into. */
data class TypingPattern(
    /** Pause between taps. */
    val delayMs: Int = 15,
    /** Characters typed in one go before each pause. */
    val atOnce: Int = 1,
    /** How much the pauses vary, in percent. */
    val variation: Int = 0,
    /** How long each key stays down. */
    val holdMs: Int = 5,
    /** An extra pause after every line. */
    val linePauseMs: Int = 0,
    /** Time to put the cursor in the right window, before the first key. */
    val startDelayMs: Int = 0,
    /** Undo what a code editor adds by itself: indents, closing brackets, suggestions. Not used for shell commands. */
    val editor: Boolean = true,
    /** Enter after the last line. */
    val enterAtEnd: Boolean = false,
    val layoutKeys: LayoutKeys = LayoutKeys.NONE,
) {
    fun coerced() = copy(
        delayMs = delayMs.coerceIn(DELAY),
        atOnce = atOnce.coerceIn(AT_ONCE),
        variation = variation.coerceIn(VARIATION),
        holdMs = holdMs.coerceIn(HOLD),
        linePauseMs = linePauseMs.coerceIn(LINE_PAUSE),
        startDelayMs = startDelayMs.coerceIn(START_DELAY),
    )

    /** This pattern with the rhythm of [other]; what is typed and where stays. */
    fun withRhythm(other: TypingPattern) = copy(
        delayMs = other.delayMs, atOnce = other.atOnce, variation = other.variation, holdMs = other.holdMs, linePauseMs = other.linePauseMs,
    )

    companion object {
        val DELAY = 0..500
        val AT_ONCE = 1..50
        val VARIATION = 0..100
        val HOLD = 1..100
        val LINE_PAUSE = 0..3000
        val START_DELAY = 0..10_000

        val FAST = TypingPattern(delayMs = 0, holdMs = 2)
        val NORMAL = TypingPattern()
        val HUMAN = TypingPattern(delayMs = 90, variation = 70, holdMs = 35, linePauseMs = 350)
    }
}

/** The board this phone types through (one at a time) and its pattern. Kept on this phone only. */
class KeyboardStore(context: Context) {
    data class Board(val address: String, val name: String)

    private val prefs = context.getSharedPreferences("keyboard", Context.MODE_PRIVATE)
    private val _pcScreen = MutableStateFlow(prefs.getBoolean(PC_SCREEN, false))
    private val _board = MutableStateFlow(prefs.getString(ADDRESS, null)?.let { Board(it, prefs.getString(NAME, null) ?: it) })
    private val _pattern = MutableStateFlow(load())

    val board: StateFlow<Board?> = _board.asStateFlow()
    val pattern: StateFlow<TypingPattern> = _pattern.asStateFlow()

    /** Whether code blocks can be typed as screenshots from the computer (the PC helper, tools/pc-screenshot). */
    val pcScreen: StateFlow<Boolean> = _pcScreen.asStateFlow()

    fun setPcScreen(on: Boolean) {
        prefs.edit().putBoolean(PC_SCREEN, on).apply()
        _pcScreen.value = on
    }

    /** The one-time token the PC helper is launched with and answers to; made once and kept on this phone. */
    fun screenToken(): String = prefs.getString(TOKEN, null) ?: buildString {
        val chars = "0123456789abcdef"
        repeat(32) { append(chars[kotlin.random.Random.nextInt(16)]) }
    }.also { prefs.edit().putString(TOKEN, it).apply() }

    fun setBoard(board: Board?) {
        prefs.edit().apply {
            if (board == null) remove(ADDRESS).remove(NAME) else putString(ADDRESS, board.address).putString(NAME, board.name)
        }.apply()
        _board.value = board
    }

    fun setPattern(pattern: TypingPattern) {
        val p = pattern.coerced()
        prefs.edit()
            .putInt("delay", p.delayMs).putInt("at_once", p.atOnce).putInt("variation", p.variation).putInt("hold", p.holdMs)
            .putInt("line_pause", p.linePauseMs).putInt("start_delay", p.startDelayMs)
            .putBoolean("editor", p.editor).putBoolean("enter", p.enterAtEnd).putString("layout", p.layoutKeys.name)
            .apply()
        _pattern.value = p
    }

    private fun load(): TypingPattern {
        val d = TypingPattern()
        return TypingPattern(
            delayMs = prefs.getInt("delay", d.delayMs),
            atOnce = prefs.getInt("at_once", d.atOnce),
            variation = prefs.getInt("variation", d.variation),
            holdMs = prefs.getInt("hold", d.holdMs),
            linePauseMs = prefs.getInt("line_pause", d.linePauseMs),
            startDelayMs = prefs.getInt("start_delay", d.startDelayMs),
            editor = prefs.getBoolean("editor", d.editor),
            enterAtEnd = prefs.getBoolean("enter", d.enterAtEnd),
            layoutKeys = LayoutKeys.entries.firstOrNull { it.name == prefs.getString("layout", null) } ?: d.layoutKeys,
        ).coerced()
    }

    private companion object {
        const val ADDRESS = "address"
        const val NAME = "name"
        const val PC_SCREEN = "pc_screen"
        const val TOKEN = "screen_token"
    }
}
