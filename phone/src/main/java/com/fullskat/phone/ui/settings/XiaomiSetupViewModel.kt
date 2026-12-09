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
import com.fullskat.phone.R
import com.fullskat.phone.xiaomi.LiteBridgeService
import com.fullskat.phone.xiaomi.XiaomiBridge
import com.fullskat.phone.xiaomi.XiaomiException
import com.fullskat.phone.xiaomi.MiAccount
import com.fullskat.phone.xiaomi.MiFitnessLog
import com.fullskat.phone.xiaomi.MiPairingNotification
import com.fullskat.phone.xiaomi.MiPairingOverlay
import com.fullskat.phone.xiaomi.XiaomiStore
import com.fullskat.phone.xiaomi.hex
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
    val account: MiAccountState = MiAccountState(),
    /** Reading the key from Mi Fitness's log: whether that panel is open, and the reader's progress. */
    val miLogOpen: Boolean = false,
    val miLog: MiFitnessLog.State = MiFitnessLog.State(),
    /** The key in the field came from Mi Fitness's log. */
    val keyFromLog: Boolean = false,
    /** The wireless-debugging pairing code typed into FullSkat (Settings beside it, in split screen or a window). */
    val pairCode: String = "",
) {
    val keyValid: Boolean get() = XiaomiStore.parseKey(key) != null
}

