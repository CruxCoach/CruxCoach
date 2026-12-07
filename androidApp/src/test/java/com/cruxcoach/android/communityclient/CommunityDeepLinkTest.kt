package com.cruxcoach.android.communityclient

import com.cruxcoach.android.communityclient.HomeFixtures.CODE_A
import com.cruxcoach.android.communityclient.HomeFixtures.HOST
import com.cruxcoach.android.ui.navigation.Routes
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An invite link opened from outside: what MainActivity hands the navigation, and where the code waits. */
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
    fun theCommunityRoute_isNoOtherScreensRoute() {
        assertTrue(Routes.isCommunity(Routes.community()))
        assertFalse(Routes.isCommunity("community_room/abc/stream"))
        assertFalse(Routes.isCommunity("community?invite=x"), "no route with the code in it is opened any more")
    }
}
