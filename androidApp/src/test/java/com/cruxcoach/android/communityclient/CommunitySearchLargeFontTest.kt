package com.cruxcoach.android.communityclient

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import com.cruxcoach.android.communityclient.DmFixtures.JONAS
import com.cruxcoach.android.communityclient.DmFixtures.ME
import com.cruxcoach.android.communityclient.DmFixtures.MIRA
import com.cruxcoach.android.communityclient.DmFixtures.PROFILES
import com.cruxcoach.android.communityclient.DmFixtures.ROOMS
import com.cruxcoach.android.ui.common.LargestFontRule
import com.cruxcoach.android.ui.common.announceKeyboard
import com.cruxcoach.android.ui.common.windowView
import com.cruxcoach.communityclient.SearchScope
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The community's two searches at the largest font: while one types with the keyboard open, the chips around the field
 * take one line or none, so what is found has room. Invented names only, no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "de")
class CommunitySearchLargeFontTest {
    @get:Rule(order = -10) val largestFont = LargestFontRule()
    @get:Rule val compose = createComposeRule()

    private fun keyboard(open: Boolean, field: String) {
        compose.waitForIdle()
        announceKeyboard(compose.onNodeWithTag(field).windowView(), open, height = 130)
        compose.waitForIdle()
    }

    @Test
    fun theSearchsChips_standInOneLine() {
        var state by mutableStateOf(SearchScreenState(input = "hallo", phase = SearchPhase.NOTHING))
        compose.setContent { MaterialTheme { CommunitySearchContent(state, SearchActions()) } }
        val chips = compose.onNodeWithTag("community_search_chips")
        val oneLine = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        chips.assert(!oneLine)
        keyboard(open = true, field = "community_search_field")
        chips.assert(oneLine)
        for (scope in SearchScope.entries) compose.onNodeWithTag("community_search_scope_${scope.name.lowercase()}").assertExists()

        state = state.copy(input = "")
        compose.waitForIdle()
        chips.assert(!oneLine)
        state = state.copy(input = "hallo")
        keyboard(open = false, field = "community_search_field")
        chips.assert(!oneLine)
    }

    @Test
    fun thePickersPicks_makeRoom_andStayCounted() {
        val all = pickablePeople(ROOMS.people, PROFILES, ME, hidden = emptySet())
        val picker = buildPicker(all, PickerChoices(picked = listOf(MIRA, JONAS)))
        compose.setContent { MaterialTheme { PeoplePickerSheet(picker, PickerActions()) } }
        keyboard(open = true, field = "community_dm_search")
        // Nothing typed yet: nothing to make room for.
        compose.onNodeWithTag("community_dm_picked").assertExists()
        compose.onNodeWithTag("community_dm_search").performTextInput("P")
        compose.waitForIdle()
        compose.onNodeWithTag("community_dm_picked").assertDoesNotExist()
        compose.onNodeWithTag("community_dm_picked_count").assertExists()
        keyboard(open = false, field = "community_dm_search")
        compose.onNodeWithTag("community_dm_picked").assertExists()
    }
}
