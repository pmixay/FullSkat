package com.fullskat.phone.keyboard

import java.io.ByteArrayOutputStream
import java.text.Normalizer
import kotlin.random.Random

/** What the board plays: [bytes] holds one stroke per two bytes (firmware/esp32-keyboard/job.h). */
class Strokes(
    val bytes: ByteArray,
    /** Characters no key could be found for (emoji and the like); they are left out. */
    val skipped: Int,
    /** About how long typing takes, for [TypingPattern.holdMs] and the pauses in [bytes]. */
    val durationMs: Long,
) {
    val count: Int get() = bytes.size / 2
}

/**
 * Turns text into key strokes for a computer on the US English layout (and, with [TypingPattern.layoutKeys], its
 * Russian one). All timing is in the strokes too, so the board only plays them.
 */
class KeyStrokes(private val pattern: TypingPattern, private val random: Random = Random.Default) {
    private val out = ByteArrayOutputStream()
    private var waits = 0L
    private var keys = 0L
    private var skipped = 0
    private var inGroup = 0
    private var russian = false
    private var editor = false

    /** [capsLock]: the computer has Caps Lock on, which would swap the case of every letter. */
    fun build(text: String, language: String = "", capsLock: Boolean = false): Strokes {
        val source = text.replace("\r\n", "\n").replace('\r', '\n').trimEnd()
        editor = pattern.editor && language.trim().lowercase() !in SHELLS
        pause(pattern.startDelayMs)
        // With Caps Lock as the layout switch its light means the layout, not capitals.
        val undoCaps = capsLock && pattern.layoutKeys != LayoutKeys.CAPS_LOCK
        if (undoCaps) capsLock()
        var i = 0
        while (i < source.length) {
            val c = source.codePointAt(i)
            i += Character.charCount(c)
            if (c == '\n'.code) newLine() else type(c)
        }
        if (pattern.enterAtEnd) {
            if (editor) key(0, ESC)
            key(0, ENTER)
        }
        layout(false)
        if (undoCaps) capsLock()
        // Two reports down and one up, a millisecond each, besides the hold.
        return Strokes(out.toByteArray(), skipped, waits + keys * (pattern.holdMs + 2L))
    }

    /**
     * The strokes that open the Run box (Win+R) and run [command], for the PC screenshot helper. Plain ASCII on the US
     * layout; [capsLock] on the computer is undone first so the token keeps its case.
     */
    fun launch(command: String, capsLock: Boolean = false): Strokes {
        editor = false
        russian = false
        pause(pattern.startDelayMs.coerceAtLeast(300))
        // With Caps Lock as the layout switch its light means the layout, not capitals.
        val undoCaps = capsLock && pattern.layoutKeys != LayoutKeys.CAPS_LOCK
        if (undoCaps) capsLock()
        key(GUI, US.getValue('r') and 0xFF) // Win+R
        pause(RUN_OPEN_MS)                   // the Run box opens with its last command selected, so typing replaces it
        command.forEach {
            put(it)
            typed()
        }
        key(0, ENTER)
        pause(RUN_LAUNCH_MS)
        if (undoCaps) capsLock()
        return Strokes(out.toByteArray(), skipped, waits + keys * (pattern.holdMs + 2L))
    }

    private fun newLine() {
        if (editor) {
            key(0, ESC) // an open suggestion list would take the Enter
            key(SHIFT, END) // the bracket or quote the editor closed by itself: the Enter replaces it
            key(0, ENTER)
            // The new line's own indent goes: a space first, so there is something to select even without one.
            key(0, SPACE)
            key(SHIFT, HOME)
            key(0, BACKSPACE)
        } else {
            key(0, ENTER)
        }
        typed()
        pause(vary(pattern.linePauseMs))
    }

    private fun type(c: Int) {
        val ch = if (c < 0x10000) c.toChar() else null
        if (ch != null && put(ch)) return typed()
        val same = ch?.let { LOOKALIKE[it] }
            ?: ch?.let { TRANSLIT[it.lowercaseChar()] }?.let { t -> if (ch.isUpperCase()) t.replaceFirstChar { it.uppercase() } else t }
            // "é" as "e": the letter without its accent.
            ?: Normalizer.normalize(String(Character.toChars(c)), Normalizer.Form.NFKD).filter { it in US }.ifEmpty { null }
        if (same == null) {
            if (Character.getType(c) != Character.FORMAT.toInt() && Character.getType(c) != Character.NON_SPACING_MARK.toInt()) skipped++
            return
        }
        same.forEach {
            put(it)
            typed()
        }
    }

    /** Presses the key of [c], on the layout that is on if it has it; false when there is none. */
    private fun put(c: Char): Boolean {
        val withRussian = pattern.layoutKeys != LayoutKeys.NONE
        val key = when {
            russian && c in RU -> RU.getValue(c)
            c in US -> { layout(false); US.getValue(c) }
            withRussian && c in RU -> { layout(true); RU.getValue(c) }
            else -> return false
        }
        key(key shr 8, key and 0xFF)
        return true
    }

