package com.cruxcoach.android.communityclient

import android.app.Application
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.CommunityProfile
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
 * Design review of notifications (slice 11): the row "Benachrichtigungen" on the account screen in
 * every state (on, off, with Amber, not allowed with "Erlauben", channel off with "Einstellungen")
 * and the start screen's info with its point on notifications. Every screen dark and light, English
 * and German, at 320 and 411 dp and font scale 1.0 and 2.0 into `CRUXCOACH_UI_REVIEW_DIR`. Skipped
 * unless that variable is set. Invented names, initials only, no pictures.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityNotifyUiReviewTest(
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

        val ME = "b0".repeat(32)
    }

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")
    private val prefix: String = System.getenv("CRUXCOACH_UI_REVIEW_PREFIX") ?: ""
    private val variant = "$locale-${if (dark) "dark" else "light"}-w$width-f${if (fontScale > 1f) "2" else "1"}"
    private fun t(de: String, en: String) = if (locale == "de") de else en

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

    /** Renders [content], runs [before] (a tap), waits until [waitFor] shows, and saves the screen with its dialogs and sheets. */
    private fun shoot(name: String, waitFor: String, before: () -> Unit = {}, content: @Composable () -> Unit) {
        var view: android.view.View? = null
        compose.setContent {
            view = LocalView.current
            CruxCoachTheme(if (dark) DarkModeSetting.DARK else DarkModeSetting.LIGHT) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        compose.waitForIdle()
        before()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(waitFor, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.runOnIdle {
            val root = requireNotNull(view)
            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            root.draw(canvas)
            windows().filter { it !== root.rootView && it.width > 0 }.forEach { w ->
                // Dialogs and sheets dim what is below, as on the phone.
                val panel = (w.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL ||
                    w.javaClass.name.contains("Popup")
                if (!panel) canvas.drawColor(android.graphics.Color.argb(0x52, 0, 0, 0))
                val at = IntArray(2).also { w.getLocationOnScreen(it) }
                canvas.save(); canvas.translate(at[0].toFloat(), at[1].toFloat()); w.draw(canvas); canvas.restore()
            }
            java.io.File(dir!!).mkdirs()
            java.io.File(dir, "${prefix}notify-$name-$variant.png").outputStream().use {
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

    // ── Fixtures ─────────────────────────────────────────────────────────────

    private val notJoined = CommunityHomeState(enabled = false, joined = false)

    private fun account(notify: NotifyRowState, usesAmber: Boolean = notify.amber) = CommunityAccountState(
        npub = "npub1kq2w9x7v3m8s4h6j0t5c2n9r7y4u1e3a8d6f0g2l5p9z7b4x2qy7r3k",
        pubkey = ME,
        mode = if (usesAmber) CommunityAccountMode.APP_IDENTITY else CommunityAccountMode.OWN,
        usesAmber = usesAmber,
        myName = "Kai Weber",
        role = "member",
        hasOwnKey = true,
        profiles = mapOf(ME to CommunityProfile(ME, "Kai Weber", null, null, 1)),
        notify = notify,
    )

    /** The German texts carry soft hyphens for the line break: wait for their end. */
    private val offLine get() = t("gungen aus", "Notifications off")

    /** On (the default): checks every 15 minutes. */
    @Test
    fun on() = shoot("on", waitFor = "15 min") { CommunityAccountScreen(account(NotifyRowState()), AccountActions()) }

    @Test
    fun off() = shoot("off", waitFor = "Kai Weber") { CommunityAccountScreen(account(NotifyRowState(on = false)), AccountActions()) }

    /** With Amber nothing signs in the background: the switch rests, the chip says why. */
    @Test
    fun amber() = shoot("amber", waitFor = t("Nur bei offener App", "Only while the app is open")) {
        CommunityAccountScreen(account(NotifyRowState(amber = true)), AccountActions())
    }

    /** On here, but the phone does not allow notifications: one line with "Erlauben". */
    @Test
    fun notAllowed() = shoot("not-allowed", waitFor = offLine) {
        CommunityAccountScreen(account(NotifyRowState(permission = NotifyPermission.NOT_ALLOWED)), AccountActions())
    }

    /** The channel "Community" is off in the system settings: the same line with "Einstellungen". */
    @Test
    fun channelBlocked() = shoot("channel-blocked", waitFor = offLine) {
        CommunityAccountScreen(account(NotifyRowState(permission = NotifyPermission.CHANNEL_BLOCKED)), AccountActions())
    }

    /** The start screen's info, scrolled to the new point on notifications. */
    @Test
    fun startInfo() = shoot(
        "start-info",
        waitFor = t("alle 15 Minuten", "every 15 minutes"),
        before = {
            compose.onNode(hasContentDescription(t("Beitritt", "Joining"), substring = true)).performClick()
            compose.waitForIdle()
            compose.onNode(hasText(t("alle 15 Minuten", "every 15 minutes"), substring = true), useUnmergedTree = true).performScrollTo()
        },
    ) { CommunityStartScreen(notJoined, StartActions()) }
}
