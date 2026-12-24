package com.fullskat.phone.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fullskat.core.link.WatchLink
import com.fullskat.core.net.ApiException
import com.fullskat.core.net.Device
import com.fullskat.core.net.Prefs
import com.fullskat.core.session.SessionState
import com.fullskat.phone.speech.ModelState
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.wear.LinkEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Settings, the model picker and the account: preferences go through sync, so the watch gets them too. */
class SettingsViewModel(private val app: PhoneContainer) : ViewModel() {
    private val core = app.core
    val session: StateFlow<SessionState?> = core.session.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** GigaAM, the phone's speech model: download, progress, delete (it runs in the app's scope, not this screen's). */
    val speechModel: StateFlow<ModelState> = app.speechModel.state
    fun downloadSpeechModel() = app.speechModel.download()
    fun cancelSpeechModel() = app.speechModel.cancel()
    fun deleteSpeechModel() = app.speechModel.delete()

    /** The Xiaomi or Redmi watch this phone serves, if any: its name and whether it works (Link a device shows more). */
    val xiaomiStatus: StateFlow<com.fullskat.phone.xiaomi.XiaomiBridge.Status> = app.xiaomi.status
    val xiaomiWatch: String? get() = app.xiaomi.store.watch?.name
    val xiaomiLinked: Boolean get() = app.xiaomi.store.linked

    /** The ESP32 board that types code on a computer, if one is set up. */
    val keyboardBoard: StateFlow<com.fullskat.phone.keyboard.KeyboardStore.Board?> = app.keyboard.board

    /** The server's address as the user chose it, without the scheme. */
    val serverAddress: String get() = core.api.endpoint?.url?.removePrefix("https://").orEmpty()

    /** Asks the server again for models, providers and usage (the rings go stale). */
    fun refresh() = viewModelScope.launch { core.account.refresh() }

    /** [model] null (or the server default) means "the server's default". */
    fun setModel(model: String?) = viewModelScope.launch {
        val default = session.value?.info?.model
        if (model == null || model == default) core.sync.putPrefs(Prefs(), clear = setOf("model"))
        else core.sync.putPrefs(Prefs(model = model))
    }

    fun setEffort(effort: String?) = viewModelScope.launch {
        if (effort == null) core.sync.putPrefs(Prefs(), clear = setOf("effort")) else core.sync.putPrefs(Prefs(effort = effort))
    }

    /** Brief answers on or off for the account (the server adds "Keep your answers brief." to the system prompt). */
    fun setBrief(on: Boolean) = viewModelScope.launch { core.sync.putPrefs(Prefs(brief = on)) }

    /** Photos taken in the app also go to the gallery (Pictures/FullSkat); this phone only, on by default. */
    val saveToGallery: StateFlow<Boolean> = app.photoPrefs.saveToGallery
    fun setSaveToGallery(on: Boolean) = app.photoPrefs.setSaveToGallery(on)




    /** Unlinks this phone on the server and forgets the account here; the app returns to onboarding. */
    fun signOut() = viewModelScope.launch { core.account.signOut() }
}

/** The link-the-watch screen: no code, the phone finds its watch over the data layer and sends it a session. */
sealed interface LinkState {
    /**
     * Searching: the phone tells every connected watch, again every few seconds, until one asks back. [noAnswer]: a
     * watch is connected but FullSkat on it has not answered for a while (not open, not installed, another build).
     */
    data class Searching(val noAnswer: Boolean = false) : LinkState

    /** Nobody to tell (still searching): [reason] is one of WatchLink.Reach. */
    data class NoWatch(val reason: String = WatchLink.Reach.NOT_CONNECTED) : LinkState

    /** A watch asked; the phone gets its token from the server and sends it. */
    data class Waiting(val watchName: String = "") : LinkState
    data class Linked(val name: String) : LinkState

    /** [code] is one of WatchLink.Errors. */
    data class Failed(val code: String, val message: String = "") : LinkState
}

/** The linking code another device (a phone, a tablet) signs in with. */
sealed interface CodeState {
    data object Loading : CodeState

    /** [code] is valid until [expiresAt] (System.currentTimeMillis). */
    data class Shown(val code: String, val expiresAt: Long) : CodeState
    data object Expired : CodeState
    data class Failed(val offline: Boolean, val message: String = "") : CodeState
}

/**
 * Linking a device to this account, two ways at once while the screen is open: a linking code any device with the
 * app enters (with the server's address) at sign-in, and the Wear OS watch nearby found without a code.
 */
class LinkViewModel(private val app: PhoneContainer) : ViewModel() {
    var state by mutableStateOf<LinkState>(LinkState.Searching())
        private set
    var code by mutableStateOf<CodeState>(CodeState.Loading)
        private set

    /** The device that signed in with the code. */
    var joined by mutableStateOf<Device?>(null)
        private set

    /** The address the new device enters. */
    val serverUrl: String get() = app.core.api.endpoint?.url.orEmpty()

    /** The pin of a self-signed server's certificate: the new device shows its fingerprint to compare. */
    val serverPin: String? get() = app.core.api.endpoint?.pin

    private var attempt: Job? = null
    private var codeJob: Job? = null

    /** The code last shown, kept until it is used or runs out, so the page shows the same one each time it opens. */
    private val codes = app.appContext.getSharedPreferences("link_code", android.content.Context.MODE_PRIVATE)

