package com.cruxcoach.android.communityclient

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MusicOff
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.MediaAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * A voice note: play or pause, a thin progress bar and its length. Nothing loads before the tap;
 * it plays here, never in another app. Unplayable, one line and "Save" take the bar's place.
 */
@Composable
internal fun VoiceNoteRow(attachment: MediaAttachment, env: MediaEnv) {
    val state by env.audio.state.collectAsState()
    val mine = state.url == attachment.url
    val playing = mine && state.playing
    val loading = mine && state.loading
    val problem = if (mine) state.problem else null
    val durationMs = if (mine && state.durationMs > 0) state.durationMs else ((attachment.durationSeconds ?: 0.0) * 1000).toInt()
    val length = formatDuration(durationMs / 1000.0)
    val description = stringResource(if (playing) R.string.community_media_voice_playing else R.string.community_media_voice_paused, length)
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().testTag("community_media_voice"),
    ) {
        if (problem != null) {
            // Unplayable or not loaded: the problem's symbol takes the play button's place, one line says why.
            Row(Modifier.heightIn(min = 44.dp).padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                PlaybackProblem(
                    problem, unplayableIcon = Icons.Outlined.MusicOff,
                    onSave = { env.save(attachment) }, onRetry = { env.audio.toggle(attachment, env.privateRoom) },
                )
            }
            return@Surface
        }
        Row(Modifier.heightIn(min = 44.dp).padding(start = 2.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { env.audio.toggle(attachment, env.privateRoom) },
                modifier = Modifier.size(44.dp).semantics { contentDescription = description }.testTag("community_media_voice_toggle"),
            ) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null, tint = OrangeAccent, modifier = Modifier.size(26.dp))
                }
            }
            val position = if (mine) state.positionMs else 0
            LinearProgressIndicator(
                progress = { if (durationMs > 0) (position.toFloat() / durationMs).coerceIn(0f, 1f) else 0f },
                color = OrangeAccent,
                trackColor = MaterialTheme.colorScheme.outlineVariant,
                strokeCap = StrokeCap.Round,
                drawStopIndicator = {},
                modifier = Modifier.weight(1f).height(4.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                if (mine && position > 0) formatDuration(position / 1000.0) else length,
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
        }
    }
}

/** Why a voice note or video does not play, in one line, with "Save" (unplayable here) or "Retry" (not loaded). */
@Composable
private fun PlaybackProblem(
    problem: MediaProblem,
    unplayableIcon: ImageVector,
    onSave: () -> Unit,
    onRetry: () -> Unit,
    color: Color? = null,
) {
    when (problem) {
        MediaProblem.UNPLAYABLE -> MediaStatusLine(
            unplayableIcon, stringResource(R.string.community_media_unplayable),
            action = onSave, actionLabel = stringResource(R.string.community_media_save), actionIcon = Icons.Outlined.Save,
            color = color ?: MaterialTheme.colorScheme.onSurfaceVariant,
        )
        MediaProblem.CORRUPT -> MediaStatusLine(Icons.Outlined.ErrorOutline, stringResource(R.string.community_media_corrupt), error = true)
        MediaProblem.TOO_LARGE -> MediaStatusLine(Icons.Outlined.ErrorOutline, stringResource(R.string.community_media_too_large), error = true)
        MediaProblem.FAILED, MediaProblem.NEEDS_APPROVAL -> MediaStatusLine(
            Icons.Outlined.CloudOff, stringResource(R.string.community_media_failed), action = onRetry,
            color = color ?: MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A video full screen: downloaded into the app's cache (a private room's into memory), checked
 * against its hash, then played here with a [MediaPlayer]. A tap pauses and plays on; the bar
 * offers "Save". The download goes when the player closes.
 */
@Composable
internal fun VideoPlayer(attachment: MediaAttachment, env: MediaEnv, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        var body by remember { mutableStateOf<MediaBody?>(null) }
        var problem by remember { mutableStateOf<MediaProblem?>(null) }
        var attempt by remember { mutableIntStateOf(0) }
        LaunchedEffect(attempt) {
            problem = null
            body = try {
                env.store.downloadApproving(attachment, env.privateRoom)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = problemOf(e)
                null
            } catch (e: OutOfMemoryError) {
                problem = MediaProblem.TOO_LARGE
                null
            }
        }
        val current = body
        DisposableEffect(current) { onDispose { env.store.release(current) } }
        val saving by env.store.saving.collectAsState()
        // The checked video that plays is what gets saved: nothing is downloaded a second time, and
        // nothing is offered while the player's own download runs.
        val save = { if (current != null) env.saveHeld(attachment, current) else env.save(attachment) }
        Box(Modifier.fillMaxSize().background(Color.Black).testTag("community_media_player"), contentAlignment = Alignment.Center) {
            val shown = problem
            when {
                shown != null -> Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.padding(16.dp).widthIn(max = 360.dp)) {
                    Box(Modifier.padding(horizontal = 12.dp)) {
                        PlaybackProblem(shown, Icons.Outlined.VideocamOff, onSave = save, onRetry = { attempt++ })
                    }
                }
                current == null -> CircularProgressIndicator(color = Color.White)
                else -> VideoSurface(current, onUnplayable = { problem = MediaProblem.UNPLAYABLE })
            }
            Box(Modifier.align(Alignment.TopCenter)) {
                ViewerBar(position = null, onClose = onClose, onSave = save.takeIf { current != null || shown != null }, saving = saving == attachment.url)
            }
        }
    }
}