/** "Get the key from my Mi account": the sign-in form, a captcha or verification on the way, and what it found. */
data class MiAccountState(
    val open: Boolean = false,
    val user: String = "",
    val password: String = "",
    val busy: Boolean = false,
    val captcha: ByteArray? = null,
    val captchaWrong: Boolean = false,
    val captchaText: String = "",
    val verifyUrl: String? = null,
    val verifyCookies: List<String> = emptyList(),
    val error: String? = null,
    val errorDetail: String? = null,
    val found: List<MiAccount.AccountWatch>? = null,
    /** The name of the watch whose key was filled in. */
    val used: String? = null,
)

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

    fun openMiLog(open: Boolean) {}
    fun readMiLog() {}
    fun setPairCode(text: String) {}
    fun pairWithCode() {}
    fun useLogKey(key: MiFitnessLog.LogKey) {}
    fun openAccount(open: Boolean) {}
    fun setAccountUser(text: String) {}
    fun setAccountPassword(text: String) {}
    fun setAccountCaptcha(text: String) {}
    fun signInToAccount() {}
    /** The browser view reached the end of the verification: its cookies for the account site, and the end URL. */
    fun accountVerified(cookies: String, endUrl: String?) {}
    fun cancelAccountVerification() {}
    /** Back from the "Display over other apps" settings: show the floating code box if it is now allowed. */
    fun overlayPermissionChanged() {}
    fun useAccountWatch(watch: MiAccount.AccountWatch) {}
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
            // The key stays in the field: the saved one, or what was entered last time before leaving the screen.
            key = saved?.key?.hex() ?: bridge.store.draft,
            linked = bridge.store.linked,
            bundled = XiaomiBridge.bundledRpk(context) != null,
        )
        refresh()
        viewModelScope.launch { bridge.status.collect { state = state.copy(bridge = it) } }
        viewModelScope.launch { bridge.log.collect { state = state.copy(log = it) } }
        viewModelScope.launch {
            var last: MiFitnessLog.Phase? = null
            app.miLog.state.collect { s ->
                state = state.copy(miLog = s)
                MiPairingOverlay.update(context, s)
                if (s.phase != last) {
                    last = s.phase
                    when (s.phase) {
                        MiFitnessLog.Phase.NEEDS_PAIRING -> MiPairingNotification.show(
                            context,
                            context.getString(if (s.error == "pairing") R.string.xm_log_err_pairing else R.string.xm_log_notif_body),
                        )
                        MiFitnessLog.Phase.DONE -> {
                            MiPairingNotification.cancel(context)
                            val selected = state.selected
                            val match = s.keys.firstOrNull { k -> selected != null && k.mac != null && MiAccount.sameAddress(selected, k.mac) }
                                ?: s.keys.firstOrNull { k -> k.mac != null && state.watches.any { MiAccount.sameAddress(it.address, k.mac) } }
                                ?: s.keys.takeIf { it.size == 1 || it.none { k -> k.mac != null } }?.firstOrNull()
                            if (match != null) useLogKey(match)
                        }
                        MiFitnessLog.Phase.FAILED, MiFitnessLog.Phase.IDLE -> MiPairingNotification.cancel(context)
                        else -> Unit
                    }
                }
            }
        }
        viewModelScope.launch { app.core.session.state.collect { state = state.copy(signedIn = it.signedIn) } }
        if (saved != null && !bridge.running && state.missingPermissions.isEmpty()) LiteBridgeService.start(context)
    }

    /** Permissions still needed: Bluetooth, the microphone, notifications (Android 13+). */
    private fun missing(): List<String> = buildList {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        // Finding this phone's own wireless debugging (for the key from Mi Fitness's log) is a local-network lookup.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }

    fun refresh() {
        val missing = missing()
        state = state.copy(missingPermissions = missing, watches = if (Manifest.permission.BLUETOOTH_CONNECT in missing) emptyList() else pairedWatches())
        if (state.selected == null) state.watches.singleOrNull()?.address?.let(::select)
    }

    /** A new key in the field: kept at once, and remembered for the chosen watch when it is a valid key. */
    private fun keyChanged(text: String, fromLog: Boolean) {
        state = state.copy(key = text, keyFromLog = fromLog)
        bridge.store.draft = text
        val key = XiaomiStore.parseKey(text) ?: return
        state.selected?.let { bridge.store.remember(it, key) }
    }

    @SuppressLint("MissingPermission") // only called once BLUETOOTH_CONNECT is granted
    private fun pairedWatches(): List<XiaomiWatchChoice> {
        val bonded: Set<BluetoothDevice> = runCatching { context.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices }.getOrNull().orEmpty()
        val all = bonded.map { XiaomiWatchChoice(it.address, runCatching { it.name }.getOrNull() ?: it.address) }
        val xiaomi = all.filter { XiaomiStore.NAME_PATTERN.matches(it.name) }
        return xiaomi.ifEmpty { all }.sortedBy { it.name }
    }

    override fun openMiLog(open: Boolean) {
        state = state.copy(miLogOpen = open)
        if (open) app.miLog.start() else app.miLog.stop()
    }

    override fun readMiLog() = app.miLog.start()

    override fun setPairCode(text: String) {
        state = state.copy(pairCode = text.filter(Char::isDigit).take(6))
    }

    override fun pairWithCode() {
        val code = state.pairCode
        if (code.length != 6) return
        state = state.copy(pairCode = "")
        app.miLog.pairingCode(code)
    }

    override fun useLogKey(key: MiFitnessLog.LogKey) {
        key.mac?.let { mac -> state.watches.firstOrNull { MiAccount.sameAddress(it.address, mac) } }?.let { state = state.copy(selected = it.address) }
        keyChanged(key.key, fromLog = true)
        state = state.copy(miLogOpen = false, account = state.account.copy(used = null))
    }

    override fun onCleared() {
        app.miLog.stop()
        MiPairingNotification.cancel(context)
        MiPairingOverlay.remove(context)
    }

    private var miAccount: MiAccount? = null

    private fun account(update: (MiAccountState) -> MiAccountState) {
        state = state.copy(account = update(state.account))
    }

    override fun openAccount(open: Boolean) = account { it.copy(open = open, error = null) }

    override fun setAccountUser(text: String) = account { it.copy(user = text.take(100), error = null) }

    override fun setAccountPassword(text: String) = account { it.copy(password = text.take(200), error = null) }

    override fun setAccountCaptcha(text: String) = account { it.copy(captchaText = text.take(12)) }

    override fun signInToAccount() {
        val a = state.account
        if (a.busy || a.user.isBlank() || a.password.isEmpty()) return
        val captcha = a.captchaText.trim().takeIf { a.captcha != null && it.isNotEmpty() }
        val client = miAccount?.takeIf { captcha != null } ?: MiAccount(bridge.store.miDeviceId).also { miAccount = it }
        account { it.copy(busy = true, error = null, errorDetail = null, found = null, used = null) }
        viewModelScope.launch { onSignIn(client, client.signIn(a.user, a.password, captcha)) }
    }

    override fun accountVerified(cookies: String, endUrl: String?) {
        val client = miAccount ?: return
        account { it.copy(verifyUrl = null, verifyCookies = emptyList(), busy = true) }
        viewModelScope.launch { onSignIn(client, client.finishVerification(cookies, endUrl)) }
    }

    override fun overlayPermissionChanged() {
        MiPairingOverlay.update(context, app.miLog.state.value)
    }

    override fun cancelAccountVerification() = account { it.copy(verifyUrl = null, verifyCookies = emptyList(), busy = false) }

    private suspend fun onSignIn(client: MiAccount, result: MiAccount.SignIn) {
        when (result) {
            MiAccount.SignIn.Done -> {
                account { it.copy(password = "", captcha = null, captchaText = "", captchaWrong = false) }
                findWatches(client)
            }
            is MiAccount.SignIn.Captcha -> account { it.copy(busy = false, captcha = result.image, captchaWrong = result.wrong, captchaText = "") }
            is MiAccount.SignIn.Verify -> account { it.copy(verifyUrl = result.url, verifyCookies = client.browserCookies()) }
            is MiAccount.SignIn.Failed -> account { it.copy(busy = false, error = result.code, errorDetail = result.detail) }
        }
    }

    /** Reads the account's watches and fills in the key of the chosen one (or of the paired watch that matches). */
    private suspend fun findWatches(client: MiAccount) {
        val country = java.util.Locale.getDefault().country.lowercase().ifEmpty { "ru" }
        val result = runCatching { client.watches(country) }.recoverCatching { e ->
            if (e is MiAccount.MiAccountException && e.code.startsWith("cloud_") && country != "ru") client.watches("ru") else throw e
        }
        result.onFailure { e ->
            val code = (e as? MiAccount.MiAccountException)?.code ?: "network"
            account { it.copy(busy = false, error = code, errorDetail = e.message) }
            return
        }
        val found = result.getOrThrow()
        account { it.copy(busy = false, found = found, error = if (found.isEmpty()) "no_watches" else null) }
        val selected = state.selected
        val match = found.firstOrNull { selected != null && MiAccount.sameAddress(selected, it.mac) }
            ?: found.firstOrNull { w -> state.watches.any { MiAccount.sameAddress(it.address, w.mac) } }
            ?: found.singleOrNull()
        if (match != null) useAccountWatch(match)
    }

    override fun useAccountWatch(watch: MiAccount.AccountWatch) {
        state.watches.firstOrNull { MiAccount.sameAddress(it.address, watch.mac) }?.let { state = state.copy(selected = it.address) }
        keyChanged(watch.key, fromLog = false)
        account { it.copy(used = watch.name, open = false) }
    }

    /** Choosing a watch fills in the key known for it, unless another valid key is already being entered. */
    override fun select(address: String) {
        state = state.copy(selected = address)
        val known = bridge.store.keyFor(address)
        val typed = XiaomiStore.parseKey(state.key)
        when {
            known != null && (typed == null || state.saved != null) -> state = state.copy(key = known.hex(), keyFromLog = false)
            typed != null && state.saved?.address.let { it == null || it == address } -> bridge.store.remember(address, typed)
            known == null && state.saved != null -> state = state.copy(key = "") // the saved watch's key is not this one's
        }
    }

    override fun setKey(text: String) = keyChanged(text.take(80), fromLog = false)

    /** Saves the watch and key and starts the link (the service keeps it in the background). */
    override fun connect() {
        val address = state.selected ?: return
        val key = XiaomiStore.parseKey(state.key) ?: return
        val name = state.watches.firstOrNull { it.address == address }?.name ?: address
        bridge.store.save(address, name, key)
        bridge.store.draft = ""
        state = state.copy(saved = bridge.store.watch, key = key.hex())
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
        // The key stays known: picking the watch again (or another one) fills it in.
        state = state.copy(saved = null, linked = false, key = state.selected?.let(bridge.store::keyFor)?.hex() ?: "")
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
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return
        @Suppress("DEPRECATION")
        runCatching { cdm.startObservingDevicePresence(address) }.onFailure { bridge.log("presence: $it") }
    }
}
