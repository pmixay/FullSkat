package com.fullskat.phone.xiaomi

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The watch as a Bluetooth hands-free headset (HFP): voice recognition, and whether its sound (SCO) is really up. A
 * seam over [BluetoothHeadset], so the microphone's logic runs in JVM tests.
 */
interface WatchHeadset {
    /** Finds the watch among the connected headsets. Null when found, else why not. [release] in any case. */
    suspend fun find(address: String?): String?

    /** The headset supports voice recognition started by the phone. */
    val voiceSupported: Boolean

    /** Starts voice recognition, which opens the sound; false: refused (also while earlier sound is still closing). */
    fun startVoice(): Boolean
    fun stopVoice()

    /** Whether the watch's sound link is up; null when Bluetooth does not say (the watch was not found). */
    val audioOn: Boolean?
    fun release()
}

@SuppressLint("MissingPermission") // without BLUETOOTH_CONNECT these throw SecurityException, which HeadsetMic handles
class SystemWatchHeadset(private val context: Context) : WatchHeadset {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    @Volatile private var proxy: BluetoothHeadset? = null
    @Volatile private var device: BluetoothDevice? = null

    override suspend fun find(address: String?): String? {
        val a = adapter ?: return "no Bluetooth"
        val bound = CompletableDeferred<BluetoothHeadset>()
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, p: BluetoothProfile) {
                // Too late (the wait below is over): nobody else would close it.
                if (!bound.complete(p as BluetoothHeadset)) a.closeProfileProxy(BluetoothProfile.HEADSET, p)
            }
            override fun onServiceDisconnected(profile: Int) { proxy = null }
        }
        if (!a.getProfileProxy(context, listener, BluetoothProfile.HEADSET)) return "no headset service"
        withTimeoutOrNull(BIND_MS) { bound.await() }
        bound.cancel()
        @Suppress("OPT_IN_USAGE")
        val p = (if (bound.isCancelled) null else bound.getCompleted()) ?: return "the headset service did not answer"
        proxy = p
        val all = p.connectedDevices
        device = pickWatch(all, address, { it.address }, { it.name.orEmpty() })
        return if (device != null) null
        else if (all.isEmpty()) "no headset is connected for calls"
        else "none of the connected headsets is the watch: ${all.joinToString { "'${it.name}' ${it.address}" }}"
    }

    override val voiceSupported: Boolean get() = with(device) { this != null && proxy?.isVoiceRecognitionSupported(this) == true }
    override fun startVoice(): Boolean = with(device) { this != null && proxy?.startVoiceRecognition(this) == true }
    override fun stopVoice() { device?.let { proxy?.stopVoiceRecognition(it) } }
    override val audioOn: Boolean? get() = device?.let { d -> runCatching { proxy?.isAudioConnected(d) }.getOrNull() }

    override fun release() {
        device = null
        proxy?.let { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        proxy = null
    }

    private companion object {
        const val BIND_MS = 1_500L
    }
}

/** The watch among [all]: by its address, else a name with "watch", else the only one. Never a guess between several. */
internal fun <T> pickWatch(all: List<T>, address: String?, addressOf: (T) -> String, nameOf: (T) -> String): T? =
    all.firstOrNull { address != null && addressOf(it).equals(address, ignoreCase = true) }
        ?: all.firstOrNull { nameOf(it).contains("watch", ignoreCase = true) }
        ?: all.singleOrNull()
