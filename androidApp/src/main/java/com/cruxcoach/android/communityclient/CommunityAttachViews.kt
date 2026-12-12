package com.cruxcoach.android.communityclient

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.NoPhotography
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.OutgoingAttachment
import com.cruxcoach.communityclient.OutgoingMedia
import com.cruxcoach.communityclient.OutgoingMessage
import com.cruxcoach.communityclient.OutgoingState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** What a composer's "+" shows and does: the picks, the line about the last one, and the actions on them. */
@Immutable
data class AttachUi(
    val state: AttachState,
    /** The file of a pick's local name, for its thumbnail. */
    val files: (String) -> File?,
    val onAdd: () -> Unit,
    val onRemove: (String) -> Unit,
    val onDismissNotice: () -> Unit,
    /** Opens the app's system settings (the camera was refused). */
    val onSettings: () -> Unit,
) {
    val canAdd: Boolean get() = state.items.size < OutgoingMedia.MAX_ATTACHMENTS

    /** Something picked and nothing still being prepared. */
    val canSend: Boolean get() = state.ready.isNotEmpty() && !state.preparing

    /** No more picks than a message takes: sending is refused past it (see [AttachmentDraft.take]). */
    val withinLimit: Boolean get() = state.ready.size <= OutgoingMedia.MAX_ATTACHMENTS
}

private val PICK_SIDE = 72.dp
private val PICK_SHAPE = RoundedCornerShape(10.dp)

/** The picked files' lines take at most this height; more scroll. */
private val FILES_MAX_HEIGHT = 168.dp

/** "+" next to the text field: opens the sheet with photo, camera and file. */
@Composable
internal fun AttachButton(ui: AttachUi, enabled: Boolean = true) {
    IconButton(onClick = ui.onAdd, enabled = enabled && ui.canAdd, modifier = Modifier.size(48.dp).testTag("community_attach")) {
        Icon(Icons.Outlined.AddCircleOutline, stringResource(R.string.community_attach_add), modifier = Modifier.size(26.dp))
    }
}

