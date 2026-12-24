package com.cruxcoach.android.ui.training.fuel

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.repeatOnLifecycle
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.findActivity
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay

/**
 * Full-screen barcode scanner (FEAT-069). CameraX preview plus ZXing on the
 * luminance plane – no Google Play services, nothing stored or sent; the
 * code is looked up in the on-device product database by the caller.
 */
@Composable
fun BarcodeScannerDialog(onResult: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var asked by remember { mutableStateOf(false) }
    // Refused for good: Android no longer asks, only the app settings can allow it.
    var refused by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        refused = !it && context.findActivity()?.let { a -> !ActivityCompat.shouldShowRequestPermissionRationale(a, Manifest.permission.CAMERA) } == true
        asked = true
    }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.CAMERA) }
    // Back from the app settings.
    LifecycleResumeEffect(Unit) {
        granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        onPauseOrDispose { }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).testTag("fuel_scanner")) {
            if (granted) {
                var picture by remember { mutableStateOf(true) }
                CameraPreview(onResult, onPicture = { picture = it })
                Box(
                    Modifier.align(Alignment.Center).fillMaxWidth(0.8f).height(160.dp)
                        .border(2.dp, Color.White, MaterialTheme.shapes.medium),
                )
                Text(stringResource(if (picture) R.string.trf_scan_hint else R.string.trf_scan_no_picture), color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(32.dp).testTag("fuel_scanner_hint"))
            } else if (asked) {
                Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.trf_scan_permission), color = Color.White)
                    TextButton(
                        onClick = { if (refused) openAppSettings(context) else permission.launch(Manifest.permission.CAMERA) },
                        modifier = Modifier.testTag("fuel_scanner_allow"),
                    ) { Text(stringResource(if (refused) R.string.board_sync_open_settings else R.string.relay_bt_name_permission_action)) }
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).testTag("fuel_scanner_close")) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.tr_action_cancel), tint = Color.White)
            }
        }
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    runCatching { (context.findActivity() ?: context).startActivity(intent) }
}

/** How long the camera may show nothing before the scanner says so. Slow phones need two seconds just to open it. */
private const val NO_PICTURE_MS = 3_500L

/**
 * The camera behind the frame. [onPicture] says whether it shows anything: another app can hold it, and with the camera
 * switched off in the quick settings Android delivers black frames instead of an error.
 */
@Composable
private fun CameraPreview(onResult: (String) -> Unit, onPicture: (Boolean) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val done = remember { AtomicBoolean(false) }
    val reader = remember {
        MultiFormatReader().apply {
            setHints(mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E),
                DecodeHintType.TRY_HARDER to true,
            ))
        }
    }
    val view = remember { PreviewView(context) }
    // awaitInstance rather than getInstance(): the ListenableFuture type is not on
    // the compile classpath next to the Health Connect client (Guava's empty
    // listenablefuture artifact replaces it there).
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val lastPicture = remember { AtomicLong(SystemClock.elapsedRealtime()) }
    val report by rememberUpdatedState(onPicture)
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            lastPicture.set(SystemClock.elapsedRealtime())
            while (true) {
                delay(500)
                report(SystemClock.elapsedRealtime() - lastPicture.get() < NO_PICTURE_MS)
            }
        }
    }
    LaunchedEffect(Unit) {
        val cameras = ProcessCameraProvider.awaitInstance(context)
        val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                ).build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(executor) { image ->
            val code = image.use { frame ->
                val luma = brightness(frame)
                if (luma != null && !isBlack(luma)) lastPicture.set(SystemClock.elapsedRealtime())
                luma?.let { decode(reader, it, frame) }
            }
            if (code != null && done.compareAndSet(false, true)) {
                ContextCompat.getMainExecutor(context).execute { onResult(code) }
            }
        }
        runCatching {
            cameras.unbindAll()
            cameras.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }
        provider = cameras
    }
    // Unbind first, so no frame reaches the analyzer after its executor is gone.
    DisposableEffect(Unit) { onDispose { runCatching { provider?.unbindAll() }; executor.shutdown() } }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { view })
}

/** A frame of a camera that is switched off: every pixel black, with room for the format's 16 and some noise. */
internal fun isBlack(luma: ByteArray): Boolean = luma.indices.step(BLACK_SAMPLE_STEP).none { (luma[it].toInt() and 0xFF) > BLACK_MAX }

private const val BLACK_MAX = 24
/** A prime, so the samples do not all fall into the same columns. */
private const val BLACK_SAMPLE_STEP = 101

/** The frame's brightness (the Y plane) without the padding at the row ends. */
private fun brightness(image: ImageProxy): ByteArray? {
    val plane = image.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    val rowStride = plane.rowStride
    val width = image.width
    val height = image.height
    val luma = ByteArray(width * height)
    for (y in 0 until height) {
        buffer.position(y * rowStride)
        buffer.get(luma, y * width, width)
    }
    return luma
}

/**
 * Reads EAN/UPC from [luma]. The frame is turned upright first: 1D
 * readers scan rows, and a barcode held level in a portrait UI lies
 * vertically in the sensor's landscape frame.
 */
private fun decode(reader: MultiFormatReader, luma: ByteArray, image: ImageProxy): String? {
    val width = image.width
    val height = image.height
    val (data, w, h) = when (image.imageInfo.rotationDegrees) {
        90, 270 -> Triple(rotate90(luma, width, height), height, width)
        else -> Triple(luma, width, height)
    }
    val source = PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)
    return try {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: NotFoundException) {
        null
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
}

private fun rotate90(src: ByteArray, width: Int, height: Int): ByteArray {
    val out = ByteArray(src.size)
    var i = 0
    for (x in 0 until width) {
        for (y in height - 1 downTo 0) {
            out[i++] = src[y * width + x]
        }
    }
    return out
}
