package com.cruxcoach.android.communityclient

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.MediaAttachment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min

/** What the screen shows above the room: images in the viewer, or one video in the player. */
private sealed interface MediaOverlay {
    data class Images(val items: List<MediaAttachment>, val start: Int) : MediaOverlay
    data class Video(val attachment: MediaAttachment) : MediaOverlay
}

/**
 * Gives a room's or thread's rows their media ([LocalCommunityMedia]) and hosts what opens from
 * them: the image viewer, the video player, the voice-note player (one note at a time, paused
 * when the app goes to the background, stopped when the screen goes) and "Save": download and
 * check first, then the system's save dialog. Without a [store] the rows show text only.
 */
@Composable
internal fun CommunityMediaHost(store: CommunityMediaStore?, privateRoom: Boolean, content: @Composable () -> Unit) {
    if (store == null) {
        content()
        return
    }
    val context = LocalContext.current.applicationContext
    var overlay by remember { mutableStateOf<MediaOverlay?>(null) }
    val audio = remember(store) { CommunityAudio(store, context) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(audio, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) audio.pause() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            audio.stop()
        }
    }
    val saver = rememberLauncherForActivityResult(SaveDocument()) { uri ->
        val pending = store.takePendingSave()
        when {
            // Cancelled: the checked download goes.
            uri == null -> store.release(pending?.body)
            // The app was ended while the dialog was open: nothing to write, so no empty document stays.
            pending == null -> discardDocument(context, uri)
            // In the community's scope: the save finishes when the user has left the room meanwhile.
            else -> store.scope.launch { writeSaved(context, store, pending, uri) }
        }
    }
    val scope = rememberCoroutineScope()
    val env = remember(store, privateRoom, audio) {
        val save: (MediaAttachment, MediaBody?) -> Unit = save@{ attachment, held ->
            if (held == null && store.saving.value != null) return@save
            scope.launch { prepareAndSave(context, store, attachment, privateRoom, held) { saver.launch(it) } }
        }
        MediaEnv(
            store, privateRoom, audio,
            openImages = { items, index -> overlay = MediaOverlay.Images(items, index) },
            playVideo = { audio.stop(); overlay = MediaOverlay.Video(it) },
            save = { save(it, null) },
            saveHeld = save,
        )
    }
    CompositionLocalProvider(LocalCommunityMedia provides env) {
        content()
        when (val shown = overlay) {
            is MediaOverlay.Images -> ImageViewer(shown.items, shown.start, env, onClose = { overlay = null })
            is MediaOverlay.Video -> VideoPlayer(shown.attachment, env, onClose = { overlay = null })
            null -> Unit
        }
    }
}

/**
 * "Save" in the order that leaves nothing half-written: the `imeta` size against the cap, the
 * download and its check (or the body [held] that is already here), and only then the system's
 * save dialog through [launch], with the checked body waiting in the store for its answer.
 */
internal suspend fun prepareAndSave(
    context: android.content.Context,
    store: CommunityMediaStore,
    attachment: MediaAttachment,
    privateRoom: Boolean,
    held: MediaBody?,
    launch: (SaveTarget) -> Unit,
) {
    var body: MediaBody? = null
    try {
        body = store.prepareSave(attachment, privateRoom, held)
        store.holdForSave(attachment, body)
        body = null
        launch(saveTargetOf(attachment))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // No app that takes documents (a stripped-down phone), or the download failed.
        store.takePendingSave()?.let { store.release(it.body) }
        toastSave(context, problemOf(e))
    } catch (e: OutOfMemoryError) {
        toastSave(context, MediaProblem.TOO_LARGE)
    } finally {
        store.release(body)
    }
}

private const val MAX_ZOOM = 4f
private const val DOUBLE_TAP_ZOOM = 2.5f
private const val DISMISS_VELOCITY = 700f

/**
 * Images full screen on black: pinch and double tap zoom, a drag pans the zoomed image, a swipe
 * sideways goes to the next, a swipe down (or back) closes. "Save" offers the system's save
 * dialog; a tap hides and shows the bar.
 */
@Composable
internal fun ImageViewer(items: List<MediaAttachment>, start: Int, env: MediaEnv, onClose: () -> Unit) {
    if (items.isEmpty()) return
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val pager = rememberPagerState(initialPage = start.coerceIn(0, items.lastIndex)) { items.size }
        var dismissY by remember { mutableFloatStateOf(0f) }
        var chrome by remember { mutableStateOf(true) }
        val threshold = with(LocalDensity.current) { 100.dp.toPx() }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 1f - min(abs(dismissY) / (threshold * 6), 0.6f))).testTag("community_media_viewer")) {
            HorizontalPager(
                pager,
                modifier = Modifier.fillMaxSize().graphicsLayer { translationY = dismissY },
                beyondViewportPageCount = 1,
                key = { items[it].url },
            ) { page ->
                ZoomableImage(
                    items[page], env,
                    onDrag = { dismissY += it },
                    onDragEnd = { velocity -> if (abs(dismissY) > threshold || abs(velocity) > DISMISS_VELOCITY) onClose() else dismissY = 0f },
                    onTap = { chrome = !chrome },
                )
            }
            if (chrome) {
                val saving by env.store.saving.collectAsState()
                ViewerBar(
                    position = if (items.size > 1) stringResource(R.string.community_media_position, pager.currentPage + 1, items.size) else null,
                    onClose = onClose,
                    onSave = { env.save(items[pager.currentPage]) },
                    saving = saving != null,
                )
            }
        }
    }
}

