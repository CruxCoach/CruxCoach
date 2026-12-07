package com.cruxcoach.android.communityclient

import com.cruxcoach.android.communityclient.HomeFixtures.CODE_A
import com.cruxcoach.android.communityclient.HomeFixtures.HOST
import com.cruxcoach.android.ui.navigation.Routes
import org.junit.After
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An invite link or a notification opened from outside: what MainActivity takes and hands the
 * navigation, where the code waits, and which builds declare the link.
 */
class CommunityDeepLinkTest {
    @After
    fun emptyTheInbox() {
        CommunityInviteInbox.take()
    }

    @Test
    fun anInviteLink_opensCommunity_andTheCodeWaitsInMemory() {
        for (link in listOf("https://community.example/invite/$CODE_A", "buzz://join?relay=wss%3A%2F%2Fcommunity.example&code=$CODE_A")) {
            val route = assertNotNull(communityInviteRoute(link, HOST), link)
            assertTrue(Routes.isCommunity(route), "the deep-link dispatcher opens it: $route")
            assertFalse(CODE_A in route, "the code stays out of the route, which Android keeps in saved state")
            assertEquals(CODE_A, CommunityInviteInbox.take()?.code)
        }
    }

    @Test
    fun otherLinks_openNothing_andLeaveNothingWaiting() {
        assertNull(communityInviteRoute("https://elsewhere.example/invite/$CODE_A", HOST))
        assertNull(communityInviteRoute("https://community.example/about", HOST))
        assertNull(CommunityInviteInbox.waiting.value)
    }

    @Test
    fun navigateToFromOutside_takesCommunityAndANotificationsRoomOrThread_inEveryBuild() {
        val room = "community_room/0b6ad5a2-35b3-4c43-9f31-7a7c2c1f5c11/stream"
        val thread = "community_thread/0b6ad5a2-35b3-4c43-9f31-7a7c2c1f5c11/forum/" + "ab".repeat(32)
        for (raw in listOf(Routes.COMMUNITY, room, thread)) assertTrue(isCommunityNavigateTo(raw), raw)
        for (raw in listOf("community?invite=x", "community_room/x/stream", "community_room/../../board_sync", "communityx", "")) {
            assertFalse(isCommunityNavigateTo(raw), raw)
        }
    }

    /**
     * Release builds declare no community.cruxcoach.org link. On Android 11 and older (minSdk is
     * 28) the system verifies the app's App Links only if every web host in the manifest serves
     * assetlinks.json; an unverified community host there would stop the verified cruxcoach.org
     * /c/ and /l/ links from opening the app. The community server serves none yet, so release
     * builds open invite links in the browser, and the filter moves to the main manifest, with
     * autoVerify, once it does.
     */
    @Test
    fun theMainManifest_declaresNoCommunityHost_soTheVerifiedLinksStayVerified() {
        val main = manifest("src/main/AndroidManifest.xml")
        val hosts = main.elements("data").map { it.getAttribute("android:host") }
        assertFalse("community.cruxcoach.org" in hosts, "an unverified host breaks App Link verification on Android 11 and older")
        assertTrue(hosts.none { it.startsWith("community.") }, hosts.toString())
    }

    @Test
    fun debugBuilds_openTheInviteLink_unverified() {
        val debug = manifest("src/debug/AndroidManifest.xml")
        val activity = debug.elements("activity").single { it.getAttribute("android:name") == ".MainActivity" }
        val filter = activity.elements("intent-filter").single { filter ->
            filter.elements("data").any { it.getAttribute("android:host") == "community.cruxcoach.org" }
        }
        assertEquals(listOf("android.intent.action.VIEW"), filter.elements("action").map { it.getAttribute("android:name") })
        assertEquals(
            setOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"),
            filter.elements("category").map { it.getAttribute("android:name") }.toSet(),
        )
        val data = filter.elements("data").single()
        assertEquals("https", data.getAttribute("android:scheme"))
        assertEquals("/invite/", data.getAttribute("android:pathPrefix"))
        // No assetlinks.json on the community server yet: a verification would fail.
        assertFalse(filter.hasAttribute("android:autoVerify"), "not a verified App Link")
    }

    @Test
    fun theCommunityRoute_isNoOtherScreensRoute() {
        assertTrue(Routes.isCommunity(Routes.community()))
        assertFalse(Routes.isCommunity("community_room/abc/stream"))
        assertFalse(Routes.isCommunity("community?invite=x"), "no route with the code in it is opened any more")
    }

    private fun manifestFile(path: String): File =
        listOf(File(path), File("androidApp/$path")).first { it.exists() }

    private fun manifest(path: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile(path)).documentElement

    private fun Element.elements(tag: String): List<Element> =
        getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
}
