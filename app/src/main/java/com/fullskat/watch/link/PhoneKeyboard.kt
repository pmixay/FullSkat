package com.fullskat.watch.link

import android.content.Context
import android.util.Log
import com.fullskat.core.link.KeyboardError
import com.fullskat.core.link.KeyboardLink
import com.fullskat.core.link.WatchLink
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.util.UUID

/** The ESP32 keyboard the phone has set up, used from the watch (see [KeyboardLink]). */
class PhoneKeyboard(private val context: Context) {
    /** Whether the phone has a board: its data item is on the watch even while the phone is away. */
    val available: Flow<Boolean> = callbackFlow {
        val client = Wearable.getDataClient(context)
        fun on(item: DataItem) = DataMapItem.fromDataItem(item).dataMap.getBoolean(KeyboardLink.STATE_ON)
        val listener = DataClient.OnDataChangedListener { events ->
            events.filter { it.dataItem.uri.path == KeyboardLink.STATE }.forEach { trySend(it.type == DataEvent.TYPE_CHANGED && on(it.dataItem)) }
        }
        launch {
            try {
                client.addListener(listener).await()
                val items = client.dataItems.await()
                try {
                    trySend(items.any { it.uri.path == KeyboardLink.STATE && on(it) })
                } finally {
                    items.release()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "no data layer: ${e.message}")
                trySend(false)
            }
        }
        awaitClose { client.removeListener(listener) }
    }

    /** Has the phone type [code]; null once the board has it, else why not. */
    suspend fun type(code: String, language: String): KeyboardError? {
        val request = KeyboardLink.Request(UUID.randomUUID().toString(), code, language)
        val messages = Wearable.getMessageClient(context)
        val answer = CompletableDeferred<KeyboardLink.Reply>()
        val listener = MessageClient.OnMessageReceivedListener { event ->
            if (event.path == KeyboardLink.TYPED) KeyboardLink.reply(event.data)?.takeIf { it.id == request.id }?.let(answer::complete)
        }
        return try {
            withTimeout(ANSWER_MS) {
                messages.addListener(listener).await()
                val nodes = Wearable.getCapabilityClient(context)
                    .getCapability(WatchLink.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
                val phone = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull() ?: return@withTimeout KeyboardError.NO_PHONE
                messages.sendMessage(phone.id, KeyboardLink.TYPE, request.bytes()).await()
                answer.await().error
            }
        } catch (e: TimeoutCancellationException) {
            KeyboardError.NO_PHONE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "could not ask the phone: ${e.message}")
            KeyboardError.NO_PHONE
        } finally {
            messages.removeListener(listener)
        }
    }

    private companion object {
        const val TAG = "PhoneKeyboard"

        /** The phone may have to find the board first (up to three tries of 8 s). */
        const val ANSWER_MS = 40_000L
    }
}
