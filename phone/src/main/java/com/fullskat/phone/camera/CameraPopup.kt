package com.fullskat.phone.camera

import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R
import com.fullskat.phone.ui.chat.UriThumbnail
import kotlinx.coroutines.delay
import java.io.File

/** Screenshot tests draw the popup without CameraX: this stands in for the live picture when provided. */
val LocalViewfinderStandIn = staticCompositionLocalOf<(@Composable (Modifier) -> Unit)?> { null }

/** Why the camera popup gave up or a shot was lost. */
enum class CameraFailure { NO_CAMERA, SHOT }

/**
 * The in-app camera: a card above the composer with the back camera's live picture. Every tap on the shutter takes
 * a photo and hands it to [onShot] at once (no confirmation), so the user can keep shooting; the photos of the
 * message show in a strip under the picture, up to [max]. Done, the cross, Back or a tap outside closes it.
 *
 * With [instant] on (the paper plane on the picture) the shutter takes one photo and hands it to [onShot] marked to
 * be sent right away. That mode is for a message without photos: one that has some goes on collecting them.
 *
 * [shots] are the images the message has now (the composer's, so a gallery pick counts too).
 */
@Composable
fun CameraPopup(
    shots: List<Uri>,
    max: Int,
    instant: Boolean,
    onInstant: (Boolean) -> Unit,
    onShot: (uri: Uri, send: Boolean) -> Unit,
    onClose: () -> Unit,
    onFailed: (CameraFailure) -> Unit,
    modifier: Modifier = Modifier,
) {
    LocalViewfinderStandIn.current?.let { standIn ->
        CameraPopupContent(
            shots, pending = 0, max, flash = false, instant = instant, onInstant = onInstant, onFlash = {}, onShoot = {}, onClose = onClose, modifier = modifier,
            viewfinder = standIn,
        )
        return
    }
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val currentOnShot by rememberUpdatedState(onShot)
    val currentOnFailed by rememberUpdatedState(onFailed)
    val controller = remember {
        LifecycleCameraController(context).apply {
            cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            setEnabledUseCases(CameraController.IMAGE_CAPTURE)
            imageCaptureMode = ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            imageCaptureFlashMode = ImageCapture.FLASH_MODE_OFF
            // The server scales photos to 1568 px anyway: ~3 MP shots save quickly, so the next tap is ready sooner.
            imageCaptureResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(2048, 1536), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build()
        }
    }
    DisposableEffect(owner) {
        controller.bindToLifecycle(owner)
        controller.initializationFuture.addListener({
            val hasBack = runCatching { controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false)
            if (!hasBack) currentOnFailed(CameraFailure.NO_CAMERA)
        }, ContextCompat.getMainExecutor(context))
        onDispose { controller.unbind() }
    }

    var flash by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableIntStateOf(0) }

    CameraPopupContent(
        shots = shots,
        pending = pending,
        max = max,
        flash = flash,
        instant = instant,
        onInstant = onInstant,
        onFlash = {
            flash = !flash
            controller.imageCaptureFlashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        },
        onShoot = { send ->
            pending++
            takePhoto(context, controller,
                onSaved = { uri -> pending--; currentOnShot(uri, send) },
                onError = { pending--; currentOnFailed(CameraFailure.SHOT) },
            )
        },
        onClose = onClose,
        modifier = modifier,
        viewfinder = { m ->
            AndroidView(
                factory = {
                    PreviewView(it).apply {
                        // A TextureView, so the picture is clipped to the card's rounded corners.
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        this.controller = controller // tap to focus, pinch to zoom
                    }
                },
                modifier = m,
            )
        },
    )
}

private fun takePhoto(context: Context, controller: CameraController, onSaved: (Uri) -> Unit, onError: () -> Unit) {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val file = File(dir, "IMG_${System.currentTimeMillis()}_${(0..999).random()}.jpg")
    controller.takePicture(
        ImageCapture.OutputFileOptions.Builder(file).build(),
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                onSaved(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
            }

            override fun onError(exception: ImageCaptureException) {
                Log.w("CameraPopup", "a shot failed", exception)
                file.delete()
                onError()
            }
        },
    )
}

/**
 * What the popup draws, apart from the camera itself ([viewfinder] gets the picture's place): the scrim, the card,
 * the controls on the picture, the strip of the message's photos and Done. Screenshot tests draw it with a stand-in.
 */
