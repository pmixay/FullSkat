package com.fullskat.phone.wear

import android.content.Context
import android.util.Log
import com.fullskat.core.link.WatchLink
import com.fullskat.core.net.ApiException
import com.fullskat.core.net.DeviceKind
import com.fullskat.phone.PhoneContainer
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.tasks.await

/** What happened while linking a watch, for the link screen. */
sealed interface LinkEvent {
    /** The watch asked; the phone is getting its token. */
    data class Linking(val nodeName: String) : LinkEvent

    /** The watch took its session ([name]: what it calls itself). */
    data class Linked(val name: String) : LinkEvent

    /** It could not: [code] is one of [WatchLink.Errors]; [message] what the server said, if anything. */
    data class Failed(val code: String, val message: String = "") : LinkEvent
}

/**
 * The phone's half of linking a watch over the data layer (see [WatchLink]). The listener service hands requests
 * to [grant]; the link screen calls [offer] and follows [events].
 */
class WatchLinker(private val context: Context, private val app: PhoneContainer) {
    private val _events = MutableSharedFlow<LinkEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<LinkEvent> = _events.asSharedFlow()

    private val messages get() = Wearable.getMessageClient(context)

    /** Who [offer] told: by the FullSkat capability, or (no capability seen) every connected node. */
    data class Offer(val told: Int, val byCapability: Boolean, val reason: String? = null, val connected: List<String> = emptyList())

    /**
     * Tells the watches they can be linked; each FullSkat watch answers with a request. Watches that advertise the
     * FullSkat capability are told first; when none does (the capability has not reached the phone yet, or the app on
     * the watch is from another build), every connected node is told anyway: a FullSkat watch still answers, anything
     * else ignores it. [Offer.reason] (a [WatchLink.Reach]) says why nobody could be told.
     */
    suspend fun offer(): Offer {
        val connected = try {
            Wearable.getNodeClient(context).connectedNodes.await().toList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "No Wear OS data layer: ${e.message}")
            return Offer(0, false, WatchLink.Reach.NO_WEAR_API) // no Play services / Wear OS app on this phone
        }
        val capable = try {
            Wearable.getCapabilityClient(context)
                .getCapability(WatchLink.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes.toList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        Log.i(TAG, "Connected: ${connected.map { it.displayName }}, with FullSkat: ${capable.map { it.displayName }}")
        val targets = capable.ifEmpty { connected }
        if (targets.isEmpty()) return Offer(0, false, WatchLink.Reach.NOT_CONNECTED)
        var told = 0
        for (node in targets) {
            runCatching { messages.sendMessage(node.id, WatchLink.OFFER, ByteArray(0)).await() }
                .onSuccess { told++ }
                .onFailure { Log.w(TAG, "Offer to ${node.displayName} failed: ${it.message}") }
        }
        val names = connected.map { it.displayName }
        return if (told == 0) Offer(0, false, WatchLink.Reach.NOT_CONNECTED, names) else Offer(told, capable.isNotEmpty(), connected = names)
    }

    /** A watch asked to be linked: get a token for it from the server and send it, or say why not. */
    suspend fun grant(nodeId: String, nodeName: String, request: WatchLink.Request) {
        val endpoint = app.core.api.endpoint
        val signedIn = app.core.session.current().signedIn
        if (endpoint == null || !signedIn) {
            fail(nodeId, WatchLink.Errors.SIGNED_OUT)
            return
        }
        // Watches of older builds ask while already linked, at every offer: re-linking one would only replace its
        // token (and announce a link that changes nothing). Skip a watch this account already has.
        if (request.signedIn == null && alreadyLinked(request.deviceId)) {
            Log.i(TAG, "${request.deviceName.ifBlank { nodeName }} is already linked: not linking it again")
            return
        }
        _events.tryEmit(LinkEvent.Linking(nodeName))
        try {
            val session = app.core.account.addDevice(request.deviceId, request.deviceName.ifBlank { nodeName }, DeviceKind.WATCH)
            messages.sendMessage(nodeId, WatchLink.LINK, WatchLink.grantBytes(WatchLink.Grant(endpoint, session))).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException.Unauthorized) {
            fail(nodeId, WatchLink.Errors.SIGNED_OUT)
        } catch (e: ApiException.Network) {
            fail(nodeId, WatchLink.Errors.OFFLINE)
        } catch (e: ApiException) {
            fail(nodeId, WatchLink.Errors.SERVER, e.message.orEmpty())
        } catch (e: Exception) {
            Log.w(TAG, "Could not send the link to the watch: ${e.message}")
            _events.tryEmit(LinkEvent.Failed(WatchLink.Errors.OFFLINE))
        }
    }

    private suspend fun alreadyLinked(deviceId: String): Boolean = try {
        app.core.account.devices().any { it.id == deviceId }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        false // offline: linking fails anyway and says so
    }

    fun linked(name: String) {
        _events.tryEmit(LinkEvent.Linked(name))
    }

    private suspend fun fail(nodeId: String, code: String, message: String = "") {
        _events.tryEmit(LinkEvent.Failed(code, message))
        runCatching { messages.sendMessage(nodeId, WatchLink.ERROR, WatchLink.errorBytes(code)).await() }
    }

    private companion object {
        const val TAG = "WatchLinker"
    }
}
