package com.fullskat.phone.xiaomi

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import com.fullskat.core.audio.AudioCapture
import com.fullskat.core.audio.AudioFrame
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.R
import com.fullskat.phone.ui.chat.VoiceError
import com.fullskat.phone.ui.chat.VoiceInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What the phone's call audio offers (a seam over [AudioManager], so the route logic runs in JVM tests). */
interface CallAudio {
    class Dev(val id: Int, val type: Int, val name: String, val address: String, val info: AudioDeviceInfo? = null) {
        override fun toString() = "${typeName(type)} '$name' $address"
    }

    var mode: Int
    /** Every device the system offers for calls (any type). */
    fun devices(): List<Dev>
    fun setDevice(d: Dev): Boolean
    fun currentDevice(): Dev?
    fun clear()
    /** The recording side of [d] (it is a device to play on, which a recording can't prefer); null when not listed. */
    fun input(d: Dev?): AudioDeviceInfo? = null
    /** Pre-Android-12 way, deprecated in 14; only a fallback. */
    fun startLegacySco()
    fun stopLegacySco()
    val legacyScoOn: Boolean

    companion object {
        fun typeName(t: Int): String = when (t) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "SCO"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "A2DP"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "the phone's own microphone"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE"
            else -> "type$t"
        }
    }
}

@Suppress("DEPRECATION")
class SystemCallAudio(context: Context) : CallAudio {
    private val am = context.getSystemService(AudioManager::class.java)
    private fun AudioDeviceInfo.dev() = CallAudio.Dev(id, type, productName?.toString().orEmpty(), runCatching { address }.getOrDefault(""), this)

    override var mode: Int
        get() = am.mode
        set(v) { am.mode = v }

    override fun devices() = am.availableCommunicationDevices.map { it.dev() }
    override fun setDevice(d: CallAudio.Dev) = d.info?.let { am.setCommunicationDevice(it) } ?: false
    override fun currentDevice() = am.communicationDevice?.dev()
    override fun clear() = am.clearCommunicationDevice()
    override fun input(d: CallAudio.Dev?): AudioDeviceInfo? {
        val scos = am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        return scos.firstOrNull { d != null && it.dev().address.equals(d.address, ignoreCase = true) } ?: scos.singleOrNull()
    }
    override fun startLegacySco() = am.startBluetoothSco()
    override fun stopLegacySco() = am.stopBluetoothSco()
    override val legacyScoOn: Boolean get() = am.isBluetoothScoOn
}

/** One recording for [HeadsetMic]: [source] and [device] pick the microphone; [onRouted] hears which one it really is. */
class CaptureRequest(val source: Int, val device: AudioDeviceInfo?, val onRouted: (AudioDeviceInfo?) -> Unit)

/**
 * The watch's microphone: a Xiaomi watch is a Bluetooth hands-free headset of the phone, so the phone opens its sound
 * (SCO) and records through it. Speech is recognised on the phone by GigaAM-v4 (as in the phone app's dictation;
 * downloaded in Settings); only the words go to the watch. Two ways to open the sound, tried in this order:
 *
 * 1. **Voice recognition** ([WatchHeadset]), as for a voice assistant: no call is shown to the watch.
 * 2. **Call audio** ([CallAudio]), as a calling app does. Android then shows the watch a made-up call, which Xiaomi's
 *    firmware may hang up, or cover FullSkat Lite with its call screen (docs/XIAOMI.md). Used when the first way does
 *    not open, closes at once, or carries no sound.
 *
 * Every failure is a [Failure] (never another exception) whose [Failure.detail] names the reason and what the system
 * offered, for the link log.
 */
