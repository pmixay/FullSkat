package com.fullskat.phone.wear

import android.content.Context
import android.util.Log
import com.fullskat.core.link.KeyboardLink
import com.fullskat.phone.keyboard.CodeKeyboard
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/** Lets the watches know whether this phone has a keyboard board: their chats then show Type on code (see [KeyboardLink]). */
class KeyboardSharer(private val context: Context, private val keyboard: CodeKeyboard, private val scope: CoroutineScope) {
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch {
            keyboard.board.map { it != null }.distinctUntilChanged().collect { on ->
                try {
                    val request = PutDataMapRequest.create(KeyboardLink.STATE).apply { dataMap.putBoolean(KeyboardLink.STATE_ON, on) }
                    // The same value again changes nothing and wakes no watch.
                    Wearable.getDataClient(context).putDataItem(request.asPutDataRequest().setUrgent()).await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.i("KeyboardSharer", "no data layer: ${e.message}") // no Play services, no watch to tell
                }
            }
        }
    }

    /** A watch sent code: types it and says how that went. */
    suspend fun type(nodeId: String, request: KeyboardLink.Request) {
        val error = keyboard.type(request.code, request.language)
        runCatching { Wearable.getMessageClient(context).sendMessage(nodeId, KeyboardLink.TYPED, KeyboardLink.Reply(request.id, error).bytes()).await() }
            .onFailure { Log.w("KeyboardSharer", "could not answer the watch: ${it.message}") }
    }
}
