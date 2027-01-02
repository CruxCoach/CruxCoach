package com.cruxcoach.android.ui.common

import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.material3.AlertDialog as MaterialAlertDialog

/**
 * The app's alert dialog: Material's, with its look and its parameters, for every dialog that asks or tells something.
 *
 * Two things Material leaves to the caller are done here, because each of them hid something on a phone:
 * - **The keyboard.** The window ends above it, so the buttons below a text field stay in sight. Left alone, Android
 *   does that only for a dialog with something scrollable in it and otherwise just moves the field into view.
 * - **Little height** (a large font, the keyboard, a long text). Title and text scroll together, a line marks the edge
 *   where more follows, and the buttons keep their place. Material cuts the text off instead.
 *
 * @param textScrolls false for a [text] that scrolls by itself: one that keeps its scroll state, or has its own list
 *   with something pinned beside it (a search field, say). The title then stays in place and [text] has to fit itself
 *   into the height it is given.
 * @param searching true while something is typed into a search in [text]. With the keyboard open at a large font, title
 *   and buttons left no room for what it finds; they step aside then and are back once the keyboard closes.
 */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    textScrolls: Boolean = true,
    searching: Boolean = false,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
    properties: DialogProperties = DialogProperties(),
) {
    // Below an icon Material centres the title, so there it stays Material's.
    val titleScrolls = textScrolls && text != null && icon == null
    // The dialog's window keeps the keyboard's insets to itself, so its content asks here and not keyboardOpen().
    var keyboardOpen by remember { mutableStateOf(false) }
    val cramped = searching && keyboardOpen && LocalDensity.current.fontScale >= LARGE_FONT_SCALE
    val shownTitle = title.takeUnless { cramped }
    MaterialAlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            MakeRoomForKeyboard { keyboardOpen = it }
            if (!cramped) confirmButton()
        },
        modifier = modifier,
        dismissButton = dismissButton.takeUnless { cramped },
        icon = icon,
        title = shownTitle.takeUnless { titleScrolls },
        text = if (text == null || !textScrolls) text else {
            {
                ScrollingColumn {
                    if (titleScrolls && shownTitle != null) {
                        CompositionLocalProvider(LocalContentColor provides titleContentColor) {
                            ProvideTextStyle(MaterialTheme.typography.headlineSmall) {
                                Box(Modifier.padding(bottom = 16.dp)) { shownTitle() }
                            }
                        }
                    }
                    Box { text() }
                }
            }
        },
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = properties,
    )
}

/** A column that scrolls once it does not fit, with a line at the edge where more follows. */
@Composable
private fun ScrollingColumn(content: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    val line = MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier
            .drawWithContent {
                drawContent()
                val width = 1.dp.toPx()
                if (scroll.canScrollBackward) drawLine(line, Offset(0f, width / 2), Offset(size.width, width / 2), width)
                if (scroll.canScrollForward) drawLine(line, Offset(0f, size.height - width / 2), Offset(size.width, size.height - width / 2), width)
            }
            .verticalScroll(scroll)
            // Finite, so a text that scrolls on its own may stand in here: it gets all the height it wants.
            .heightIn(max = 8000.dp),
    ) { content() }
}

/**
 * Ends the window of the dialog this runs in above the keyboard. Compose itself only ever passes "unspecified".
 *
 * The mode alone is not enough. Android works out where a dialog stands when it lays its windows out, and a keyboard
 * that has just come up is often only announced after that. A dialog as high as its content does nothing with the
 * announcement, so it stayed where it was, its buttons behind the keyboard. It therefore asks for its place again
 * whenever the keyboard comes, goes or covers more or less of it.
 *
 * @param onKeyboard hears whether the keyboard is open, whenever that or what it covers has changed.
 */
@Composable
internal fun MakeRoomForKeyboard(onKeyboard: (Boolean) -> Unit = {}) {
    val view = LocalView.current
    val heard by rememberUpdatedState(onKeyboard)
    SideEffect { (view.parent as? DialogWindowProvider)?.window?.resizeForKeyboard() }
    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window
        window?.askForPlaceWithKeyboard { heard(it) }
        onDispose { window?.let { ViewCompat.setOnApplyWindowInsetsListener(it.decorView, null) } }
    }
}

/** On the decor view, because that keeps the keyboard's insets to itself and the content never sees them. */
private fun Window.askForPlaceWithKeyboard(onKeyboard: (Boolean) -> Unit) {
    var last = false to 0
    ViewCompat.setOnApplyWindowInsetsListener(decorView) { decor, insets ->
        val keyboard = WindowInsetsCompat.Type.ime()
        val now = insets.isVisible(keyboard) to insets.getInsets(keyboard).bottom
        // Only on a change: the new place brings new insets, and with them this again.
        if (now != last) {
            last = now
            setLayout(attributes.width, attributes.height)
            onKeyboard(now.first)
        }
        ViewCompat.onApplyWindowInsets(decor, insets)
    }
}

@Suppress("DEPRECATION") // ADJUST_RESIZE: how a window that fits the system bars still makes room for the keyboard.
private fun Window.resizeForKeyboard() {
    val mode = attributes.softInputMode
    val adjust = WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
    if (mode and adjust != WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE) {
        setSoftInputMode(mode and adjust.inv() or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
}