class HeadsetMic(
    private val context: Context,
    private val audio: CallAudio = SystemCallAudio(context),
    private val headset: WatchHeadset = SystemWatchHeadset(context),
    private val speechAvailable: () -> Boolean = { PhoneApp.container(context).speech.available },
    private val newVoice: (VoiceInput.Listener) -> VoiceInput = { VoiceInput(context, it) },
    private val capture: (CaptureRequest) -> Flow<AudioFrame> = { AudioCapture(it.source, it.device, it.onRouted).frames() },
    private val hasPermission: () -> Boolean = { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
    private val routeWaitMs: Long = 4_000,
    private val settleMs: Long = 300,
    /** Android refused the background service the microphone ([XiaomiBridge.micRefused]): it would record silence. */
    private val refused: () -> Boolean = { false },
    private val log: (String) -> Unit = {},
) {
    /** [code]: "no_mic", "voice_no_model", or a "mic_*"/"voice_*" reason; [detail] for the log; [watchText] for the watch. */
    class Failure(val code: String, val detail: String = "", val watchText: String? = null) : Exception("$code $detail")

    /** The sound opened but is of no use (closed, silent, another microphone), and no word was heard yet. */
    private class Unusable(val failure: Failure) : Exception(failure.message)

    @Volatile private var voice: VoiceInput? = null
    @Volatile private var active = false
    @Volatile private var stopRequested = false
    /** Called with the first real sound of a question, then dropped. */
    @Volatile private var opened: (() -> Unit)? = null
    @Volatile private var ended: () -> Unit = {}
    /** Voice recognition did not work and call audio did: later questions go straight to call audio. */
    @Volatile private var callOnly = false
    private val lock = Mutex()

    /**
     * Listens once: [onPartial] with the words so far, [onLevel] 0..1, [onOpen] once when the watch's microphone is
     * really heard (opening it takes seconds; what is said before is lost), [onEnd] when recording ended and the rest is
     * being recognised; returns the final text ("" when nothing was heard). Throws only [Failure]. A second call waits
     * for the first to release the route.
     */
    suspend fun listen(
        watchAddress: String?,
        onPartial: (String) -> Unit,
        onLevel: (Float) -> Unit,
        onOpen: () -> Unit = {},
        onEnd: () -> Unit = {},
    ): String = lock.withLock {
        active = true
        stopRequested = false
        opened = onOpen
        ended = onEnd
        try {
            if (!speechAvailable()) throw Failure(NO_MODEL, "GigaAM is not downloaded")
            if (!hasPermission()) throw Failure("voice_no_permission", "RECORD_AUDIO is not granted", context.getString(R.string.lite_mic_no_permission))
            if (refused()) throw Failure("mic_background", "the service was started without the app on screen, so Android refuses it the microphone", context.getString(R.string.lite_mic_background))
            val missing = runCatching { headset.find(watchAddress) }.getOrElse { if (it is CancellationException) throw it else "$it" }
            if (missing != null) log("mic: headset: $missing")
            val tryVoice = missing == null && !callOnly
            val byVoice = if (tryVoice) byVoiceRecognition(watchAddress, onPartial, onLevel) else null
            byVoice ?: byCallAudio(watchAddress, onPartial, onLevel).also { if (tryVoice && it.isNotBlank()) callOnly = true }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Failure) {
            callOnly = false
            throw Failure(e.code, "${e.detail}; ${snapshot(watchAddress)}", e.watchText)
        } catch (e: Throwable) {
            throw Failure("mic_error", "$e; ${snapshot(watchAddress)}", context.getString(R.string.lite_mic_error))
        } finally {
            voice = null
            active = false
            runCatching { headset.release() }
        }
    }

    /** The first way. Null when it is of no use and call audio should be tried. */
    private suspend fun byVoiceRecognition(watchAddress: String?, onPartial: (String) -> Unit, onLevel: (Float) -> Unit): String? {
        var started = false
        try {
            val refused = when {
                !headset.voiceSupported -> "the watch does not offer it"
                // Refused while the sound of an earlier question is still closing: again a moment later.
                !await(VOICE_START_MS, every = 300) { headset.startVoice().also { started = it } } -> "refused by the phone"
                !await(routeWaitMs) { headset.audioOn == true } -> "the sound did not start in $routeWaitMs ms"
                else -> null
            }
            if (refused != null) {
                log("mic: voice recognition: $refused; trying call audio")
                return null
            }
            delay(settleMs)
            val d = runCatching { pick(audio.devices(), watchAddress) }.getOrNull()
            val text = record(MediaRecorder.AudioSource.VOICE_RECOGNITION, audio.input(d), strict = true, onPartial, onLevel)
            log("mic: ok via voice recognition, heard ${text.length} characters")
            return text
        } catch (e: Unusable) {
            if (stopRequested) throw e.failure // the user is done speaking: opening it again would record nobody
            log("mic: voice recognition: ${e.failure.detail}; trying call audio")
            return null
        } catch (e: SecurityException) { // Android 12 keeps voice recognition to system apps
            log("mic: voice recognition: $e; trying call audio")
            return null
        } finally {
            if (started) withContext(NonCancellable) {
                runCatching { headset.stopVoice() }
                await(CLOSE_MS) { headset.audioOn != true } // call audio is refused while this sound is still up
            }
        }
    }

    /** The second way. */
    private suspend fun byCallAudio(watchAddress: String?, onPartial: (String) -> Unit, onLevel: (Float) -> Unit): String {
        val savedMode = runCatching { audio.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        var modeChanged = false
        var legacy = false
        try {
            val devices = audio.devices()
            val d = pick(devices, watchAddress) ?: throw Failure(
                NO_MIC,
                if (devices.none { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }) "no Bluetooth call audio (SCO) device is offered" else "several SCO devices, none is the watch",
            )
            // The documented sequence for apps on Android 12+: communication mode first, then the device.
            if (savedMode != AudioManager.MODE_IN_COMMUNICATION) {
                audio.mode = AudioManager.MODE_IN_COMMUNICATION
                modeChanged = true
            }
            if (!audio.setDevice(d)) throw Failure("mic_route", "setCommunicationDevice(${d}) returned false", context.getString(R.string.lite_mic_refused))
            var ok = await(routeWaitMs) { audio.currentDevice()?.id == d.id }
            if (!ok) {
                // Some stacks report the device late or never; the deprecated SCO switch still works there.
                audio.startLegacySco()
                legacy = true
                ok = await(LEGACY_WAIT_MS) { audio.legacyScoOn }
                if (ok) log("mic: communicationDevice stayed unset, legacy startBluetoothSco worked")
            }
            if (!ok) throw Failure("mic_route", "route to $d did not come up in ${routeWaitMs} ms", context.getString(R.string.lite_mic_no_route))
            // The route is reported once it is chosen; the sound link itself comes up a moment later.
            if (headset.audioOn == false && !await(SOUND_WAIT_MS) { headset.audioOn == true }) log("mic: call audio is routed, but Bluetooth reports no sound link")
            delay(settleMs) // the SCO link carries sound a moment after it is reported
            val text = record(MediaRecorder.AudioSource.VOICE_COMMUNICATION, audio.input(d), strict = false, onPartial, onLevel)
            log("mic: ok via call audio, $d${if (legacy) " (legacy SCO)" else ""}, heard ${text.length} characters")
            return text
        } catch (e: Unusable) {
            throw e.failure
        } finally {
            withContext(NonCancellable) {
                if (legacy) runCatching { audio.stopLegacySco() }
                runCatching { audio.clear() }
                if (modeChanged) runCatching { if (audio.mode == AudioManager.MODE_IN_COMMUNICATION) audio.mode = savedMode }
            }
        }
    }

    /**
     * Records and recognises one question over the open sound. Throws [Unusable] when the watch closes the sound before
     * a word was heard (after that, the words so far are the question) and, if [strict], when the recording is not the
     * watch's microphone or starts with [STRICT_SILENT_FRAMES] of exact silence.
     */
    private suspend fun record(source: Int, device: AudioDeviceInfo?, strict: Boolean, onPartial: (String) -> Unit, onLevel: (Float) -> Unit): String {
        var zeroFrames = 0
        var sound = false
        var captureError: Throwable? = null
        val silent = { Failure("mic_silent", "the recording is all zeros: Android gives silence to a service without the microphone type, or the SCO link carries no sound", context.getString(R.string.lite_mic_silent)) }
        val request = CaptureRequest(source, device) { routed ->
            val type = routed?.type
            log("mic: recording from ${type?.let(CallAudio::typeName) ?: "an unknown device"}")
            if (strict && type != null && type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                throw Unusable(Failure("mic_route", "the recording came from ${CallAudio.typeName(type)}, not the watch", context.getString(R.string.lite_mic_no_route)))
            }
        }
        val frames = capture(request)
            .onEach { f ->
                if (f.pcm.all { it == 0.toByte() }) zeroFrames++ else {
                    zeroFrames = 0
                    sound = true
                    opened?.invoke()
                    opened = null
                }
                if (strict && !sound && zeroFrames >= STRICT_SILENT_FRAMES) throw Unusable(silent())
            }
            .onCompletion { e -> if (e != null && e !is CancellationException) captureError = e }
        return withContext(Dispatchers.Main) {
            var heard = false
            var closed: Job? = null
            try {
                suspendCancellableCoroutine { cont ->
                    val v = newVoice(object : VoiceInput.Listener {
                        override fun onPartial(text: String) { heard = true; onPartial(text) }
                        override fun onFinal(text: String) { if (cont.isActive) cont.resume(text) }
                        override fun onLevel(value: Float) = onLevel(value)
                        override fun onRecognising() { if (sound) ended() }
                        override fun onError(error: VoiceError) {
                            if (!cont.isActive) return
                            val failed = captureError
                            when {
                                error == VoiceError.NOTHING_HEARD && zeroFrames >= SILENT_FRAMES -> cont.resumeWithException(silent())
                                error == VoiceError.NOTHING_HEARD -> cont.resume("")
                                failed is Unusable -> cont.resumeWithException(failed)
                                failed != null ->
                                    cont.resumeWithException(Failure("mic_record", "recording failed: $failed", context.getString(R.string.lite_mic_record)))
                                else -> cont.resumeWithException(Failure("voice_" + error.name.lowercase(), "recogniser: $error"))
                            }
                        }
                    })
                    voice = v
                    cont.invokeOnCancellation { context.mainExecutor.execute { v.destroy() } }
                    v.start(frames)
                    if (stopRequested) v.stop() // "stop" came while the route was still coming up
                    closed = launch {
                        awaitSoundClosed()
                        if (heard || stopRequested) {
                            log("mic: the watch closed its sound; the words so far are the question")
                            v.stop()
                        } else if (cont.isActive) {
                            v.destroy()
                            cont.resumeWithException(Unusable(Failure("mic_closed", "the watch closed its sound", context.getString(R.string.lite_mic_closed))))
                        }
                    }
                }
            } finally {
                closed?.cancel()
            }
        }
    }

    /** Returns when the sound link, seen up, is down twice in a row. Never, when Bluetooth does not say. */
    private suspend fun awaitSoundClosed() {
        var up = false
        var down = 0
        while (true) {
            when (headset.audioOn) {
                true -> { up = true; down = 0 }
                false -> if (up && ++down >= 2) return
                null -> down = 0
            }
            delay(200)
        }
    }

    private fun pick(devices: List<CallAudio.Dev>, watchAddress: String?): CallAudio.Dev? =
        pickWatch(devices.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }, watchAddress, { it.address }, { it.name })

    /** The user is done speaking: the words so far become the final result. Remembered if the route is still coming up. */
    fun finish() {
        if (active) stopRequested = true
        context.mainExecutor.execute { voice?.stop() }
    }

    fun cancel() {
        context.mainExecutor.execute { voice?.destroy(); voice = null }
    }

    /** Checks [ok] now and [every] ms until it holds; false when it did not within [ms]. */
    private suspend fun await(ms: Long, every: Long = 100, ok: () -> Boolean): Boolean {
        var waited = 0L
        while (true) {
            if (ok()) return true
            if (waited >= ms) return false
            delay(every)
            waited += every
        }
    }

    /** One line for the link log: the watch address, what the system offers for calls and the route now. */
    private fun snapshot(watchAddress: String?): String = runCatching {
        val all = audio.devices()
        val sco = all.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val others = all.filter { it.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        "watch=$watchAddress, SCO=${if (sco.isEmpty()) "none" else sco.joinToString { it.toString() }}, " +
            "other=${others.joinToString { CallAudio.typeName(it.type) }}, route=${audio.currentDevice() ?: "none"}, " +
            "mode=${audio.mode}, scoOn=${audio.legacyScoOn}, soundLink=${headset.audioOn ?: "unknown"}, micPermission=${hasPermission()}"
    }.getOrElse { "state unavailable: $it" }

    companion object {
        const val NO_MIC = "no_mic"

        /** GigaAM is not downloaded on the phone. */
        const val NO_MODEL = "voice_no_model"

        /** 100 ms frames of exact zeros (2 s) after which the recording counts as silence. */
        const val SILENT_FRAMES = 20

        /** The same at the start of a recording by voice recognition (3 s): then call audio is tried. */
        const val STRICT_SILENT_FRAMES = 30
        private const val LEGACY_WAIT_MS = 3_000L
        private const val VOICE_START_MS = 900L
        private const val SOUND_WAIT_MS = 2_000L
        private const val CLOSE_MS = 1_500L
    }
}
