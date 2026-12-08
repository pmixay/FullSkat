package com.fullskat.phone.ui.settings

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.xiaomi.LiteBridgeService
import com.fullskat.phone.xiaomi.XiaomiBridge
import com.fullskat.phone.xiaomi.XiaomiException
import com.fullskat.phone.xiaomi.XiaomiStore
import kotlinx.coroutines.launch

/** A Bluetooth-paired Xiaomi watch the user can pick. */
data class XiaomiWatchChoice(val address: String, val name: String)

/** What the Xiaomi steps show; [bridge] is the live link status. */
data class XiaomiSetupState(
    val missingPermissions: List<String> = emptyList(),
    val watches: List<XiaomiWatchChoice> = emptyList(),
    val selected: String? = null,
    val key: String = "",
    val saved: XiaomiStore.Watch? = null,
    val bridge: XiaomiBridge.Status = XiaomiBridge.Status(),
    val bundled: Boolean = true,
    val installError: String? = null,
    val linked: Boolean = false,
    val signedIn: Boolean = true,
    val log: List<String> = emptyList(),
) {
    val keyValid: Boolean get() = XiaomiStore.parseKey(key) != null
}

/** What the Xiaomi steps can do (the view model; a stub in screenshot tests). */
interface XiaomiActions {
    fun select(address: String)
    fun setKey(text: String)
    fun connect()
    fun retry()
    fun install()
    fun link()
    fun unlink()
    fun forget()
}

/** The Xiaomi HyperOS branch of Install the watch app: pair and key, connect, install FullSkat Lite, link. */
class XiaomiSetupViewModel(private val app: PhoneContainer) : ViewModel(), XiaomiActions {
    private val context: Context = app.appContext
    private val bridge = app.xiaomi

    var state by mutableStateOf(XiaomiSetupState())
        private set

    init {
        val saved = bridge.store.watch
        state = state.copy(
            saved = saved,
            selected = saved?.address,
            linked = bridge.store.linked,
            bundled = XiaomiBridge.bundledRpk(context) != null,
        )
        refresh()
        viewModelScope.launch { bridge.status.collect { state = state.copy(bridge = it) } }
        viewModelScope.launch { bridge.log.collect { state = state.copy(log = it) } }
        viewModelScope.launch { app.core.session.state.collect { state = state.copy(signedIn = it.signedIn) } }
        if (saved != null && !bridge.running && state.missingPermissions.isEmpty()) LiteBridgeService.start(context)
    }

    /** Permissions still needed: Bluetooth (Android 12+), the microphone, notifications (Android 13+). */
    private fun missing(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }

    fun refresh() {
        val missing = missing()
        state = state.copy(missingPermissions = missing, watches = if (Manifest.permission.BLUETOOTH_CONNECT in missing) emptyList() else pairedWatches())
        if (state.selected == null) state = state.copy(selected = state.watches.singleOrNull()?.address)
    }

    @SuppressLint("MissingPermission") // only called once BLUETOOTH_CONNECT is granted
    private fun pairedWatches(): List<XiaomiWatchChoice> {
        val bonded: Set<BluetoothDevice> = runCatching { context.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices }.getOrNull().orEmpty()
        val all = bonded.map { XiaomiWatchChoice(it.address, runCatching { it.name }.getOrNull() ?: it.address) }
        val xiaomi = all.filter { XiaomiStore.NAME_PATTERN.matches(it.name) }
        return xiaomi.ifEmpty { all }.sortedBy { it.name }
    }

    override fun select(address: String) {
        state = state.copy(selected = address)
    }

    override fun setKey(text: String) {
        state = state.copy(key = text.take(80))
    }

    /** Saves the watch and key and starts the link (the service keeps it in the background). */
    override fun connect() {
        val address = state.selected ?: return
        val key = XiaomiStore.parseKey(state.key) ?: return
        val name = state.watches.firstOrNull { it.address == address }?.name ?: address
        bridge.store.save(address, name, key)
        state = state.copy(saved = bridge.store.watch, key = "")
        LiteBridgeService.start(context)
        bridge.reconnect()
    }

    override fun retry() {
        LiteBridgeService.start(context)
        bridge.reconnect()
    }

    override fun install() {
        val rpk = XiaomiBridge.bundledRpk(context) ?: return
        state = state.copy(installError = null)
        viewModelScope.launch {
            try {
                bridge.install(rpk)
                if (state.signedIn) link()
            } catch (e: XiaomiException) {
                state = state.copy(installError = e.code)
            } catch (e: Exception) {
                state = state.copy(installError = e.message ?: "error")
            }
        }
    }

    override fun link() {
        bridge.store.linked = true
        state = state.copy(linked = true)
        bridge.pushState()
    }

    override fun unlink() {
        bridge.store.linked = false
        state = state.copy(linked = false)
        bridge.pushState()
    }

    /** Forgets the watch: the link and the service stop. */
    override fun forget() {
        LiteBridgeService.stop(context)
        bridge.stop()
        bridge.store.forget()
        state = state.copy(saved = null, linked = false, key = "")
    }

    /**
     * Asks the system to associate the watch with FullSkat as a companion device (one confirmation dialog), so it may
     * start the link in the background when the watch comes near. [launch] shows the system's dialog.
     */
    fun associate(launch: (IntentSender) -> Unit) {
        val address = bridge.store.watch?.address ?: return
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return
        val known = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) cdm.myAssociations.any { it.deviceMacAddress?.toString().equals(address, true) }
            else @Suppress("DEPRECATION") cdm.associations.any { it.equals(address, true) }
        }.getOrDefault(false)
        if (known) return observe(address)
        val request = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(address).build())
            .setSingleDevice(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cdm.associate(request, context.mainExecutor, object : CompanionDeviceManager.Callback() {
                    override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)
                    override fun onAssociationCreated(associationInfo: AssociationInfo) = observe(address)
                    override fun onFailure(error: CharSequence?) = bridge.log("companion association failed: $error")
                })
            } else {
                @Suppress("DEPRECATION")
                cdm.associate(request, object : CompanionDeviceManager.Callback() {
                    @Deprecated("Deprecated in Java")
                    override fun onDeviceFound(chooserLauncher: IntentSender) = launch(chooserLauncher)
                    override fun onFailure(error: CharSequence?) = bridge.log("companion association failed: $error")
                }, null)
            }
        }.onFailure { bridge.log("companion association unavailable: $it") }
    }

    /** After the user confirmed the association: follow the watch's presence. */
    fun associated() {
        bridge.store.watch?.address?.let(::observe)
    }

    private fun observe(address: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return
        @Suppress("DEPRECATION")
        runCatching { cdm.startObservingDevicePresence(address) }.onFailure { bridge.log("presence: $it") }
    }
}
