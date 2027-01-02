package com.cruxcoach.android.communityclient

import com.cruxcoach.android.communityclient.HomeFixtures.HOST
import com.cruxcoach.android.communityclient.HomeFixtures.ME
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityProfile
import com.cruxcoach.communityclient.LeaveOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The account: leaving (on the server, then here), removing from the device, the role, the nickname. */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityAccountViewModelTest {
    private val main = StandardTestDispatcher()
    private val port = FakeHomePort().apply {
        setup.value = CommunitySetup(enabled = true, joined = HOST, pubkey = ME)
    }

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(): CommunityAccountViewModel = CommunityAccountViewModel(port).also { vm ->
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
    }

    @Test
    fun leaving_sendsTheLeave_thenForgetsTheCommunityHere() = runTest(main) {
        val vm = viewModel()
        vm.leave()
        advanceUntilIdle()
        assertEquals(1, port.member.leaves)
        assertEquals(listOf("remove"), port.calls)
        assertEquals(CommunitySetup(enabled = false, joined = null), port.setup.value)
        assertFalse(vm.state.value.leaving)
    }

    @Test
    fun aKeyTheRelayNoLongerKnows_isJustForgotten() = runTest(main) {
        port.member.leaveOutcome = LeaveOutcome.NOT_MEMBER
        val vm = viewModel()
        vm.leave()
        advanceUntilIdle()
        assertEquals(listOf("remove"), port.calls)
    }

    @Test
    fun theOwner_cannotLeave_andIsNotOfferedIt() = runTest(main) {
        port.member.leaveOutcome = LeaveOutcome.OWNER
        val vm = viewModel()
        assertTrue(vm.state.value.canLeave)
        vm.leave()
        advanceUntilIdle()
        assertEquals(emptyList(), port.calls, "nothing is forgotten")
        assertFalse(vm.state.value.canLeave)
    }

    @Test
    fun theRole_comesFromTheRelay() = runTest(main) {
        port.member.role = "owner"
        val vm = viewModel()
        vm.loadRole()
        advanceUntilIdle()
        assertFalse(vm.state.value.canLeave)

        port.member.role = "admin"
        val admin = viewModel()
        admin.loadRole()
        advanceUntilIdle()
        assertTrue(admin.state.value.isAdmin && admin.state.value.canLeave, "an admin may leave; the role ends")
    }

    @Test
    fun offline_rateLimited_orRefusedSignature_keepTheCommunity_andShowOneLine() = runTest(main) {
        val vm = viewModel()
        port.member.leaveOutcome = LeaveOutcome.OFFLINE
        vm.leave()
        advanceUntilIdle()
        assertEquals(LeaveProblem.OFFLINE, vm.state.value.leaveProblem)

        port.member.leaveError = CommunityException("timeout: no answer from the relay")
        vm.leave()
        advanceUntilIdle()
        assertEquals(LeaveProblem.OFFLINE, vm.state.value.leaveProblem)

        port.member.leaveError = IllegalStateException("Amber said no")
        vm.leave()
        advanceUntilIdle()
        assertEquals(LeaveProblem.SIGN_REFUSED, vm.state.value.leaveProblem)

        port.member.leaveError = com.cruxcoach.communityclient.SignerNoAnswerException()
        vm.leave()
        advanceUntilIdle()
        assertEquals(LeaveProblem.SIGN_NO_ANSWER, vm.state.value.leaveProblem)

        port.member.leaveError = null
        port.member.leaveOutcome = LeaveOutcome.RATE_LIMITED
        vm.leave()
        advanceUntilIdle()
        assertEquals(LeaveProblem.RATE_LIMITED, vm.state.value.leaveProblem)
        assertEquals(emptyList(), port.calls)

        // "Retry" leaves for real; the line goes.
        port.member.leaveOutcome = LeaveOutcome.LEFT
        vm.leave()
        advanceUntilIdle()
        assertEquals(listOf("remove"), port.calls)
        assertNull(vm.state.value.leaveProblem)
    }

    @Test
    fun removingFromTheDevice_sendsNothing_andSaysWhetherTheKeyComesBack() = runTest(main) {
        port.comesBack = false
        val vm = viewModel()
        assertFalse(vm.state.value.keyComesBack)
        vm.removeFromDevice()
        advanceUntilIdle()
        assertEquals(listOf("remove"), port.calls)
        assertEquals(0, port.member.leaves)
    }

    @Test
    fun theNickname_andHiddenPeople() = runTest(main) {
        val mira = "a1".repeat(32)
        port.member.profiles.value = mapOf(ME to CommunityProfile(ME, "Kai", null, null, 1), mira to CommunityProfile(mira, "Mira", null, null, 1))
        port.hidden.value = listOf(mira)
        val vm = viewModel()
        assertEquals("Kai", vm.state.value.myName)
        assertEquals(listOf(mira), vm.state.value.hidden)
        assertTrue(mira in port.member.requested)

        vm.saveName("Kai B.")
        advanceUntilIdle()
        assertEquals(listOf("Kai B."), port.member.names)
        assertEquals(1, vm.state.value.name.savedCount)

        port.member.nameAccepted = false
        vm.saveName("Kai C.")
        advanceUntilIdle()
        assertEquals(PublishError.RATE_LIMITED, vm.state.value.name.error)

        vm.showPerson(mira)
        assertEquals("hidden a1a1=false", port.calls.last())
    }

    @Test
    fun theNotificationSwitch_andWhatThePhoneAllows_showInTheRow() = runTest(main) {
        val vm = viewModel()
        assertEquals(NotifyRowState(), vm.state.value.notify)
        vm.setNotify(false)
        runCurrent()
        assertEquals(listOf("notify=false"), port.calls)
        assertFalse(vm.state.value.notify.on)
        assertNull(vm.state.value.notify.blocked, "off: no line about the phone")

        vm.setNotify(true)
        port.permission = NotifyPermission.CHANNEL_BLOCKED
        vm.refreshNotify()
        runCurrent()
        assertEquals(NotifyPermission.CHANNEL_BLOCKED, vm.state.value.notify.blocked)
        assertFalse(vm.state.value.notify.running)
    }
}
