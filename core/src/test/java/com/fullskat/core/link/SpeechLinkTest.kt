package com.fullskat.core.link

import com.fullskat.core.speech.ListenEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeechLinkTest {
    @Test
    fun eventsSurviveTheLine() {
        val events = listOf(
            ListenEvent.Ready,
            ListenEvent.Partial(""),
            ListenEvent.Partial("Привет, мир"),
            ListenEvent.Final("Две\nстроки"),
            ListenEvent.Error(SpeechLink.NO_MODEL, "GigaAM is not downloaded"),
        )
        val back = events.map { SpeechLink.decode(SpeechLink.encode(it)) }
        assertEquals(
            listOf(
                ListenEvent.Ready,
                ListenEvent.Partial(""),
                ListenEvent.Partial("Привет, мир"),
                ListenEvent.Final("Две строки"),
                ListenEvent.Error(SpeechLink.NO_MODEL, "GigaAM is not downloaded"),
            ),
            back,
        )
        assertNull(SpeechLink.decode("X something"))
    }
}
