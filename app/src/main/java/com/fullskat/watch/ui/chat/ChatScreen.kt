package com.fullskat.watch.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.fullskat.watch.FullSkatApp
import com.fullskat.watch.R
import com.fullskat.core.db.MessageEntity
import com.fullskat.core.net.MessageStatus
import com.fullskat.core.ui.rich.AttachmentImage
import com.fullskat.watch.domain.TurnState
import com.fullskat.watch.ui.AppViewModel
import com.fullskat.watch.ui.components.ErrorChip
import com.fullskat.watch.ui.components.UsageLimitCard
import com.fullskat.watch.ui.components.errorText
import com.fullskat.core.ui.rich.LocalCodeTyper
import com.fullskat.core.ui.rich.RichText
import com.fullskat.watch.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

@Composable
fun ChatScreen(vm: AppViewModel, dialogId: String, autoListen: Boolean) {
    val context = LocalContext.current
    val messages by remember(dialogId) { vm.messages(dialogId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val turn by vm.turnState.collectAsStateWithLifecycle()
    val view = LocalView.current

    // Keep the screen on only while a turn is running; the rest of the time the system may dim as usual.
    DisposableEffect(turn.busy) {
        view.keepScreenOn = turn.busy
        onDispose { view.keepScreenOn = false }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startTurn(dialogId)
    }
    val startListening = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) vm.startTurn(dialogId) else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    AutoListen(dialogId, autoListen, busy = turn.busy, start = startListening)
    StopListeningWhenLeaving(listening = turn is TurnState.Listening || turn is TurnState.Transcribing, stop = { vm.stopListening() })
    // Errors clear themselves after a few seconds.
    LaunchedEffect(turn) {
        val failure = turn as? TurnState.Failed
        if (failure != null) {
            // A usage-limit card carries more to read (and a wait time), so it stays longer than a chip.
            delay(if (failure.kind.isUsageLimit) 10_000 else 4_000)
            vm.dismissError()
        }
    }

    val listState = rememberTransformingLazyColumnState()
    val scope = rememberCoroutineScope()
    val answering = turn as? TurnState.Answering
    val itemCount = messages.size + (if (turn is TurnState.Thinking) 1 else 0)
    // The jump button shows once the newest item has scrolled completely out of view.
    val showJump by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItems.lastOrNull()
            lastVisible != null && info.totalItemsCount > 0 && lastVisible.index < info.totalItemsCount - 1
        }
    }
    // A new message always scrolls to the end; a growing answer only follows while the user has not scrolled away.
    LaunchedEffect(itemCount) {
        if (itemCount > 0) listState.scrollToItem(itemCount - 1)
    }
    LaunchedEffect(answering?.text?.length?.div(40)) {
        if (itemCount > 0 && !showJump) listState.scrollToItem(itemCount - 1)
    }

    // Code can be typed on the computer when the phone has a keyboard board.
    val keyboard = remember(context) { FullSkatApp.container(context).phoneKeyboard }
    val canType by keyboard.available.collectAsStateWithLifecycle(initialValue = false)
    val typing = remember(keyboard) { CodeTyping(scope, keyboard) }
    val typer: ((String, String) -> Unit)? = remember(canType, typing) { if (canType) typing::type else null }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        val bottomInset = 36.dp // room for the half-circle button on the bottom edge
        val padding = PaddingValues(
            top = contentPadding.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding() + bottomInset,
        )
        TransformingLazyColumn(state = listState, contentPadding = padding) {
            if (messages.isEmpty() && turn !is TurnState.Thinking) {
                item {
                    Text(
                        stringResource(R.string.empty_dialog),
                        color = Tokens.userText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
            items(messages.size, key = { messages[it].id }) { index ->
                val m = messages[index]
                val streaming = m.pending && index == messages.lastIndex && answering != null
                CompositionLocalProvider(LocalCodeTyper provides typer) {
                    MessageRow(
                        m,
                        if (streaming) answering.text else m.content,
                        if (streaming) answering.thinking else m.thinking,
                    )
                }
            }
            if (turn is TurnState.Thinking) {
                item {
                    Text(
                        stringResource(R.string.thinking),
                        color = Tokens.label,
                        fontSize = 13.sp,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // Half-circle button bounded to the bottom edge of the round display (its flat side is the screen's lowest point).
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            when (turn) {
                is TurnState.Listening, TurnState.Transcribing -> Unit
                TurnState.Thinking -> CircularProgressIndicator(modifier = Modifier.padding(bottom = 4.dp).size(26.dp), strokeWidth = 3.dp)
                is TurnState.Answering -> BottomHalfButton(
                    onClick = { vm.cancelTurn() },
                    container = Tokens.surfaceHigh,
                    content = { Icon(painterResource(R.drawable.ic_stop), contentDescription = stringResource(R.string.stop), tint = Tokens.accent, modifier = Modifier.size(15.dp)) },
                )
                else -> BottomHalfButton(
                    onClick = startListening,
                    container = Tokens.accent,
                    content = { Icon(painterResource(R.drawable.ic_mic), contentDescription = stringResource(R.string.mic), tint = Tokens.onAccent, modifier = Modifier.size(18.dp)) },
                )
            }
        }
        // Jump to the newest message: bottom right, on the circle 42 degrees from the bottom, only after scrolling up.
        if (showJump && turn !is TurnState.Listening && turn !is TurnState.Transcribing) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val d = minOf(maxWidth.value, maxHeight.value)
                val radius = 0.41f * d
                val angle = Math.toRadians(42.0)
                val centerX = (radius * sin(angle)).toFloat().dp
                val centerY = (d / 2f - radius * cos(angle)).toFloat().dp // height of the button centre above the bottom edge
                FilledIconButton(
                    onClick = { scope.launch { listState.animateScrollToItem(itemCount - 1) } },
                    modifier = Modifier.align(Alignment.BottomCenter).offset(x = centerX, y = -(centerY - 14.dp)).size(28.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Tokens.surfaceHigh, contentColor = Tokens.accent),
                ) {
                    Icon(painterResource(R.drawable.ic_chevron_down), contentDescription = stringResource(R.string.scroll_to_latest), modifier = Modifier.size(18.dp))
                }
            }
        }
        typing.note?.let { note ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                CodeTypingNote(note, Modifier.padding(bottom = 36.dp).clickable { typing.dismiss() })
            }
        }
        val failed = turn as? TurnState.Failed
        if (failed != null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                if (failed.kind.isUsageLimit) {
                    UsageLimitCard(failed.kind, failed.retryAfterSec, Modifier.padding(bottom = 30.dp).clickable { vm.dismissError() })
                } else {
                    ErrorChip(errorText(failed.kind), Modifier.padding(bottom = 36.dp).clickable { vm.dismissError() })
                }
            }
        }
        val listening = turn as? TurnState.Listening
        if (listening != null || turn is TurnState.Transcribing) {
            ListeningOverlay(
                partial = listening?.partial.orEmpty(),
                level = listening?.level ?: 0f,
                loading = turn is TurnState.Transcribing,
                finishing = listening?.finishing == true,
                onTap = { vm.finishListening() },
            )
        }
    }
}

