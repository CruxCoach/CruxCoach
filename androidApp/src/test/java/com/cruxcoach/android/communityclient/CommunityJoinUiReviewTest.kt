package com.cruxcoach.android.communityclient

import android.app.Application
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.JoinPolicy
import com.cruxcoach.communityclient.SessionState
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
 * Design review of joining and leaving (slice 8): the start screen (and with "Already a member?"
 * first, and after a key was brought in), its info, the import dialog at its password, the rules
 * sheet folded and open, the nickname step, every problem line, the account (and with "Advanced"
 * open) and both confirmations. Every screen dark and light, English and German, at 320 and 411 dp
 * and font scale 1.0 and 2.0 into `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that variable is set.
 * Invented names, initials only, no pictures.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityJoinUiReviewTest(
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
        val MIRA = "a1".repeat(32)
        val JONAS = "c2".repeat(32)

        /** Shaped like the server's rules (Markdown with headings and lists); the words are made up. */
        val POLICY = JoinPolicy(
            termsMarkdown = "## Community rules\n\n- Be kind. Disagree with ideas, not people.\n- No spam, no ads, nothing illegal.\n" +
                "- Moderators may remove posts and ban accounts.",
            privacyMarkdown = "## Privacy\n\nThe server stores your public key, your nickname and what you post. " +
                "Deleting hides a post for everyone; it stays on the server.",
            ageAttestationRequired = true,
            version = "2026-11-30",
        )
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
            java.io.File(dir, "${prefix}join-$name-$variant.png").outputStream().use {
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
    private val visible = t("für alle Mitglieder sichtbar", "visible to all members")

    private fun accountState(role: String? = "member", keyComesBack: Boolean = true) = CommunityAccountState(
        npub = "npub1kq2w9x7v3m8s4h6j0t5c2n9r7y4u1e3a8d6f0g2l5p9z7b4x2qy7r3k",
        pubkey = ME,
        myName = "Kai Weber",
        role = role,
        keyComesBack = keyComesBack,
        hasOwnKey = true,
        hidden = listOf(JONAS),
        profiles = mapOf(
            ME to CommunityProfile(ME, "Kai Weber", null, null, 1),
            MIRA to CommunityProfile(MIRA, "Mira Stein", null, null, 1),
            JONAS to CommunityProfile(JONAS, "Jonas Berg", null, null, 1),
        ),
    )

    @Test
    fun start() = shoot("start", waitFor = visible) { CommunityStartScreen(notJoined, StartActions()) }

    /** After "Already a member" in the bug-report hint: that button comes first. */
    @Test
    fun startMemberFirst() = shoot("start-member-first", waitFor = visible) {
        CommunityStartScreen(notJoined.copy(memberFirst = true), StartActions())
    }

    @Test
    fun startInfo() = shoot(
        "start-info",
        waitFor = "#welcome-everyone",
        before = { compose.onNode(hasContentDescription(t("Beitritt", "Joining"), substring = true)).performClick() },
    ) { CommunityStartScreen(notJoined, StartActions()) }

    /** CruxCoach signs with Amber: the account to join with, above the buttons. */
    @Test
    fun startAmber() = shoot("start-amber", waitFor = visible) { CommunityStartScreen(notJoined.copy(amber = true), StartActions()) }

    @Test
    fun startAmberConfirm() = shoot(
        "start-amber-confirm",
        waitFor = t("Mit Amber beitreten?", "Join with Amber?"),
        before = { compose.onNodeWithTag("community_join").performClick() },
    ) { CommunityStartScreen(notJoined.copy(amber = true, mode = CommunityAccountMode.APP_IDENTITY), StartActions()) }

    /** Amber's account, asked for as a member: the relay does not know it, or Amber never answered. */
    @Test
    fun startAmberLines() = shoot("start-amber-lines", waitFor = t("Kein Mitglied", "Not a member")) {
        CommunityStartScreen(
            notJoined.copy(enabled = true, amber = true, mode = CommunityAccountMode.APP_IDENTITY, refusedProbe = true, problem = JoinProblem.SIGN_NO_ANSWER),
            StartActions(),
        )
    }

    /** "Already a member?" with Amber above the key field; at 320 dp only, as [importPassword]. */
    @Test
    fun memberAmber() {
        Assume.assumeTrue(width == 320)
        shoot(
            "member-amber",
            waitFor = t("Mit Amber", "With Amber"),
            before = { compose.onNodeWithTag("community_already_member").performClick() },
        ) { CommunityStartScreen(notJoined.copy(amber = true), StartActions()) }
    }

    /** "Join" is fetching the invite and the rules. */
    @Test
    fun startBusy() = shoot("start-busy", waitFor = visible) { CommunityStartScreen(notJoined.copy(enabled = true, busy = true), StartActions()) }

    @Test
    fun rules() = shoot("rules", waitFor = t("Regeln (Englisch)", "Rules (English)")) {
        CommunityStartScreen(notJoined.copy(enabled = true, rules = RulesStep(POLICY)), StartActions())
    }

    @Test
    fun rulesExpanded() = shoot("rules-expanded", waitFor = "Disagree with ideas") {
        CommunityStartScreen(notJoined.copy(enabled = true, rules = RulesStep(POLICY)), StartActions(), rulesExpanded = true)
    }

    /** New rules on the way: accept again; the line has no button, "Accept" is the fix. */
    @Test
    fun rulesChanged() = shoot("rules-changed", waitFor = t("Regeln geändert", "Rules changed")) {
        CommunityStartScreen(notJoined.copy(enabled = true, rules = RulesStep(POLICY, problem = JoinProblem.POLICY_CHANGED)), StartActions())
    }

    /** The invite ran out twice: full right now, with "Retry". */
    @Test
    fun rulesFull() = shoot("rules-full", waitFor = t("gerade voll", "full right now")) {
        CommunityStartScreen(notJoined.copy(enabled = true, rules = RulesStep(POLICY, problem = JoinProblem.FULL)), StartActions())
    }

    @Test
    fun startPaused() = shoot("start-paused", waitFor = t("pausiert", "paused")) {
        CommunityStartScreen(notJoined.copy(enabled = true, problem = JoinProblem.PAUSED), StartActions())
    }

    @Test
    fun startOffline() = shoot("start-offline", waitFor = "Offline.") {
        CommunityStartScreen(notJoined.copy(enabled = true, problem = JoinProblem.OFFLINE), StartActions())
    }

    @Test
    fun startWait() = shoot("start-wait", waitFor = "42 s") {
        CommunityStartScreen(notJoined.copy(enabled = true, problem = JoinProblem.RATE_LIMITED, waitSeconds = 42), StartActions())
    }

    /** A link from outside that did not work, with the chip of the link and "Join" (the public invite) as the fix. */
    @Test
    fun startInvalidLink() = shoot("start-invalid", waitFor = t("ungültig", "not valid")) {
        CommunityStartScreen(notJoined.copy(enabled = true, hasInvite = true, problem = JoinProblem.INVALID), StartActions())
    }

    /** The relay does not know the key (any more): bring the Buzz key, or try an earlier key. */
    @Test
    fun startNotMember() = shoot("start-not-member", waitFor = t("Kein Mitglied", "Not a member")) {
        CommunityStartScreen(
            CommunityHomeState(enabled = true, joined = true, session = SessionState.NotMember("restricted: not a relay member"), earlierKeys = 1),
            StartActions(),
        )
    }

    /**
     * A key brought in that the relay does not know, with an invite link waiting (device test 08):
     * both chips, the line with both fixes, and the bar with "Join" and "Already a member?".
     * Scrolled to the line (by its tag: at a large font its fixes are icons), so the chips and the
     * line show above the bar.
     */
    @Test
    fun startAfterImport() = shoot(
        "start-after-import",
        waitFor = visible,
        before = { compose.onNodeWithTag("community_not_member").performScrollTo() },
    ) {
        CommunityStartScreen(
            CommunityHomeState(
                enabled = true, hasInvite = true, refusedProbe = true, earlierKeys = 1,
                account = AccountEdit(importedCount = 1, importedKey = ME),
            ),
            StartActions(),
        )
    }

    /**
     * "Already a member?" with an encrypted key: the password field has the focus (the keyboard
     * itself is not drawn here). At 320 dp only: wider than that, Robolectric lays out any dialog
     * with a text field again and again and never gets idle (a plain AlertDialog with one
     * OutlinedTextField does it too), which the phone does not.
     */
    @Test
    fun importPassword() {
        Assume.assumeTrue(width == 320)
        shoot(
            "import-password",
            waitFor = t("Passwort", "Password"),
            before = {
                compose.onNodeWithTag("community_already_member").performClick()
                compose.onNodeWithTag("community_account_import_field").performTextInput("ncryptsec1made-up")
                // Below the fold where the text is long: scrolled into the dialog's view first, as a finger would.
                compose.onNodeWithTag("community_account_import_password").performScrollTo().performClick()
            },
        ) { CommunityStartScreen(CommunityHomeState(enabled = true, refusedProbe = true), StartActions()) }
    }

    /** Every problem line once, with its fix, as the screens show them. */
    @Test
    fun lines() = shoot("lines", waitFor = t("Nicht verlassen", "Not left")) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (problem in JoinProblem.entries) {
                StatusLine(joinProblemText(problem), joinFix(problem, 0, {}))
            }
            StatusLine(
                joinProblemText(JoinProblem.RATE_LIMITED),
                joinFix(JoinProblem.RATE_LIMITED, 59, {}),
                detail = joinProblemDetail(JoinProblem.RATE_LIMITED, 59),
            )
            StatusLine(
                stringResource(R.string.community_start_not_member),
                LineFix(stringResource(R.string.community_account_member_import), Icons.Outlined.ContentPaste, {}),
                also = LineFix(stringResource(R.string.community_account_try_earlier), Icons.Outlined.Key, {}),
            )
            StatusLine(
                stringResource(R.string.community_account_leave_failed, stringResource(R.string.community_list_reason_sign_refused)),
                LineFix(stringResource(R.string.community_list_retry), Icons.Outlined.Refresh, {}),
            )
        }
    }

    @Test
    fun nickname() = shoot("nickname", waitFor = t("Dein Spitzname", "Your nickname")) {
        CommunityNameScreen(NameEdit(), onSave = {}, onSkip = {}, onBack = {})
    }

    @Test
    fun account() = shoot("account", waitFor = "Kai Weber") { CommunityAccountScreen(accountState(role = "admin"), AccountActions()) }

    @Test
    fun accountAdvanced() = shoot("account-advanced", waitFor = t("Ausgeblendete Personen", "Hidden people")) {
        CommunityAccountScreen(accountState(), AccountActions(), startAdvanced = true)
    }

    /** The owner: no "Leave community" (the relay refuses it). */
    @Test
    fun accountOwner() = shoot("account-owner", waitFor = "Kai Weber") { CommunityAccountScreen(accountState(role = "owner"), AccountActions()) }

    /** "Remove from device" with a key that does not come back: the loss stands out. */
    @Test
    fun confirmRemove() = shoot("confirm-remove", waitFor = t("Dein Konto bleibt", "Your account stays")) {
        CommunityAccountScreen(accountState(keyComesBack = false), AccountActions(), startConfirm = AccountConfirm.REMOVE)
    }

    /** "Leave community" as an admin with a key that does not come back: the role ends, and the key goes too. */
    @Test
    fun confirmLeave() = shoot("confirm-leave", waitFor = t("Beiträge bleiben sichtbar", "posts stay visible")) {
        CommunityAccountScreen(accountState(role = "admin", keyComesBack = false), AccountActions(), startConfirm = AccountConfirm.LEAVE)
    }
}