    private fun layout(toRussian: Boolean) {
        if (russian == toRussian) return
        russian = toRussian
        when (pattern.layoutKeys) {
            LayoutKeys.NONE -> return
            LayoutKeys.ALT_SHIFT -> key(ALT or SHIFT, OP_MODS)
            LayoutKeys.CTRL_SHIFT -> key(CTRL or SHIFT, OP_MODS)
            LayoutKeys.WIN_SPACE -> key(GUI, SPACE)
            LayoutKeys.CTRL_SPACE -> key(CTRL, SPACE)
            LayoutKeys.CAPS_LOCK -> key(0, CAPS)
        }
        pause(LAYOUT_SETTLE_MS)
    }

    private fun capsLock() {
        key(0, CAPS)
        pause(CAPS_SETTLE_MS)
    }

    /** One character is typed: the pause comes after every [TypingPattern.atOnce] of them. */
    private fun typed() {
        if (++inGroup < pattern.atOnce) return
        inGroup = 0
        pause(vary(pattern.delayMs))
    }

    private fun vary(ms: Int): Int {
        if (ms == 0 || pattern.variation == 0) return ms
        val swing = pattern.variation / 100.0
        return (ms * (1 + swing * (random.nextDouble() * 2 - 1))).toInt()
    }

    private fun pause(ms: Int) {
        waits += ms
        var left = ms
        while (left > 255) {
            val tens = (left / 10).coerceAtMost(255)
            stroke(tens, OP_WAIT_10MS)
            left -= tens * 10
        }
        if (left > 0) stroke(left, OP_WAIT_MS)
    }

    private fun key(mods: Int, key: Int) {
        keys++
        stroke(mods, key)
    }

    private fun stroke(mods: Int, key: Int) {
        out.write(mods)
        out.write(key)
    }

    companion object {
        const val OP_WAIT_MS = 0
        const val OP_WAIT_10MS = 1
        const val OP_MODS = 2

        const val CTRL = 1
        const val SHIFT = 2
        const val ALT = 4
        const val GUI = 8

        const val ENTER = 0x28
        const val ESC = 0x29
        const val BACKSPACE = 0x2A
        const val TAB = 0x2B
        const val SPACE = 0x2C
        const val CAPS = 0x39
        const val HOME = 0x4A
        const val END = 0x4D

        private const val LAYOUT_SETTLE_MS = 120
        private const val CAPS_SETTLE_MS = 60
        private const val RUN_OPEN_MS = 700
        private const val RUN_LAUNCH_MS = 500

        /** Blocks for a terminal: there is no editor to tidy up after, and Esc or Home would do harm. */
        private val SHELLS = setOf(
            "bash", "sh", "shell", "zsh", "fish", "console", "terminal", "shellsession", "shell-session", "powershell", "ps1", "pwsh", "cmd", "bat", "batch", "dos",
        )

        /** The keys of the main block row by row: usage, plain and shifted characters of the US and Russian (PC) layouts. */
        private val US: Map<Char, Int>
        private val RU: Map<Char, Int>

        init {
            val digits = listOf(0x1E, 0x1F, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27)
            val rows = listOf(
                listOf(0x35) + digits + listOf(0x2D, 0x2E),
                "qwertyuiop".map { 4 + (it - 'a') } + listOf(0x2F, 0x30, 0x31),
                "asdfghjkl".map { 4 + (it - 'a') } + listOf(0x33, 0x34),
                "zxcvbnm".map { 4 + (it - 'a') } + listOf(0x36, 0x37, 0x38),
            )
            fun table(plain: List<String>, shifted: List<String>): Map<Char, Int> = buildMap {
                put(' ', SPACE)
                put('\t', TAB)
                rows.forEachIndexed { r, keys ->
                    check(plain[r].length == keys.size && shifted[r].length == keys.size)
                    keys.forEachIndexed { i, k ->
                        put(plain[r][i], k)
                        put(shifted[r][i], SHIFT shl 8 or k)
                    }
                }
            }
            US = table(
                listOf("`1234567890-=", "qwertyuiop[]\\", "asdfghjkl;'", "zxcvbnm,./"),
                listOf("~!@#$%^&*()_+", "QWERTYUIOP{}|", "ASDFGHJKL:\"", "ZXCVBNM<>?"),
            )
            RU = table(
                listOf("ё1234567890-=", "йцукенгшщзхъ\\", "фывапролджэ", "ячсмитьбю."),
                listOf("Ё!\"№;%:?*()_+", "ЙЦУКЕНГШЩЗХЪ/", "ФЫВАПРОЛДЖЭ", "ЯЧСМИТЬБЮ,"),
            )
        }

        /** Characters no keyboard has, as the ones people type for them. */
        private val LOOKALIKE: Map<Char, String> = buildMap {
            fun all(chars: String, s: String) = chars.forEach { put(it, s) }
            all("“”„‟«»″", "\"")
            all("‘’‚‛′", "'")
            all("‐‑‒–—―−─━", "-")
            all("│┃", "|")
            all("┌┐└┘├┤┬┴┼", "+")
            all("•·∙", "*")
            all("\u00A0\u2002\u2003\u2007\u2009\u200A\u202F", " ")
            put('…', "...")
            put('→', "->")
            put('←', "<-")
            put('⇒', "=>")
            put('≤', "<=")
            put('≥', ">=")
            put('≠', "!=")
            put('×', "x")
            put('÷', "/")
            put('№', "No.")
        }

        private val TRANSLIT: Map<Char, String> = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo", 'ж' to "zh", 'з' to "z", 'и' to "i",
            'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
            'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "",
            'э' to "e", 'ю' to "yu", 'я' to "ya", 'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g",
        )
    }
}
