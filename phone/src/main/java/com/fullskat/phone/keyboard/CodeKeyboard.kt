package com.fullskat.phone.keyboard

import android.util.Log
import com.fullskat.core.link.KeyboardError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

class BoardException(val error: KeyboardError, message: String? = null) : Exception(message ?: error.code)

/** A connected board. Its calls throw [BoardException] once the link is gone. */
interface BoardLink {
    /** The board's latest word; null once the link is gone. */
    val status: StateFlow<BoardStatus?>

    /** Bytes that fit in one write. */
    val chunk: Int

    /** Asks the board for its status now. */
    suspend fun refresh(): BoardStatus
    suspend fun control(data: ByteArray)
    suspend fun keys(data: ByteArray)
    fun close()
}

/** The phone's Bluetooth, for finding and connecting the board. */
interface BoardRadio {
    /** Boards in reach, for as long as it is collected; throws [BoardException] when it cannot look. */
    fun scan(): Flow<KeyboardStore.Board>

    /** Connects, pairing first if the phones do not know each other or [pair] asks to start afresh. */
    suspend fun connect(address: String, pair: Boolean): BoardLink
    fun unpair(address: String)
}

/**
 * Types code on a computer through the ESP32 board (firmware/esp32-keyboard). The strokes go over quickly and the
 * board plays them on its own, so once [type] returns the phone may sleep or leave; while the link is up [state]
 * follows the typing and [stop] ends it.
 */
