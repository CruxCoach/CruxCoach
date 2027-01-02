package com.cruxcoach.android.communityclient

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.cruxcoach.android.communityclient.HomeFixtures.HOST
import com.cruxcoach.android.communityclient.HomeFixtures.ME
import com.cruxcoach.android.ui.theme.CruxCoachTheme
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityChannel
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.RoomsState
import com.cruxcoach.communityclient.SessionState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The reminder to back up a community account that is only on this phone (made with Amber). Made-up keys only. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityBackupHintTest {
    @get:Rule val compose = createComposeRule()

    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("backup_hint_test", Context.MODE_PRIVATE)

    /** As stored on a phone where a key from [source] joined, also with a build before the reminder. */
    private fun accounts(source: CommunityKeySource, mode: CommunityAccountMode = CommunityAccountMode.OWN): CommunityAccounts {
        prefs.edit().clear().commit()
        val modes = PrefsAccountModeStore(prefs, CommunityClientHolder.KEY_JOINED_PUBKEY)
        modes.saveMode(mode.name)
        modes.saveOwnMember(ME)
        prefs.edit().putBoolean(CommunityClientHolder.KEY_ENABLED, true).putString(CommunityClientHolder.KEY_HOST, HOST.host)
            .putString(CommunityClientHolder.KEY_JOINED_PUBKEY, if (mode == CommunityAccountMode.OWN) ME else APP).commit()
        val vault = object : CommunityKeyVault {
            override fun load() = StoredCommunityKey(SECRET, source)
            override fun save(key: StoredCommunityKey) = error("nothing is written here")
            override fun loadEarlier() = emptyList<StoredCommunityKey>()
            override fun replace(own: StoredCommunityKey, earlier: List<StoredCommunityKey>) = error("nothing is written here")
            override fun clear() = error("nothing is written here")
        }
        val app = object : AppIdentity {
            override val pubkey = APP
            override val usesAmber = true
            override fun localSecret(): ByteArray? = null
        }
        return CommunityAccounts(vault, app, modes, pubkeyOf = { ME }, randomSecret = { error("no new key") })
    }

    @Test
    fun onlyAMemberWithARandomKey_isAsked() {
        assertEquals(CommunityKeyBackup.MISSING, storedSetup(prefs, accounts(CommunityKeySource.RANDOM)).backup)
        for (source in CommunityKeySource.entries - CommunityKeySource.RANDOM) {
            assertEquals(CommunityKeyBackup.NOT_NEEDED, storedSetup(prefs, accounts(source)).backup, source.name)
        }
        val identity = storedSetup(prefs, accounts(CommunityKeySource.RANDOM, CommunityAccountMode.APP_IDENTITY))
        assertEquals(HOST, identity.joined)
        assertEquals(CommunityKeyBackup.NOT_NEEDED, identity.backup)
    }

    @Test
    fun whatIsRemembered_isPerPublicKey_neverTheKey_andGoesWithTheRemoval() {
        val accounts = accounts(CommunityKeySource.RANDOM)
        accounts.closeBackupHint()
        assertEquals(CommunityKeyBackup.MISSING_HINT_CLOSED, storedSetup(prefs, accounts).backup)
        accounts.backupMade()
        assertEquals(CommunityKeyBackup.NOT_NEEDED, storedSetup(prefs, accounts).backup)
        assertTrue(prefs.all.none { (key, value) -> SECRET in key || SECRET in value.toString() })
        assertTrue(prefs.all.keys.any { ME in it })
        CommunityLocalData.wipe(prefs)
        assertTrue(prefs.all.keys.none { ME in it })
    }

    @Test
    fun theHomeScreen_asksFromItsFirstState_andNotAfterClosing() {
        val port = FakeHomePort()
        port.setup.value = CommunitySetup(enabled = true, joined = HOST, pubkey = ME, ownIsMember = true, backup = CommunityKeyBackup.MISSING)
        assertTrue(CommunityHomeViewModel(port).state.value.askBackup)
        CommunityHomeViewModel(port).closeBackupHint()
        assertEquals(listOf("backup hint closed"), port.calls)
        assertFalse(CommunityHomeViewModel(port).state.value.askBackup)
    }

    private fun room(id: String) = RoomListItem(
        CommunityChannel(
            id = id, name = id, type = ChannelType.STREAM, about = "", topic = null, isPrivate = false, isHidden = false,
            isArchived = false, joinRole = null, labels = emptyList(), creator = null, createdAt = null, revisionAt = 1,
        ),
        isMember = true, lastActivityAt = null, onlyOwner = false,
    )

    private val rooms = buildListState(
        RoomsState(loading = false, firstListAfterSeconds = 1.0, rooms = (1..20).map { room("wall-$it") }),
        emptyMap(), RoomPrefs(), SessionState.Ready, RoomListChoices(),
    )

    @Test
    fun theCard_isOnTopOfTheRooms_alsoWhenItComesLater_andScrollsAway() {
        var asks by mutableStateOf(false)
        val taps = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                CommunityListScreen(
                    rooms, CommunityListActions(), onNavigateBack = {},
                    reminder = if (asks) { { BackupCard(onBackUp = { taps += "back up" }, onClose = { taps += "close"; asks = false }) } } else null,
                )
            }
        }
        compose.onNodeWithTag("community_backup_card").assertDoesNotExist()
        compose.runOnIdle { asks = true }
        compose.onNodeWithText("Sichere dein Community-Konto. Sonst ist es mit dem Handy weg.").assertIsDisplayed()
        compose.onNodeWithTag("community_filter_all").assertIsDisplayed()
        compose.onNodeWithTag("community_backup_start").performClick()
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_list_account"))
        compose.onNodeWithTag("community_backup_card").assertDoesNotExist()
        compose.onNodeWithTag("community_room_list").performScrollToNode(hasTestTag("community_backup_card"))
        compose.onNodeWithTag("community_backup_close").performClick()
        compose.onNodeWithTag("community_backup_card").assertDoesNotExist()
        assertEquals(listOf("back up", "close"), taps)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp")
    fun theCard_atTheLargestFont_keepsItsWordsAndBothButtons() {
        val taps = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                CruxCoachTheme { BackupCard(onBackUp = { taps += "back up" }, onClose = { taps += "close" }) }
            }
        }
        for (text in listOf("Sichere dein Community-Konto. Sonst ist es mit dem Handy weg.", "Sichern")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            assertEquals(2f, layout.layoutInput.density.fontScale, "rendered at the largest font")
            for (line in 0 until layout.lineCount) {
                assertTrue(layout.getLineRight(line) <= layout.size.width + 0.5f, "\"$text\" is cut off in line $line")
                val last = text[layout.getLineEnd(line) - 1]
                assertTrue(line == layout.lineCount - 1 || last == ' ' || last == '-', "\"$text\" breaks inside a word after line $line")
            }
            assertTrue(layout.getLineBottom(layout.lineCount - 1) <= layout.size.height + 0.5f, "\"$text\" is cut off at the bottom")
        }
        compose.onNodeWithTag("community_backup_start").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Schließen").assertIsDisplayed().performClick()
        assertEquals(listOf("back up", "close"), taps)
    }

    private var made = 0

    private fun account(edit: AccountEdit) {
        var state by mutableStateOf(CommunityAccountState(npub = "npub1made-up", pubkey = ME, hasOwnKey = true, notBackedUp = true, account = edit))
        val keys = AccountKeyActions({}, {}, {}, {}, onBackupMade = { made++; state = state.copy(notBackedUp = false) })
        compose.setContent { MaterialTheme { CommunityAccountScreen(state, AccountActions(keys = keys)) } }
    }

    /** Also after the reminder was closed: the state shows without a tap on "Advanced". */
    @Test
    fun theAccountPage_saysNotBackedUp_untilTheEncryptedKeyWasShown() {
        account(AccountEdit(exported = "ncryptsec1made-up"))
        compose.onNodeWithText("Nicht gesichert").performScrollTo().assertIsDisplayed()
        assertEquals(0, made)

        compose.onNodeWithTag("community_account_export").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, made)
        compose.onNodeWithTag("community_account_not_backed_up").assertDoesNotExist()
        compose.onNodeWithContentDescription("QR-Code des Schlüssels").assertExists("the dialog stays until the user closes it")
    }

    @Test
    fun thePlainKeyForTheBuzzApp_isNoBackup() {
        account(AccountEdit(exportedNsec = "nsec1made-up"))
        compose.onNodeWithTag("community_account_export").performScrollTo().performClick()
        compose.onNodeWithText("Für die Buzz-App (unverschlüsselt)").performScrollTo().performClick()
        compose.onNodeWithContentDescription("QR-Code des Schlüssels").assertExists()
        assertEquals(0, made)
        compose.onNodeWithTag("community_account_not_backed_up").assertExists()
    }

    private companion object {
        val SECRET = "07".repeat(32)
        val APP = "a1".repeat(32)
    }
}
