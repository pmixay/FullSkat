package com.fullskat.watch.link

import android.content.Context
import android.util.Log
import com.fullskat.core.link.WatchLink
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/** The phone in reach, for what this watch asks of the phone app; null when there is none. */
suspend fun phoneNode(context: Context): Node? {
    val capable = try {
        Wearable.getCapabilityClient(context)
            .getCapability(WatchLink.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.i("PhoneNode", "no capability: ${e.message}")
        emptySet()
    }
    return pickPhone(capable, if (capable.isEmpty()) Wearable.getNodeClient(context).connectedNodes.await() else emptyList())
}

/**
 * A phone that says it has FullSkat first. The capability can be missing though the app is there (just installed, or a
 * build that lost it), so any connected node is asked then: one without FullSkat just does not answer.
 */
internal fun pickPhone(capable: Collection<Node>, connected: Collection<Node>): Node? =
    capable.ifEmpty { connected }.let { nodes -> nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull() }
