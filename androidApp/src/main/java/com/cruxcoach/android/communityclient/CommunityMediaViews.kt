package com.cruxcoach.android.communityclient

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.Blurhash
import com.cruxcoach.communityclient.MediaAttachment
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MediaRef
import com.cruxcoach.communityclient.ReadTokenState
import kotlinx.coroutines.launch

/**
 * What a room's rows need for media: the community's store, whether the room is private (its
 * media never reach the disk), and the screen's image viewer, video player, voice player and save dialog.
 */
@Stable
internal class MediaEnv(
    val store: CommunityMediaStore,
    val privateRoom: Boolean,
    val audio: AudioControl,
    val openImages: (List<MediaAttachment>, Int) -> Unit,
    val playVideo: (MediaAttachment) -> Unit,
    /** "Save": downloads and checks the attachment, then opens the system's save dialog. */
    val save: (MediaAttachment) -> Unit,
    /** "Save" from the player, with the checked body it already holds: nothing is downloaded again. */
    val saveHeld: (MediaAttachment, MediaBody) -> Unit = { attachment, _ -> save(attachment) },
)

/** Set by the room and thread screens; without it messages show their text only, links included. */
internal val LocalCommunityMedia = staticCompositionLocalOf<MediaEnv?> { null }

internal val MEDIA_SHAPE = RoundedCornerShape(8.dp)
private val MAX_IMAGE_WIDTH = 300.dp
private val MAX_IMAGE_HEIGHT = 320.dp
private val MIN_IMAGE_SIDE = 64.dp
private val GRID_GAP = 3.dp
private const val GRID_TILES = 4

/**
 * A message's attachments: one image at its size, several as a compact grid (a tap opens the
 * viewer, which swipes between them), then a card per video, a player row per voice note and a
 * chip per file. Below the images one line says what keeps them from showing, with the button that helps.
 * What takes a tap takes the long press away from the message's row, so it calls [onLongPress] itself.
 */
@Composable
internal fun MessageAttachments(attachments: List<MediaAttachment>, env: MediaEnv, onLongPress: (() -> Unit)? = null) {
    val images = attachments.filter { it.kind == MediaKind.IMAGE }
    val problems = remember(attachments) { mutableStateMapOf<String, MediaProblem>() }
    var retries by remember(attachments) { mutableIntStateOf(0) }
    val approvals by env.store.tokens.approvals.collectAsState()
    val attempt = "$retries-$approvals"
    val report: (String, MediaProblem?) -> Unit = { url, problem ->
        if (problem == null) {
            problems.remove(url)
        } else {
            problems[url] = problem
        }
    }
    Column(Modifier.padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (images.size == 1) {
            SingleImage(images[0], env, attempt, onLongPress, report)
        } else if (images.size > 1) {
            ImageGrid(images, env, attempt, onLongPress, report)
        }
        worst(problems.values)?.let { problem ->
            ImageStatusLine(problem, env, onRetry = { problems.clear(); retries++ })
        }
        attachments.forEach { attachment ->
            when (attachment.kind) {
                MediaKind.VIDEO -> VideoCard(attachment, env, onLongPress)
                MediaKind.VOICE -> VoiceNoteRow(attachment, env)
                MediaKind.FILE -> FileChip(attachment, env, onLongPress)
                MediaKind.IMAGE -> Unit
            }
        }
    }
}

private fun worst(problems: Collection<MediaProblem>): MediaProblem? =
    listOf(MediaProblem.NEEDS_APPROVAL, MediaProblem.FAILED, MediaProblem.CORRUPT, MediaProblem.TOO_LARGE).firstOrNull { it in problems }

/** One image as large as its `dim` allows in the row: at most 300 × 320 dp, its aspect kept. */
@Composable
private fun SingleImage(attachment: MediaAttachment, env: MediaEnv, attempt: String, onLongPress: (() -> Unit)?, report: (String, MediaProblem?) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val aspect = (attachment.aspect ?: (4f / 3f)).coerceIn(0.3f, 4f)
        val natural = attachment.width?.let { with(density) { it.toDp() } }?.coerceAtLeast(160.dp) ?: MAX_IMAGE_WIDTH
        var width = minOf(maxWidth, MAX_IMAGE_WIDTH, natural)
        var height = width / aspect
        if (height > MAX_IMAGE_HEIGHT) {
            height = MAX_IMAGE_HEIGHT
            width = height * aspect
        }
        height = height.coerceAtLeast(MIN_IMAGE_SIDE)
        ImageTile(attachment, env, attempt, width, height, onOpen = { env.openImages(listOf(attachment), 0) }, onLongPress = onLongPress, report = report)
    }
}