/** The small sheet behind "+": „Foto“, „Kamera“, „Datei“. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AttachSheet(onPhoto: () -> Unit, onCamera: () -> Unit, onFile: () -> Unit, onDismiss: () -> Unit, note: String? = null) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("community_attach_sheet"),
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            note?.let { AttachNote(it) }
            SheetEntry(Icons.Outlined.PhotoLibrary, stringResource(R.string.community_attach_photo), "community_attach_photo", onPhoto)
            SheetEntry(Icons.Outlined.PhotoCamera, stringResource(R.string.community_attach_camera), "community_attach_camera", onCamera)
            SheetEntry(Icons.Outlined.AttachFile, stringResource(R.string.community_attach_file), "community_attach_file", onFile)
        }
    }
}

/** One line above the options, with an open lock: what an attachment here means (a DM's). */
@Composable
private fun AttachNote(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).testTag("community_attach_note"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Outlined.LockOpen, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SheetEntry(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick, role = Role.Button).padding(horizontal = 24.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Icon(icon, null, tint = OrangeAccent, modifier = Modifier.size(26.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Above the composer: the line about the last pick that did not work, then the pictures as a row
 * of thumbnails and the files below, each on a line of its own as wide as the composer (the name
 * ends in „…“ on the screen), each with ×. [inset]: the space at the sides (none in a sheet that
 * has its own).
 */
@Composable
internal fun AttachStrip(ui: AttachUi, inset: Dp = 12.dp) {
    val notice = ui.state.notice
    if (notice == null && ui.state.items.isEmpty()) return
    val (pictures, others) = ui.state.items.partition { it.image }
    Column(Modifier.fillMaxWidth().testTag("community_attach_strip")) {
        notice?.let { AttachNoticeLine(it, ui.onDismissNotice, ui.onSettings, inset) }
        if (pictures.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = inset, end = inset, top = 8.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                pictures.forEachIndexed { i, item -> PickedImage(item, i + 1, ui) }
            }
        }
        if (others.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = FILES_MAX_HEIGHT).verticalScroll(rememberScrollState())
                    .padding(start = inset, end = inset, top = if (pictures.isEmpty()) 8.dp else 2.dp, bottom = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                others.forEach { PickedFile(it, ui) }
            }
        }
    }
}

@Composable
private fun PickedImage(item: PickedItem, number: Int, ui: AttachUi) {
    val label = stringResource(R.string.community_attach_image_item, number)
    Box(Modifier.size(PICK_SIDE + 6.dp)) {
        Box(
            Modifier.padding(top = 6.dp, end = 6.dp).size(PICK_SIDE).clip(PICK_SHAPE).background(MaterialTheme.colorScheme.surfaceVariant)
                .semantics { contentDescription = label }.testTag("community_attach_item"),
            contentAlignment = Alignment.Center,
        ) {
            val a = item.attachment
            if (a == null) Preparing() else LocalThumbnail(ui.files(a.localName), Modifier.fillMaxSize())
        }
        RemoveButton(label, { ui.onRemove(item.id) }, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun PickedFile(item: PickedItem, ui: AttachUi) {
    val a = item.attachment
    val context = LocalContext.current
    val name = a?.filename ?: stringResource(R.string.community_attach_preparing)
    val label = stringResource(R.string.community_media_file, name)
    val program = stringResource(R.string.community_media_program)
    val size = a?.size?.let { Formatter.formatShortFileSize(context, it) }
    Box(Modifier.fillMaxWidth()) {
        Surface(
            shape = PICK_SHAPE,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, end = 6.dp).heightIn(min = 52.dp)
                .semantics { contentDescription = listOfNotNull(label, size, program.takeIf { a?.isExecutable == true }).joinToString(", ") }
                .testTag("community_attach_item"),
        ) {
            // The end leaves room for × on the corner.
            Row(Modifier.padding(start = 10.dp, end = 22.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (a == null) {
                    Preparing()
                    Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                } else {
                    FileIcon(a)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (a.isExecutable) ProgramWarning(program)
                    }
                    size?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                }
            }
        }
        RemoveButton(label, { ui.onRemove(item.id) }, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun FileIcon(a: OutgoingAttachment, size: Dp = 24.dp) {
    val warn = a.isExecutable
    Icon(
        if (warn) Icons.Outlined.Android else Icons.AutoMirrored.Outlined.InsertDriveFile, null,
        tint = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(size),
    )
}

/** Slice 9's warning on an app or program, the same look. */
@Composable
private fun ProgramWarning(label: String) {
    Row(
        Modifier.background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(50)).padding(horizontal = 6.dp, vertical = 1.dp).testTag("community_attach_warning"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(14.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onErrorContainer, maxLines = 1)
    }
}

@Composable
private fun Preparing() {
    val label = stringResource(R.string.community_attach_preparing)
    CircularProgressIndicator(
        Modifier.size(24.dp).semantics { contentDescription = label }.testTag("community_attach_preparing"),
        color = OrangeAccent,
        strokeWidth = 2.dp,
    )
}

/** × on a pick: a small dark circle on its top corner, with a full-size touch target. */
@Composable
private fun RemoveButton(itemLabel: String, onClick: () -> Unit, modifier: Modifier) {
    val label = stringResource(R.string.community_attach_remove, itemLabel)
    Box(
        modifier.offset(x = 10.dp, y = (-10).dp).minimumInteractiveComponentSize().clickable(onClick = onClick, role = Role.Button).clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
        }.testTag("community_attach_remove"),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(24.dp).background(Color(0xE6202124), CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Close, null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}

/** Thumbnails decode one at a time: a row of picks never holds several full decodes at once. */
private val ThumbnailDecoding = Dispatchers.IO.limitedParallelism(1)

/** A picture from the outgoing folder, decoded small off the main thread. */
@Composable
internal fun LocalThumbnail(file: File?, modifier: Modifier = Modifier) {
    val bitmap by produceState<ImageBitmap?>(null, file) {
        value = file?.let { withContext(ThumbnailDecoding) { decodeThumbnail(it) } }
    }
    val image = bitmap
    if (image != null) {
        Image(image, null, contentScale = ContentScale.Crop, modifier = modifier.testTag("community_attach_thumb_loaded"))
    }
}

private fun decodeThumbnail(file: File, side: Int = 256): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

/**
 * One line about a pick that did not work, with the button that helps (camera refused: the
 * settings) and ×. With large text it may take a second line rather than lose its end.
 */
@Composable
internal fun AttachNoticeLine(notice: AttachNotice, onDismiss: () -> Unit, onSettings: () -> Unit, inset: Dp = 12.dp) {
    val error = MaterialTheme.colorScheme.error
    val large = LocalDensity.current.fontScale > COMPACT_FONT_SCALE
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = inset, end = if (inset > 4.dp) 4.dp else 0.dp).testTag("community_attach_notice"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (notice == AttachNotice.CAMERA_REFUSED) Icons.Outlined.NoPhotography else Icons.Outlined.ErrorOutline, null, tint = error, modifier = Modifier.size(16.dp))
        Text(
            stringResource(noticeText(notice)),
            color = error,
            style = MaterialTheme.typography.labelLarge,
            maxLines = if (large) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 6.dp),
        )
        if (notice == AttachNotice.CAMERA_REFUSED) {
            val settings = stringResource(R.string.community_attach_settings)
            if (large) {
                IconButton(onClick = onSettings, modifier = Modifier.size(40.dp).testTag("community_attach_settings")) {
                    Icon(Icons.Outlined.Settings, settings, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                }
            } else {
                TextButton(onClick = onSettings, modifier = Modifier.testTag("community_attach_settings")) { Text(settings, maxLines = 1) }
            }
        }
        IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp).testTag("community_attach_dismiss")) {
            Icon(Icons.Outlined.Close, stringResource(R.string.community_attach_dismiss), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

private fun noticeText(notice: AttachNotice): Int = when (notice) {
    AttachNotice.TOO_BIG_IMAGE -> R.string.community_attach_too_big_image
    AttachNotice.TOO_BIG_FILE -> R.string.community_attach_too_big_file
    AttachNotice.AUDIO -> R.string.community_attach_audio
    AttachNotice.PROGRAM -> R.string.community_attach_program
    AttachNotice.VIDEO -> R.string.community_attach_video
    AttachNotice.UNSUPPORTED -> R.string.community_attach_unsupported
    AttachNotice.UNREADABLE -> R.string.community_attach_unreadable
    AttachNotice.LIMIT -> R.string.community_attach_limit
    AttachNotice.CAMERA_REFUSED -> R.string.community_attach_camera_refused
}

/**
 * An own message's attachments while it is on its way: a row of small thumbnails, the file names
 * below, each on a line of its own no wider than the message (the name ends in „…“ on the
 * screen), all from the outgoing folder; while they upload a thin bar with the share as a chip.
 */
@Composable
internal fun OutgoingAttachments(item: OutgoingMessage) {
    if (item.attachments.isEmpty()) return
    val files = LocalCommunityMedia.current?.store?.outgoing
    val (pictures, others) = item.attachments.partition { it.kind == MediaKind.IMAGE }
    Column(Modifier.fillMaxWidth().padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (pictures.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pictures.forEachIndexed { i, a ->
                    val label = stringResource(R.string.community_attach_image_item, i + 1)
                    Box(Modifier.size(56.dp).clip(MEDIA_SHAPE).background(MaterialTheme.colorScheme.surfaceVariant).semantics { contentDescription = label }) {
                        LocalThumbnail(files?.fileOf(a.localName), Modifier.fillMaxSize())
                    }
                }
            }
        }
        for (a in others) {
            val label = stringResource(R.string.community_media_file, a.filename.orEmpty())
            Row(
                Modifier.heightIn(min = 40.dp).background(MaterialTheme.colorScheme.surfaceVariant, MEDIA_SHAPE)
                    .padding(horizontal = 8.dp, vertical = 6.dp).semantics(mergeDescendants = true) { contentDescription = label },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FileIcon(a, 20.dp)
                Text(a.filename.orEmpty(), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
        }
        val progress = item.uploadProgress
        if (item.state == OutgoingState.SENDING && progress != null) UploadProgress(progress)
    }
}

/** The upload's share: a thin bar and "42 %" as a chip; TalkBack reads "Uploading, 42 %". */
@Composable
internal fun UploadProgress(progress: Float) {
    val percent = (progress * 100).toInt().coerceIn(0, 100)
    val label = stringResource(R.string.community_upload_progress, percent)
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f)
        }.testTag("community_upload_progress"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            color = OrangeAccent,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)),
        )
        Row(
            Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Outlined.CloudUpload, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(14.dp))
            Text(stringResource(R.string.community_upload_percent, percent), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1)
        }
    }
}
