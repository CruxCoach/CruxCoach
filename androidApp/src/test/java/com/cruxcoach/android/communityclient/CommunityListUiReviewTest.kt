package com.cruxcoach.android.communityclient

import android.app.Application
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.settings.SettingsLayout
import com.cruxcoach.android.ui.settings.SettingsPage
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomUnread
import com.cruxcoach.communityclient.RoomsState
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
 * Design review of the room list: sections with a favourite, a room with 120 unread, an unread
 * mention, a muted room with a mention, a private room and a private forum, forums and
 * folded-out "More rooms"; the unread filter while offline; the long-press menu (also of a room
 * the user is the only owner of); the leave question; a failed leave while connecting; a failed
 * leave pinned on top of the scrolled list; offline before the first list; and the dot at
 * Settings → Community. Every screen dark and light, English and German, at 320 and 411 dp and
 * font scale 1.0 and 2.0 into `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that variable is set.
 * Invented names only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityListUiReviewTest(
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

        private fun room(
            id: String,
            name: String,
            member: Boolean = true,
            type: ChannelType = ChannelType.STREAM,
            private: Boolean = false,
            onlyOwner: Boolean = false,
        ) =
            RoomListItem(
                CommunityChannel(
                    id = id, name = name, type = type, about = if (member) "" else "Discuss it: ideas, questions and what you would use it for.", topic = null, isPrivate = private, isHidden = false,
                    isArchived = false, joinRole = null, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
                ),
                isMember = member,
                lastActivityAt = null,
                onlyOwner = onlyOwner,
            )

        val ROOMS = RoomsState(
            loading = false,
            firstListAfterSeconds = 1.4,
            rooms = listOf(
                room("training", "Training"),
                room("general", "allgemein", onlyOwner = true),
                room("tuesday", "Boulder-Treff am Dienstagabend"),
                room("kilter", "Kilterboard"),
                room("moon", "Moonboard 2019"),
                room("setters", "Routensetzer", private = true),
                room("qa", "Fragen & Antworten", type = ChannelType.FORUM),
                room("ideas", "Ideen für die App", type = ChannelType.FORUM),
                room("team", "Team intern", type = ChannelType.FORUM, private = true),
                room("spray", "Spraywall", member = false),
                room("hang", "Hangboard-Training", member = false),
                room("gear", "Material & Schuhe", member = false, type = ChannelType.FORUM),
            ),
        )
        val UNREAD = mapOf(
            "training" to RoomUnread(3, mentioned = false),
            "general" to RoomUnread(120, mentioned = false),
            "tuesday" to RoomUnread(2, mentioned = true),
            // Muted, with a mention: the @ stays orange, the count grey.
            "kilter" to RoomUnread(14, mentioned = true),
            "qa" to RoomUnread(5, mentioned = false),
        )
        val PREFS = RoomPrefs(favorites = setOf("training"), muted = setOf("kilter"))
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
            // Dialogs and menus live in windows of their own: draw them on top, dimming for dialogs as on the phone.
            windows().filter { it !== root.rootView && it.width > 0 }.forEach { w ->
                val panel = (w.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                if (!panel) canvas.drawColor(android.graphics.Color.argb(0x52, 0, 0, 0))
                val at = IntArray(2).also { w.getLocationOnScreen(it) }
                canvas.save(); canvas.translate(at[0].toFloat(), at[1].toFloat()); w.draw(canvas); canvas.restore()
            }
            java.io.File(dir!!).mkdirs()
            java.io.File(dir, "${prefix}list-$name-$variant.png").outputStream().use {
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

    private fun state(choices: RoomListChoices = RoomListChoices(moreOpen = true), session: SessionState = SessionState.Ready) =
        buildListState(ROOMS, UNREAD, PREFS, session, choices)

    @Composable
    private fun ListScreen(state: CommunityListState) =
        CommunityListScreen(state, CommunityListActions(), onNavigateBack = {})

    /** Favourite, 99+, mention, muted, private, forums, and "More rooms" folded out. */
    @Test
    fun rooms() = shoot("rooms") { ListScreen(state()) }

    /** The end of the list, for large fonts on small screens. */
    @Test
    fun roomsEnd() = shoot("rooms-end", ready = {
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_gear"))
    }) { ListScreen(state()) }

    /** "Unread" on, while offline. */
    @Test
    fun unreadOffline() = shoot("unread-offline") {
        ListScreen(state(RoomListChoices(filter = RoomFilter.UNREAD), SessionState.Offline("network down", 30)))
    }

    /** Nothing unread with the filter on, while connecting, after a leave the relay refused. */
    @Test
    fun failedLeave() = shoot("failed-leave") {
        val failure = RoomActionFailure(RoomAction.LEAVE, "setters", PublishError.REFUSED)
        ListScreen(buildListState(ROOMS, emptyMap(), PREFS, SessionState.Connecting, RoomListChoices(filter = RoomFilter.UNREAD, failure = failure)))
    }

    /** Unsent text in a favourite, a room with a mention, the muted one and a private one: a pen; none for an open room the user is not in. */
    @Test
    fun drafts() = shoot("drafts") {
        ListScreen(buildListState(ROOMS, UNREAD, PREFS, SessionState.Ready, RoomListChoices(moreOpen = true), draftRooms = setOf("training", "tuesday", "kilter", "setters", "spray")))
    }

    /** Long press on the room with the mention. */
    @Test
    fun menu() = shoot("menu") { ListScreen(state(RoomListChoices(menuFor = "tuesday"))) }

    /** Long press on a room the user is the only owner of: no Leave. */
    @Test
    fun menuOwner() = shoot("menu-owner") { ListScreen(state(RoomListChoices(menuFor = "general"))) }

    /** Scrolled to the end, a leave the relay refused stays on top and names its room. */
    @Test
    fun failedLeavePinned() = shoot("failed-leave-pinned", ready = {
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_gear"))
    }) {
        val failure = RoomActionFailure(RoomAction.LEAVE, "tuesday", PublishError.NETWORK)
        ListScreen(state(RoomListChoices(moreOpen = true, failure = failure)))
    }

    /** Offline before the first list came: the chip only, no "No rooms yet". */
    @Test
    fun offlineFirst() = shoot("offline-first") {
        val noKey = RoomsState(loading = false, error = "the community server did not name its key; trying again")
        ListScreen(buildListState(noKey, emptyMap(), RoomPrefs(), SessionState.Offline("network down", 2)))
    }

    /** Leaving a private room asks first. */
    @Test
    fun leave() = shoot("leave") { ListScreen(state(RoomListChoices(confirmLeave = "setters"))) }

    /** The dot at Settings → Community. */
    @Test
    fun settingsDot() = shoot("settings-dot", ready = {
        compose.onNodeWithTag("settings_open_COMMUNITY").performScrollTo()
    }) {
        SettingsLayout(
            isLoading = false,
            openUpdates = false,
            onNavigateBack = {},
            onNavigateToAppShare = {},
            externalPages = mapOf(SettingsPage.COMMUNITY to {}),
            dots = mapOf(SettingsPage.COMMUNITY to "New messages"),
        ) {}
    }
}
