package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import com.cruxcoach.android.communityclient.DmFixtures.JONAS
import com.cruxcoach.android.communityclient.DmFixtures.LENA
import com.cruxcoach.android.communityclient.DmFixtures.ME
import com.cruxcoach.android.communityclient.DmFixtures.MIRA_DM
import com.cruxcoach.android.communityclient.DmFixtures.PAUL
import com.cruxcoach.android.communityclient.DmFixtures.PAUL_DM
import com.cruxcoach.android.communityclient.DmFixtures.PROFILES
import com.cruxcoach.android.communityclient.DmFixtures.ROOMS
import com.cruxcoach.android.communityclient.DmFixtures.TEAM_DM
import com.cruxcoach.android.communityclient.DmFixtures.TOBI
import com.cruxcoach.android.communityclient.DmFixtures.UNREAD
import com.cruxcoach.android.data.DarkModeSetting
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.DmPreview
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.RoomListItem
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
import java.time.LocalDate
import java.time.ZoneId

/**
 * Design review of the DMs in the list with their newest message: the user's own ("You:"), a group's
 * with the sender, a picture alone, a deleted message, a hidden person's, newest on top; the rooms
 * above as they were. Dark and light, English and German, at 320 dp with font scale 2.0 and at 411
 * dp with 1.0, into `CRUXCOACH_UI_REVIEW_DIR`. Skipped unless that variable is set. Invented names only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityDmPreviewUiReviewTest(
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
                for ((width, scale) in listOf(320 to 2.0f, 411 to 1.0f)) add(arrayOf(locale, dark, width, scale))
        }

        const val LENA_DM = "4c5d6e7f-8091-4a23-bc4d-5e6f708192a4"
        const val TOBI_DM = "5d6e7f80-91a2-4b34-8d5e-6f708192a3b5"
    }

    private val dir: String? = System.getenv("CRUXCOACH_UI_REVIEW_DIR")
    private val prefix: String = System.getenv("CRUXCOACH_UI_REVIEW_PREFIX") ?: ""
    private val variant = "$locale-${if (dark) "dark" else "light"}-w$width-f${if (fontScale > 1f) "2" else "1"}"

    private val zone = ZoneId.systemDefault()
    private fun daysAgo(days: Long, hour: Int, minute: Int) = LocalDate.now(zone).minusDays(days).atTime(hour, minute).atZone(zone).toEpochSecond()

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

    private fun shoot(name: String, ready: () -> Unit, content: @Composable () -> Unit) {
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
            root.draw(android.graphics.Canvas(bitmap))
            java.io.File(dir!!).mkdirs()
            java.io.File(dir, "${prefix}dmlast-$name-$variant.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    private val lenaDm = RoomListItem(DmFixtures.dm(LENA_DM, listOf(ME, LENA), creator = LENA), isMember = true, lastActivityAt = null, myRole = "member")
    private val tobiDm = RoomListItem(DmFixtures.dm(TOBI_DM, listOf(TOBI, ME), creator = ME), isMember = true, lastActivityAt = null, myRole = "member")
    private val rooms = ROOMS.copy(rooms = ROOMS.rooms + listOf(lenaDm, tobiDm))

    private val previews by lazy {
        mapOf(
            TEAM_DM to DmPreview("%064x".format(1), JONAS, daysAgo(0, 10, 30), "Wer schraubt am Samstag mit? Ich bringe die neuen Griffe und den Akkuschrauber mit."),
            MIRA_DM to DmPreview("%064x".format(2), ME, daysAgo(0, 9, 20), "Ja, ab 19 Uhr."),
            LENA_DM to DmPreview("%064x".format(3), LENA, daysAgo(1, 18, 2), "", attachment = MediaKind.IMAGE),
            PAUL_DM to DmPreview("%064x".format(4), PAUL, daysAgo(3, 21, 40), "", deleted = true),
            TOBI_DM to DmPreview("%064x".format(5), TOBI, daysAgo(9, 8, 15), "Hast du kurz Zeit?"),
        )
    }

    @Composable
    private fun Direct() {
        val looks = dmLooks(rooms.rooms, PROFILES, ME, rememberPeopleWording(), previews = previews, hidden = setOf(TOBI))
        CommunityListScreen(buildListState(rooms, UNREAD, RoomPrefs(), SessionState.Ready, dmLooks = looks), CommunityListActions(), onNavigateBack = {})
    }

    /** "Direct" from its top: the group's newest message with Jonas's name, then the user's own. */
    @Test
    fun top() = shoot("top", ready = {
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_$TEAM_DM"))
    }) { Direct() }

    /** The end of "Direct": a picture alone, a deleted message, a hidden person's. */
    @Test
    fun end() = shoot("end", ready = {
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_room_$TOBI_DM"))
    }) { Direct() }
}
