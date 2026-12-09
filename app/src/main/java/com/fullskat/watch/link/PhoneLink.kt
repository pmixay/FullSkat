package com.fullskat.watch.link

import android.content.Context
import android.util.Log
import com.fullskat.core.FullSkatCore
import com.fullskat.core.link.WatchLink
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/** Where linking with the phone stands, for the watch's setup screen. */
sealed interface PhoneLinkState {
    /** Waiting for the phone: its Link a watch screen searches and offers the link. */
    data object Waiting : PhoneLinkState

    /** The phone offered; this watch asked and waits for its session. */
    data object Linking : PhoneLinkState

    /** Linked: this watch now has its own session and talks to the server by itself. */
    data object Linked : PhoneLinkState

    /** The phone said no ([code] is one of [WatchLink.Errors]); still waiting for its next offer. */
    data class Failed(val code: String) : PhoneLinkState
}

/**
 * The watch's half of linking (see [WatchLink]). The watch only waits: the phone's Link a watch screen searches for
 * it over the Wear OS data layer (Bluetooth, or Wi-Fi and the cloud) and offers the link; the watch asks back with its
 * device id, and the phone answers with the server and a session made for this watch. Nothing stays connected
 * afterwards. Messages arrive through [WatchLinkService].
 */
class PhoneLink(private val context: Context, private val core: FullSkatCore, private val deviceName: () -> String) {
    private val _state = MutableStateFlow<PhoneLinkState>(PhoneLinkState.Waiting)
    val state: StateFlow<PhoneLinkState> = _state.asStateFlow()

    private val messages get() = Wearable.getMessageClient(context)
    private var askedAt = 0L

    /**
     * The phone's link screen offers a link: ask that phone (once per offer burst, see [ASK_GAP_MS]). A linked watch
     * ignores offers: asking would make the phone replace its session (and announce a link) for nothing. To move it
     * to another account, unlink it first (Settings → Unlink this watch).
     */
    suspend fun onOffer(nodeId: String) {
        if (core.session.current().signedIn) return
        val now = System.currentTimeMillis()
        // The phone repeats its offer while it searches; one request at a time, so it makes one token for us.
        if (_state.value == PhoneLinkState.Linking && now - askedAt < ASK_GAP_MS) return
        askedAt = now
        _state.value = PhoneLinkState.Linking
        if (!request(nodeId)) _state.value = PhoneLinkState.Waiting
    }

    /** The phone sent the server and this watch's session: take them, say thanks, then catch up with the dialogs. */
    suspend fun onGrant(nodeId: String, bytes: ByteArray) {
        val grant = WatchLink.grant(bytes)
        if (grant == null) {
            _state.value = PhoneLinkState.Failed(WatchLink.Errors.SERVER)
            return
        }
        core.account.adopt(grant.endpoint, grant.session, core::useServer)
        _state.value = PhoneLinkState.Linked
        runCatching { messages.sendMessage(nodeId, WatchLink.LINKED, WatchLink.linkedBytes(deviceName())).await() }
        core.scope.launch { runCatching { core.sync.sync() } }
    }

    fun onError(bytes: ByteArray) {
        _state.value = PhoneLinkState.Failed(WatchLink.error(bytes))
    }

    /** Back to waiting once this watch is unlinked. */
    fun reset() {
        _state.value = PhoneLinkState.Waiting
    }

    private suspend fun request(nodeId: String): Boolean = try {
        val r = WatchLink.Request(core.session.deviceId(), deviceName(), signedIn = false)
        messages.sendMessage(nodeId, WatchLink.REQUEST, WatchLink.requestBytes(r)).await()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Could not answer the phone: ${e.message}")
        false
    }

    private companion object {
        const val TAG = "PhoneLink"

        /** Longer than the phone needs to get a token from its server and send it. */
        const val ASK_GAP_MS = 30_000L
    }
}
