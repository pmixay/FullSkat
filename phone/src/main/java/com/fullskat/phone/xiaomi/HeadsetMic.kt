package com.fullskat.phone.xiaomi

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import com.fullskat.core.audio.AudioCapture
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.ui.chat.VoiceError
import com.fullskat.phone.ui.chat.VoiceInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The watch's microphone, the way calls use it: a Xiaomi watch is a Bluetooth hands-free headset of the phone, so the
 * phone opens its call audio (SCO) and records through it, as the dialer and the system recorder do. Speech is
 * recognised on the phone by GigaAM-v4 (as in the phone app's dictation; downloaded in Settings); only the words go to
 * the watch.
 */
class HeadsetMic(private val context: Context) {
    class Failure(val code: String) : Exception(code)

    private val audio = context.getSystemService(AudioManager::class.java)
    @Volatile private var voice: VoiceInput? = null

    /**
     * Listens once: [onPartial] with the words so far, [onLevel] 0..1; returns the final text ("" when nothing was
     * heard). Throws [Failure] ("no_mic" when the watch's call audio is not available, else a recogniser error).
     */
    suspend fun listen(watchAddress: String?, onPartial: (String) -> Unit, onLevel: (Float) -> Unit): String {
        if (!PhoneApp.container(context).speech.available) throw Failure(NO_MODEL)
        val device = route(watchAddress) ?: throw Failure(NO_MIC)
        try {
            if (!awaitRoute(device)) throw Failure(NO_MIC)
            val frames = AudioCapture(MediaRecorder.AudioSource.VOICE_COMMUNICATION, device.device).frames()
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val v = VoiceInput(context, object : VoiceInput.Listener {
                        override fun onPartial(text: String) = onPartial(text)
                        override fun onFinal(text: String) { if (cont.isActive) cont.resume(text) }
                        override fun onLevel(value: Float) = onLevel(value)
                        override fun onError(error: VoiceError) {
                            if (!cont.isActive) return
                            if (error == VoiceError.NOTHING_HEARD) cont.resume("") else cont.resumeWithException(Failure("voice_" + error.name.lowercase()))
                        }
                    })
                    voice = v
                    v.start(frames)
                    cont.invokeOnCancellation { context.mainExecutor.execute { v.destroy() } }
                }
            }
        } finally {
            voice = null
            unroute()
        }
    }

    /** The user is done speaking: the words so far become the final result. */
    fun finish() {
        context.mainExecutor.execute { voice?.stop() }
    }

    fun cancel() {
        context.mainExecutor.execute { voice?.destroy(); voice = null }
    }

    // --- Call audio route ---

    private class Route(val device: AudioDeviceInfo?)

    private fun route(address: String?): Route? {
        val scos = audio.availableCommunicationDevices.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val d = scos.firstOrNull { address != null && it.address.equals(address, ignoreCase = true) }
            ?: scos.firstOrNull { it.productName?.toString()?.contains("watch", ignoreCase = true) == true }
            ?: scos.singleOrNull()
            ?: return null
        return if (audio.setCommunicationDevice(d)) Route(d) else null
    }

    private suspend fun awaitRoute(route: Route): Boolean {
        repeat(40) {
            if (audio.communicationDevice?.id == route.device?.id) {
                delay(300) // the SCO link carries sound a moment after it is reported
                return true
            }
            delay(100)
        }
        return false
    }

    private fun unroute() {
        audio.clearCommunicationDevice()
    }

    companion object {
        const val NO_MIC = "no_mic"

        /** GigaAM is not downloaded on the phone. */
        const val NO_MODEL = "voice_no_model"
    }
}