    init {
        viewModelScope.launch {
            app.watchLinker.events.collect { e ->
                state = when (e) {
                    is LinkEvent.Linking -> LinkState.Waiting(e.nodeName)
                    is LinkEvent.Linked -> LinkState.Linked(e.name)
                    is LinkEvent.Failed -> LinkState.Failed(e.code, e.message)
                }
                // A watch asked: stop offering, so it gets exactly one token.
                attempt?.cancel()
                if (e is LinkEvent.Linked) codeJob?.cancel()
            }
        }
        link()
        showCode()
    }

    private val searching: Boolean get() = state is LinkState.Searching || state is LinkState.NoWatch

    /**
     * Searches while the screen is open: offers the link to every connected watch every few seconds until one asks
     * back (the watch app only waits for this). A request stops the search; so do the screen closing and a failure.
     */
    fun link() {
        attempt?.cancel()
        state = LinkState.Searching()
        attempt = viewModelScope.launch {
            var unanswered = 0L
            while (searching) {
                val offer = app.watchLinker.offer()
                if (!searching) break
                if (offer.told == 0) {
                    unanswered = 0
                    state = LinkState.NoWatch(offer.reason ?: WatchLink.Reach.NOT_CONNECTED)
                } else {
                    state = LinkState.Searching(noAnswer = unanswered >= NO_ANSWER_MS)
                    unanswered += OFFER_EVERY_MS
                }
                delay(OFFER_EVERY_MS)
            }
        }
    }

    /**
     * The code from last time if it still works (not used, not run out), else a new one. A code used while the page
     * was closed shows as a device that was not there when it was made: then a new one is made.
     */
    private fun showCode() {
        val saved = codes.getString(CODE, null)
        val until = codes.getLong(UNTIL, 0)
        val known = codes.getStringSet(KNOWN, null)?.toSet()
        if (saved == null || known == null || until - System.currentTimeMillis() < MIN_LEFT_MS) return newCode()
        codeJob?.cancel()
        code = CodeState.Loading
        codeJob = viewModelScope.launch {
            val used = try {
                app.core.account.devices().any { it.id !in known && !it.current }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                false // offline: show it anyway, it may still work
            }
            if (used) {
                forgetCode()
                newCode()
            } else {
                watch(CodeState.Shown(saved, until), known)
            }
        }
    }

    /**
     * A new linking code (the previous one stops working), then watches the account's devices until one that was not
     * there before appears: the device that entered the code. A code that runs out is replaced by itself.
     */
    fun newCode() {
        codeJob?.cancel()
        code = CodeState.Loading
        codeJob = viewModelScope.launch {
            val known: Set<String>
            val shown: CodeState.Shown
            try {
                known = app.core.account.devices().map { it.id }.toSet()
                val c = app.core.account.createLinkCode()
                shown = CodeState.Shown(c.code, System.currentTimeMillis() + c.expiresInSec * 1000L)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                code = CodeState.Failed(offline = e is ApiException.Network, message = e.message.orEmpty())
                return@launch
            }
            codes.edit().putString(CODE, shown.code).putLong(UNTIL, shown.expiresAt).putStringSet(KNOWN, known).apply()
            watch(shown, known)
        }
    }

    private suspend fun watch(shown: CodeState.Shown, known: Set<String>) {
        code = shown
        while (System.currentTimeMillis() < shown.expiresAt) {
            delay(POLL_MS)
            val fresh = try {
                app.core.account.devices().firstOrNull { it.id !in known && !it.current }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                null // offline for a moment: look again
            }
            if (fresh != null) {
                forgetCode() // used up on the server: the next visit makes a new one
                joined = fresh
                attempt?.cancel()
                return
            }
        }
        // Ran out unused: a new one in its place, without asking.
        viewModelScope.launch { newCode() }
    }

    private fun forgetCode() = codes.edit().clear().apply()

    internal fun show(state: LinkState, code: CodeState = CodeState.Shown("48207316", System.currentTimeMillis() + 9 * 60_000L), joined: Device? = null) {
        attempt?.cancel()
        codeJob?.cancel()
        this.state = state
        this.code = code
        this.joined = joined
    }

    private companion object {
        const val OFFER_EVERY_MS = 4_000L

        /** A FullSkat watch answers an offer within a second or two. */
        const val NO_ANSWER_MS = 16_000L

        /** How often the account's devices are checked for the one that used the code. */
        const val POLL_MS = 3_000L

        /** A saved code with less time left than this is not shown again: there would be no time to type it. */
        const val MIN_LEFT_MS = 90_000L

        const val CODE = "code"
        const val UNTIL = "until"
        const val KNOWN = "known"
    }
}

sealed interface DevicesState {
    data object Loading : DevicesState
    data class Loaded(val devices: List<Device>) : DevicesState
    data object Offline : DevicesState
}

class DevicesViewModel(private val app: PhoneContainer) : ViewModel() {
    var state by mutableStateOf<DevicesState>(DevicesState.Loading)
        private set
    var unlinkFailed by mutableStateOf(false)
        private set

    init {
        load()
    }

    fun load() = viewModelScope.launch {
        if (state !is DevicesState.Loaded) state = DevicesState.Loading
        state = try {
            // this phone first, then the most recently seen
            DevicesState.Loaded(app.core.account.devices().sortedWith(compareByDescending<Device> { it.current }.thenByDescending { it.lastSeen }))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            DevicesState.Offline
        }
    }

    fun unlink(device: Device) = viewModelScope.launch {
        unlinkFailed = try {
            app.core.account.unlink(device.id)
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            true
        }
        load()
    }

    fun dismissError() {
        unlinkFailed = false
    }

    internal fun show(state: DevicesState) {
        this.state = state
    }
}
