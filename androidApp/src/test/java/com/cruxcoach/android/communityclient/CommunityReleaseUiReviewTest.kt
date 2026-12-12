package com.cruxcoach.android.communityclient

import android.app.Application
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.cruxcoach.android.R
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.devcontact.CommunityReportHintDialog
import com.cruxcoach.android.ui.settings.AccountAccessConfirmation
import com.cruxcoach.android.ui.settings.AmberSuccessDialog
import com.cruxcoach.android.ui.settings.SettingsLayout
import com.cruxcoach.android.ui.settings.SettingsPage
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Design review of what changes when the community client ships in release builds (slice 13):
 * the Community row in the settings overview (with its dot), the key dialogs with the line
 * "Community account stays" (switching the signer, removing the key copy after Amber), scrolled
 * to that line, which comes last and at 320 dp and font scale 2.0 sits below the fold, and the
 * hints after a sent bug report or feature request. Every screen dark and light, English and
 * German, at 320 and 411 dp and font scale 1.0 and 2.0 into `CRUXCOACH_UI_REVIEW_DIR`. Skipped
 * unless that variable is set. No people, no real keys.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityReleaseUiReviewTest(
    private val locale: String,
    private val dark: Boolean,
    private val width: Int,
    private val fontScale: Float,
) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}-w{2}-f{3}")
        fun matrix(): List<Array<Any>> = buildList {
            for (locale in listOf("en", "de")) for (dark in listOf(true, false))
                for (width in listOf(320, 411)) for (scale in listOf(1.0f, 2.0f)) add(arrayOf(locale, dark, width, scale))
        }

        /** Shaped like an npub; no key behind it. */
        val TARGET = "npub1" + "qpzry9x8gf2tvdw0s3jn54khce6mua7l".repeat(2).take(58)
    }

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")
    private val prefix: String = System.getenv("CRUXCOACH_UI_REVIEW_PREFIX") ?: ""
    private val variant = "$locale-${if (dark) "dark" else "light"}-w$width-f${if (fontScale > 1f) "2" else "1"}"

    /** Sets language, size and font scale before the compose rule starts its activity. */
    @get:Rule(order = 0)
    val device = TestRule { base: Statement, _: Description ->
        object : Statement() {
            override fun evaluate() {
                Assume.assumeTrue(dir != null)
                val height = if (width == 320) 640 else 891
                RuntimeEnvironment.setQualifiers("$locale-w${width}dp-h${height}dp-${if (dark) "night" else "notnight"}-xhdpi")
                RuntimeEnvironment.setFontScale(fontScale)
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    /** Renders [content], runs [ready] (a scroll or a tap) and saves the screen with its dialogs. */
    private fun shoot(name: String, ready: () -> Unit = {}, content: @Composable () -> Unit) {
        var view: android.view.View? = null
        compose.setContent {
            view = LocalView.current
            CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        compose.waitForIdle()
        ready()
        compose.waitForIdle()
        compose.runOnIdle {
            val root = requireNotNull(view)
            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            root.draw(canvas)
            windows().filter { it !== root.rootView && it.width > 0 }.forEach { w ->
                // Dialogs dim what is below, as on the phone.
                val panel = (w.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL ||
                    w.javaClass.name.contains("Popup")
                if (!panel) canvas.drawColor(android.graphics.Color.argb(0x52, 0, 0, 0))
                val at = IntArray(2).also { w.getLocationOnScreen(it) }
                canvas.save(); canvas.translate(at[0].toFloat(), at[1].toFloat()); w.draw(canvas); canvas.restore()
            }
            java.io.File(dir!!).mkdirs()
            java.io.File(dir, "${prefix}release-$name-$variant.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun windows(): List<android.view.View> = runCatching {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<android.view.View>).toList()
    }.getOrDefault(emptyList())

    /** The overview, scrolled down to the "App & help" group: the Community row with its dot. */
    @Test
    fun settings() = shoot("settings", ready = {
        compose.onNodeWithTag("settings_content").performScrollToNode(hasTestTag("settings_open_ABOUT"))
    }) {
        SettingsLayout(
            isLoading = false,
            openUpdates = false,
            onNavigateBack = {},
            onNavigateToAppShare = {},
            externalPages = mapOf(SettingsPage.COMMUNITY to {}),
            dots = mapOf(SettingsPage.COMMUNITY to stringResource(R.string.community_settings_unread)),
        ) { Text(it.name) }
    }

    /** Back from Amber to the key in the app, with a community account on the phone. */
    @Test
    fun keySwitch() = shoot("key-switch", ready = {
        compose.onNodeWithTag("key_dialog_community_stays").performScrollTo()
    }) {
        AccountAccessConfirmation(TARGET, sameAccount = false, toAmber = false, onDismiss = {}, onConfirm = {}, communityStays = true)
    }

    /** After Amber took over: removing the key copy, with a community account on the phone. */
    @Test
    fun keyRemove() = shoot("key-remove", ready = {
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.account_remove_local_copy)).performClick()
        compose.onNodeWithTag("key_dialog_community_stays").performScrollTo()
    }) {
        AmberSuccessDialog(onKeepLocalKey = {}, onDeleteLocalKey = {}, communityStays = true)
    }

    @Test
    fun hintBug() = shoot("hint-bug") {
        CommunityReportHintDialog(
            stringResource(R.string.devcontact_bug_sent), stringResource(R.string.community_report_hint),
            onJoin = {}, onAlreadyMember = {}, onClose = {},
        )
    }

    @Test
    fun hintFeature() = shoot("hint-feature") {
        CommunityReportHintDialog(
            stringResource(R.string.devcontact_feature_sent), stringResource(R.string.community_report_hint_feature),
            onJoin = {}, onAlreadyMember = {}, onClose = {},
        )
    }
}
