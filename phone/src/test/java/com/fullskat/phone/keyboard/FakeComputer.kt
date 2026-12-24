package com.fullskat.phone.keyboard

/**
 * A computer with an open text window, fed with the board's strokes. As a [codeEditor] it does what VS Code does on
 * its own: keeps the indent on Enter, closes brackets and quotes (and types over the ones it closed), and offers a
 * suggestion that Enter would accept.
 */
class FakeComputer(private val codeEditor: Boolean = false, private val layoutKeys: LayoutKeys = LayoutKeys.NONE, var capsLock: Boolean = false) {
    private val text = StringBuilder()
    private var cursor = 0
    private var anchor = 0
    private var russian = false
    private var suggesting = false
    /** Positions of closing characters the editor added. */
    private val auto = mutableListOf<Int>()
    var waited = 0L
    /** Characters typed between two pauses. */
    val groups = mutableListOf(0)

    override fun toString() = text.toString()
    val onEnglish get() = !russian

    fun play(strokes: ByteArray): FakeComputer {
        for (i in strokes.indices step 2) stroke(strokes[i].toInt() and 0xFF, strokes[i + 1].toInt() and 0xFF)
        return this
    }

    private fun stroke(mods: Int, key: Int) {
        when (key) {
            KeyStrokes.OP_WAIT_MS -> waited(mods)
            KeyStrokes.OP_WAIT_10MS -> waited(mods * 10)
            KeyStrokes.OP_MODS -> if (
                layoutKeys == LayoutKeys.ALT_SHIFT && mods == KeyStrokes.ALT or KeyStrokes.SHIFT || layoutKeys == LayoutKeys.CTRL_SHIFT && mods == KeyStrokes.CTRL or KeyStrokes.SHIFT
            ) russian = !russian
            KeyStrokes.CAPS -> if (layoutKeys == LayoutKeys.CAPS_LOCK) russian = !russian else capsLock = !capsLock
            KeyStrokes.SPACE -> when {
                mods == KeyStrokes.GUI && layoutKeys == LayoutKeys.WIN_SPACE || mods == KeyStrokes.CTRL && layoutKeys == LayoutKeys.CTRL_SPACE -> russian = !russian
                mods == 0 -> insert(" ")
                else -> error("mods $mods with space")
            }
            KeyStrokes.TAB -> insert("\t")
            KeyStrokes.ESC -> suggesting = false
            KeyStrokes.ENTER -> enter()
            KeyStrokes.BACKSPACE -> if (cursor != anchor) replace("") else if (cursor > 0) { anchor = cursor - 1; replace("") }
            KeyStrokes.HOME -> { check(mods == KeyStrokes.SHIFT); cursor = lineStart() }
            KeyStrokes.END -> { check(mods == KeyStrokes.SHIFT); cursor = text.indexOf("\n", cursor).let { if (it < 0) text.length else it } }
            else -> character(mods, key)
        }
    }

    private fun waited(ms: Int) {
        waited += ms
        if (groups.last() > 0) groups += 0
    }

    private fun lineStart() = text.lastIndexOf("\n", cursor - 1) + 1

    private fun character(mods: Int, key: Int) {
        val row = LAYOUTS.getValue(russian)
        val index = KEYS.indexOf(key)
        check(index >= 0) { "key $key" }
        var c = row[if (mods and KeyStrokes.SHIFT != 0) 1 else 0][index]
        if (capsLock && c.isLetter()) c = if (c.isUpperCase()) c.lowercaseChar() else c.uppercaseChar()
        groups[groups.lastIndex]++
        if (codeEditor && cursor == anchor && cursor in auto && text[cursor] == c) {
            auto.remove(cursor) // typing over the bracket the editor closed
            cursor++
            anchor = cursor
            return
        }
        insert(c.toString())
        val close = PAIRS[c]
        if (codeEditor && close != null && (cursor == text.length || text[cursor].isWhitespace() || text[cursor] in ")]}")) {
            text.insert(cursor, close)
            auto.replaceAll { if (it >= cursor) it + 1 else it }
            auto += cursor
        }
        suggesting = codeEditor && c.isLetter()
    }

    private fun enter() {
        if (suggesting) {
            suggesting = false
            insert("SUGGESTION")
            return
        }
        val indent = if (codeEditor) text.substring(lineStart(), minOf(cursor, anchor)).takeWhile { it == ' ' || it == '\t' } else ""
        val opened = codeEditor && minOf(cursor, anchor) > 0 && text[minOf(cursor, anchor) - 1] in "{(["
        insert("\n" + indent + if (opened) "    " else "")
    }

    private fun insert(s: String) = replace(s)

    private fun replace(s: String) {
        val from = minOf(cursor, anchor)
        val to = maxOf(cursor, anchor)
        text.replace(from, to, s)
        auto.removeAll { it in from until to }
        auto.replaceAll { if (it >= to) it + s.length - (to - from) else it }
        cursor = from + s.length
        anchor = cursor
    }

    private companion object {
        val PAIRS = mapOf('(' to ")", '[' to "]", '{' to "}", '"' to "\"", '\'' to "'")

        // Written out key by key, apart from the tables under test: usages 4..29 are a..z, 30..39 the digits.
        val KEYS = (4..29).toList() + (30..39).toList() + listOf(45, 46, 47, 48, 49, 51, 52, 53, 54, 55, 56)
        val LAYOUTS = mapOf(
            false to listOf("abcdefghijklmnopqrstuvwxyz1234567890-=[]\\;'`,./", "ABCDEFGHIJKLMNOPQRSTUVWXYZ!@#$%^&*()_+{}|:\"~<>?"),
            true to listOf("фисвуапршолдьтщзйкыегмцчня1234567890-=хъ\\жэёбю.", "ФИСВУАПРШОЛДЬТЩЗЙКЫЕГМЦЧНЯ!\"№;%:?*()_+ХЪ/ЖЭЁБЮ,"),
        )
    }
}