/** The viewer's and player's top bar: close, "2 of 5", and "Save" (its symbol only at large font sizes; a spinner while the download for it runs). */
@Composable
internal fun ViewerBar(position: String?, onClose: () -> Unit, onSave: (() -> Unit)?, saving: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).statusBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose, modifier = Modifier.testTag("community_media_close")) {
            Icon(Icons.Outlined.Close, stringResource(R.string.community_media_close), tint = Color.White)
        }
        Text(
            position.orEmpty(), color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
        )
        if (onSave != null) {
            val label = stringResource(R.string.community_media_save)
            if (saving) {
                Box(Modifier.size(48.dp).testTag("community_media_saving"), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp, trackColor = Color.White.copy(alpha = 0.3f))
                }
            } else if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) {
                IconButton(onClick = onSave, modifier = Modifier.testTag("community_media_save")) { Icon(Icons.Outlined.Save, label, tint = Color.White) }
            } else {
                TextButton(onClick = onSave, modifier = Modifier.testTag("community_media_save")) {
                    Icon(Icons.Outlined.Save, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(label, color = Color.White, maxLines = 1)
                }
            }
        }
    }
}

/** One page of the viewer: the image fitted to the screen, zoomed and panned in place. */
@Composable
private fun ZoomableImage(attachment: MediaAttachment, env: MediaEnv, onDrag: (Float) -> Unit, onDragEnd: (Float) -> Unit, onTap: () -> Unit) {
    val mime = attachment.mime ?: return
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var retries by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<MediaProblem?>(null) }
    val approvals by env.store.tokens.approvals.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val box = IntSize(constraints.maxWidth, constraints.maxHeight)
        val aspect = (attachment.aspect ?: 1f).coerceIn(0.05f, 20f)
        val fit = if (box.width / aspect <= box.height) IntSize(box.width, (box.width / aspect).toInt()) else IntSize((box.height * aspect).toInt(), box.height)
        fun clamp(o: Offset, s: Float): Offset {
            val maxX = fit.width * (s - 1) / 2
            val maxY = fit.height * (s - 1) / 2
            return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
        }
        val density = LocalDensity.current
        val description = attachment.alt ?: attachment.name
        // The gestures cover the whole page, so a swipe down closes from anywhere on it.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(attachment.url, fit) {
                    detectTapGestures(
                        onTap = { onTap() },
                        onDoubleTap = { tap ->
                            if (scale > 1f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = DOUBLE_TAP_ZOOM
                                offset = clamp((Offset(size.width / 2f, size.height / 2f) - tap) * (DOUBLE_TAP_ZOOM - 1), DOUBLE_TAP_ZOOM)
                            }
                        },
                    )
                }
                .pointerInput(attachment.url, fit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var dismissing = false
                        var moved = Offset.Zero
                        val tracker = VelocityTracker()
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            if (pressed > 1 || scale > 1f) {
                                // Zoomed: pinch and pan stay with the image; the pager waits.
                                scale = (scale * event.calculateZoom()).coerceIn(1f, MAX_ZOOM)
                                offset = if (scale == 1f) Offset.Zero else clamp(offset + event.calculatePan(), scale)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else {
                                val change = event.changes.first()
                                val delta = change.positionChange()
                                moved += delta
                                if (!dismissing && abs(moved.y) > viewConfiguration.touchSlop && abs(moved.y) > abs(moved.x) * 1.5f) dismissing = true
                                if (dismissing) {
                                    tracker.addPosition(change.uptimeMillis, change.position)
                                    onDrag(delta.y)
                                    change.consume()
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        if (dismissing) onDragEnd(tracker.calculateVelocity().y)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            MediaImage(
                attachment.ref, mime, attachment.blurhash, env,
                attempt = "viewer-$retries-$approvals",
                widthPx = fit.width.coerceAtLeast(1), heightPx = fit.height.coerceAtLeast(1),
                onProblem = { problem = it },
                modifier = Modifier.size(with(density) { fit.width.toDp() }, with(density) { fit.height.toDp() })
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .semantics { contentDescription = description }
                    .testTag("community_media_viewer_image"),
                contentScale = ContentScale.Fit,
                shape = null,
            )
        }
        problem?.let {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).widthIn(max = 360.dp),
            ) {
                Box(Modifier.padding(horizontal = 12.dp)) {
                    ImageStatusLine(it, env, onRetry = { problem = null; retries++ })
                }
            }
        }
    }
}
