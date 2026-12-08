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

    /** Watches with the FullSkat app that can be reached now (over Bluetooth, Wi-Fi or the cloud). */
    suspend fun watches(): List<Node> = try {
        Wearable.getCapabilityClient(context)
            .getCapability(WatchLink.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes.toList()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "No Wear OS data layer: ${e.message}")
        emptyList() // no Google Play services / Wear OS app on this phone
    }

    /** Tells every reachable watch it can be linked; each answers with a request. The number of watches told. */
    suspend fun offer(): Int {
        val nodes = watches()
        for (node in nodes) runCatching { messages.sendMessage(node.id, WatchLink.OFFER, ByteArray(0)).await() }
        return nodes.size
    }

    /** A watch asked to be linked: get a token for it from the server and send it, or say why not. */
    suspend fun grant(nodeId: String, nodeName: String, request: WatchLink.Request) {
        val endpoint = app.core.api.endpoint
        val signedIn = app.core.session.current().signedIn
        if (endpoint == null || !signedIn) {
            fail(nodeId, WatchLink.Errors.SIGNED_OUT)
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
