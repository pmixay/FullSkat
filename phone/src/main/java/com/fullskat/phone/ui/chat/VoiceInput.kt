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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.consumeAsFlow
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
 * uses: not Android's or Google's. Audio never leaves the phone. Words arrive while the user speaks; the utterance ends
 * after 2.5 s of quiet once words were heard (as on the watch), on [stop], or after 30 s of silence. Without the model
 * it fails at once with [VoiceError.NO_MODEL]. [Listener.onFinal] or [Listener.onError] ends a session. Main thread only.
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
    }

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
    fun start(frames: Flow<AudioFrame>? = null) {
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
            val result = runCatching { recognise(id, frames ?: AudioCapture().frames(), stop) }
            if (id != session) return@launch
            job = null
            stopSignal = null
            result.fold(
                onSuccess = { text -> if (text.isBlank()) listener.onError(VoiceError.NOTHING_HEARD) else listener.onFinal(text) },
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
        // The microphone opens right away and its frames wait while the model loads (about a second, the first
        // time), so the first words are not lost.
        val captured = frames.buffer(Channel.UNLIMITED).produceIn(this)
        if (!speech.loaded) speech.warmUp()
        val detector = EndpointDetector()
        val pcm = captured.consumeAsFlow().untilEndpoint(detector, stopRequested = { stop.replayCache.isNotEmpty() }) { f ->
            val value = level(f.rms)
            main.post { if (id == session) listener.onLevel(value) }
        }
        var final: String? = null
        var last = ""
        speech.listen(pcm, stop).collect { ev ->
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
        /** A frame's loudness (RMS, 0..1 of full scale) as 0..1 for the level meter: quiet room 0, loud speech 1. */
        fun level(rms: Float): Float = (ln(rms.coerceAtLeast(QUIET) / QUIET) / ln(LOUD / QUIET)).coerceIn(0f, 1f)

        private const val QUIET = 0.004f
        private const val LOUD = 0.2f
    }
}
