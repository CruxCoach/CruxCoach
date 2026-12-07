package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint
import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * When the app's key dialogs (import a key, switch to or from Amber, delete the local key) say
 * "Community account stays": only for the own community account the server confirmed as a member,
 * the one these flows never touch.
 */
class CommunityAccountStaysTest {
    private val community = CommunityEndpoint("community.example")
    private val member = CommunitySetup(enabled = true, joined = community, mode = CommunityAccountMode.OWN, pubkey = "b0".repeat(32), ownIsMember = true, hasOwnKey = true)

    @Test
    fun theOwnAccountThatIsAMember_stays() {
        assertTrue(member.accountStaysOnKeyChange())
        // Switched off or removed from the list of joined communities: the key on the phone still stays.
        assertTrue(member.copy(enabled = false).accountStaysOnKeyChange())
        assertTrue(member.copy(joined = null).accountStaysOnKeyChange())
    }

    @Test
    fun noLine_withoutACommunityAccount() {
        assertFalse(CommunitySetup(enabled = false, joined = null).accountStaysOnKeyChange(), "never used")
        // A derived key that is no member yet follows the app key: it does not stay.
        assertFalse(member.copy(ownIsMember = false).accountStaysOnKeyChange())
        assertFalse(member.copy(ownIsMember = false, joined = null).accountStaysOnKeyChange())
    }

    @Test
    fun noLine_withTheCruxCoachIdentity_whichIsTheAppKeyItself() {
        assertFalse(member.copy(mode = CommunityAccountMode.APP_IDENTITY).accountStaysOnKeyChange())
    }
}
