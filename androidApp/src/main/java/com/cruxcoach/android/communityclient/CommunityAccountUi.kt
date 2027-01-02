package com.cruxcoach.android.communityclient

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/** Dialogs that show or take a secret key: no screenshots, no screen recording. */
private val SecureDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

private const val MIN_EXPORT_PASSWORD = 8
private const val CLIPBOARD_CLEAR_SECONDS = 60
private const val MAX_KEY_FILE_BYTES = 1024

/** What the key rows under "Advanced" do: back up the own key, or switch to the CruxCoach identity. */
internal class AccountKeyActions(
    val onExport: (String) -> Unit,
    val onShowNsec: () -> Unit,
    val onCloseExport: () -> Unit,
    val onUseAppIdentity: (Boolean) -> Unit,
    /** The encrypted key is on screen as a QR code, or was copied. */
    val onBackupMade: () -> Unit = {},
)

/**
 * The key rows of the account, under "Advanced": back up the own key ([hasOwnKey], also while the
 * CruxCoach identity is in use, since a removal deletes it) and that it is [notBackedUp], or use the
 * CruxCoach identity instead (a switch with its confirmation).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountSection(mode: CommunityAccountMode, hasOwnKey: Boolean, notBackedUp: Boolean, edit: AccountEdit, actions: AccountKeyActions) {
    var exporting by remember { mutableStateOf(false) }
    var switchTo by remember { mutableStateOf<CommunityAccountMode?>(null) }
    if (hasOwnKey) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = { exporting = true }, modifier = Modifier.testTag("community_account_export")) {
                Text(stringResource(R.string.community_account_export))
            }
            if (notBackedUp) {
                Box(Modifier.testTag("community_account_not_backed_up")) {
                    StateChip(Icons.Outlined.ErrorOutline, stringResource(R.string.community_backup_missing), MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.community_account_use_identity), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(
            checked = mode == CommunityAccountMode.APP_IDENTITY,
            onCheckedChange = { switchTo = if (it) CommunityAccountMode.APP_IDENTITY else CommunityAccountMode.OWN },
            modifier = Modifier.testTag("community_account_use_identity"),
        )
    }
    switchTo?.let { target ->
        val toIdentity = target == CommunityAccountMode.APP_IDENTITY
        AlertDialog(
            onDismissRequest = { switchTo = null },
            title = { Text(stringResource(if (toIdentity) R.string.community_account_use_identity_title else R.string.community_account_use_own_title)) },
            text = { Text(stringResource(if (toIdentity) R.string.community_account_use_identity_body else R.string.community_account_use_own_body)) },
            confirmButton = {
                Button(onClick = { actions.onUseAppIdentity(toIdentity); switchTo = null }) { Text(stringResource(R.string.community_account_switch)) }
            },
            dismissButton = { TextButton(onClick = { switchTo = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (exporting) {
        ExportAccountDialog(edit, actions, onDismiss = { exporting = false })
    }
}

/**
 * Takes a key brought from the Buzz app (nsec as text or as its file, also ncryptsec or hex).
 * The key lives only in memory here, never in saved state; a pasted key leaves the clipboard
 * once it is taken. The keyboard's Done takes it as the button does. [amber] names the way without
 * a key, above the field: the account in Amber.
 */
