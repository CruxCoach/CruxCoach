package com.cruxcoach.communityclient

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

/** `/join` answers: only a 302 to exactly our invite address, or 503. Made-up codes only. */
class PublicInviteTest {
    private val host = CommunityEndpoint("community.example")
    private val code = "v2." + "Ab9_-".repeat(8) + "xyz"

    private fun answer(status: Int, location: String?) = PublicInvite.fromResponse(status, location, host)

    @Test
    fun aRedirectToTheInviteAddressOfTheSameHost_givesTheCode() {
        assertEquals(43, code.length - 3)
        val found = assertIs<JoinRedirect.Invite>(answer(302, "https://community.example/invite/$code"))
        assertEquals(CommunityInvite(host, code), found.invite)
        assertEquals("https://community.example/join", PublicInvite.url(host))
    }

    @Test
    fun anyOtherLocation_isRefused() {
        val refused = listOf(
            "https://evil.example/invite/$code",
            "https://community.example.evil.example/invite/$code",
            "https://community.example:8443/invite/$code",
            "http://community.example/invite/$code",
            "HTTPS://community.example/invite/$code",
            "https://Community.Example/invite/$code",
            "https://user@community.example/invite/$code",
            "https://community.example/join/$code",
            "https://community.example/invite/$code/",
            "https://community.example/invite/$code?x=1",
            "https://community.example/invite/$code#x",
            "https://community.example//invite/$code",
            "https://community.example/invite/" + "a".repeat(46),
            "https://community.example/invite/v1.${code.drop(3)}",
            "https://community.example/invite/${code}A",
            "https://community.example/invite/${code.dropLast(1)}",
            "https://community.example/invite/${code.dropLast(1)}=",
            "https://community.example/invite/${code.dropLast(1)}.",
            "https://community.example/invite/${code.dropLast(1)}%",
            " https://community.example/invite/$code",
            "https://community.example/invite/$code ",
            "/invite/$code",
            "",
        )
        for (location in refused) {
            assertEquals(JoinRedirect.Refused(302), answer(302, location), location)
        }
        assertEquals(JoinRedirect.Refused(302), answer(302, null), "no Location (or several)")
    }

    @Test
    fun onlyA302Counts_and503MeansPaused() {
        val good = "https://community.example/invite/$code"
        assertEquals(JoinRedirect.Paused, answer(503, null))
        assertEquals(JoinRedirect.Paused, answer(503, good))
        for (status in listOf(200, 201, 204, 301, 303, 307, 308, 400, 401, 403, 404, 429, 500, 502, 504)) {
            assertEquals(JoinRedirect.Refused(status), answer(status, good), "HTTP $status")
        }
    }

    @Test
    fun aTestServerOverHttp_isReadWithItsOwnOrigin() {
        val local = CommunityEndpoint("127.0.0.1:3000", secure = false)
        assertIs<JoinRedirect.Invite>(PublicInvite.fromResponse(302, "http://127.0.0.1:3000/invite/$code", local))
        assertIs<JoinRedirect.Refused>(PublicInvite.fromResponse(302, "https://127.0.0.1:3000/invite/$code", local))
        assertNull(PublicInvite.inviteAt("http://127.0.0.1:3001/invite/$code", local))
    }

    @Test
    fun theCode_neverShowsInText() {
        val invite = CommunityInvite(host, code)
        val found = JoinRedirect.Invite(invite)
        for (text in listOf(invite.toString(), found.toString(), JoinRedirect.Refused(302).toString())) {
            assertFalse(code in text, text)
            assertFalse(code.drop(3) in text, text)
        }
    }
}