@Composable
fun CameraPopupContent(
    shots: List<Uri>,
    pending: Int,
    max: Int,
    flash: Boolean,
    instant: Boolean,
    onInstant: (Boolean) -> Unit,
    onFlash: () -> Unit,
    onShoot: (send: Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewfinder: @Composable (Modifier) -> Unit,
) {
    BackHandler(onBack = onClose)
    val count = shots.size + pending
    // Sending at once is for a single photo: a message that already has some collects more as usual.
    val canSendAtOnce = shots.isEmpty()
    val sendAtOnce = instant && canSendAtOnce
    val full = count >= if (sendAtOnce) 1 else max
    // A white blink on each shot (left out when the system turns animations off).
    var blinks by remember { mutableIntStateOf(0) }
    var blinking by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val animate = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
    LaunchedEffect(blinks) {
        if (blinks > 0 && animate) {
            blinking = true
            delay(140)
            blinking = false
        }
    }

    Box(modifier.fillMaxSize()) {
        // The scrim: the chat dims and a tap on it closes the camera (the composer below stays live).
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0x99000000))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = stringResource(R.string.camera_close), onClick = onClose),
        )
        Surface(
            color = Ember.surfaceLow,
            shape = RoundedCornerShape(28.dp),
            shadowElevation = 12.dp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 8.dp, top = 8.dp).fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .weight(1f, fill = false)
                        .aspectRatio(3f / 4f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black),
                ) {
                    viewfinder(Modifier.fillMaxSize())
                    if (blinking) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.85f)))

                    Row(
                        Modifier.fillMaxWidth().padding(10.dp).align(Alignment.TopCenter),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        RoundIconButton(onClick = onClose) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.camera_close), tint = Color.White)
                        }
                        Box(
                            Modifier.height(32.dp).clip(RoundedCornerShape(16.dp)).background(Color(0x73000000)).padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (sendAtOnce) stringResource(R.string.camera_instant) else "$count / $max",
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        val flashState = stringResource(if (flash) R.string.camera_flash_on else R.string.camera_flash_off)
                        RoundIconButton(
                            onClick = onFlash,
                            active = flash,
                            modifier = Modifier.semantics { stateDescription = flashState },
                        ) {
                            Icon(
                                painterResource(if (flash) R.drawable.ic_flash_on else R.drawable.ic_flash_off),
                                contentDescription = stringResource(R.string.camera_flash),
                                tint = if (flash) Ember.onAccent else Color.White,
                            )
                        }
                    }

                    if (canSendAtOnce) {
                        val instantState = stringResource(if (instant) R.string.camera_flash_on else R.string.camera_flash_off)
                        RoundIconButton(
                            onClick = { if (pending == 0) onInstant(!instant) },
                            active = instant,
                            modifier = Modifier.align(Alignment.TopEnd).padding(top = 64.dp, end = 10.dp).semantics { stateDescription = instantState },
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = stringResource(R.string.camera_instant),
                                tint = if (instant) Ember.onAccent else Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    Column(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (full && !sendAtOnce) {
                            Text(
                                stringResource(R.string.camera_limit, max),
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0x99000000)).padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                        Shutter(enabled = !full, sends = sendAtOnce, onClick = {
                            blinks++
                            onShoot(sendAtOnce)
                        })
                    }
                }

                Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (count == 0) {
                            Text(
                                stringResource(if (sendAtOnce) R.string.camera_instant_hint else R.string.camera_hint),
                                color = Ember.userText,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        } else {
                            val strip = rememberLazyListState()
                            LaunchedEffect(count) { strip.animateScrollToItem((count - 1).coerceAtLeast(0)) }
                            LazyRow(state = strip, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                itemsIndexed(shots, key = { _, uri -> uri.toString() }) { i, uri ->
                                    val newest = i == shots.lastIndex && pending == 0
                                    UriThumbnail(
                                        uri,
                                        Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .border(2.dp, if (newest) Ember.accent else Color.Transparent, RoundedCornerShape(10.dp)),
                                        maxSide = 128,
                                    )
                                }
                                items(pending) {
                                    Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Ember.surfaceHigh), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ember.accent)
                                    }
                                }
                            }
                        }
                    }
                    Button(
                        onClick = onClose,
                        colors = ButtonDefaults.buttonColors(containerColor = Ember.accent, contentColor = Ember.onAccent),
                        modifier = Modifier.padding(start = 8.dp).height(44.dp),
                    ) {
                        Text(stringResource(R.string.camera_done))
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, active: Boolean = false, content: @Composable () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = modifier.size(44.dp),
        colors = IconButtonDefaults.iconButtonColors(containerColor = if (active) Ember.accent else Color(0x73000000)),
        content = content,
    )
}

/** The round white shutter, amber with a paper plane when it also [sends]; grey once there is no room for a photo. */
@Composable
private fun Shutter(enabled: Boolean, sends: Boolean, onClick: () -> Unit) {
    val ring = if (enabled) Color.White else Color(0xFF5A5A5F)
    val core = if (!enabled) Ember.outline else if (sends) Ember.accent else Color.White
    val label = stringResource(if (sends) R.string.camera_shoot_send else R.string.camera_shoot)
    Box(
        Modifier
            .size(76.dp)
            .clip(CircleShape)
            .border(4.dp, ring, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(60.dp).clip(CircleShape).background(core), contentAlignment = Alignment.Center) {
            if (sends) Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = Ember.onAccent, modifier = Modifier.size(26.dp))
        }
    }
}
