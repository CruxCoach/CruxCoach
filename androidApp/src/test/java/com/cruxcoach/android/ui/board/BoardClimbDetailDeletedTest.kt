package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ui.navigation.ClimbNavigationState
import io.mockk.every
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The page of a draft that is deleted there closes. It used to load the climb once more, which was gone:
 * the search for it kept the lists from dropping the draft.
 */
class BoardClimbDetailDeletedTest : BoardClimbDetailTestBase() {

    override val climbNavState = ClimbNavigationState()

    private val me = "ab".repeat(32)
    private val lookups = AtomicInteger()

    @Before
    fun ownDraft() {
        every { nostrSigner.getPublicKeyHex() } returns me
        every { boardRepository.getClimbByUuid(any(), any()) } answers {
            lookups.incrementAndGet()
            climb(climbUuid).copy(origin = "cruxcoach", source = "local", syncStatus = "draft", createdByPubkey = me)
        }
    }

    @Test
    fun `a deleted draft is not loaded again`() {
        val vm = buildViewModel()
        await { vm.state.value.run { climb != null && currentUserPubkey == me && !isLoading } }
        var closed = false
        vm.requestDraftDelete()
        val before = lookups.get()
        vm.confirmDraftDelete { closed = true }
        await { closed }
        assertEquals(1, climbNavState.creatorRevision.value)
        Thread.sleep(300) // The load would run on the real IO dispatcher.
        assertEquals(before, lookups.get())
    }

    @Test
    fun `an edited climb is loaded again`() {
        val vm = buildViewModel()
        await { vm.state.value.run { climb != null && !isLoading } }
        val before = lookups.get()
        climbNavState.creatorDataChanged = true
        await { lookups.get() > before }
    }

    private fun await(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(done())
    }
}
