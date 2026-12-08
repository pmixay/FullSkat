package com.fullskat.watch.link

import com.fullskat.core.link.WatchLink
import com.fullskat.watch.FullSkatApp
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Messages from the phone app about linking (see [WatchLink]); started by Play services, also while the app is closed. */
class WatchLinkService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        val link = FullSkatApp.container(this).phoneLink
        // Listener callbacks run on a background thread; finish the work before the service may be stopped.
        runBlocking {
            withTimeoutOrNull(20_000) {
                when (event.path) {
                    WatchLink.OFFER -> link.onOffer(event.sourceNodeId)
                    WatchLink.LINK -> link.onGrant(event.sourceNodeId, event.data)
                    WatchLink.ERROR -> link.onError(event.data)
                }
            }
        }
    }
}
