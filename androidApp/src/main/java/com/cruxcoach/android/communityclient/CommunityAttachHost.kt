package com.cruxcoach.android.communityclient

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.NoPhotography
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.R
import java.io.File

/** How many pictures one pick of the photo picker brings at most. */
private const val PHOTOS_PER_PICK = 4

/**
 * The "+" of one composer around [content]: the sheet with „Foto“ (the system photo picker,
 * images only; without one, as on phones without Google, the document picker for images), „Kamera“
 * (the in-app camera; CAMERA is asked for only on this tap) and „Datei“ (the document picker, one
 * file). No storage or photo permission is ever needed. [content] gets the picks to show, or null
 * without [draft] or without media. [note]: one line above the three (a DM: who can open attachments).
 */
@Composable
internal fun AttachHost(draft: AttachmentDraft?, note: String? = null, content: @Composable (AttachUi?) -> Unit) {
    if (draft == null || !draft.available) {
        content(null)
        return
    }
    val context = LocalContext.current
    val state by draft.state.collectAsStateWithLifecycle()
    var sheet by rememberSaveable { mutableStateOf(false) }
    var camera by rememberSaveable { mutableStateOf(false) }
    val resolver = context.contentResolver
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(PHOTOS_PER_PICK)) { uris ->
        draft.addImages(uris.take(PHOTOS_PER_PICK).map { uri -> { resolver.openInputStream(uri) } })
    }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) draft.addFile({ resolver.openInputStream(uri) }) { describe(context, uri) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) camera = true else draft.cameraRefused()
    }
    val ui = AttachUi(
        state = state,
        files = { name -> draft.fileOf(name) },
        onAdd = { sheet = true },
        onRemove = draft::remove,
        onDismissNotice = draft::dismissNotice,
        onSettings = { openAppSettings(context) },
    )
    content(ui)
    if (sheet) {
        AttachSheet(
            onPhoto = {
                sheet = false
                photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onCamera = {
                sheet = false
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camera = true
                else permission.launch(Manifest.permission.CAMERA)
            },
            onFile = {
                sheet = false
                document.launch(arrayOf("*/*"))
            },
            onDismiss = { sheet = false },
            note = note,
        )
    }
    if (camera) {
        CameraDialog(
            target = draft::captureFile,
            onCaptured = { file ->
                camera = false
                draft.addCaptured(file)
            },
            onClose = { camera = false },
        )
    }
}

/** A picked document's name, type and size, as its provider tells them. */
private fun describe(context: Context, uri: Uri): FileFacts {
    var name: String? = null
    var size: Long? = null
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(c::getString)
                size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
            }
        }
    }
    return FileFacts(name, runCatching { context.contentResolver.getType(uri) }.getOrNull(), size)
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/**
 * The in-app camera, full screen: the back camera's preview, the shutter and ×. The photo goes
 * into a file of the outgoing folder ([target]) and from there through the same preparation as a
 * picked one (upright, no metadata). Nothing is kept if it fails.
 */
@Composable
private fun CameraDialog(target: () -> File?, onCaptured: (File) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context) }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // awaitInstance rather than getInstance(): the ListenableFuture type is not on the compile classpath (see BarcodeScanner).
    LaunchedEffect(Unit) {
        val cameras = runCatching { ProcessCameraProvider.awaitInstance(context) }.getOrNull()
        if (cameras == null) {
            failed = true
            return@LaunchedEffect
        }
        val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
        failed = runCatching {
            cameras.unbindAll()
            cameras.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
        }.isFailure
        provider = cameras
    }
    DisposableEffect(Unit) { onDispose { runCatching { provider?.unbindAll() } } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CameraControls(
            preview = { AndroidView(modifier = Modifier.fillMaxSize(), factory = { view }) },
            busy = busy,
            failed = failed,
            onShutter = shutter@{
                val file = target() ?: return@shutter
                busy = true
                view.display?.rotation?.let { capture.targetRotation = it }
                capture.takePicture(
                    ImageCapture.OutputFileOptions.Builder(file).build(),
                    ContextCompat.getMainExecutor(context),
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                            busy = false
                            onCaptured(file)
                        }

                        override fun onError(exception: ImageCaptureException) {
                            busy = false
                            file.delete()
                            failed = true
                        }
                    },
                )
            },
            onClose = onClose,
        )
    }
}

/**
 * The camera screen's controls over [preview]: × at the top, the round shutter at the bottom
 * (a spinner in it while the photo is taken); [failed]: one line instead of the preview.
 */
@Composable
internal fun CameraControls(preview: @Composable () -> Unit, busy: Boolean, failed: Boolean, onShutter: () -> Unit, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black).testTag("community_camera")) {
        if (failed) {
            Row(Modifier.align(Alignment.Center).padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.NoPhotography, null, tint = Color.White, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.community_camera_unavailable), color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
        } else {
            preview()
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp).background(Color(0x66000000), CircleShape).testTag("community_camera_close"),
        ) {
            Icon(Icons.Outlined.Close, stringResource(R.string.action_close), tint = Color.White)
        }
        val shutter = stringResource(R.string.community_camera_shutter)
        Surface(
            onClick = onShutter,
            enabled = !busy && !failed,
            shape = CircleShape,
            color = Color.White.copy(alpha = if (failed) 0.4f else 1f),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 32.dp).size(76.dp)
                .border(4.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                .semantics { contentDescription = shutter; role = Role.Button }
                .testTag("community_camera_shutter"),
        ) {
            Box(Modifier.fillMaxSize().padding(6.dp).border(2.dp, Color.Black.copy(alpha = 0.6f), CircleShape), contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(Modifier.size(32.dp), color = Color.Black, strokeWidth = 3.dp)
            }
        }
    }
}
