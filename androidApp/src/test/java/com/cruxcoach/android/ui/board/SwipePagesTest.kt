package com.cruxcoach.android.ui.board

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The pager of the climb page while its list changes under it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SwipePagesTest {

    @get:Rule val compose = createComposeRule()

    private val all = List(400) { "climb $it" }
    private val pages = SwipePages(all)
    private var wanted by mutableStateOf<List<String>?>(null)

    /** Every climb the pager opened, as the climb page does it. */
    private val opened = mutableListOf<String?>()
    private lateinit var pager: PagerState

    private fun show(start: Int) = compose.setContent {
        pager = rememberPagerState(initialPage = start) { pages.list.size }
        LaunchedEffect(wanted) { pages.change(pager) { current -> (wanted ?: all).keeping(current) } }
        LaunchedEffect(pager) { snapshotFlow { pages.at(pager.settledPage) }.collect { opened += it } }
        HorizontalPager(pager, Modifier.fillMaxSize().testTag("pager"), beyondViewportPageCount = 1, key = { pages.list[it] }) {
            Text(pages.list[it])
        }
    }

    private fun shown(climb: String) {
        compose.waitForIdle()
        compose.onNodeWithText(climb).assertIsDisplayed()
        assertEquals(climb, pages.at(pager.settledPage))
    }

    @Test fun `the climb on screen stays and no other one is opened`() {
        show(300)
        shown("climb 300")
        // Far from its old place: a pager by itself would look for it nearby and show another climb.
        wanted = WallSwipe(all, setOf("climb 2", "climb 300", "climb 310"), 40).pages("climb 300")
        shown("climb 300")
        assertEquals(3, pages.list.size)
        wanted = null
        shown("climb 300")
        assertEquals(listOf<String?>("climb 300"), opened)
    }

    @Test fun `a swipe goes to the next climb that fits`() {
        show(300)
        wanted = WallSwipe(all, setOf("climb 2", "climb 310"), 40).pages("climb 300")
        shown("climb 300")
        compose.onNodeWithTag("pager").performTouchInput { swipeLeft() }
        shown("climb 310")
        compose.onNodeWithTag("pager").performTouchInput { swipeRight() }
        shown("climb 300")
        compose.onNodeWithTag("pager").performTouchInput { swipeRight() }
        shown("climb 2")
        assertEquals(listOf<String?>("climb 300", "climb 310", "climb 300", "climb 2"), opened)
    }

    @Test fun `a list without the climb on screen gets it`() {
        show(5)
        wanted = listOf("climb 7", "climb 8")
        shown("climb 5")
        assertEquals(listOf("climb 7", "climb 8", "climb 5"), pages.list)
        assertEquals(listOf<String?>("climb 5"), opened)
    }
}
