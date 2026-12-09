package com.fullskat.core.speech

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/**
 * Recognises with [primary] and, if it fails before the final text (an [ListenEvent.Error], or the flow throws),
 * recognises the same utterance again with [fallback]: the audio is kept as it is captured and the fallback gets all of
 * it, the part already spoken first. Used by the watch: GigaAM on the phone first, its own model if the phone cannot.
 *
 * Both engines run until [listen]'s audio ends: the caller's audio flow must end on the stop signal (the watch's
 * end-of-speech wrapper does), because a fallback that starts after the stop must still hear everything.
 */
class FallbackSpeech(
    private val primary: SpeechEngine,
    private val fallback: SpeechEngine,
    private val onFallback: (ListenEvent.Error) -> Unit = {},
) : SpeechEngine {
    override val available: Boolean get() = primary.available || fallback.available

    /** The fallback is the one that must be ready before the microphone opens; the primary loads on its own side. */
    override val loaded: Boolean get() = fallback.loaded

    override suspend fun warmUp() = fallback.warmUp()

    override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = channelFlow {
        val lock = Any()
        val recorded = ArrayList<ByteArray>()
        var ended = false
        var sink = Channel<ByteArray>(Channel.UNLIMITED)
        val first = sink
        val pump = launch {
            try {
                audio.collect { pcm ->
                    synchronized(lock) {
                        recorded += pcm
                        sink.trySend(pcm)
                    }
                }
            } finally {
                synchronized(lock) {
                    ended = true
                    sink.close()
                }
            }
        }
        val never = flow<Unit> { awaitCancellation() }

        var failure: ListenEvent.Error? = null
        var ready = false
        var done = false
        primary.listen(first.consumeAsFlow(), never)
            .catch { e -> failure = ListenEvent.Error("failed", e.message ?: e.javaClass.simpleName) }
            .collect { ev ->
                if (done || failure != null) return@collect
                when (ev) {
                    is ListenEvent.Error -> failure = ev
                    is ListenEvent.Final -> {
                        done = true
                        send(ev)
                    }
                    ListenEvent.Ready -> {
                        ready = true
                        send(ev)
                    }
                    is ListenEvent.Partial -> send(ev)
                }
            }
        if (!done) {
            val error = failure ?: ListenEvent.Error("failed", "no final text")
            onFallback(error)
            val replay = synchronized(lock) {
                val ch = Channel<ByteArray>(Channel.UNLIMITED)
                recorded.forEach { ch.trySend(it) }
                if (ended) ch.close()
                sink = ch
                ch
            }
            fallback.listen(replay.consumeAsFlow(), never).collect { ev ->
                if (ev == ListenEvent.Ready && ready) return@collect
                send(ev)
            }
        }
        pump.join()
    }
}