@Composable
internal fun ImportAccountDialog(
    edit: AccountEdit,
    onImport: (String, String?) -> Unit,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
    amber: String? = null,
    onAmber: () -> Unit = {},
) {
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var pasted by remember { mutableStateOf<String?>(null) }
    // Set when the key may have come from the clipboard (Paste button, or many characters at once
    // from the text menu or the keyboard's clipboard); only then is the clipboard looked at again.
    var maybeFromClipboard by remember { mutableStateOf(false) }
    val doneAt = remember { edit.importedCount }
    LaunchedEffect(edit.importedCount) {
        if (edit.importedCount > doneAt) onDismiss()
    }
    // Also when the dialog goes away without an import (cancelled, or the screen changed at once).
    val inputNow by rememberUpdatedState(input)
    val pastedNow by rememberUpdatedState(pasted)
    val fromClipboardNow by rememberUpdatedState(maybeFromClipboard)
    DisposableEffect(Unit) {
        onDispose { if (fromClipboardNow) clearClipboardIfKey(context, inputNow, pastedNow) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readSmallText(context, uri)?.let { input = it.trim(); maybeFromClipboard = false; onClearError() }
    }
    val needsPassword = input.trim().lowercase().startsWith("ncryptsec1")
    val canImport = !edit.importing && input.isNotBlank() && (!needsPassword || password.isNotEmpty())
    val takeKey = {
        if (canImport) {
            // Taken: off the clipboard now. The text stays in the field for another try.
            if (maybeFromClipboard) clearClipboardIfKey(context, input, pasted)
            onImport(input, password.takeIf { needsPassword })
        }
    }
    AlertDialog(
        onDismissRequest = { if (!edit.importing) onDismiss() },
        properties = SecureDialog,
        title = { Text(stringResource(if (amber != null) R.string.community_client_already_member else R.string.community_account_member_import)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (amber != null) {
                    OutlinedButton(onClick = onAmber, enabled = !edit.importing, modifier = Modifier.fillMaxWidth().testTag("community_member_amber")) { Text(amber) }
                }
                Text(stringResource(R.string.community_account_import_body), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        // Typing adds a character or two; a paste adds the whole key at once.
                        if (it.length - input.length >= PASTE_MIN_CHARS) maybeFromClipboard = true
                        input = it
                        onClearError()
                    },
                    label = { Text(stringResource(R.string.community_account_import_key)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().testTag("community_account_import_field"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { clipboardText(context)?.let { input = it.trim(); pasted = it; maybeFromClipboard = true; onClearError() } }) {
                        Text(stringResource(R.string.community_client_paste))
                    }
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.community_account_import_file)) }
                }
                if (needsPassword) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it; onClearError() },
                        label = { Text(stringResource(R.string.community_account_password)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        // Done takes the key, as the button does (nothing while the button would be off).
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { takeKey() }),
                        modifier = Modifier.fillMaxWidth().testTag("community_account_import_password"),
                    )
                }
                edit.importError?.let {
                    Text(importErrorText(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (edit.importing) {
                CircularProgressIndicator(Modifier.size(24.dp))
            } else {
                Button(
                    onClick = takeKey,
                    enabled = canImport,
                    modifier = Modifier.testTag("community_account_import_confirm"),
                ) { Text(stringResource(R.string.community_account_import_confirm)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !edit.importing) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * The reminder on top of the room list: this community account is only on this phone. One sentence and the button to
 * its backup; closed, it does not come back for this key.
 */
@Composable
internal fun BackupCard(onBackUp: () -> Unit, onClose: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("community_backup_card")) {
        Row(Modifier.padding(start = 16.dp, bottom = 8.dp)) {
            Column(Modifier.weight(1f).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.community_backup_hint), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onBackUp, modifier = Modifier.testTag("community_backup_start")) {
                    Text(stringResource(R.string.community_backup_start))
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.testTag("community_backup_close")) {
                Icon(Icons.Outlined.Close, stringResource(R.string.action_close))
            }
        }
    }
}

/**
 * Backs up the own key: encrypted with a password by default, as a plain nsec for the Buzz app after an extra tap.
 * Only the encrypted one counts as a backup: the plain one is for an app that may be on this same phone.
 */
@Composable
internal fun ExportAccountDialog(edit: AccountEdit, actions: AccountKeyActions, onDismiss: () -> Unit) {
    val close = { onDismiss(); actions.onCloseExport() }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var forBuzz by remember { mutableStateOf(false) }
    val shown = if (forBuzz) edit.exportedNsec else edit.exported
    val canEncrypt = !edit.exporting && password.length >= MIN_EXPORT_PASSWORD && password == repeat
    AlertDialog(
        onDismissRequest = close,
        properties = SecureDialog,
        title = { Text(stringResource(R.string.community_account_export)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    shown != null -> ShownKey(shown, plain = forBuzz, onTaken = { if (!forBuzz) actions.onBackupMade() })
                    forBuzz -> {
                        Text(stringResource(R.string.community_account_export_plain_warning), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = actions.onShowNsec, modifier = Modifier.testTag("community_account_show_nsec")) { Text(stringResource(R.string.community_account_export_show)) }
                    }
                    else -> {
                        Text(stringResource(R.string.community_account_export_body), style = MaterialTheme.typography.bodyMedium)
                        PasswordField(password, { password = it }, R.string.community_account_password)
                        PasswordField(repeat, { repeat = it }, R.string.community_account_password_repeat)
                        if (edit.exporting) CircularProgressIndicator(Modifier.size(24.dp))
                        TextButton(onClick = { forBuzz = true }) { Text(stringResource(R.string.community_account_export_for_buzz)) }
                    }
                }
            }
        },
        confirmButton = {
            if (shown == null && !forBuzz) {
                Button(onClick = { actions.onExport(password) }, enabled = canEncrypt, modifier = Modifier.testTag("community_account_encrypt")) {
                    Text(stringResource(R.string.community_account_export_encrypt))
                }
            } else {
                TextButton(onClick = close) { Text(stringResource(R.string.action_done)) }
            }
        },
        dismissButton = {
            if (shown == null && !forBuzz) TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: Int) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * The exported key as QR code and text, with a copy button that clears the clipboard again. [onTaken]: the QR code is
 * on screen, or the text was copied.
 */
@Composable
private fun ShownKey(text: String, plain: Boolean, onTaken: () -> Unit) {
    val context = LocalContext.current
    // The dialog is its own window: its focus counts when the user comes back from the Buzz app.
    ClearCopiedKeyOnFocus()
    val qr = remember(text) { qrBitmap(text) }
    LaunchedEffect(text) { if (qr != null) onTaken() }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        qr?.let { Image(it.asImageBitmap(), contentDescription = stringResource(R.string.community_account_export_qr), modifier = Modifier.size(220.dp)) }
        Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
        OutlinedButton(onClick = { copySensitive(context, text); onTaken() }) { Text(stringResource(R.string.action_copy)) }
        Text(
            stringResource(if (plain) R.string.community_account_export_plain_hint else R.string.community_account_export_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun importErrorText(error: AccountImportError): String = stringResource(
    when (error) {
        AccountImportError.INVALID -> R.string.community_account_import_invalid
        AccountImportError.NEEDS_PASSWORD -> R.string.community_account_import_needs_password
        AccountImportError.WRONG_PASSWORD -> R.string.community_account_import_wrong_password
        AccountImportError.FAILED -> R.string.community_account_import_failed
    },
)

private fun qrBitmap(text: String): Bitmap? = runCatching {
    val size = 512
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565).apply {
        for (x in 0 until size) for (y in 0 until size) setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
    }
}.getOrNull()

private fun clipboard(context: Context): ClipboardManager = context.getSystemService(ClipboardManager::class.java)

/**
 * The clipboard's text, if it holds plain text. The description is read first: that shows no
 * "pasted from your clipboard" note, and a clip with a file or link is never opened.
 */
private fun clipboardText(context: Context): String? {
    val manager = clipboard(context)
    val description = manager.primaryClipDescription ?: return null
    if (!description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) && !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)) return null
    return manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
}

/** A paste adds at least this many characters at once; typing never does. */
private const val PASTE_MIN_CHARS = 16

/** Clears the clipboard if it still holds the key in the field ([input]) or the one pasted, so it does not stay there. */
private fun clearClipboardIfKey(context: Context, input: String, pasted: String?) {
    if (input.isBlank() && pasted == null) return
    val held = clipboardText(context)?.trim()?.takeIf { it.isNotEmpty() } ?: return
    if (held == input.trim() || held == pasted?.trim()) clipboard(context).clearPrimaryClip()
}

/**
 * A copied key waiting to be cleared. Since Android 10 an app without window focus cannot read
 * the clipboard, and the key is copied to paste it into another app: so the clear also runs when
 * a community screen or key dialog has focus again, and only if the clipboard still holds the key
 * (by its random label). The label and the time are kept in the feature's preferences (excluded
 * from backup), so a process Android ended while the user was in the Buzz app still clears it.
 */
internal object PendingClipClear {
    /** Kept by "Remove from device" ([CommunityLocalData]): a clear still due must still happen. */
    const val KEY_LABEL = "pending_clip_label"
    const val KEY_DUE = "pending_clip_due"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(CommunityClientHolder.PREFS, Context.MODE_PRIVATE)

    fun schedule(context: Context, clipLabel: String) {
        prefs(context).edit()
            .putString(KEY_LABEL, clipLabel)
            .putLong(KEY_DUE, System.currentTimeMillis() + CLIPBOARD_CLEAR_SECONDS * 1000L)
            .apply()
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({ check(app) }, CLIPBOARD_CLEAR_SECONDS * 1000L)
    }

    fun check(context: Context) {
        val prefs = prefs(context)
        val wanted = prefs.getString(KEY_LABEL, null) ?: return
        val left = prefs.getLong(KEY_DUE, 0L) - System.currentTimeMillis()
        // Not due yet (also after Android ended the app, which dropped the timer): check again then.
        // More than the whole wait left means the clock moved back: due now.
        if (left in 1..CLIPBOARD_CLEAR_SECONDS * 1000L) {
            val app = context.applicationContext
            Handler(Looper.getMainLooper()).postDelayed({ check(app) }, left)
            return
        }
        // Null without focus (or with an empty clipboard): try again when the app has focus.
        val description = clipboard(context).primaryClipDescription ?: return
        // Do not erase what the user copied after the key.
        if (description.label?.toString() == wanted) clipboard(context).clearPrimaryClip()
        prefs.edit().remove(KEY_LABEL).remove(KEY_DUE).apply()
    }
}

/** Clears a copied key that is due as soon as this screen's window has focus again. */
@Composable
internal fun ClearCopiedKeyOnFocus() {
    val context = LocalContext.current
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { if (focused) PendingClipClear.check(context) }
}

/** Copies a key marked as sensitive (hidden from clipboard previews) and clears it again after a minute. */
private fun copySensitive(context: Context, text: String) {
    val manager = clipboard(context)
    val label = "community_key_" + java.util.UUID.randomUUID()
    val clip = ClipData.newPlainText(label, text)
    clip.description.extras = PersistableBundle().apply {
        putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
    }
    manager.setPrimaryClip(clip)
    PendingClipClear.schedule(context, label)
    Toast.makeText(context, context.getString(R.string.community_account_copied, CLIPBOARD_CLEAR_SECONDS), Toast.LENGTH_SHORT).show()
}

/** A key file is a line of text; anything larger is not one. */
private fun readSmallText(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { stream ->
        val buffer = ByteArray(MAX_KEY_FILE_BYTES + 1)
        var size = 0
        while (size < buffer.size) {
            val read = stream.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
        if (size > MAX_KEY_FILE_BYTES) null else buffer.decodeToString(0, size)
    }
}.getOrNull()