/** The video itself: plays with audio focus, pauses when another app or a call takes it and when the app goes to the background. */
@Composable
private fun VideoSurface(body: MediaBody, onUnplayable: () -> Unit) {
    val context = LocalContext.current
    val player = remember(body) { MediaPlayer() }
    val playingState = remember(body) { mutableStateOf(false) }
    var playing by playingState
    var aspect by remember(body) { mutableFloatStateOf(16f / 9f) }
    var position by remember(body) { mutableIntStateOf(0) }
    var duration by remember(body) { mutableIntStateOf(0) }
    var prepared by remember(body) { mutableStateOf(false) }
    val attributes = remember { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build() }
    val focus = remember(body) {
        MediaFocus(context, attributes, speech = false) {
            runCatching { player.pause() }
            playingState.value = false
        }
    }
    val pause = {
        runCatching { if (player.isPlaying) player.pause() }
        playing = false
        focus.abandon()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player) {
        try {
            player.setAudioAttributes(attributes)
            when (body) {
                is MediaBody.OnDisk -> player.setDataSource(body.file.path)
                is MediaBody.InMemory -> player.setDataSource(BytesDataSource(body.bytes))
            }
            player.setOnPreparedListener {
                duration = it.duration.coerceAtLeast(0)
                prepared = true
                // Ready while the app is in the background: it waits there for a tap instead of starting.
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && focus.request()) {
                    it.start()
                    playing = true
                }
            }
            player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) aspect = w.toFloat() / h }
            player.setOnCompletionListener {
                playing = false
                focus.abandon()
            }
            player.setOnErrorListener { _, _, _ ->
                playing = false
                focus.abandon()
                onUnplayable()
                true
            }
            player.prepareAsync()
        } catch (e: Exception) {
            onUnplayable()
        }
        onDispose {
            runCatching { player.stop() }
            player.release()
            focus.abandon()
        }
    }
    DisposableEffect(lifecycle, player) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) pause() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(playing) {
        while (playing) {
            position = runCatching { player.currentPosition }.getOrDefault(position)
            delay(250)
        }
    }
    val toggle = {
        if (runCatching { player.isPlaying }.getOrDefault(false)) {
            pause()
        } else if (prepared && focus.request()) {
            runCatching { player.start() }
            playing = runCatching { player.isPlaying }.getOrDefault(false)
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            runCatching { player.setDisplay(holder) }
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            runCatching { player.setDisplay(null) }
                        }
                    })
                }
            },
            modifier = Modifier.fillMaxWidth().aspectRatio(aspect).clickable(onClick = toggle),
        )
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = toggle, modifier = Modifier.testTag("community_media_video_toggle")) {
                Icon(
                    if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    stringResource(if (playing) R.string.community_media_pause else R.string.community_media_play),
                    tint = Color.White,
                )
            }
            LinearProgressIndicator(
                progress = { if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f },
                color = OrangeAccent, trackColor = Color.White.copy(alpha = 0.3f), drawStopIndicator = {},
                modifier = Modifier.weight(1f).height(4.dp),
            )
            Text(
                formatDuration(position / 1000.0) + " / " + formatDuration(duration / 1000.0),
                color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Clip,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

/** `m:ss`, or `h:mm:ss` from an hour on. */
internal fun formatDuration(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
