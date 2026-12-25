package com.fullskat.phone.keyboard

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.fullskat.core.link.KeyboardError
import com.fullskat.phone.ScreenshotApp
import com.fullskat.phone.keyboard.CodeKeyboard.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The phone's side of typing, against a board that behaves like the firmware (job.h) and types on [FakeComputer]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class CodeKeyboardTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = KeyboardStore(ApplicationProvider.getApplicationContext<Application>())
    private val radio = Radio()
    private val keyboard = CodeKeyboard(store, radio, scope, idleMs = 300)
    private val address = KeyboardStore.Board("AA:BB:CC:DD:EE:02", "FullSkat Keyboard")

    /** The board: a ring of [capacity] strokes, [perTick] of them typed every millisecond while it is [on]. */
    private inner class Board(val capacity: Int = 64, val perTick: Int = 20) {
        val computer = FakeComputer()
        var usb = true
        var trusts = true
        @Volatile var on = true
        var jobs = 0
        private var id = 0
        private var total = 0
        private var received = 0
        private var done = 0
        private var stop = 0
        private var active = false
        private val queue = ArrayDeque<Byte>()
        var link: Link? = null
        var overflow = false

        init {
            scope.launch { while (true) { delay(1); if (on) tick() } }
        }

        @Synchronized fun bytes(): ByteArray = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).put(1)
            .put(((if (usb) 1 else 0) or (if (active) 2 else 0)).toByte()).put(id.toByte()).put(stop.toByte())
            .putInt(received).putInt(done).putInt(capacity).putInt(1).array()

        private fun tell() { link?.told(bytes()) }

        @Synchronized private fun tick() {
            if (!active) return
            repeat(perTick) {
                if (queue.size >= 2) {
                    computer.play(byteArrayOf(queue.removeFirst(), queue.removeFirst()))
                    if (++done == total) active = false
                }
            }
            tell()
        }

        @Synchronized fun control(d: ByteArray) {
            if (!trusts) return
            when (d[0].toInt()) {
                1 -> {
                    val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
                    total = b.getInt(1); id = (id + 1) and 0xFF; jobs++
                    received = 0; done = 0; stop = 0; active = true; queue.clear()
                }
                2 -> end(1)
                3 -> { trusts = false; link?.drop() }
            }
            tell()
        }

        @Synchronized fun keys(d: ByteArray) {
            if (!active) return
            received += d.size / 2
            if (received - done > capacity) overflow = true
            queue.addAll(d.toList())
        }

        @Synchronized fun end(why: Int) {
            if (active) { active = false; stop = why; queue.clear() }
            tell()
        }
    }

    private class Link(val board: Board) : BoardLink {
        override val status = MutableStateFlow(BoardStatus.parse(board.bytes()))
        override val chunk = 20
        private var gone = false
        var writes = 0
        var dropAfter = Int.MAX_VALUE

        fun told(b: ByteArray) { if (!gone) status.value = BoardStatus.parse(b) }
        fun drop() { gone = true; status.value = null }
        private fun up() { if (gone) throw BoardException(KeyboardError.LOST) }
        override suspend fun refresh(): BoardStatus { up(); return BoardStatus.parse(board.bytes())!!.also { status.value = it } }
        override suspend fun control(data: ByteArray) { up(); board.control(data) }
        override suspend fun keys(data: ByteArray) {
            if (++writes > dropAfter) drop()
            up()
            delay(1)
            board.keys(data)
        }
        override fun close() = drop()
    }

    private inner class Radio : BoardRadio {
        var board = Board()
        var error: KeyboardError? = null
        var connects = 0
        var dropAfter = Int.MAX_VALUE
        val unpaired = mutableListOf<String>()
        override fun scan(): Flow<KeyboardStore.Board> = emptyFlow()
        override suspend fun connect(address: String, pair: Boolean): BoardLink {
            connects++
            error?.let { throw BoardException(it) }
            return Link(board).also { board.link = it; it.dropAfter = dropAfter }
        }
        override fun unpair(address: String) { unpaired += address }
    }

    @Before fun setUp() {
        store.setBoard(address)
        store.setPattern(TypingPattern(delayMs = 0, editor = false))
    }

    @After fun tearDown() = scope.cancel()

    private fun run(block: suspend () -> Unit) = runBlocking { withTimeout(10_000) { block() } }
    private suspend fun ended() = keyboard.state.first { it is State.Done || it is State.Failed || it is State.Idle }

    @Test fun `launchHelper types Win+R and the command on the board`() = run {
        store.setBoard(address)
        assertNull(keyboard.launchHelper("pyw app.pyw --token zz"))
        assertEquals(State.Done(0), ended())
        // FakeComputer types the "r" of Win+R as a letter, then the command, then Enter.
        assertEquals("rpyw app.pyw --token zz\n", radio.board.computer.toString())
    }

    @Test fun `long code goes through a small buffer whole`() = run {
        val code = (1..60).joinToString("\n") { "line $it: value = $it;" }
        assertNull(keyboard.type(code))
        assertEquals(State.Done(0), ended())
        assertEquals(code, radio.board.computer.toString())
        assertEquals(false, radio.board.overflow)
    }

    @Test fun `the link is reused and dropped when idle`() = run {
        assertNull(keyboard.type("one"))
        ended()
        assertNull(keyboard.type(" two"))
        ended()
        assertEquals("one two", radio.board.computer.toString())
        assertEquals(1, radio.connects)
        radio.board.link!!.status.first { it == null }
        assertNull(keyboard.type("!"))
        assertEquals(2, radio.connects)
    }

    @Test fun `a kept link that died is replaced`() = run {
        assertNull(keyboard.type("a"))
        ended()
        // Gone without the phone having been told: the next call finds out.
        val dead = radio.board.link!!
        dead.drop()
        dead.status.value = BoardStatus.parse(radio.board.bytes())
        assertNull(keyboard.type("b"))
        assertEquals(State.Done(0), ended())
        assertEquals("ab", radio.board.computer.toString())
    }

    @Test fun `a second block waits for its own tap`() = run {
        radio.board.on = false
        assertNull(keyboard.type("first"))
        assertEquals(KeyboardError.BUSY, keyboard.type("second"))
        keyboard.start("third") // refused without hiding the running one
        delay(50)
        assertTrue(keyboard.state.value is State.Typing)
        radio.board.on = true
        ended()
        assertEquals("first", radio.board.computer.toString())
    }

    @Test fun `stop ends it on the board, also in the middle of sending`() = run {
        radio.board.on = false
        scope.launch { keyboard.type("x".repeat(500)) }
        keyboard.state.first { it is State.Typing }
        delay(30) // the buffer is full by now
        keyboard.stop()
        radio.board.link!!.status.first { it?.stop == BoardStatus.Stop.PHONE }
        assertEquals(State.Idle, keyboard.state.first { it is State.Idle })
        radio.board.on = true
        delay(20)
        assertEquals("", radio.board.computer.toString())
    }

    @Test fun `what can go wrong is told`() = run {
        radio.board.usb = false
        assertEquals(KeyboardError.NO_COMPUTER, keyboard.type("x"))
        assertEquals(State.Failed(KeyboardError.NO_COMPUTER), keyboard.state.value)
        assertEquals(0, radio.board.jobs)

        radio.board = Board().apply { trusts = false }
        delay(400) // the idle link goes
        assertEquals(KeyboardError.PAIRING, keyboard.type("x"))

        delay(400)
        radio.error = KeyboardError.NOT_FOUND
        assertEquals(KeyboardError.NOT_FOUND, keyboard.type("x"))
        radio.error = null

        radio.board = Board()
        radio.dropAfter = 2
        assertEquals(KeyboardError.LOST, keyboard.type("x".repeat(200)))

        assertEquals(KeyboardError.NOTHING, keyboard.type(" \n"))
        store.setBoard(null)
        assertEquals(KeyboardError.NOT_SET_UP, keyboard.type("x"))
    }

    @Test fun `the board's button stops it`() = run {
        radio.board.on = false
        assertNull(keyboard.type("hello"))
        radio.board.end(2)
        assertEquals(State.Failed(KeyboardError.STOPPED), keyboard.state.first { it is State.Failed })
    }

    @Test fun `losing the link after everything was sent is no failure`() = run {
        radio.board.on = false
        assertNull(keyboard.type("hello"))
        radio.board.link!!.drop()
        assertEquals(State.Idle, ended())
        radio.board.on = true
        delay(50)
        assertEquals("hello", radio.board.computer.toString())
    }

    @Test fun `pairing and forgetting`() = run {
        store.setBoard(null)
        radio.error = KeyboardError.PAIRING
        assertEquals(KeyboardError.PAIRING, keyboard.pair(address))
        assertNull(keyboard.board.value)
        radio.error = null
        assertNull(keyboard.pair(address))
        assertEquals(address, keyboard.board.value)
        // Kept for the next start of the app.
        assertNotNull(KeyboardStore(ApplicationProvider.getApplicationContext<Application>()).board.value)
        keyboard.forget()
        assertNull(keyboard.board.value)
        while (radio.unpaired.isEmpty()) delay(5)
        assertEquals(false, radio.board.trusts)
    }
}
