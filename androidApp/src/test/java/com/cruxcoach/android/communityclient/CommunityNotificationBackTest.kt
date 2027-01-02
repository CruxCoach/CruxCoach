package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.cruxcoach.android.ui.navigation.Routes
import com.cruxcoach.android.ui.navigation.goBack
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * A tap on a community notification ([openCommunityTarget]), as the app's first screen after a
 * cold start or from elsewhere in the app: Back from the room leads to the room list, from a thread
 * to its room and then the list, never straight out of the community. Already in the community, a
 * tap only puts the room or thread on top, as before; the very screen on top stays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommunityNotificationBackTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var nav: NavHostController

    private val roomId = "6d0f3a52-1c7e-4b9a-9f20-3e5a7c1b2d40"
    private val otherRoom = "7e1f4b63-2d8f-4cab-8f31-4f6b8d2c3e51"
    private val root = "ab".repeat(32)
    private val room = Routes.communityRoom(roomId, "stream")
    private val thread = Routes.communityThread(roomId, "stream", root)

    /** The app's graph as far as these routes go; started on the board browser, as after a cold start. */
    private fun host() {
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = Routes.BOARD_BROWSER) {
                composable(Routes.BOARD_BROWSER) {}
                composable(Routes.SETTINGS) {}
                composable(Routes.COMMUNITY) {}
                composable(
                    Routes.COMMUNITY_ROOM,
                    arguments = listOf(navArgument("focus") { type = NavType.StringType; nullable = true; defaultValue = null }),
                ) {}
                composable(Routes.COMMUNITY_THREAD) {}
            }
        }
    }

    private fun open(vararg routes: String) = compose.runOnIdle { routes.forEach { nav.navigate(it) } }

    private fun tap(route: String) = compose.runOnIdle { openCommunityTarget(nav, route) }

    /** The screens on the back stack, bottom first, as routes with their ids. */
    private fun stack(): List<String> = compose.runOnIdle {
        nav.currentBackStack.value.mapNotNull { entry ->
            val args = entry.arguments
            when (entry.destination.route) {
                null -> null
                Routes.COMMUNITY_ROOM -> Routes.communityRoom(args?.getString("channelId")!!, args.getString("type")!!)
                Routes.COMMUNITY_THREAD -> Routes.communityThread(args?.getString("channelId")!!, args.getString("type")!!, args.getString("rootId")!!)
                else -> entry.destination.route
            }
        }
    }

    private fun back(): String {
        compose.runOnIdle { nav.goBack() }
        return stack().last()
    }

    @Test
    fun aRoomNotification_afterAColdStart_opensTheRoom_andBackLeadsToTheList() {
        host()
        tap(room)

        assertEquals(listOf(Routes.BOARD_BROWSER, Routes.COMMUNITY, room), stack())
        assertEquals(Routes.COMMUNITY, back(), "Back from the room: the room list")
        assertEquals(Routes.BOARD_BROWSER, back(), "Back from the list: the app's first screen, as from Settings")
    }

    @Test
    fun aThreadNotification_afterAColdStart_opensTheThread_andBackLeadsToItsRoom_thenTheList() {
        host()
        tap(thread)

        assertEquals(listOf(Routes.BOARD_BROWSER, Routes.COMMUNITY, room, thread), stack())
        assertEquals(room, back())
        assertEquals(Routes.COMMUNITY, back())
    }

    @Test
    fun fromAnotherScreenOfTheApp_theListGoesBelowTheRoomToo() {
        host()
        open(Routes.SETTINGS)
        tap(room)

        assertEquals(listOf(Routes.BOARD_BROWSER, Routes.SETTINGS, Routes.COMMUNITY, room), stack())
        assertEquals(Routes.COMMUNITY, back())
        assertEquals(Routes.SETTINGS, back())
    }

    @Test
    fun inTheCommunityAlready_onlyTheRoomOrThreadGoesOnTop() {
        host()
        open(Routes.COMMUNITY, Routes.communityRoom(otherRoom, "forum"))
        tap(room)
        assertEquals(listOf(Routes.BOARD_BROWSER, Routes.COMMUNITY, Routes.communityRoom(otherRoom, "forum"), room), stack())

        tap(thread)
        assertEquals(listOf(Routes.BOARD_BROWSER, Routes.COMMUNITY, Routes.communityRoom(otherRoom, "forum"), room, thread), stack())
    }

    @Test
    fun theVeryRoomOrThreadOnTop_staysAsItIs() {
        host()
        tap(room)
        tap(room)
        assertEquals(listOf(Routes.BOARD_BROWSER, Routes.COMMUNITY, room), stack())

        tap(thread)
        tap(thread)
        assertEquals(listOf(Routes.BOARD_BROWSER, Routes.COMMUNITY, room, thread), stack())
    }
}
