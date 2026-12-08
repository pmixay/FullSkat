package com.fullskat.phone.xiaomi

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.ParcelFileDescriptor
import com.fullskat.phone.ui.chat.VoiceError
import com.fullskat.phone.ui.chat.VoiceInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.sqrt

/**
 * The watch's microphone, the way calls use it: a Xiaomi watch is a Bluetooth hands-free headset of the phone, so the
 * phone opens its call audio (SCO) and records through it, as the dialer and the system recorder do. Speech is
 * recognised on the phone (Android's recogniser, as in the phone app's own dictation); only the words go to the
 * watch. On Android 13+ the phone records the headset itself and hands the recogniser the sound (and the voice level
 * for the watch's ring); before that the recogniser records, following the call audio route.
 */
class HeadsetMic(private val context: Context) {
    class Failure(val code: String) : Exception(code)

    private val audio = context.getSystemService(AudioManager::class.java)
    @Volatile private var voice: VoiceInput? = null
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var pipe: ParcelFileDescriptor? = null

    /**
     * Listens once: [onPartial] with the words so far, [onLevel] 0..1; returns the final text ("" when nothing was
     * heard). Throws [Failure] ("no_mic" when the watch's call audio is not available, else a recogniser error).
     */
    suspend fun listen(watchAddress: String?, locale: Locale, onPartial: (String) -> Unit, onLevel: (Float) -> Unit): String {
        val device = route(watchAddress) ?: throw Failure(NO_MIC)
        try {
            if (!awaitRoute(device)) throw Failure(NO_MIC)
            val source = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) startRecording(device, onLevel) else null
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val v = VoiceInput(context, object : VoiceInput.Listener {
                        override fun onPartial(text: String) = onPartial(text)
                        override fun onFinal(text: String) { if (cont.isActive) cont.resume(text) }
                        override fun onLevel(value: Float) { if (source == null) onLevel(value) }
                        override fun onError(error: VoiceError) {
                            if (!cont.isActive) return
                            if (error == VoiceError.NOTHING_HEARD) cont.resume("") else cont.resumeWithException(Failure("voice_" + error.name.lowercase()))
                        }
                    })
                    voice = v
                    v.start(locale, source)
                    cont.invokeOnCancellation { context.mainExecutor.execute { v.destroy() } }
                }
            }
        } finally {
            voice = null
            stopRecording()
            unroute()
        }
    }

    /** The user is done speaking: the words so far become the final result. */
    fun finish() {
        stopRecording() // end of the sound: the recogniser finishes with what it heard
        context.mainExecutor.execute { voice?.stop() }
    }

    fun cancel() {
        stopRecording()
        context.mainExecutor.execute { voice?.destroy(); voice = null }
    }

    // --- Call audio route ---

    private class Route(val device: AudioDeviceInfo?)

    @Suppress("DEPRECATION")
    private fun route(address: String?): Route? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val scos = audio.availableCommunicationDevices.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            val d = scos.firstOrNull { address != null && it.address.equals(address, ignoreCase = true) }
                ?: scos.firstOrNull { it.productName?.toString()?.contains("watch", ignoreCase = true) == true }
                ?: scos.singleOrNull()
                ?: return null
            return if (audio.setCommunicationDevice(d)) Route(d) else null
        }
        if (!audio.isBluetoothScoAvailableOffCall) return null
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        audio.startBluetoothSco()
        audio.isBluetoothScoOn = true
        return Route(null)
    }

    @Suppress("DEPRECATION")
    private suspend fun awaitRoute(route: Route): Boolean {
        repeat(40) {
            val up = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.communicationDevice?.id == route.device?.id else audio.isBluetoothScoOn
            if (up) {
                delay(300) // the SCO link carries sound a moment after it is reported
                return true
            }
            delay(100)
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun unroute() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audio.clearCommunicationDevice()
        } else {
            audio.isBluetoothScoOn = false
            audio.stopBluetoothSco()
            audio.mode = AudioManager.MODE_NORMAL
        }
    }

    // --- Own recording (Android 13+) ---

    @SuppressLint("MissingPermission") // RECORD_AUDIO is checked before the bridge offers the mic
    private fun startRecording(route: Route, onLevel: (Float) -> Unit): ParcelFileDescriptor? {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE))
        }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED } ?: return null
        route.device?.let { rec.preferredDevice = it }
        val (read, write) = ParcelFileDescriptor.createPipe()
        recorder = rec
        pipe = write
        rec.startRecording()
        Thread({
            val out = ParcelFileDescriptor.AutoCloseOutputStream(write)
            val buf = ShortArray(RATE / 20) // 50 ms
            val bytes = ByteArray(buf.size * 2)
            try {
                while (recorder === rec) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) break
                    var sum = 0.0
                    for (i in 0 until n) {
                        val s = buf[i].toInt()
                        sum += (s * s).toDouble()
                        bytes[2 * i] = s.toByte()
                        bytes[2 * i + 1] = (s shr 8).toByte()
                    }
                    onLevel((sqrt(sum / n) / 3000.0).toFloat().coerceIn(0f, 1f))
                    out.write(bytes, 0, n * 2)
                }
            } catch (_: Exception) {
                // the recogniser closed its end
            } finally {
                runCatching { out.close() }
            }
        }, "fullskat-headset").start()
        return read
    }

    private fun stopRecording() {
        val rec = recorder ?: return
        recorder = null
        runCatching { rec.stop() }
        rec.release()
        pipe = null
    }

    companion object {
        const val NO_MIC = "no_mic"
        private const val RATE = 16_000
    }
}
