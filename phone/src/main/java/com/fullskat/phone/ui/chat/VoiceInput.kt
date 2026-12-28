package com.fullskat.phone.ui.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.fullskat.core.audio.AudioCapture
import com.fullskat.core.audio.AudioFrame
import com.fullskat.core.audio.EndpointDetector
import com.fullskat.core.audio.untilEndpoint
import com.fullskat.core.speech.ListenEvent
import com.fullskat.core.speech.SpeechEngine
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.speech.GigaAmSpeech
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlin.math.ln

/** Why dictation stopped without text. */
enum class VoiceError {
    NOTHING_HEARD,
    NO_PERMISSION,

    /** GigaAM is not downloaded yet (Settings → Speech recognition). */
    NO_MODEL,
    UNAVAILABLE,
    OTHER,
}

/**
 * Dictation with GigaAM-v4 on the phone ([GigaAmSpeech], downloaded in Settings), the only recogniser the phone
 * uses: not Android's or Google's. Audio never leaves the phone. Without the model it fails at once with
 * [VoiceError.NO_MODEL]. [Listener.onFinal] or [Listener.onError] ends a session. Main thread only. Two ways ([Mode]):
 *
 * * [Mode.LIVE] (a Xiaomi watch's headset microphone): words arrive while the user speaks; the utterance ends after
 *   2.5 s of quiet once words were heard (as on the watch), on [stop], or after 30 s of silence.
 * * [Mode.RECORD] (the phone's mic button): it records until [stop], recognises the whole recording once it ends
 *   ([Listener.onRecognising], then the text), and shows nothing while recording. It stops by itself after
 *   [RECORD_QUIET_MS] in which nothing was heard (from the start, or since the voice was last heard); with nothing heard
 *   at all it ends with [VoiceError.NOTHING_HEARD] without recognising.
 */