/** Two or three images in one row, four and more as 2 × 2 with "+n" on the last tile. */
@Composable
private fun ImageGrid(images: List<MediaAttachment>, env: MediaEnv, attempt: String, onLongPress: (() -> Unit)?, report: (String, MediaProblem?) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val full = minOf(maxWidth, MAX_IMAGE_WIDTH)
        val perRow = if (images.size == 3) 3 else 2
        val side = (full - GRID_GAP * (perRow - 1)) / perRow
        val shown = images.take(GRID_TILES)
        Column(verticalArrangement = Arrangement.spacedBy(GRID_GAP)) {
            shown.chunked(perRow).forEachIndexed { row, tiles ->
                Row(horizontalArrangement = Arrangement.spacedBy(GRID_GAP)) {
                    tiles.forEachIndexed { column, attachment ->
                        val index = row * perRow + column
                        val more = if (index == GRID_TILES - 1) images.size - GRID_TILES else 0
                        ImageTile(
                            attachment, env, attempt, side, side,
                            onOpen = { env.openImages(images, index) }, onLongPress = onLongPress, report = report, more = more,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageTile(
    attachment: MediaAttachment,
    env: MediaEnv,
    attempt: String,
    width: Dp,
    height: Dp,
    onOpen: () -> Unit,
    onLongPress: (() -> Unit)?,
    report: (String, MediaProblem?) -> Unit,
    more: Int = 0,
) {
    val mime = attachment.mime ?: return
    val description = attachment.alt ?: attachment.name
    val open = stringResource(R.string.community_media_open)
    val density = LocalDensity.current
    MediaImage(
        ref = attachment.ref,
        mime = mime,
        blurhash = attachment.blurhash,
        env = env,
        attempt = attempt,
        widthPx = with(density) { width.roundToPx() },
        heightPx = with(density) { height.roundToPx() },
        onProblem = { report(attachment.url, it) },
        modifier = Modifier.size(width, height)
            .combinedClickable(onClickLabel = open, role = Role.Image, onLongClick = onLongPress, onClick = onOpen)
            .semantics { contentDescription = description },
    ) {
        if (more > 0) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                Text("+$more", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * An image through the community's own loader: its blurhash (or a neutral field) until it is
 * there, a symbol for what kept it away. [attempt] changes after "Retry" or a granted signature.
 */
@Composable
internal fun MediaImage(
    ref: MediaRef,
    mime: String,
    blurhash: String?,
    env: MediaEnv,
    attempt: String,
    widthPx: Int,
    heightPx: Int,
    onProblem: (MediaProblem?) -> Unit,
    modifier: Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    shape: RoundedCornerShape? = MEDIA_SHAPE,
    showProblem: Boolean = true,
    overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {},
) {
    val request = remember(ref.url, mime, attempt, widthPx, heightPx, env.privateRoom) {
        env.store.imageRequest(ref, mime, env.privateRoom, widthPx, heightPx, attempt)
    }
    val painter = rememberAsyncImagePainter(request, env.store.imageLoader)
    val state = painter.state
    // Only this request's failure counts: right after "Retry" the painter still holds the last one,
    // and a new failure of the same kind must be told again, however fast it comes.
    val problem = problemFor(state, request)
    LaunchedEffect(problem, request) { onProblem(problem) }
    Box(modifier.then(if (shape != null) Modifier.clip(shape) else Modifier).background(MaterialTheme.colorScheme.surfaceVariant)) {
        val loaded = state is AsyncImagePainter.State.Success
        if (!loaded) BlurhashField(blurhash, widthPx, heightPx, Modifier.matchParentSize())
        Image(
            painter, contentDescription = null, contentScale = contentScale,
            modifier = Modifier.matchParentSize().testTag(if (loaded) "community_media_image_loaded" else "community_media_image"),
        )
        if (problem != null && showProblem) {
            Icon(
                problemIcon(problem), null, tint = Color.White,
                modifier = Modifier.align(Alignment.Center).size(36.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape).padding(7.dp),
            )
        }
        overlay()
    }
}

private fun problemIcon(problem: MediaProblem): ImageVector = when (problem) {
    MediaProblem.NEEDS_APPROVAL -> Icons.Outlined.Image
    MediaProblem.CORRUPT, MediaProblem.TOO_LARGE, MediaProblem.UNPLAYABLE -> Icons.Outlined.BrokenImage
    MediaProblem.FAILED -> Icons.Outlined.CloudOff
}

/** The colour field of [hash] scaled to the box, or nothing (the box's neutral colour shows). */
@Composable
internal fun BlurhashField(hash: String?, widthPx: Int, heightPx: Int, modifier: Modifier) {
    val bitmap = remember(hash, widthPx, heightPx) {
        hash ?: return@remember null
        // At most 32 on the long side: the field is a blur, scaled up when drawn.
        val wide = widthPx >= heightPx
        val w = if (wide) 32 else maxOf(4, 32 * widthPx / maxOf(heightPx, 1))
        val h = if (wide) maxOf(4, 32 * heightPx / maxOf(widthPx, 1)) else 32
        Blurhash.decode(hash, w, h)
            ?.let { Bitmap.createBitmap(it, w, h, Bitmap.Config.ARGB_8888).asImageBitmap() }
    } ?: return
    Image(bitmap, null, modifier, contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Low)
}

/**
 * The one line under images that do not show: "Load images" (Amber; a tap asks one signature for
 * the next hour), "Retry" after a refused signature or a failed load, "File damaged" when the
 * bytes did not match their hash.
 */
@Composable
internal fun ImageStatusLine(problem: MediaProblem, env: MediaEnv, onRetry: () -> Unit) {
    val scope = rememberCoroutineScope()
    val tokenState by env.store.tokens.state.collectAsState()
    when (problem) {
        MediaProblem.NEEDS_APPROVAL -> {
            val signing = tokenState == ReadTokenState.SIGNING
            val refused = tokenState == ReadTokenState.REFUSED
            FilledTonalButton(
                onClick = { scope.launch { env.store.approve() } },
                enabled = !signing,
                modifier = Modifier.heightIn(min = 40.dp).testTag("community_media_approve"),
            ) {
                if (signing) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(if (refused) Icons.Outlined.Refresh else Icons.Outlined.Image, null, Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (refused) R.string.community_list_retry else R.string.community_media_load_images), maxLines = 1)
            }
        }
        MediaProblem.FAILED -> MediaStatusLine(Icons.Outlined.CloudOff, stringResource(R.string.community_media_failed), action = onRetry)
        MediaProblem.CORRUPT, MediaProblem.UNPLAYABLE -> MediaStatusLine(Icons.Outlined.BrokenImage, stringResource(R.string.community_media_corrupt), error = true)
        MediaProblem.TOO_LARGE -> MediaStatusLine(Icons.Outlined.BrokenImage, stringResource(R.string.community_media_too_large), error = true)
    }
}

/** One line: a symbol, a few words, and the button that helps ("Retry", or [actionLabel]); only its symbol at large font sizes. */
@Composable
internal fun MediaStatusLine(
    icon: ImageVector?,
    text: String,
    error: Boolean = false,
    action: (() -> Unit)? = null,
    actionLabel: String = stringResource(R.string.community_list_retry),
    actionIcon: ImageVector = Icons.Outlined.Refresh,
    modifier: Modifier = Modifier,
    color: Color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 32.dp).testTag("community_media_status"), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, tint = color, modifier = Modifier.size(16.dp)) }
        Text(
            text, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(start = if (icon != null) 4.dp else 0.dp, end = 4.dp),
        )
        if (action != null) {
            if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) {
                IconButton(onClick = action, modifier = Modifier.size(40.dp).testTag("community_media_action")) {
                    Icon(actionIcon, actionLabel, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                }
            } else {
                TextButton(
                    onClick = action,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.testTag("community_media_action"),
                ) { Text(actionLabel, maxLines = 1) }
            }
        }
    }
}

/**
 * A video: poster (or blurhash) with a play symbol, its length and size as chips. Nothing of the
 * video loads before a tap; the tap downloads it, checks it and plays it here.
 */
@Composable
private fun VideoCard(attachment: MediaAttachment, env: MediaEnv, onLongPress: (() -> Unit)?) {
    val context = LocalContext.current
    val duration = attachment.durationSeconds?.let(::formatDuration)
    val description = duration?.let { stringResource(R.string.community_media_video_duration, it) } ?: stringResource(R.string.community_media_video)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val aspect = (attachment.aspect ?: (16f / 9f)).coerceIn(0.5f, 2.4f)
        var width = minOf(maxWidth, MAX_IMAGE_WIDTH)
        var height = width / aspect
        if (height > MAX_IMAGE_HEIGHT * 0.75f) {
            height = MAX_IMAGE_HEIGHT * 0.75f
            width = height * aspect
        }
        val density = LocalDensity.current
        // A narrow card at a large font has room for the length only.
        val sizeFits = width >= 110.dp * density.fontScale
        val box = Modifier.size(width, height)
            .clip(MEDIA_SHAPE)
            .combinedClickable(onClickLabel = stringResource(R.string.community_media_play), role = Role.Button, onLongClick = onLongPress) { env.playVideo(attachment) }
            .semantics { contentDescription = description }
            .testTag("community_media_video")
        val poster = attachment.poster
        val posterType = poster?.let(MediaAttachment::posterType)
        val saving by env.store.saving.collectAsState()
        val chips: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {
            Box(Modifier.align(Alignment.Center).size(52.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
                if (saving == attachment.url) {
                    CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 2.dp, trackColor = Color.White.copy(alpha = 0.3f))
                } else {
                    Icon(Icons.Outlined.PlayArrow, null, tint = Color.White, modifier = Modifier.size(36.dp))
                }
            }
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                duration?.let { MediaChip(it) } ?: Spacer(Modifier)
                attachment.size?.takeIf { sizeFits }?.let { MediaChip(Formatter.formatShortFileSize(context, it)) }
            }
        }
        if (poster != null && posterType != null) {
            MediaImage(
                poster, posterType, attachment.blurhash, env, attempt = "poster",
                widthPx = with(density) { width.roundToPx() }, heightPx = with(density) { height.roundToPx() },
                onProblem = {}, modifier = box, showProblem = false, overlay = chips,
            )
        } else {
            Box(box.background(MaterialTheme.colorScheme.surfaceVariant)) {
                BlurhashField(attachment.blurhash, with(density) { width.roundToPx() }, with(density) { height.roundToPx() }, Modifier.matchParentSize())
                chips()
            }
        }
    }
}

/** A small dark chip on media (length, size), readable on any picture. */
@Composable
private fun MediaChip(text: String) {
    Text(
        text, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1,
        modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/**
 * A file: its symbol, name and size, with a warning chip for apps and programs. A tap offers
 * only "Save" (downloaded, checked, then the system's save dialog); it is never opened.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun FileChip(attachment: MediaAttachment, env: MediaEnv, onLongPress: (() -> Unit)?) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val size = attachment.size?.let { Formatter.formatShortFileSize(context, it) }
    val warn = attachment.isExecutable
    val program = stringResource(R.string.community_media_program)
    val description = listOfNotNull(stringResource(R.string.community_media_file, attachment.name), size, program.takeIf { warn }).joinToString(", ")
    val saving by env.store.saving.collectAsState()
    val busy = saving == attachment.url
    Box {
        Surface(
            shape = MEDIA_SHAPE,
            color = MaterialTheme.colorScheme.surfaceVariant,
            // As Surface(onClick) does it, which knows no long press.
            modifier = Modifier.widthIn(max = MAX_IMAGE_WIDTH).minimumInteractiveComponentSize().clip(MEDIA_SHAPE)
                .combinedClickable(enabled = !busy, onLongClick = onLongPress) { menu = true }
                .semantics { contentDescription = description }.testTag("community_media_file"),
        ) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    if (warn) Icons.Outlined.Android else Icons.AutoMirrored.Outlined.InsertDriveFile, null,
                    tint = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
                Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(attachment.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        size?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                        if (warn) WarningChip(program)
                    }
                }
                if (busy) {
                    val track = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                    CircularProgressIndicator(Modifier.size(20.dp).testTag("community_media_saving"), strokeWidth = 2.dp, trackColor = track)
                } else {
                    Icon(Icons.Outlined.Save, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.community_media_save)) },
                leadingIcon = { Icon(Icons.Outlined.Save, null) },
                onClick = { menu = false; env.save(attachment) },
                modifier = Modifier.testTag("community_media_file_save"),
            )
        }
    }
}

@Composable
private fun WarningChip(label: String) {
    Row(
        Modifier.background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(50)).padding(horizontal = 6.dp, vertical = 1.dp).testTag("community_media_warning"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(14.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onErrorContainer, maxLines = 1)
    }
}
