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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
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
    /** Pre-Android-12 way, deprecated in 14; only a fallback. */
    fun startLegacySco()
    fun stopLegacySco()
    val legacyScoOn: Boolean

    companion object {
        fun typeName(t: Int): String = when (t) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "SCO"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "A2DP"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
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
    override fun startLegacySco() = am.startBluetoothSco()
    override fun stopLegacySco() = am.stopBluetoothSco()
    override val legacyScoOn: Boolean get() = am.isBluetoothScoOn
}

/**
 * The watch's microphone, the way calls use it: a Xiaomi watch is a Bluetooth hands-free headset of the phone, so the
 * phone opens its call audio (SCO) and records through it, as the dialer and the system recorder do. Speech is
 * recognised on the phone by GigaAM-v4 (as in the phone app's dictation; downloaded in Settings); only the words go to
 * the watch.
 *
 * Every failure is a [Failure] (never another exception) whose [Failure.detail] names the reason and what the system
 * offered, for the link log.
 */
class HeadsetMic(
    private val context: Context,
    private val audio: CallAudio = SystemCallAudio(context),
    private val speechAvailable: () -> Boolean = { PhoneApp.container(context).speech.available },
    private val newVoice: (VoiceInput.Listener) -> VoiceInput = { VoiceInput(context, it) },
    private val capture: (AudioDeviceInfo?) -> Flow<AudioFrame> = { AudioCapture(MediaRecorder.AudioSource.VOICE_COMMUNICATION, it).frames() },
    private val hasPermission: () -> Boolean = { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
    private val routeWaitMs: Long = 4_000,
    private val settleMs: Long = 300,
    private val log: (String) -> Unit = {},
) {
    /** [code]: "no_mic", "voice_no_model", or a "mic_*"/"voice_*" reason; [detail] for the log; [watchText] for the watch. */
    class Failure(val code: String, val detail: String = "", val watchText: String? = null) : Exception("$code $detail")

    @Volatile private var voice: VoiceInput? = null
    @Volatile private var active = false
    @Volatile private var stopRequested = false
    private val lock = Mutex()

    /**
     * Listens once: [onPartial] with the words so far, [onLevel] 0..1; returns the final text ("" when nothing was
     * heard). Throws only [Failure]. A second call waits for the first to release the route.
     */
    suspend fun listen(watchAddress: String?, onPartial: (String) -> Unit, onLevel: (Float) -> Unit): String = lock.withLock {
        active = true
        stopRequested = false
        val savedMode = runCatching { audio.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        var modeChanged = false
        var legacy = false
        var zeroFrames = 0
        var captureError: Throwable? = null
        try {
            if (!speechAvailable()) throw Failure(NO_MODEL, "GigaAM is not downloaded")
            if (!hasPermission()) throw Failure("voice_no_permission", "RECORD_AUDIO is not granted", context.getString(R.string.lite_mic_no_permission))
            val devices = audio.devices()
            val scos = devices.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            val d = scos.firstOrNull { watchAddress != null && it.address.equals(watchAddress, ignoreCase = true) }
                ?: scos.firstOrNull { it.name.contains("watch", ignoreCase = true) }
                ?: scos.singleOrNull()
                ?: throw Failure(NO_MIC, if (scos.isEmpty()) "no Bluetooth call audio (SCO) device is offered" else "several SCO devices, none is the watch")
            // The documented sequence for apps on Android 12+: communication mode first, then the device.
            if (savedMode != AudioManager.MODE_IN_COMMUNICATION) {
                audio.mode = AudioManager.MODE_IN_COMMUNICATION
                modeChanged = true
            }
            if (!audio.setDevice(d)) throw Failure("mic_route", "setCommunicationDevice(${d}) returned false", context.getString(R.string.lite_mic_refused))
            var ok = awaitRoute(d)
            if (!ok) {
                // Some stacks report the device late or never; the deprecated SCO switch still works there.
                audio.startLegacySco()
                legacy = true
                ok = awaitLegacy()
                if (ok) log("mic: communicationDevice stayed unset, legacy startBluetoothSco worked")
            }
            if (!ok) throw Failure("mic_route", "route to $d did not come up in ${routeWaitMs} ms", context.getString(R.string.lite_mic_no_route))
            delay(settleMs) // the SCO link carries sound a moment after it is reported
            val frames = capture(d.info)
                .onEach { f -> zeroFrames = if (f.pcm.all { it == 0.toByte() }) zeroFrames + 1 else 0 }
                .onCompletion { e -> if (e != null && e !is CancellationException) captureError = e }
            val text = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val v = newVoice(object : VoiceInput.Listener {
                        override fun onPartial(text: String) = onPartial(text)
                        override fun onFinal(text: String) { if (cont.isActive) cont.resume(text) }
                        override fun onLevel(value: Float) = onLevel(value)
                        override fun onError(error: VoiceError) {
                            if (!cont.isActive) return
                            when {
                                error == VoiceError.NOTHING_HEARD && zeroFrames >= SILENT_FRAMES ->
                                    cont.resumeWithException(Failure("mic_silent", "the recording is all zeros: Android gives silence to a service without the microphone type, or the SCO link carries no sound", context.getString(R.string.lite_mic_silent)))
                                error == VoiceError.NOTHING_HEARD -> cont.resume("")
                                captureError != null ->
                                    cont.resumeWithException(Failure("mic_record", "recording failed: ${captureError}", context.getString(R.string.lite_mic_record)))
                                else -> cont.resumeWithException(Failure("voice_" + error.name.lowercase(), "recogniser: $error"))
                            }
                        }
                    })
                    voice = v
                    cont.invokeOnCancellation { context.mainExecutor.execute { v.destroy() } }
                    v.start(frames)
                    if (stopRequested) v.stop() // "stop" came while the route was still coming up
                }
            }
            log("mic: ok via $d${if (legacy) " (legacy SCO)" else ""}, heard ${text.length} characters")
            text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Failure) {
            throw Failure(e.code, "${e.detail}; ${snapshot(watchAddress)}", e.watchText)
        } catch (e: Throwable) {
            throw Failure("mic_error", "$e; ${snapshot(watchAddress)}", context.getString(R.string.lite_mic_error))
        } finally {
            withContext(NonCancellable) {
                voice = null
                active = false
                if (legacy) runCatching { audio.stopLegacySco() }
                runCatching { audio.clear() }
                if (modeChanged) runCatching { if (audio.mode == AudioManager.MODE_IN_COMMUNICATION) audio.mode = savedMode }
            }
        }
    }

    /** The user is done speaking: the words so far become the final result. Remembered if the route is still coming up. */
    fun finish() {
        if (active) stopRequested = true
        context.mainExecutor.execute { voice?.stop() }
    }

    fun cancel() {
        context.mainExecutor.execute { voice?.destroy(); voice = null }
    }

    private suspend fun awaitRoute(route: CallAudio.Dev): Boolean {
        var waited = 0L
        while (waited <= routeWaitMs) {
            if (audio.currentDevice()?.id == route.id) return true
            delay(100)
            waited += 100
        }
        return false
    }

    private suspend fun awaitLegacy(): Boolean {
        var waited = 0L
        while (waited <= LEGACY_WAIT_MS) {
            if (audio.legacyScoOn) return true
            delay(100)
            waited += 100
        }
        return false
    }

    /** One line for the link log: the watch address, what the system offers for calls and the route now. */
    private fun snapshot(watchAddress: String?): String = runCatching {
        val all = audio.devices()
        val sco = all.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val others = all.filter { it.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        "watch=$watchAddress, SCO=${if (sco.isEmpty()) "none" else sco.joinToString { it.toString() }}, " +
            "other=${others.joinToString { CallAudio.typeName(it.type) }}, route=${audio.currentDevice() ?: "none"}, " +
            "mode=${audio.mode}, scoOn=${audio.legacyScoOn}, micPermission=${hasPermission()}"
    }.getOrElse { "state unavailable: $it" }

    companion object {
        const val NO_MIC = "no_mic"

        /** GigaAM is not downloaded on the phone. */
        const val NO_MODEL = "voice_no_model"

        /** 100 ms frames of exact zeros (2 s) after which the recording counts as silence. */
        const val SILENT_FRAMES = 20
        private const val LEGACY_WAIT_MS = 3_000L
    }
}