class VoiceInput(
    private val context: Context,
    private val listener: Listener,
    private val engine: () -> SpeechEngine = { PhoneApp.container(context).speech },
) {
    interface Listener {
        fun onPartial(text: String)
        fun onFinal(text: String)
        fun onLevel(value: Float)
        fun onError(error: VoiceError)
        /** Recording ended; what is not recognised yet still is ([Mode.RECORD]: all of it), then the text comes. */
        fun onRecognising() {}
    }

    enum class Mode { LIVE, RECORD }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private var stopSignal: MutableSharedFlow<Unit>? = null
    /** Counts sessions, so a late level from an ended one is dropped. */
    private var session = 0

    /** The recogniser can run (GigaAM is downloaded). */
    val available: Boolean get() = engine().available

    val listening: Boolean get() = job?.isActive == true

    /**
     * Listens once. [frames]: the sound to recognise (16 kHz mono PCM16 frames, such as a Xiaomi watch's headset
     * microphone); the phone's microphone when null.
     */
    fun start(frames: Flow<AudioFrame>? = null, mode: Mode = Mode.LIVE) {
        destroy()
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listener.onError(VoiceError.NO_PERMISSION)
            return
        }
        if (!engine().available) {
            listener.onError(VoiceError.NO_MODEL)
            return
        }
        val id = ++session
        val stop = MutableSharedFlow<Unit>(replay = 1).also { stopSignal = it }
        job = scope.launch {
            val audio = frames ?: AudioCapture().frames()
            val result = runCatching { if (mode == Mode.RECORD) record(id, audio, stop) else recognise(id, audio, stop) }
            if (id != session) return@launch
            job = null
            stopSignal = null
            result.fold(
                onSuccess = { text -> if (text.isNullOrBlank()) listener.onError(VoiceError.NOTHING_HEARD) else listener.onFinal(text) },
                onFailure = { e ->
                    if (e is CancellationException) return@fold
                    Log.w(TAG, "dictation failed", e)
                    listener.onError(
                        when {
                            e is SpeechFailure && e.code == GigaAmSpeech.NO_MODEL -> VoiceError.NO_MODEL
                            e is SpeechFailure -> VoiceError.UNAVAILABLE
                            else -> VoiceError.OTHER
                        },
                    )
                },
            )
        }
    }

    private suspend fun recognise(id: Int, frames: Flow<AudioFrame>, stop: MutableSharedFlow<Unit>): String = coroutineScope {
        val speech = engine()
        val detector = EndpointDetector()
        // The microphone runs on its own: the level, the end of speech and [stop] act on the sound as it is recorded,
        // however long the model takes to load (seconds on a phone) or to catch up. What was recorded waits here, and
        // all of it is recognised, also when [stop] came first.
        val captured = frames.untilEndpoint(detector, stopRequested = { stop.replayCache.isNotEmpty() }) { f ->
            val value = level(f.rms)
            main.post { if (id == session) listener.onLevel(value) }
        }.onCompletion { e -> if (e == null) main.post { if (id == session) listener.onRecognising() } }
            .flowOn(Dispatchers.Default).buffer(Channel.UNLIMITED).produceIn(this)
        if (!speech.loaded) speech.warmUp()
        var final: String? = null
        var last = ""
        // The sound ends by itself (above): a stop signal here would throw away what is still waiting.
        speech.listen(captured.consumeAsFlow(), flow { awaitCancellation() }).collect { ev ->
            when (ev) {
                ListenEvent.Ready -> Unit
                is ListenEvent.Partial -> if (ev.text.isNotBlank()) {
                    detector.markTextReceived()
                    last = ev.text
                    listener.onPartial(ev.text)
                }
                is ListenEvent.Final -> final = ev.text
                is ListenEvent.Error -> throw SpeechFailure(ev.code, ev.message)
            }
        }
        final?.takeIf { it.isNotBlank() } ?: last
    }

    /**
     * [Mode.RECORD]: records until [stop] or [RECORD_QUIET_MS] without a voice, then recognises all of it at once. Null
     * when the time ran out with nothing heard. The model loads while recording.
     */
    private suspend fun record(id: Int, frames: Flow<AudioFrame>, stop: MutableSharedFlow<Unit>): String? = coroutineScope {
        val speech = engine()
        val warm = if (speech.loaded) null else launch { speech.warmUp() }
        val detector = EndpointDetector(silenceMs = RECORD_QUIET_MS, noSpeechTimeoutMs = RECORD_QUIET_MS, maxUtteranceMs = RECORD_MAX_MS)
        val recording = java.io.ByteArrayOutputStream()
        frames.untilEndpoint(detector, stopRequested = { stop.replayCache.isNotEmpty() }) { f ->
            val value = level(f.rms)
            main.post { if (id == session) listener.onLevel(value) }
        }.collect { recording.write(it) }
        val stopped = stop.replayCache.isNotEmpty()
        // Ran out of time without a voice: nothing to recognise. A tap on stop always recognises (a quiet voice).
        if (!stopped && !detector.speaking) return@coroutineScope null
        main.post { if (id == session) listener.onRecognising() }
        warm?.join()
        val pcm = recording.toByteArray()
        val chunks = flow {
            var i = 0
            while (i < pcm.size) {
                emit(pcm.copyOfRange(i, minOf(pcm.size, i + AudioCapture.FRAME_BYTES)))
                i += AudioCapture.FRAME_BYTES
            }
        }
        var final: String? = null
        var last = ""
        speech.listen(chunks, MutableSharedFlow()).collect { ev -> // never stopped: all of it is recognised
            when (ev) {
                is ListenEvent.Partial -> last = ev.text
                is ListenEvent.Final -> final = ev.text
                is ListenEvent.Error -> throw SpeechFailure(ev.code, ev.message)
                ListenEvent.Ready -> Unit
            }
        }
        final?.takeIf { it.isNotBlank() } ?: last
    }

    /** Stops listening; the text heard so far still arrives as the final result. */
    fun stop() {
        stopSignal?.tryEmit(Unit)
    }

    /** Stops without a result. */
    fun destroy() {
        session++
        job?.cancel()
        job = null
        stopSignal = null
    }

    private class SpeechFailure(val code: String, message: String) : Exception(message)

    companion object {
        private const val TAG = "VoiceInput"

        /** [Mode.RECORD] stops by itself after this long without a voice. */
        const val RECORD_QUIET_MS = 15_000

        /** [Mode.RECORD]'s longest recording. */
        const val RECORD_MAX_MS = 3 * 60_000
        /** A frame's loudness (RMS, 0..1 of full scale) as 0..1 for the level meter: quiet room 0, loud speech 1. */
        fun level(rms: Float): Float = (ln(rms.coerceAtLeast(QUIET) / QUIET) / ln(LOUD / QUIET)).coerceIn(0f, 1f)

        private const val QUIET = 0.004f
        private const val LOUD = 0.2f
    }
}
