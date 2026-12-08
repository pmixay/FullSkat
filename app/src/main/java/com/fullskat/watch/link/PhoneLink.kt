package com.fullskat.watch.link

import android.content.Context
import android.util.Log
import com.fullskat.core.FullSkatCore
import com.fullskat.core.link.WatchLink
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/** Where linking with the phone stands, for the watch's setup screen. */
sealed interface PhoneLinkState {
    /** Looking for the phone, or waiting for its answer. */
    data object Asking : PhoneLinkState

    /** No phone with FullSkat can be reached (not installed, or the watch is not connected to it). */
    data object NoPhone : PhoneLinkState

    /** Linked: this watch now has its own session and talks to the server by itself. */
    data object Linked : PhoneLinkState

    /** The phone said no: [code] is one of [WatchLink.Errors]. */
    data class Failed(val code: String) : PhoneLinkState
}

/**
 * The watch's half of linking (see [WatchLink]): it asks the phone over the Wear OS data layer (Bluetooth, or Wi-Fi
 * and the cloud), and the phone answers with the server and a session made for this watch. Nothing stays connected
 * afterwards. Messages arrive through [WatchLinkService].
 */
class PhoneLink(private val context: Context, private val core: FullSkatCore, private val deviceName: () -> String) {
    private val _state = MutableStateFlow<PhoneLinkState>(PhoneLinkState.Asking)
    val state: StateFlow<PhoneLinkState> = _state.asStateFlow()

    private val messages get() = Wearable.getMessageClient(context)

    /** Asks every reachable phone with FullSkat for a session; the answer comes back as a message. */
    suspend fun ask() {
        _state.value = PhoneLinkState.Asking
        val phones = try {
            Wearable.getCapabilityClient(context)
                .getCapability(WatchLink.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "No Wear OS data layer: ${e.message}")
            emptySet()
        }
        var sent = 0
        for (phone in phones) if (request(phone.id)) sent++
        if (sent == 0) _state.value = PhoneLinkState.NoPhone
    }

    /** The phone's link screen offers a link: ask that phone. */
    suspend fun onOffer(nodeId: String) {
        _state.value = PhoneLinkState.Asking
        if (!request(nodeId)) _state.value = PhoneLinkState.NoPhone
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

    /** Back to the start once this watch is unlinked, so the setup screen asks afresh. */
    fun reset() {
        _state.value = PhoneLinkState.Asking
    }

    private suspend fun request(nodeId: String): Boolean = try {
        val r = WatchLink.Request(core.session.deviceId(), deviceName())
        messages.sendMessage(nodeId, WatchLink.REQUEST, WatchLink.requestBytes(r)).await()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Could not ask the phone: ${e.message}")
        false
    }

    private companion object {
        const val TAG = "PhoneLink"
    }
}
