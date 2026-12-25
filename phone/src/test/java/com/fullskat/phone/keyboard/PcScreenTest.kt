package com.fullskat.phone.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcScreenTest {
    @Test fun `token hash matches the Python helper`() {
        // hashlib.sha256(b"abc").hexdigest()[:16]
        assertEquals("ba7816bf8f01cfea", PcScreen.tokenHash("abc"))
        assertEquals(16, PcScreen.tokenHash("whatever").length)
    }

    @Test fun `only the helper advertising our token matches`() {
        val token = "0123456789abcdef0123456789abcdef"
        val hash = PcScreen.tokenHash(token)
        assertTrue(PcScreen.matchesToken(mapOf("h" to hash.toByteArray()), token))
        assertFalse(PcScreen.matchesToken(mapOf("h" to "nope".toByteArray()), token))
        assertFalse(PcScreen.matchesToken(emptyMap(), token))
        assertFalse(PcScreen.matchesToken(null, token))
    }
}
