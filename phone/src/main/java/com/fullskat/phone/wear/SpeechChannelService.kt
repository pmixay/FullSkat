package com.fullskat.phone.wear

import android.util.Log
import com.fullskat.core.link.SpeechLink
import com.fullskat.core.speech.ListenEvent
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.keepAwake
import com.fullskat.phone.speech.GigaAmSpeech
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.io.OutputStream

/**
 * "Better transcription" for the Wear OS watch ([SpeechLink]): the watch opens a channel and streams its microphone;
 * GigaAM-v4 recognises it here and the words go back as they come. Started by Play services, also while the app is
 * closed. A separate service from [PhoneWearService], so a long utterance never holds up linking messages.
 */
class SpeechChannelService : WearableListenerService() {
    /** The watch app opened ([SpeechLink.WARM_UP]): the model loads now, so its first question need not wait for it. */
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != SpeechLink.WARM_UP) return
        val speech = PhoneApp.container(this).speech
        if (!speech.available) return
        runBlocking {
            coroutineContext.job.keepAwake(this@SpeechChannelService, MAX_UTTERANCE_MS)
            speech.warmUp()
        }
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path != SpeechLink.PATH) return
        val channels = Wearable.getChannelClient(this)
        val speech = PhoneApp.container(this).speech
        // Callbacks run on the service's own background thread: blocking keeps the service alive for the utterance.
        runBlocking {
            coroutineContext.job.keepAwake(this@SpeechChannelService, MAX_UTTERANCE_MS)
            withTimeoutOrNull(MAX_UTTERANCE_MS) {
                var output: OutputStream? = null
                try {
                    val out = channels.getOutputStream(channel).await().also { output = it }
                    fun send(event: ListenEvent) {
                        out.write((SpeechLink.encode(event) + "\n").toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                    if (!speech.available) {
                        send(ListenEvent.Error(SpeechLink.NO_MODEL, "GigaAM is not downloaded on the phone"))
                        return@withTimeoutOrNull
                    }
                    val input = channels.getInputStream(channel).await()
                    speech.listen(pcm(input), flow { awaitCancellation() }).collect { event ->
                        send(
                            if (event is ListenEvent.Error && event.code == GigaAmSpeech.NO_MODEL) ListenEvent.Error(SpeechLink.NO_MODEL, event.message)
                            else event,
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "watch speech failed", e)
                    runCatching {
                        output?.write((SpeechLink.encode(ListenEvent.Error("failed", e.message ?: "")) + "\n").toByteArray())
                        output?.flush()
                    }
                } finally {
                    runCatching { output?.close() }
                }
            }
            runCatching { channels.close(channel).await() }
        }
    }

    /** The watch's audio as it arrives, in whole 16-bit samples; it ends when the watch closes its side. */
    private fun pcm(input: InputStream) = flow {
        input.use {
            val buffer = ByteArray(PACKET_BYTES)
            var carry: Byte? = null
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                var bytes = buffer.copyOf(n)
                carry?.let { c -> bytes = byteArrayOf(c) + bytes }
                carry = if (bytes.size % 2 == 1) bytes.last() else null
                val even = bytes.size - bytes.size % 2
                if (even > 0) emit(if (even == bytes.size) bytes else bytes.copyOf(even))
            }
        }
    }.flowOn(Dispatchers.IO)

    private companion object {
        const val TAG = "SpeechChannel"
        /** 0.1 s of audio. */
        const val PACKET_BYTES = 3_200
        /** The watch caps a turn at 60 s; a little more for the last words. */
        const val MAX_UTTERANCE_MS = 90_000L
    }
}