/**
 * Starts listening once when a chat is opened for that (the mic on the dialog list, the assist gesture), and
 * never again for the same chat: not when it comes back from a figure or another screen on top of it, not after
 * the activity is recreated. "Done" lives in the navigation entry's saved state, which outlives both.
 */
@Composable
internal fun AutoListen(dialogId: String, autoListen: Boolean, busy: Boolean, start: () -> Unit) {
    var done by rememberSaveable(dialogId) { mutableStateOf(false) }
    LaunchedEffect(dialogId, autoListen) {
        if (autoListen && !done) {
            done = true
            if (!busy) start()
        }
    }
}

/**
 * The microphone belongs to this screen: leaving the chat (back button, swipe) or the app going to the background
 * (screen off, another app) while it is listening stops listening instead of recording on unseen.
 */
@Composable
internal fun StopListeningWhenLeaving(listening: Boolean, stop: () -> Unit) {
    val isListening by rememberUpdatedState(listening)
    val stopNow by rememberUpdatedState(stop)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && isListening) stopNow() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (isListening) stopNow()
        }
    }
}

/** A half circle (56 x 28 dp) whose flat edge rests on the bottom of the display. */
@Composable
private fun BottomHalfButton(onClick: () -> Unit, container: Color, content: @Composable () -> Unit) {
    Box(
        Modifier
            .size(width = 56.dp, height = 28.dp)
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .background(container)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(Modifier.padding(top = 5.dp)) { content() }
    }
}

