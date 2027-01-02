package com.cruxcoach.android.ui.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.location.LocationManagerCompat
import com.cruxcoach.android.BuildConfig
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.common.ErrorCard
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.android.ui.theme.SuccessGreen
import com.cruxcoach.android.util.ApkShareHelper
import com.cruxcoach.android.util.LocalShareService

/**
 * Copies [text] to the system clipboard under [label] and shows a short
 * confirmation toast. Android 13+ shows its own system-level clipboard
 * confirmation too; the toast on top is harmless duplication but keeps
 * the UX consistent across Android versions.
 */
internal fun copyToClipboardWithToast(
    context: Context,
    label: String,
    text: String,
    toastMessage: String,
    sensitive: Boolean = false,
) {
    copyToClipboard(context, text, label, sensitive)
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}

/** Trailing-icon copy button — Material outlined ContentCopy, Orange-tinted. */
@Composable
private fun CopyIconButton(onClick: () -> Unit, contentDescription: String) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(
            imageVector = Icons.Outlined.ContentCopy,
            contentDescription = contentDescription,
            tint = OrangeAccent,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Full-width "URL + copy icon" row. Long URLs used to push the trailing
 * [CopyIconButton] out of the viewport in a naked [Row] (no weight on
 * the Text, no fillMaxWidth on the Row). Wrapping both into this helper
 * keeps the icon visible, makes the whole row clickable so the user
 * doesn't have to target the 36 dp icon, and shares a single path to
 * the clipboard + confirmation toast.
 */
@Composable
private fun CopyableUrlRow(
    url: String,
    clipLabel: String,
    toastMessage: String,
    textStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodySmall,
    textColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant,
    fontWeight: FontWeight = FontWeight.Normal,
) {
    val context = LocalContext.current
    val onCopy = {
        copyToClipboardWithToast(
            context = context,
            label = clipLabel,
            text = url,
            toastMessage = toastMessage,
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onCopy),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            url,
            modifier = Modifier.weight(1f),
            style = textStyle,
            color = textColor,
            fontWeight = fontWeight,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        )
        CopyIconButton(
            onClick = onCopy,
            contentDescription = stringResource(R.string.action_copy),
        )
    }
}

/** What Android's settings call the permission missing in [results], the answer to the offline share's request. */
@StringRes
internal fun missingSharePermission(results: Map<String, Boolean>): Int = when {
    Manifest.permission.NEARBY_WIFI_DEVICES in results -> R.string.settings_share_permission_nearby
    // Android 12 offers the approximate location alone; the hotspot needs the precise one.
    results[Manifest.permission.ACCESS_COARSE_LOCATION] == true -> R.string.settings_share_permission_location_precise
    else -> R.string.settings_share_permission_location
}

