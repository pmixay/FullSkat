package com.fullskat.watch.speech

import android.content.Context
import android.util.Log
import com.fullskat.core.link.SpeechLink
import com.fullskat.core.speech.ListenEvent
import com.fullskat.core.speech.SpeechEngine
import com.fullskat.watch.link.phoneNode
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.OutputStream

/**
 * "Better transcription": the watch's audio is recognised by GigaAM-v4 on the paired phone ([SpeechLink]), over the
 * Wear OS data layer. Any trouble (no phone in reach, no model on it, no answer in time) ends in a
 * [ListenEvent.Error], on which [com.fullskat.core.speech.FallbackSpeech] hands the utterance to the watch's own model.
 */
class PhoneSpeech(private val context: Context) : SpeechEngine {
    override val loaded: Boolean get() = true

    /** Asks the phone to load GigaAM, which takes it seconds. No answer: the question itself finds out. */
    override suspend fun warmUp() {
        try {
            withTimeout(CONNECT_MS) {
                val phone = phoneNode(context) ?: return@withTimeout
                Wearable.getMessageClient(context).sendMessage(phone.id, SpeechLink.WARM_UP, ByteArray(0)).await()
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            Log.i(TAG, "warm-up: the phone did not answer")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "warm-up: ${e.message}")
        }
    }

    override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = channelFlow {
        val channels = Wearable.getChannelClient(context)
        val channel = try {
            withTimeout(CONNECT_MS) {
                val phone = phoneNode(context) ?: throw NoPhone()
                channels.openChannel(phone.id, SpeechLink.PATH).await()
            }
        } catch (e: CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            send(ListenEvent.Error("no_phone", "the phone did not answer"))
            return@channelFlow
        } catch (e: Exception) {
            Log.i(TAG, "no phone: ${e.message}")
            send(ListenEvent.Error("no_phone", e.message ?: "no phone"))
            return@channelFlow
        }
        var output: OutputStream? = null
        try {
            val out = channels.getOutputStream(channel).await().also { output = it }
            val input = channels.getInputStream(channel).await()
            // What the loop below waits for: the phone's events, its closing, and the end of the audio.
            val messages = Channel<Any>(Channel.UNLIMITED)
            launch(Dispatchers.IO) {
                try {
                    input.bufferedReader(Charsets.UTF_8).use { r ->
                        while (true) {
                            val line = r.readLine() ?: break
                            SpeechLink.decode(line)?.let { messages.send(it) }
                        }
                    }
                } catch (e: Exception) {
                    Log.i(TAG, "phone stream: ${e.message}")
                } finally {
                    messages.send(CLOSED)
                }
            }
            val sender = launch(Dispatchers.IO) {
                try {
                    audio.collect { pcm -> out.write(pcm) }
                } finally {
                    runCatching { out.close() } // the end of the utterance for the phone
                    messages.trySend(AUDIO_DONE)
                }
            }
            var ready = false
            var audioDone = false
            var readyBy = now() + READY_MS
            while (true) {
                // The phone has a while to load its model, less once the user is done and waits for the words; after
                // the audio, a while for the last ones.
                val wait = if (!ready) (readyBy - now()).coerceAtLeast(0) else if (audioDone) FINAL_MS else Long.MAX_VALUE
                val message = withTimeoutOrNull(wait) { messages.receive() }
                    ?: ListenEvent.Error("timeout", if (ready) "no final text" else "the phone did not start")
                when (message) {
                    AUDIO_DONE -> {
                        audioDone = true
                        readyBy = minOf(readyBy, now() + READY_AFTER_AUDIO_MS)
                    }
                    CLOSED -> {
                        send(ListenEvent.Error("closed", "the phone closed the stream"))
                        break
                    }
                    ListenEvent.Ready, is ListenEvent.Partial -> {
                        ready = true
                        send(message as ListenEvent)
                    }
                    is ListenEvent.Final, is ListenEvent.Error -> {
                        sender.cancel()
                        send(message)
                        break
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "phone speech failed", e)
            send(ListenEvent.Error("failed", e.message ?: "phone speech failed"))
        } finally {
            runCatching { output?.close() }
            withContext(kotlinx.coroutines.NonCancellable) { runCatching { channels.close(channel).await() } }
        }
    }

    private fun now() = android.os.SystemClock.elapsedRealtime()

    private class NoPhone : Exception("no phone with FullSkat in reach")

    private object CLOSED
    private object AUDIO_DONE

    private companion object {
        const val TAG = "PhoneSpeech"
        const val CONNECT_MS = 3_000L
        /** Loading GigaAM on the phone after its app was closed takes a few seconds. */
        const val READY_MS = 12_000L
        /** The user has finished speaking and the phone still loads: soon the watch's own model is quicker. */
        const val READY_AFTER_AUDIO_MS = 5_000L
        const val FINAL_MS = 8_000L
    }
}
