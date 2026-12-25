package com.cruxcoach.android.ui.common

import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment

/** Tells [view] that the keyboard is [open] and covers its lowest [height] pixels, as the phone does; a test has none. */
fun announceKeyboard(view: View, open: Boolean, height: Int) {
    val keyboard = WindowInsetsCompat.Type.ime()
    ViewCompat.dispatchApplyWindowInsets(
        view,
        WindowInsetsCompat.Builder()
            .setInsets(keyboard, Insets.of(0, 0, 0, if (open) height else 0))
            .setVisible(keyboard, open)
            .build(),
    )
}

/** The view of the window this node stands in: a sheet has one of its own. */
fun SemanticsNodeInteraction.windowView(): View = (fetchSemanticsNode().root as ViewRootForTest).view

/** The largest font, set before the compose rule starts its activity (so with a lower order) and reset after it. */
class LargestFontRule : ExternalResource() {
    override fun before() = RuntimeEnvironment.setFontScale(2f)
    override fun after() = RuntimeEnvironment.setFontScale(1f)
}