@Composable
private fun MessageRow(m: MessageEntity, text: String, thinking: String) {
    val isUser = m.isUser
    val shape = if (isUser) RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp) else RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
    val showThinking = !isUser && thinking.isNotBlank()
    // While the model is still reasoning there is no answer yet: the thinking header replaces the "…" placeholder.
    val showBubble = text.isNotBlank() || (m.pending && !showThinking)
    Column(
        Modifier.fillMaxWidth().padding(start = if (isUser) 18.dp else 10.dp, end = if (isUser) 18.dp else 6.dp, top = 3.dp, bottom = 3.dp),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        if (showThinking) ThinkingBlock(thinking = thinking, live = m.pending && text.isBlank())
        if (isUser) {
            // images attached on the phone: small thumbnails above the question
            val images = remember(m.attachments) { m.attachmentList }
            if (images.isNotEmpty()) {
                Row(Modifier.padding(bottom = 3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    // Up to 5 per message: five 44 dp thumbnails would run off the round screen, so they shrink.
                    val side = when (images.size) { 1 -> 92.dp; in 2..4 -> 44.dp; else -> 32.dp }
                    for (ref in images.take(5)) {
                        AttachmentImage(ref, thumb = true, modifier = Modifier.size(side).clip(RoundedCornerShape(if (side < 40.dp) 8.dp else 10.dp)))
                    }
                }
            }
        }
        if (showBubble) {
            if ((isUser || text.isBlank()) && !(isUser && text.isBlank())) {
                Text(
                    text = text.ifBlank { "…" },
                    color = if (isUser) Tokens.onUserBubble else Tokens.onAssistantBubble,
                    style = MaterialTheme.typography.bodyLarge,
                    fontSize = 16.sp,
                    lineHeight = 21.sp,
                    modifier = Modifier
                        .fillMaxWidth(if (isUser) 0.86f else 1f)
                        .wrapContentWidth(if (isUser) Alignment.End else Alignment.Start)
                        .background(if (isUser) Tokens.userBubble else Tokens.assistantBubble, shape)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            } else {
                // Assistant answers may carry Markdown, LaTeX math and code.
                RichText(
                    markdown = text,
                    color = Tokens.onAssistantBubble,
                    animateFigures = m.pending, // figures draw themselves while the answer arrives
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Tokens.assistantBubble, shape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
        if (isUser && m.status == MessageStatus.ERROR) {
            Text(stringResource(R.string.not_sent), color = Tokens.error, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp, end = 4.dp))
        }
        if (!isUser && !m.pending) {
            val sources = remember(m.sources) { m.sourceList }
            if (sources.isNotEmpty()) SourcesBlock(sources)
        }
    }
}

/** The model's reasoning summary: a one-line header with a chevron, collapsed until tapped. */
@Composable
private fun ThinkingBlock(thinking: String, live: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val rotation by animateFloatAsState(targetValue = if (expanded) 180f else 0f, animationSpec = tween(150), label = "chevron")
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.thinking_title) + if (live) "…" else "",
                color = Tokens.label,
                fontSize = 12.sp,
            )
            Icon(
                painterResource(R.drawable.ic_chevron_down),
                contentDescription = stringResource(if (expanded) R.string.collapse else R.string.expand),
                tint = Tokens.label,
                modifier = Modifier.padding(start = 4.dp).size(16.dp).rotate(rotation),
            )
        }
        if (expanded) {
            Text(
                text = thinking,
                color = Tokens.label,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(bottom = 6.dp),
            )
        }
    }
}

/**
 * Full-screen listening state: the words recognised so far, a level arc hugging the bottom
 * of the round display, and a tap-anywhere-to-send affordance.
 */
@Composable
private fun ListeningOverlay(partial: String, level: Float, loading: Boolean, finishing: Boolean, onTap: () -> Unit) {
    val animatedLevel by animateFloatAsState(targetValue = level.coerceIn(0f, 0.6f) / 0.6f, animationSpec = tween(90), label = "level")
    val accent = Tokens.accent
    Box(
        Modifier
            .fillMaxSize()
            .background(Tokens.background)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        // The recognised words stay anchored at the bottom: new lines push the older ones up, and those fade out under the top edge.
        val scroll = rememberScrollState()
        LaunchedEffect(scroll) {
            snapshotFlow { scroll.maxValue }
                .filter { it != Int.MAX_VALUE }
                .collect { scroll.animateScrollTo(it, tween(220)) }
        }
        Box(
            Modifier
                .padding(horizontal = 24.dp)
                .padding(bottom = 18.dp)
                .height(124.dp)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, endY = 30.dp.toPx()),
                        blendMode = BlendMode.DstIn,
                    )
                }
                .verticalScroll(scroll, enabled = false),
        ) {
            Box(Modifier.fillMaxWidth().heightIn(min = 124.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = partial.ifBlank { stringResource(if (finishing) R.string.recognising else R.string.listening) },
                    color = if (partial.isBlank()) Tokens.userText else Tokens.onUserBubble,
                    fontSize = 19.sp,
                    lineHeight = 24.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            // Bezel ring: a soft halo whose width follows the voice level, plus a crisp rim.
            val halo = 8.dp.toPx() + animatedLevel * 22.dp.toPx()
            drawCircle(
                color = accent.copy(alpha = 0.10f + animatedLevel * 0.35f),
                radius = size.minDimension / 2 - halo / 2,
                style = Stroke(width = halo),
            )
            val rim = 4.dp.toPx()
            drawCircle(
                color = accent,
                radius = size.minDimension / 2 - rim / 2,
                style = Stroke(width = rim),
            )
        }
        Text(
            text = when {
                loading || (finishing && partial.isBlank()) -> "…"
                !finishing -> stringResource(R.string.tap_to_send)
                else -> stringResource(R.string.recognising)
            },
            color = accent,
            fontSize = 11.sp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp),
        )
    }
}
