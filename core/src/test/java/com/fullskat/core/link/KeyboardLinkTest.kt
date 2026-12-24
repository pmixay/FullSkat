package com.fullskat.core.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyboardLinkTest {
    @Test fun `messages survive the trip`() {
        val r = KeyboardLink.Request("1", "if (a) {\n\t\"ё\"\n}", "c")
        assertEquals(r, KeyboardLink.request(r.bytes()))
        assertEquals(KeyboardLink.Reply("1", null), KeyboardLink.reply(KeyboardLink.Reply("1", null).bytes()))
        for (e in KeyboardError.entries) assertEquals(e, KeyboardLink.reply(KeyboardLink.Reply("1", e).bytes())?.error)
    }

    @Test fun `junk is no message, an unknown error is still an error`() {
        assertNull(KeyboardLink.request("junk".toByteArray()))
        assertNull(KeyboardLink.reply(ByteArray(0)))
        assertEquals(KeyboardError.LOST, KeyboardLink.reply("""{"id":"1","error":"new_one"}""".toByteArray())?.error)
    }
}
