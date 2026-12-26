package com.fullskat.phone.xiaomi

import org.junit.Assert.assertEquals
import org.junit.Test

class LongTextTest {
    @Test
    fun cutsBetweenWords() {
        assertEquals("one two", "one two three".let { it.substring(0, LongText.cut(it, 0, 9)) })
        assertEquals("all of it", 9, LongText.cut("one two t", 0, 9))
        assertEquals("a word longer than a piece is cut", 10, LongText.cut("x".repeat(30), 0, 10))
        assertEquals("from the middle", 13, LongText.cut("one two three four", 7, 9))
    }

    @Test
    fun neverThroughAnEmoji() {
        val text = "🙂".repeat(10)
        assertEquals(4, LongText.cut(text, 0, 5))
        assertEquals("🙂 and 🙃 begin alike", 2, LongText.common("🙂🙂", "🙂🙃"))
    }

    @Test
    fun whatTwoTextsShare() {
        assertEquals(0, LongText.common("", "abc"))
        assertEquals(3, LongText.common("abc", "abcdef"))
        assertEquals("a mark closed: the text changed before its end", 4, LongText.common("one **tw", "one two"))
    }
}
