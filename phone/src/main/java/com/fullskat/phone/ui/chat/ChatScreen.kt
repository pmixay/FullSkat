package com.fullskat.phone.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.fullskat.phone.camera.CameraFailure
import com.fullskat.phone.camera.CameraPopup
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fullskat.core.net.AttachmentRef
import com.fullskat.core.net.MessageStatus
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.R
import com.fullskat.phone.chat.Turn
import com.fullskat.phone.ui.ConfirmDialog
import com.fullskat.phone.ui.ErrorCard
import com.fullskat.phone.ui.ModelMenu
import com.fullskat.phone.ui.RenameDialog
import com.fullskat.phone.ui.keyboard.TypingBar
import com.fullskat.phone.ui.modelDisplayName
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: ChatViewModel, onBack: () -> Unit, onImage: (AttachmentRef) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val messages by vm.messages.collectAsStateWithLifecycle()
    val dialog by vm.dialog.collectAsStateWithLifecycle()
    val turn by vm.turn.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val list = messages.orEmpty()
    val live = turn as? Turn.Answering

    // ---------------------------------------------------------------- voice input
    // The mic records until tapped again (or 15 s without a voice); the field stays locked until the whole recording
    // is recognised, then the text joins what was typed before.
    var mic by remember { mutableStateOf(MicState.IDLE) }
    var level by remember { mutableFloatStateOf(0f) }
    var voiceBase by remember { mutableStateOf("") }
    fun joined(spoken: String) = if (voiceBase.isBlank()) spoken else voiceBase.trimEnd() + " " + spoken
    val voice = remember {
        VoiceInput(context, object : VoiceInput.Listener {
            override fun onPartial(text: String) = Unit
            override fun onRecognising() {
                mic = MicState.RECOGNISING
                level = 0f
            }
            override fun onFinal(text: String) {
                vm.setText(joined(text))
                mic = MicState.IDLE
            }
            override fun onLevel(value: Float) {
                level = value
            }
            override fun onError(error: VoiceError) {
                mic = MicState.IDLE
                scope.launch {
                    if (error == VoiceError.NO_MODEL) {
                        // The phone recognises speech only with GigaAM, downloaded once: offer it right here.
                        val answer = snackbar.showSnackbar(
                            resources.getString(R.string.err_no_speech_model),
                            actionLabel = resources.getString(R.string.speech_download),
                            withDismissAction = true,
                        )
                        if (answer == SnackbarResult.ActionPerformed) {
                            PhoneApp.container(context).speechModel.download()
                            snackbar.showSnackbar(resources.getString(R.string.speech_downloading_note))
                        }
                    } else {
                        snackbar.showSnackbar(resources.getString(voiceErrorText(error)))
                    }
                }
            }
        })
    }
    DisposableEffect(voice) { onDispose { voice.destroy() } }
    val startVoice = {
        voiceBase = vm.input.text
        level = 0f
        mic = MicState.RECORDING
        voice.start(mode = VoiceInput.Mode.RECORD)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice() else scope.launch { snackbar.showSnackbar(resources.getString(R.string.err_mic_permission)) }
    }

    // ---------------------------------------------------------------- images
    val remaining = ChatViewModel.MAX_IMAGES - vm.images.size
    val pickMany = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ChatViewModel.MAX_IMAGES)) { vm.addImages(it) }
    val pickOne = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { vm.addImages(listOf(it)) } }
    // The in-app camera: a popup above the composer (back camera only), each shot attached at once.
    var cameraOpen by rememberSaveable { mutableStateOf(false) }
    val instantSend by vm.instantSend.collectAsStateWithLifecycle()
    val pcScreen by vm.pcScreen.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val openCamera = {
        keyboard?.hide()
        cameraOpen = true
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else scope.launch { snackbar.showSnackbar(resources.getString(R.string.err_camera_permission)) }
    }

    // ---------------------------------------------------------------- the list follows the end until the user scrolls away
    val listState = rememberLazyListState()
    var follow by remember { mutableStateOf(true) }
    val endIndex = list.size // the footer after the last message
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling -> if (!scrolling) follow = !listState.canScrollForward }
    }
    val lastLength = list.lastOrNull()?.let { it.content.length + it.thinking.length } ?: 0
    LaunchedEffect(list.size, lastLength, live?.text?.length, live?.thinking?.length) {
        if (follow && list.isNotEmpty() && !listState.isScrollInProgress) listState.scrollToItem(endIndex)
    }
    // The keyboard (or the composer growing) shrinks the list: keep the newest message in view.
    val end by rememberUpdatedState(endIndex)
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.viewportSize.height }.collect {
            if (follow && end > 0 && !listState.isScrollInProgress) listState.scrollToItem(end)
        }
    }
    val showJump by remember { derivedStateOf { !follow && listState.canScrollForward } }

    val busy = turn is Turn.Uploading || turn is Turn.Waiting || turn is Turn.Answering
    val remoteStreaming = !busy && list.lastOrNull()?.let { vm.isLiveRemoteAnswer(it) } == true
    val hasDraft = vm.input.text.isNotBlank() || vm.images.isNotEmpty()
    // Stops the answer that is arriving (also one asked from the watch, while there is no draft to send instead).
    val action = if (busy || (remoteStreaming && !hasDraft)) ComposerAction.STOP else ComposerAction.SEND
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) }
                },
                title = {
                    Column {
                        Text(
                            dialog?.title?.ifBlank { null } ?: stringResource(R.string.new_dialog),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        session?.let { ModelMenu(it, onPick = vm::setModel) }
                    }
                },
                actions = {
                    // A new chat has nothing to rename or delete yet: the menu comes with its first question.
                    if (!messages.isNullOrEmpty()) Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rename)) },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                onClick = { menu = false; renaming = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.delete_dialog)) },
                                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                                onClick = { menu = false; confirmDelete = true },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Box(Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow).navigationBarsPadding().imePadding()) {
                Composer(
                    input = vm.input,
                    onInput = { vm.input = it },
                    images = vm.images,
                    onRemoveImage = vm::removeImage,
                    uploading = turn as? Turn.Uploading,
                    action = action,
                    canSend = hasDraft,
                    mic = mic,
                    level = level,
                    canAttach = remaining > 0,
                    onGallery = {
                        val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        if (remaining >= 2) pickMany.launch(request) else pickOne.launch(request)
                    },
                    onCamera = {
                        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                        if (granted) openCamera() else cameraPermission.launch(Manifest.permission.CAMERA)
                    },
                    onScreenshot = if (pcScreen) {
                        {
                            scope.launch { snackbar.showSnackbar(resources.getString(R.string.scr_taking)) }
                            vm.takeScreenshot { msg -> scope.launch { snackbar.showSnackbar(resources.getString(msg)) } }
                        }
                    } else null,
                    onAction = {
                        when (action) {
                            ComposerAction.SEND -> if (mic == MicState.IDLE && vm.send()) {
                                follow = true
                                cameraOpen = false
                            }
                            ComposerAction.STOP -> vm.stop()
                        }
                    },
                    onMic = {
                        when (mic) {
                            MicState.IDLE -> {
                                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (granted) startVoice() else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                            MicState.RECORDING -> voice.stop()
                            MicState.RECOGNISING -> Unit
                        }
                    },
                    banner = {
                        TypingBar(vm.keyboard, Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp))
                        (turn as? Turn.Failed)?.let { f ->
                            ErrorCard(f.error, f.retryAfterSec, onDismiss = vm::dismissError, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp))
                        }
                    },
                )
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (messages != null && list.isEmpty() && turn == null) EmptyChat(session?.activeModel)
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp)) {
                items(list.size, key = { list[it].id }) { i ->
                    val m = list[i]
                    val isLive = live != null && live.answerId == m.id
                    MessageItem(
                        m = m,
                        text = if (isLive) live.text else m.content,
                        thinking = if (isLive) live.thinking else m.thinking,
                        onImage = onImage,
                        onRetry = { vm.retry(m) },
                        onDelete = { vm.deleteMessage(m.id) },
                    )
                }
                item(key = "end") { Spacer(Modifier.height(1.dp)) }
            }
            if (showJump) {
                SmallFloatingActionButton(
                    onClick = {
                        follow = true
                        scope.launch { listState.animateScrollToItem(endIndex) }
                    },
                    containerColor = Ember.surfaceHigh,
                    contentColor = Ember.accent,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.scroll_to_latest))
                }
            }
            if (cameraOpen) {
                CameraPopup(
                    shots = vm.images,
                    max = ChatViewModel.MAX_IMAGES,
                    instant = instantSend,
                    onInstant = vm::setInstantSend,
                    onShot = { uri, send ->
                        if (!send) {
                            vm.addCameraShot(uri)
                        } else {
                            // While a question is dictated or an answer arrives nothing can be sent: the photo waits in the message.
                            val sent = if (mic == MicState.IDLE) vm.sendCameraShot(uri) else { vm.addCameraShot(uri); false }
                            cameraOpen = false
                            if (sent) follow = true
                            else scope.launch { snackbar.showSnackbar(resources.getString(R.string.camera_instant_later)) }
                        }
                    },
                    onClose = { cameraOpen = false },
                    onFailed = { failure ->
                        if (failure == CameraFailure.NO_CAMERA) cameraOpen = false
                        val text = if (failure == CameraFailure.NO_CAMERA) R.string.err_no_camera else R.string.err_camera_shot
                        scope.launch { snackbar.showSnackbar(resources.getString(text)) }
                    },
                )
            }
        }
    }

    if (renaming) {
        RenameDialog(
            title = stringResource(R.string.rename_dialog),
            initial = dialog?.title.orEmpty(),
            onDismiss = { renaming = false },
            onConfirm = {
                vm.rename(it)
                renaming = false
            },
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.delete_dialog_q),
            text = null,
            confirm = stringResource(R.string.delete),
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                vm.deleteDialog()
                onBack()
            },
        )
    }
}

@Composable
private fun EmptyChat(model: String?) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(64.dp).background(Ember.accent.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_mic), contentDescription = null, tint = Ember.accent, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.empty_dialog),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (model != null) {
            Spacer(Modifier.height(6.dp))
            Text(modelDisplayName(model), style = MaterialTheme.typography.labelLarge, color = Ember.label)
        }
    }
}

private fun voiceErrorText(error: VoiceError): Int = when (error) {
    VoiceError.NOTHING_HEARD -> R.string.err_nothing_heard
    VoiceError.NO_PERMISSION -> R.string.err_mic_permission
    VoiceError.NO_MODEL -> R.string.err_no_speech_model
    VoiceError.UNAVAILABLE -> R.string.err_speech_unavailable
    VoiceError.OTHER -> R.string.err_speech
}

