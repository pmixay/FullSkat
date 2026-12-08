package com.fullskat.phone.xiaomi

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom

/** Why a watch connection ended; [code] is one of the constants below (shown to the user, see XiaomiSetup). */
class XiaomiException(val code: String, message: String = code) : IOException(message) {
    companion object {
        const val NO_ANSWER = "no_answer"
        const val OLD_PROTOCOL = "old_protocol"
        const val WRONG_KEY = "wrong_key"
        const val REFUSED = "refused"
        const val CLOSED = "closed"
        const val TIMEOUT = "timeout"
        const val INSTALL_REFUSED = "install_refused"
    }
}

/**
 * One authenticated connection to a Xiaomi watch over an RFCOMM byte stream (docs/XIAOMI.md): the version probe,
 * the V2 session, authentication with the watch's 16-byte key, then encrypted protobuf commands with go-back-N
 * acknowledgements and retransmission. [run] returns or throws when the connection ends; [close] (from the owner,
 * closing the socket) ends it too.
 */
class XiaomiLink(
    private val input: InputStream,
    private val output: OutputStream,
    private val authKey: ByteArray,
    private val phone: PhoneInfo,
    private val log: (String) -> Unit = {},
    private val random: SecureRandom = SecureRandom(),
    private val resendAfterMs: Long = 10_000,
    /** Ends the byte stream (closes the socket), so a blocked read returns; called once when [run] ends. */
    private val close: () -> Unit = { runCatching { input.close() }; runCatching { output.close() } },
) {
    data class PhoneInfo(val apiLevel: Int, val model: String, val region: String)

    enum class State { CONNECTING, AUTHENTICATING, READY, CLOSED }

    private val _state = MutableStateFlow(State.CONNECTING)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _commands = MutableSharedFlow<Command>(extraBufferCapacity = 64)
    /** Every command the watch sends, after the handshake. */
    val commands: SharedFlow<Command> = _commands.asSharedFlow()

    private val version = CompletableDeferred<Int>()
    private val sessionStarted = CompletableDeferred<Unit>()
    @Volatile private var keys: SessionKeys? = null

    private class Waiter(val type: Int, val subtype: Int, val result: CompletableDeferred<Command>)
    private val waiters = mutableListOf<Waiter>()

    // Outbound data frames not yet acknowledged, oldest first (guarded by `lock`).
    private val lock = Any()
    private val unacked = ArrayDeque<Pair<Int, ByteArray>>()
    private var nextSeq = 0
    private var lastProgress = 0L
    private val inFlight = MutableStateFlow(0)
    private val sendMutex = Mutex()
    private var expectedInbound = -1

    suspend fun run() = coroutineScope {
        val reader = launch(Dispatchers.IO) { readLoop() }
        val resender = launch { resendLoop() }
        try {
            handshake()
            _state.value = State.READY
            send(XiaomiCommands.clock())
            send(XiaomiCommands.deviceInfo())
            send(XiaomiCommands.battery())
            reader.join()
        } finally {
            _state.value = State.CLOSED
            close()
            reader.cancel()
            resender.cancel()
            synchronized(waiters) { waiters.forEach { it.result.cancel() }; waiters.clear() }
        }
    }

    private suspend fun handshake() {
        write(SppV2.VERSION_PROBE)
        val v = withTimeoutOrNull(5_000) { version.await() }
        log("protocol version: ${v ?: "no answer"}")
        if (v != null && v < 2) throw XiaomiException(XiaomiException.OLD_PROTOCOL, "SPP V$v is not supported")
        write(SppV2.sessionRequest())
        withTimeoutOrNull(5_000) { sessionStarted.await() } ?: throw XiaomiException(XiaomiException.NO_ANSWER, "no session answer")
        _state.value = State.AUTHENTICATING

        val phoneNonce = ByteArray(16).also(random::nextBytes)
        val verify = request(XiaomiCommands.authStart(phoneNonce), Command.AUTH, 26, 10_000).body.message(3)?.message(31)
            ?: throw XiaomiException(XiaomiException.REFUSED, "no watch nonce")
        val watchNonce = verify.bytes(1) ?: throw XiaomiException(XiaomiException.REFUSED, "no watch nonce")
        val derived = XiaomiCrypto.deriveKeys(authKey, phoneNonce, watchNonce)
        val expected = XiaomiCrypto.hmacSha256(derived.watchKey, watchNonce, phoneNonce)
        if (!expected.contentEquals(verify.bytes(2))) throw XiaomiException(XiaomiException.WRONG_KEY, "auth key does not match")
        val info = XiaomiCommands.companionDevice(phone.apiLevel, phone.model, phone.region)
        keys = derived
        request(XiaomiCommands.authConfirm(derived, phoneNonce, watchNonce, info), Command.AUTH, 27, 10_000)
        log("authenticated")
    }

    /** Sends a command (auth commands in plain text, everything else encrypted). */
    suspend fun send(command: ByteArray) {
        val isAuth = command.size >= 2 && command[0] == 0x08.toByte() && command[1] == 0x01.toByte()
        val k = keys
        if (isAuth || k == null) sendData(SppV2.CHANNEL_PROTO, SppV2.OPCODE_PLAIN, command)
        else sendData(SppV2.CHANNEL_PROTO, SppV2.OPCODE_ENCRYPTED, XiaomiCrypto.ctr(k.appKey, k.appKey, command))
    }

    /** A future for the next command of [type]/[subtype]; register it before sending what it answers. */
    fun expect(type: Int, subtype: Int): CompletableDeferred<Command> {
        val w = Waiter(type, subtype, CompletableDeferred())
        synchronized(waiters) { waiters += w }
        w.result.invokeOnCompletion { synchronized(waiters) { waiters -= w } }
        return w.result
    }

    suspend fun request(command: ByteArray, type: Int, subtype: Int, timeoutMs: Long): Command {
        val answer = expect(type, subtype)
        send(command)
        return try {
            withTimeout(timeoutMs) { answer.await() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            answer.cancel()
            throw XiaomiException(XiaomiException.TIMEOUT, "no answer to $type/$subtype")
        }
    }

    /** Queues one DATA frame; waits while 32 frames are unacknowledged (the window the phone announced). */
    suspend fun sendData(channel: Int, opcode: Int, body: ByteArray) {
        inFlight.first { it < WINDOW }
        sendMutex.withLock {
            val frame = synchronized(lock) {
                val seq = nextSeq
                nextSeq = (nextSeq + 1) and 0xFF
                SppV2.data(seq, channel, opcode, body).also {
                    if (unacked.isEmpty()) lastProgress = System.currentTimeMillis()
                    unacked.addLast(seq to it)
                    if (unacked.size > 128) unacked.removeFirst()
                    inFlight.value = unacked.size
                }
            }
            write(frame)
        }
    }

    private suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        synchronized(output) {
            output.write(bytes)
            output.flush()
        }
    }

    private fun writeNow(bytes: ByteArray) = synchronized(output) {
        output.write(bytes)
        output.flush()
    }

    private fun readLoop() {
        val parser = SppV2.Parser()
        val buf = ByteArray(8192)
        while (true) {
            val n = try {
                input.read(buf)
            } catch (e: IOException) {
                throw XiaomiException(XiaomiException.CLOSED, e.message ?: "closed")
            }
            if (n < 0) throw XiaomiException(XiaomiException.CLOSED, "the watch closed the connection")
            if (!version.isCompleted) {
                SppV2.parseV1(buf, n)?.let { (channel, body) ->
                    if (channel == 0) version.complete(if (body.isEmpty()) 0 else body[0].toInt() and 0xFF)
                }
            }
            for (p in parser.feed(buf, n)) onPacket(p)
        }
    }

    private fun onPacket(p: SppV2.Packet) {
        when (p.type) {
            SppV2.ACK -> release(p.seq)
            SppV2.NACK -> {
                release((p.seq - 1) and 0xFF)
                val resend = synchronized(lock) { if (unacked.firstOrNull()?.first == p.seq) unacked.map { it.second } else emptyList() }
                resend.forEach(::writeNow)
            }
            SppV2.SESSION -> if (p.payload.isNotEmpty() && p.payload[0].toInt() == 2) sessionStarted.complete(Unit)
            SppV2.DATA -> onData(p)
        }
    }

    private fun onData(p: SppV2.Packet) {
        val fresh = expectedInbound < 0 || p.seq == expectedInbound
        if (!fresh) {
            // A repeat (our ack got lost): acknowledge again. A gap: ask for the missing one.
            val behind = ((expectedInbound - p.seq) and 0xFF) in 1..128
            writeNow(if (behind) SppV2.frame(SppV2.ACK, p.seq) else SppV2.frame(SppV2.NACK, expectedInbound))
            return
        }
        expectedInbound = (p.seq + 1) and 0xFF
        writeNow(SppV2.frame(SppV2.ACK, p.seq))
        if (p.payload.size < 2) return
        val channel = p.payload[0].toInt() and 0x0F
        val opcode = p.payload[1].toInt() and 0xFF
        var body = p.payload.copyOfRange(2, p.payload.size)
        if (opcode == SppV2.OPCODE_ENCRYPTED) {
            val k = keys ?: return log("encrypted data before authentication")
            body = XiaomiCrypto.ctr(k.watchKey, k.watchKey, body)
        }
        if (channel != SppV2.CHANNEL_PROTO) return log("channel $channel: ${body.size} bytes")
        val command = runCatching { Command.parse(body) }.getOrElse { return log("bad command: ${body.hex()}") }
        val waiter = synchronized(waiters) { waiters.firstOrNull { it.type == command.type && it.subtype == command.subtype } }
        waiter?.result?.complete(command)
        _commands.tryEmit(command)
    }

    private fun release(seq: Int) = synchronized(lock) {
        if (unacked.none { it.first == seq }) return@synchronized
        while (unacked.isNotEmpty()) {
            val first = unacked.removeFirst()
            if (first.first == seq) break
        }
        lastProgress = System.currentTimeMillis()
        strikes = 0
        inFlight.value = unacked.size
    }

    private var strikes = 0

    private suspend fun resendLoop() {
        while (true) {
            delay(500)
            val resend = synchronized(lock) {
                if (unacked.isEmpty() || System.currentTimeMillis() - lastProgress < resendAfterMs) return@synchronized null
                strikes++
                lastProgress = System.currentTimeMillis()
                unacked.map { it.second }
            } ?: continue
            if (strikes > 3) throw XiaomiException(XiaomiException.TIMEOUT, "the watch stopped acknowledging")
            log("resending ${resend.size} frames")
            withContext(Dispatchers.IO) { resend.forEach(::writeNow) }
        }
    }

    companion object {
        const val WINDOW = 32
    }
}
