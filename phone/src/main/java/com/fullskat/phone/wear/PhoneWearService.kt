package com.fullskat.phone.wear

import com.fullskat.core.link.KeyboardLink
import com.fullskat.core.link.WatchLink
import com.fullskat.phone.PhoneApp
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Receives the watch's link messages, also when the app is closed: a request is answered with a session for the
 * watch (the phone must be signed in), "linked" is passed to the link screen if it is open, and code the watch wants
 * typed on a computer goes to the ESP32 keyboard.
 */
class PhoneWearService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        val linker = PhoneApp.container(this).watchLinker
        when (event.path) {
            WatchLink.REQUEST -> {
                val request = WatchLink.request(event.data) ?: return
                // Called on a background thread of the service: blocking here is allowed and keeps it alive.
                runBlocking {
                    withTimeoutOrNull(30_000) {
                        val name = runCatching {
                            Wearable.getNodeClient(this@PhoneWearService).connectedNodes.await()
                                .firstOrNull { it.id == event.sourceNodeId }?.displayName
                        }.getOrNull().orEmpty()
                        linker.grant(event.sourceNodeId, name, request)
                    }
                }
            }
            KeyboardLink.TYPE -> {
                val request = KeyboardLink.request(event.data) ?: return
                // Until the board has all of the code; it types on its own after that.
                runBlocking { withTimeoutOrNull(60_000) { PhoneApp.container(this@PhoneWearService).keyboardSharer.type(event.sourceNodeId, request) } }
            }
            WatchLink.LINKED -> linker.linked(WatchLink.linked(event.data))
        }
    }
}
