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

class LinkViewModel(private val app: PhoneContainer) : ViewModel() {
    var state by mutableStateOf<LinkState>(LinkState.Searching())
        private set
    private var attempt: Job? = null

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
            }
        }
        link()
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

    internal fun show(state: LinkState) {
        attempt?.cancel()
        this.state = state
    }

    private companion object {
        const val OFFER_EVERY_MS = 4_000L

        /** A FullSkat watch answers an offer within a second or two. */
        const val NO_ANSWER_MS = 16_000L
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
