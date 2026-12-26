package com.fullskat.phone.xiaomi

/**
 * Long messages for a watch with little memory: a text travels in pieces, and of a growing answer only what changed.
 * Positions are UTF-16 units, as in the watch's JavaScript.
 */
internal object LongText {
    /** Where a piece of [text] that starts at [from] ends: at most [max] on, between words if possible. */
    fun cut(text: String, from: Int, max: Int): Int {
        val end = from + max
        if (end >= text.length) return text.length
        val space = (end downTo from + max / 2).firstOrNull { text[it].isWhitespace() }
        return space ?: whole(text, end)
    }

    /** How much of the start [a] and [b] share. */
    fun common(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return whole(b, i)
    }

    /** [at], or one less when it would split a character outside the basic plane (an emoji) in two. */
    private fun whole(text: String, at: Int) = if (at in 1 until text.length && text[at - 1].isHighSurrogate() && text[at].isLowSurrogate()) at - 1 else at
}