@Composable
internal fun AppShareSection(
    onNavigateToBugReport: (title: String, description: String) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val activity = LocalActivity.current
    val shareState by LocalShareService.state.collectAsStateWithLifecycle()
    var errorMessage by remember { mutableStateOf<String?>(null) }
    /** The permission the hotspot needs and did not get: its name in Android's settings. */
    var missingPermission by remember { mutableStateOf<Int?>(null) }
    var showReleaseQr by remember { mutableStateOf(false) }
    var showLocationRequired by remember { mutableStateOf(false) }

    // The share QR points at the project's own download route — the same one
    // behind the website's "Download APK" button — not at a release asset on
    // whichever forge this build was compiled against.
    //
    // The old form built "<forge>/<owner>/<repo>/releases/download/v<MY
    // VERSION>/…apk" from BuildConfig, which was wrong in three ways at once:
    // it ignored the runtime source list and so could not follow a forge
    // migration; it pinned the link to the *sharer's* version, so a phone
    // still on an old build handed out an old APK forever; and a direct asset
    // link is precisely what breaks when the host changes.
    //
    // The resolver survives all three: it is ours, it always resolves the
    // current release, and it carries the same fallback chain as the website's
    // Download button — selector first, then the forge, then the CDN blob.
    //
    // It has to, because a QR gets no second chance. The website button can
    // ship a durable URL and upgrade it once a beacon proves our selector is
    // up; a scanned QR is read by a different device at an unknown later time
    // and cannot change its mind. So it names the origin with the most reach
    // and the chain lives in the page, rather than naming one host directly.
    val shareDownloadUrl = remember { BuildConfig.APP_SHARE_DOWNLOAD_URL }
    val releaseQrBitmap = remember {
        runCatching { ApkShareHelper.generateQrBitmap(shareDownloadUrl) }.getOrNull()
    }

    val startSharing: () -> Unit = {
        errorMessage = null
        LocalShareService.clearFailure()
        runCatching { LocalShareService.start(context) }
            .onFailure {
                errorMessage = resources.getString(
                    R.string.settings_share_error,
                    it.message.orEmpty(),
                )
            }
    }
    val startSharingAfterPreflight: () -> Unit = {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            (locationManager == null || !LocationManagerCompat.isLocationEnabled(locationManager))
        ) {
            showLocationRequired = true
        } else {
            startSharing()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it }) {
            startSharingAfterPreflight()
        } else {
            missingPermission = missingSharePermission(results)
        }
    }

    if (showLocationRequired) {
        AlertDialog(
            onDismissRequest = { showLocationRequired = false },
            title = { Text(stringResource(R.string.settings_share_location_title)) },
            text = { Text(stringResource(R.string.settings_share_location_message)) },
            confirmButton = {
                Button(
                    onClick = {
                        showLocationRequired = false
                        context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                ) {
                    Text(stringResource(R.string.settings_share_location_open))
                }
            },
            dismissButton = {
                TextButton(onClick = { showLocationRequired = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    LaunchedEffect(shareState) {
        if (shareState is LocalShareService.State.Failed) {
            errorMessage = (shareState as LocalShareService.State.Failed).message
        }
    }

    // A QR code that dims or a display that sleeps halfway through setup is a
    // broken sender UX. Restore the user's previous brightness/flag exactly
    // when the active card leaves composition; the foreground service itself
    // continues if they navigate away.
    DisposableEffect(activity, shareState is LocalShareService.State.Active) {
        val window = activity?.window
        if (window == null || shareState !is LocalShareService.State.Active) {
            return@DisposableEffect onDispose { }
        }
        val previousBrightness = window.attributes.screenBrightness
        val alreadyKeptOn = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 1f }
        onDispose {
            window.attributes = window.attributes.apply { screenBrightness = previousBrightness }
            if (!alreadyKeptOn) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    Text(
        stringResource(R.string.settings_share_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
    )
    Text(
        stringResource(R.string.settings_share_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    // 1. Online: release page download QR
    OutlinedButton(
        onClick = { showReleaseQr = !showReleaseQr },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = OrangeAccent)
    ) {
        Text(stringResource(
            if (showReleaseQr) R.string.settings_share_online_hide
            else R.string.settings_share_online
        ))
    }
    Text(
        stringResource(R.string.settings_share_online_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (showReleaseQr && releaseQrBitmap != null) {
        ReleaseDownloadCard(
            qrBitmap = releaseQrBitmap,
            downloadUrl = shareDownloadUrl
        )
    }

    // 2. Offline: WiFi Direct hotspot
    errorMessage?.let { err ->
        ErrorCard(
            error = err,
            onDismiss = { errorMessage = null },
            onReportBug = {
                onNavigateToBugReport(
                    resources.getString(R.string.error_bug_report_share_title),
                    err
                )
                errorMessage = null
            }
        )
    }
    missingPermission?.let { name ->
        ErrorCard(
            error = stringResource(R.string.settings_share_permissions_needed, stringResource(name)),
            onDismiss = { missingPermission = null },
            onReportBug = {},
            // Back from there, "Share offline" is in its place again.
            onOpenAppSettings = {
                missingPermission = null
                openAppDetails(context)
            },
        )
    }
    val activeShare = shareState as? LocalShareService.State.Active
    if (activeShare != null) {
        val wifiQr = remember(activeShare) {
            ApkShareHelper.generateWifiQrBitmap(activeShare.ssid, activeShare.password)
        }
        val landingQr = remember(activeShare) {
            ApkShareHelper.generateQrBitmap(activeShare.baseUrl)
        }
        AppShareActiveCard(
            wifiQr = wifiQr,
            landingQr = landingQr,
            hotspotSsid = activeShare.ssid,
            hotspotPassword = activeShare.password,
            landingUrl = activeShare.baseUrl,
            missingSpaceMb = activeShare.missingSpaceMb,
            onStop = { LocalShareService.stop(context) },
        )
    } else if (errorMessage == null && missingPermission == null) {
        OutlinedButton(
            onClick = {
                val perms = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.NEARBY_WIFI_DEVICES)
                    } else {
                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                    }
                }
                permissionLauncher.launch(perms.toTypedArray())
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = OrangeAccent),
            enabled = shareState !is LocalShareService.State.Starting
        ) {
            if (shareState is LocalShareService.State.Starting) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = OrangeAccent)
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(stringResource(R.string.settings_share_local))
        }
        Text(stringResource(R.string.settings_share_local_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    // 3. Via apps (system share sheet)
    OutlinedButton(
        onClick = { ApkShareHelper.shareViaIntent(context) },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = OrangeAccent)
    ) { Text(stringResource(R.string.settings_share_via_apps)) }
}

@Composable
private fun AppShareActiveCard(
    wifiQr: Bitmap,
    landingQr: Bitmap,
    hotspotSsid: String,
    hotspotPassword: String,
    landingUrl: String,
    missingSpaceMb: Long?,
    onStop: () -> Unit
) {
    var showManualDetails by remember(hotspotSsid) { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = SuccessGreen.copy(alpha = 0.1f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(stringResource(R.string.settings_share_active_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = SuccessGreen)

            if (missingSpaceMb != null) {
                Text(
                    stringResource(R.string.settings_share_missing_space, missingSpaceMb.toInt()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Text(
                stringResource(R.string.settings_share_install_step1),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Image(
                bitmap = wifiQr.asImageBitmap(),
                contentDescription = stringResource(R.string.cd_wifi_qr_code),
                modifier = Modifier.size(200.dp)
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(
                stringResource(R.string.settings_share_install_step2),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Image(
                bitmap = landingQr.asImageBitmap(),
                contentDescription = stringResource(R.string.cd_download_qr_code),
                modifier = Modifier.size(200.dp),
            )
            Text(
                stringResource(R.string.settings_share_install_step3),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            TextButton(
                onClick = { showManualDetails = !showManualDetails },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = CruxCoachDesign.colors.onPositiveContainer,
                ),
            ) {
                Text(
                    stringResource(
                        if (showManualDetails) R.string.settings_share_manual_hide
                        else R.string.settings_share_manual_show,
                    ),
                )
                Icon(
                        if (showManualDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
            }
            if (showManualDetails) {
                val context = LocalContext.current
                val copiedPasswordMessage = stringResource(R.string.settings_share_copied_password)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        stringResource(R.string.settings_share_network, hotspotSsid),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.settings_share_password, hotspotPassword),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        CopyIconButton(
                            onClick = {
                                copyToClipboardWithToast(
                                    context = context,
                                    label = "CruxCoach WiFi password",
                                    text = hotspotPassword,
                                    toastMessage = copiedPasswordMessage,
                                    sensitive = true,
                                )
                            },
                            contentDescription = stringResource(R.string.action_copy),
                        )
                    }
                    CopyableUrlRow(
                        url = landingUrl,
                        clipLabel = "CruxCoach local page URL",
                        toastMessage = stringResource(R.string.settings_share_copied_url),
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(
                onClick = onStop,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                // Red, as it ends the share: the error pair, since the error colour alone is too faint on the green card.
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.settings_share_stop)) }
        }
    }
}

@Composable
private fun DirectDownloadCard(
    qrBitmap: Bitmap,
    downloadUrl: String,
    @androidx.annotation.StringRes hintRes: Int,
    @androidx.annotation.StringRes contentDescriptionRes: Int,
    clipLabel: String,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = OrangeAccent.copy(alpha = 0.08f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(hintRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Image(
                bitmap = qrBitmap.asImageBitmap(),
                contentDescription = stringResource(contentDescriptionRes),
                modifier = Modifier.size(220.dp),
            )
            CopyableUrlRow(
                url = downloadUrl,
                clipLabel = clipLabel,
                toastMessage = stringResource(R.string.settings_share_copied_url),
            )
        }
    }
}

@Composable
private fun ReleaseDownloadCard(
    qrBitmap: Bitmap,
    downloadUrl: String,
) = DirectDownloadCard(
    qrBitmap = qrBitmap,
    downloadUrl = downloadUrl,
    hintRes = R.string.settings_share_online_hint,
    contentDescriptionRes = R.string.cd_release_download_qr,
    // Not "Codeberg" any more: the link names no forge, which is the point.
    clipLabel = "CruxCoach APK URL",
)
