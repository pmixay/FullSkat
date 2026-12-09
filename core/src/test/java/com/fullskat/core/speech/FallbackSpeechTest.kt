package com.fullskat.core.speech

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FallbackSpeechTest {
    /** Hears every packet's first byte as a word; fails (or throws) after [failAfter] packets if set. */
    private class Engine(val name: String, val failAfter: Int? = null, val throwInstead: Boolean = false) : SpeechEngine {
        var used = false
        val heard = mutableListOf<Int>()
        override val loaded = true
        override suspend fun warmUp() = Unit
        override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = channelFlow {
            used = true
            send(ListenEvent.Ready)
            var failed = false
            audio.collect { pcm ->
                if (failed) return@collect
                heard += pcm[0].toInt()
                if (failAfter != null && heard.size >= failAfter) {
                    if (throwInstead) error("$name broke")
                    send(ListenEvent.Error("gone", "$name is gone"))
                    failed = true
                    return@collect
                }
                send(ListenEvent.Partial("$name:" + heard.joinToString(",")))
            }
            if (!failed) send(ListenEvent.Final("$name:" + heard.joinToString(",")))
        }
    }

    private fun packets(n: Int) = (1..n).map { byteArrayOf(it.toByte(), 0) }.asFlow()

    @Test
    fun thePrimaryAnswersAlone() = runTest {
        val phone = Engine("phone")
        val watch = Engine("watch")
        val events = FallbackSpeech(phone, watch).listen(packets(3), emptyFlow()).toList()
        assertEquals(ListenEvent.Final("phone:1,2,3"), events.last())
        assertFalse(watch.used)
        assertEquals(1, events.count { it == ListenEvent.Ready })
    }

    @Test
    fun theFallbackHearsTheWholeUtterance() = runTest {
        var reported: ListenEvent.Error? = null
        val watch = Engine("watch")
        val events = FallbackSpeech(Engine("phone", failAfter = 2), watch) { reported = it }
            .listen(packets(5), emptyFlow()).toList()
        assertEquals("gone", reported?.code)
        assertEquals(listOf(1, 2, 3, 4, 5), watch.heard)
        assertEquals(ListenEvent.Final("watch:1,2,3,4,5"), events.last())
        assertEquals("one Ready only", 1, events.count { it == ListenEvent.Ready })
        assertFalse("the primary's error is not passed on", events.any { it is ListenEvent.Error })
    }

    @Test
    fun aThrowingPrimaryFallsBackToo() = runTest {
        val watch = Engine("watch")
        val events = FallbackSpeech(Engine("phone", failAfter = 1, throwInstead = true), watch)
            .listen(packets(3).onEach { }, emptyFlow()).toList()
        assertEquals(ListenEvent.Final("watch:1,2,3"), events.last())
    }
}
