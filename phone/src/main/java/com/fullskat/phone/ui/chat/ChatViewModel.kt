package com.fullskat.phone.ui.chat

import android.net.Uri
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fullskat.core.db.DialogEntity
import com.fullskat.core.db.MessageEntity
import com.fullskat.core.net.MessageStatus
import com.fullskat.core.net.Prefs
import com.fullskat.core.session.SessionState
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.chat.Draft
import com.fullskat.phone.chat.Turn
import com.fullskat.phone.camera.Gallery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/** One dialog: its messages, the turn in progress and the composer's draft. */
class ChatViewModel(private val app: PhoneContainer, val dialogId: String) : ViewModel() {
    private val core = app.core
    private val dao = core.db.dao()

    val messages: StateFlow<List<MessageEntity>?> = dao.observeMessages(dialogId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val dialog: StateFlow<DialogEntity?> = dao.observeDialog(dialogId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val turn: StateFlow<Turn?> = app.turns.turn(dialogId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val session: StateFlow<SessionState?> = core.session.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    var input by mutableStateOf(TextFieldValue(""))
    val images = mutableStateListOf<Uri>()

    init {
        // Something shared into the app was given this new dialog.
        app.pendingShare.value?.takeIf { it.dialogId == dialogId }?.let { share ->
            setText(share.text)
            images += share.images.take(MAX_IMAGES)
            app.pendingShare.value = null
        }
        // A failed upload hands its draft back to the composer.
        viewModelScope.launch {
            turn.collect { t ->
                if (t is Turn.Failed && t.draft != null && input.text.isBlank() && images.isEmpty()) {
                    app.turns.takeDraft(dialogId)?.let { d ->
                        setText(d.text)
                        images += d.images
                    }
                }
            }
        }
    }

    /**
     * An answer another device of the user is streaming into this dialog (it can be stopped from here). One the
     * server has not touched for a while is taken as stale (a server restart can leave one behind).
     */
    fun isLiveRemoteAnswer(m: MessageEntity): Boolean =
        !m.isUser && m.status == MessageStatus.STREAMING && System.currentTimeMillis() - m.updatedAt < STALE_STREAM_MS

    fun setText(text: String) {
        input = TextFieldValue(text, TextRange(text.length))
    }

    fun addImages(uris: List<Uri>) {
        images += uris.filter { it !in images }.take(MAX_IMAGES - images.size)
    }

    /** A photo just taken in the app: attached at once and, with Save photos to gallery on, kept in the gallery. */
    fun addCameraShot(uri: Uri) {
        if (images.size >= MAX_IMAGES) return
        addImages(listOf(uri))
        if (app.photoPrefs.saveToGallery.value) {
            app.core.scope.launch(Dispatchers.IO) { Gallery.saveJpeg(app.appContext, uri) }
        }
    }

    /** The camera's "send at once" mode: remembered on this phone. */
    val instantSend: StateFlow<Boolean> = app.photoPrefs.instantSend

    fun setInstantSend(on: Boolean) = app.photoPrefs.setInstantSend(on)

    /** A photo taken in that mode: sent with the typed text. False when it could not go now; it stays attached then. */
    fun sendCameraShot(uri: Uri): Boolean {
        addCameraShot(uri)
        return send()
    }

    fun removeImage(uri: Uri) {
        images.remove(uri)
    }

    /** Sends the composer's text and images; the composer empties at once (a failed upload brings them back). */
    fun send(): Boolean {
        val draft = Draft(input.text, images.toList())
        if (!app.turns.send(dialogId, draft)) return false
        setText("")
        images.clear()
        return true
    }

    /** Stops this device's turn, or an answer another device of the user is streaming into this dialog. */
    fun stop() {
        if (app.turns.busy(dialogId)) {
            app.turns.stop(dialogId)
        } else {
            val streaming = messages.value?.lastOrNull(::isLiveRemoteAnswer) ?: return
            viewModelScope.launch { core.chat.stop(streaming.id) }
        }
    }

    /**
     * Sends a question marked not sent again (its images are already uploaded), under the same ids: if the first
     * attempt reached the server after all, this shows that answer rather than asking twice.
     */
    fun retry(m: MessageEntity) {
        if (app.turns.busy(dialogId)) return
        app.turns.send(dialogId, Draft(m.content, uploaded = m.attachmentList, retryOf = m.id))
    }

    /** The ESP32 keyboard the code blocks are typed with. */
    val keyboard get() = app.keyboard

    /** Whether the computer-screenshot action is offered (the keyboard's PC-screen feature is on). */
    val pcScreen: StateFlow<Boolean> = app.keyboardStore.pcScreen

    private val _screenshotBusy = mutableStateOf(false)
    val screenshotBusy: State<Boolean> get() = _screenshotBusy

    /** Grabs the computer's screen through the board and attaches it as a photo. [onError] gets a message to show. */
    fun takeScreenshot(onError: (Int) -> Unit) {
        if (_screenshotBusy.value || images.size >= MAX_IMAGES) return
        _screenshotBusy.value = true
        viewModelScope.launch {
            try {
                val bytes = app.pcScreen.grab(app.keyboard)
                val uri = withContext(Dispatchers.IO) {
                    val dir = java.io.File(app.appContext.cacheDir, "screenshot").apply { mkdirs() }
                    val file = java.io.File(dir, "SCR_${System.currentTimeMillis()}.jpg")
                    file.writeBytes(bytes)
                    androidx.core.content.FileProvider.getUriForFile(app.appContext, "${app.appContext.packageName}.files", file)
                }
                addImages(listOf(uri))
            } catch (e: com.fullskat.phone.keyboard.PcScreen.Failure) {
                onError(e.messageRes)
            } catch (e: Exception) {
                onError(com.fullskat.phone.R.string.scr_err_failed)
            } finally {
                _screenshotBusy.value = false
            }
        }
    }

    fun dismissError() = app.turns.dismiss(dialogId)

    /** Picks the model for this and every later question (shared with the watch); the server's default clears the choice. */
    fun setModel(model: String) = viewModelScope.launch {
        if (model == session.value?.info?.model) core.sync.putPrefs(Prefs(), clear = setOf("model"))
        else core.sync.putPrefs(Prefs(model = model))
    }

    fun deleteMessage(id: String) = viewModelScope.launch { core.sync.deleteMessage(id) }

    fun rename(title: String) = viewModelScope.launch { core.sync.renameDialog(dialogId, title) }

    fun deleteDialog() {
        app.turns.stop(dialogId)
        viewModelScope.launch { core.sync.deleteDialog(dialogId) }
    }

    companion object {
        const val MAX_IMAGES = 5

        /** The server saves a streaming answer at least every few seconds; this long without a change is stale. */
        const val STALE_STREAM_MS = 90_000L
    }
}