class CodeKeyboard(
    private val store: KeyboardStore,
    private val radio: BoardRadio,
    private val scope: CoroutineScope,
    private val idleMs: Long = 45_000,
) {
    sealed interface State {
        data object Idle : State
        data object Connecting : State
        data class Typing(val done: Int, val total: Int) : State

        /** Typed to the end; [skipped] characters had no key. */
        data class Done(val skipped: Int) : State
        data class Failed(val error: KeyboardError) : State
    }

    val board: StateFlow<KeyboardStore.Board?> get() = store.board
    val pattern: StateFlow<TypingPattern> get() = store.pattern

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val connecting = Mutex()
    private var link: BoardLink? = null
    private var job: Job? = null
    private var closing: Job? = null

    fun setPattern(p: TypingPattern) = store.setPattern(p)

    fun scan(): Flow<KeyboardStore.Board> = radio.scan()

    /** Pairs with [board] and uses it from now on. Null when it worked. */
    suspend fun pair(board: KeyboardStore.Board): KeyboardError? = try {
        connecting.withLock {
            dropLink()
            val l = radio.connect(board.address, pair = true)
            try {
                if (l.refresh().protocol != BoardProtocol.VERSION) throw BoardException(KeyboardError.FIRMWARE)
            } catch (e: Throwable) {
                l.close()
                throw e
            }
            link = l
        }
        store.setBoard(board)
        _state.value = State.Idle
        closeWhenIdle()
        null
    } catch (e: BoardException) {
        Log.i(TAG, "pairing failed: ${e.message}")
        e.error
    }

    /** Stops using the board; it forgets this phone too if it is in reach. */
    fun forget() {
        val b = store.board.value ?: return
        store.setBoard(null)
        val running = job
        scope.launch {
            running?.cancel()
            connecting.withLock {
                // Best effort: a board out of reach keeps the pairing, which does no harm.
                withTimeoutOrNull(8_000) {
                    runCatching { (link?.takeIf { it.status.value != null } ?: radio.connect(b.address, pair = false).also { link = it }).control(BoardProtocol.FORGET) }
                }
                dropLink()
            }
            radio.unpair(b.address)
            _state.value = State.Idle
        }
    }

    /** [type] for a screen that watches [state]. */
    fun start(text: String, language: String = "") {
        scope.launch {
            // The running job shows its own state; a refusal leaves that alone.
            val e = type(text, language)
            if (e != null && e != KeyboardError.BUSY) _state.value = State.Failed(e)
        }
    }

    /** Sends [text] to the board to type. Returns once the board has all of it (null) or it failed. */
    suspend fun type(text: String, language: String = ""): KeyboardError? {
        if (text.isBlank()) return KeyboardError.NOTHING
        return enqueue { status -> KeyStrokes(store.pattern.value).build(text, language, status.capsLock) }
    }

    /** Opens Run on the computer and types [command] (the PC screenshot helper). Null once the board has it. */
    suspend fun launchHelper(command: String): KeyboardError? =
        enqueue { status -> KeyStrokes(store.pattern.value).launch(command, status.capsLock) }

    private suspend fun enqueue(make: (BoardStatus) -> Strokes): KeyboardError? {
        val b = store.board.value ?: return KeyboardError.NOT_SET_UP
        val sent = CompletableDeferred<KeyboardError?>()
        val mine = scope.launch(start = CoroutineStart.LAZY) { run(b, make, sent) }
        while (true) {
            val before = synchronized(this) { job?.takeIf { it.isActive } ?: run { job = mine; null } } ?: break
            if (_state.value is State.Connecting || _state.value is State.Typing) {
                mine.cancel()
                return KeyboardError.BUSY
            }
            before.join() // it has shown its end and is only cleaning up
        }
        mine.invokeOnCompletion { sent.complete(KeyboardError.STOPPED) } // cancelled before it could say
        mine.start()
        return sent.await()
    }

    /** Stops typing at once (also while still connecting). */
    fun stop() {
        val running = job
        scope.launch {
            running?.cancel()
            running?.join()
            withTimeoutOrNull(3_000) { runCatching { link?.takeIf { it.status.value != null }?.control(BoardProtocol.STOP) } }
        }
    }

    /** Takes a finished or failed state off the screen. */
    fun dismiss() {
        if (job?.isActive != true) _state.value = State.Idle
    }

    private suspend fun run(b: KeyboardStore.Board, make: (BoardStatus) -> Strokes, sent: CompletableDeferred<KeyboardError?>) {
        closing?.cancel()
        _state.value = State.Connecting
        try {
            var l = connected(b)
            var status = try {
                l.refresh()
            } catch (e: BoardException) {
                // A link kept from the last block can turn out dead only now.
                l = connected(b, fresh = true)
                l.refresh()
            }
            if (status.protocol != BoardProtocol.VERSION) throw BoardException(KeyboardError.FIRMWARE)
            if (!status.computer) {
                // Just plugged in, or the computer is waking up.
                status = withTimeoutOrNull(2_500) { l.status.first { it == null || it.computer } } ?: throw BoardException(KeyboardError.NO_COMPUTER)
            }
            val strokes = make(status)
            _state.value = State.Typing(0, strokes.count)
            upload(l, strokes, store.pattern.value.holdMs, status.job)
            sent.complete(null)
            follow(l, strokes, status.job)
        } catch (e: BoardException) {
            Log.i(TAG, "typing failed: ${e.message}")
            _state.value = State.Failed(e.error)
            sent.complete(e.error)
        } catch (e: TimeoutCancellationException) {
            _state.value = State.Failed(KeyboardError.LOST)
            sent.complete(KeyboardError.LOST)
        } catch (e: CancellationException) {
            _state.value = State.Idle
            throw e
        } finally {
            withContext(NonCancellable) { closeWhenIdle() }
        }
    }

    /** Sends the strokes as room for them appears: the board holds [BoardStatus.capacity]. */
    private suspend fun upload(l: BoardLink, strokes: Strokes, holdMs: Int, previousJob: Int) {
        l.control(BoardProtocol.start(strokes.count, holdMs))
        val id = l.refresh().job
        if (id == previousJob) throw BoardException(KeyboardError.PAIRING, "the board ignored the start") // it does not trust this phone
        val perWrite = l.chunk / 2
        var at = 0
        while (at < strokes.count) {
            // A word sent just before the start still speaks of the job before: skipped.
            val status = withTimeout(20_000) {
                l.status.first { it == null || it.job != previousJob && (it.job != id || it.stop != BoardStatus.Stop.NONE || it.capacity - (at - it.done) > 0) }
            }
            check(status, id)
            val room = (status!!.capacity - (at - status.done)).toInt()
            val n = minOf(perWrite, strokes.count - at, room)
            l.keys(strokes.bytes.copyOfRange(at * 2, (at + n) * 2))
            at += n
            _state.value = State.Typing(status.done.toInt(), strokes.count)
        }
    }

    /** Shows the progress until the last stroke. The board needs the phone no more: losing the link here is no failure. */
    private suspend fun follow(l: BoardLink, strokes: Strokes, previousJob: Int) {
        val id = l.status.value?.job
        l.status.first { s ->
            when {
                // The link went, or another phone's block took over: the board goes on without us.
                s == null || (s.job != id && s.job != previousJob) -> { _state.value = State.Idle; true }
                s.job != id -> false
                s.done >= strokes.count -> { _state.value = State.Done(strokes.skipped); true }
                else -> { check(s, s.job); _state.value = State.Typing(s.done.toInt(), strokes.count); false }
            }
        }
    }

    private fun check(s: BoardStatus?, id: Int) {
        if (s == null || s.job != id) throw BoardException(KeyboardError.LOST)
        when (s.stop) {
            BoardStatus.Stop.NONE -> Unit
            BoardStatus.Stop.USB -> throw BoardException(KeyboardError.NO_COMPUTER)
            BoardStatus.Stop.BUTTON, BoardStatus.Stop.PHONE -> throw BoardException(KeyboardError.STOPPED)
            BoardStatus.Stop.LINK -> throw BoardException(KeyboardError.LOST)
        }
    }

    private suspend fun connected(b: KeyboardStore.Board, fresh: Boolean = false): BoardLink = connecting.withLock {
        link?.takeIf { !fresh && it.status.value != null } ?: run {
            dropLink()
            radio.connect(b.address, pair = false).also { link = it }
        }
    }

    private fun dropLink() {
        link?.close()
        link = null
    }

    /** The board serves one phone at a time and the radio costs battery: the link goes when nothing more is typed. */
    private fun closeWhenIdle() {
        closing?.cancel()
        closing = scope.launch {
            delay(idleMs)
            if (job?.isActive != true) connecting.withLock { dropLink() }
        }
    }

    private companion object {
        const val TAG = "CodeKeyboard"
    }
}
