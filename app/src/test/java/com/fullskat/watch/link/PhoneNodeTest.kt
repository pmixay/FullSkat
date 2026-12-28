package com.fullskat.watch.link

import com.google.android.gms.wearable.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneNodeTest {
    private class N(private val name: String, private val near: Boolean) : Node {
        override fun getId() = name
        override fun getDisplayName() = name
        override fun isNearby() = near
    }

    private val near = N("near", true)
    private val far = N("far", false)

    @Test fun `a phone that says it has FullSkat, the nearest`() {
        assertEquals(near, pickPhone(listOf(far, near), emptyList()))
        assertEquals(far, pickPhone(listOf(far), listOf(near)))
    }

    @Test fun `without the capability the connected phone is asked`() {
        assertEquals(near, pickPhone(emptyList(), listOf(far, near)))
        assertNull(pickPhone(emptyList(), emptyList()))
    }
}
