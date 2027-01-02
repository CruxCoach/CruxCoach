package com.cruxcoach.android.communityclient

import com.cruxcoach.android.communityclient.HomeFixtures.CODE_A
import com.cruxcoach.android.communityclient.HomeFixtures.CODE_B
import com.cruxcoach.android.communityclient.HomeFixtures.HOST
import com.cruxcoach.android.communityclient.HomeFixtures.POLICY
import com.cruxcoach.android.communityclient.HomeFixtures.invite
import com.cruxcoach.communityclient.ClaimRefusal
import com.cruxcoach.communityclient.ClaimResult
import com.cruxcoach.communityclient.CommunityException
import com.cruxcoach.communityclient.CommunityInvite
import com.cruxcoach.communityclient.JoinRedirect
import com.cruxcoach.communityclient.SessionState
import com.cruxcoach.communityclient.SignerNoAnswerException
import com.cruxcoach.communityclient.SignerProblem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The start screen and the join pass: fetch → rules → accept → claim → nickname, and every way it stops. */
@OptIn(ExperimentalCoroutinesApi::class)
class CommunityHomeViewModelTest {
    private val main = StandardTestDispatcher()
    private val port = FakeHomePort()

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun refused(reason: ClaimRefusal, status: Int = 403) = ClaimResult.Refused(reason, status, "made up")

    private fun TestScope.viewModel(): CommunityHomeViewModel = CommunityHomeViewModel(port).also { vm ->
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
    }

    @Test
    fun nothingIsSent_beforeTheTap() = runTest(main) {
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), port.calls)
        assertFalse(vm.state.value.enabled)
        assertNull(vm.state.value.rules)
    }

    @Test
    fun onePass_fetchRulesAcceptClaim_thenTheNickname() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims += ClaimResult.Joined(alreadyMember = false, host = HOST.host)
        val vm = viewModel()

        vm.join()
        advanceUntilIdle()
        assertEquals(listOf("enabled=true", "fetch", "rules"), port.calls)
        assertEquals(RulesStep(POLICY), vm.state.value.rules)
        assertFalse(CODE_A in vm.state.value.toString(), "the code stays out of the state")

        vm.accept(ageConfirmed = true)
        advanceUntilIdle()
        assertEquals(listOf("accept AA v1 age=true", "claim AA receipt-AA", "joined askName=true"), port.calls.drop(3))
        val joined = vm.state.value
        assertNull(joined.rules)
        assertTrue(joined.joined && joined.askName, "a new member picks a nickname")

        vm.saveName("Kai")
        advanceUntilIdle()
        assertEquals(listOf("Kai"), port.member.names)
        assertEquals("nameAsked", port.calls.last())
        assertFalse(vm.state.value.askName)
    }

    @Test
    fun aKeyThatWasAMember_skipsTheNickname() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims += ClaimResult.Joined(alreadyMember = true, host = HOST.host)
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals("joined askName=false", port.calls.last())
    }

    @Test
    fun anInviteThatRanOut_isFetchedAgainOnce_thenJoiningIsFull() = runTest(main) {
        port.invites.addAll(listOf(invite(CODE_A), invite(CODE_B)))
        port.claims.addAll(listOf(refused(ClaimRefusal.EXHAUSTED), refused(ClaimRefusal.EXPIRED)))
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        // The new code needs its own receipt: a receipt is bound to the code it was made for.
        assertEquals(
            listOf("accept AA v1 age=true", "claim AA receipt-AA", "fetch", "accept BB v1 age=true", "claim BB receipt-BB"),
            port.calls.drop(3),
        )
        assertEquals(JoinProblem.FULL, vm.state.value.rules?.problem)

        // "Retry" fetches the invite again and claims it with the rules already accepted.
        port.invites += invite(CODE_A)
        port.claims += ClaimResult.Joined(false, HOST.host)
        vm.retry()
        advanceUntilIdle()
        assertEquals(listOf("fetch", "accept AA v1 age=true", "claim AA receipt-AA", "joined askName=true"), port.calls.takeLast(4))
    }

    @Test
    fun anExpiredInvite_isRenewedOnce_andJoins() = runTest(main) {
        port.invites.addAll(listOf(invite(CODE_A), invite(CODE_B)))
        port.claims.addAll(listOf(refused(ClaimRefusal.EXPIRED), ClaimResult.Joined(false, HOST.host)))
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals("joined askName=true", port.calls.last())
        assertNull(vm.state.value.rules?.problem)
    }

    @Test
    fun tooManyTries_waitTheMinuteOut() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims += refused(ClaimRefusal.RATE_LIMITED, 429)
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        runCurrent()
        assertEquals(JoinProblem.RATE_LIMITED, vm.state.value.rules?.problem)
        assertEquals(60, vm.state.value.waitSeconds)
        val before = port.calls.size
        vm.accept(true)
        runCurrent()
        assertEquals(before, port.calls.size, "no try while waiting")
        advanceTimeBy(30_500)
        assertEquals(30, vm.state.value.waitSeconds)
        advanceTimeBy(30_000)
        assertEquals(0, vm.state.value.waitSeconds)

        port.claims += ClaimResult.Joined(false, HOST.host)
        vm.retry()
        advanceUntilIdle()
        assertEquals("joined askName=true", port.calls.last())
    }

    @Test
    fun tooManyFetches_showTheWaitOnTheStartScreen() = runTest(main) {
        port.invites += JoinRedirect.Refused(429)
        val vm = viewModel()
        vm.join()
        runCurrent()
        assertEquals(JoinProblem.RATE_LIMITED, vm.state.value.problem)
        assertTrue(vm.state.value.waitSeconds > 0)
        assertNull(vm.state.value.rules)
    }

    @Test
    fun offline_isOneLine_andRetryRunsThePassAgain() = runTest(main) {
        port.invites.addAll(listOf(java.io.IOException("unreachable"), invite(CODE_A)))
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        assertEquals(JoinProblem.OFFLINE, vm.state.value.problem)
        assertFalse(vm.state.value.busy)
        assertNull(vm.state.value.rules)

        vm.retry()
        advanceUntilIdle()
        assertNull(vm.state.value.problem)
        assertNotNull(vm.state.value.rules)
    }

    @Test
    fun offlineWhileClaiming_retriesTheSameClaim() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims.addAll(listOf(java.io.IOException("lost"), ClaimResult.Joined(false, HOST.host)))
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(JoinProblem.OFFLINE, vm.state.value.rules?.problem)
        vm.retry()
        advanceUntilIdle()
        assertEquals(listOf("accept AA v1 age=true", "claim AA receipt-AA", "joined askName=true"), port.calls.takeLast(3))
    }

    @Test
    fun pausedJoining_andOtherAnswers_stopWithTheirLine() = runTest(main) {
        port.invites.addAll(listOf(JoinRedirect.Paused, JoinRedirect.Refused(302)))
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        assertEquals(JoinProblem.PAUSED, vm.state.value.problem)
        vm.retry()
        advanceUntilIdle()
        assertEquals(JoinProblem.SERVER, vm.state.value.problem, "a redirect elsewhere is no invite")
    }

    @Test
    fun aSignerThatRefuses_isNamed() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims += IllegalStateException("Amber said no")
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(JoinProblem.SIGN_REFUSED, vm.state.value.rules?.problem)
    }

    private fun link(text: String) = assertNotNull(CommunityInvite.parse(text), text)

    @Test
    fun anInviteLinkFromOutside_skipsTheFetch_andSendsNothingBeforeTheTap() = runTest(main) {
        val vm = viewModel()
        port.outsideInvite.value = link("https://elsewhere.example/invite/$CODE_B")
        runCurrent()
        assertFalse(vm.state.value.hasInvite, "only the community's own host")
        assertNull(port.outsideInvite.value, "taken once, kept nowhere else")
        port.outsideInvite.value = link("https://community.example/invite/$CODE_A")
        runCurrent()
        assertTrue(vm.state.value.hasInvite)
        assertNull(port.outsideInvite.value)
        assertEquals(emptyList<String>(), port.calls)

        port.claims += ClaimResult.Joined(false, HOST.host)
        vm.join()
        advanceUntilIdle()
        assertEquals(listOf("enabled=true", "rules"), port.calls)
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(listOf("accept AA v1 age=true", "claim AA receipt-AA", "joined askName=true"), port.calls.drop(2))
    }

    @Test
    fun anOutsideLinkThatIsNotValid_offersThePublicInvite() = runTest(main) {
        // Waiting before the screen opened.
        port.outsideInvite.value = link("buzz://join?relay=wss%3A%2F%2Fcommunity.example&code=$CODE_B")
        val vm = viewModel()
        assertTrue(vm.state.value.hasInvite)
        port.claims += refused(ClaimRefusal.INVALID)
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(JoinProblem.INVALID, vm.state.value.rules?.problem)

        port.invites += invite(CODE_A)
        vm.retry()
        advanceUntilIdle()
        assertEquals(listOf("fetch", "rules"), port.calls.takeLast(2))
        assertEquals(RulesStep(POLICY), vm.state.value.rules)
        assertFalse(vm.state.value.hasInvite)
    }

    @Test
    fun rulesThatChangedOnTheWay_areShownToAcceptAgain() = runTest(main) {
        val newer = POLICY.copy(termsMarkdown = "Be kinder.", version = "v2")
        port.invites += invite(CODE_A)
        port.policies += listOf(POLICY, newer)
        port.acceptError = CommunityException("accepting the rules failed: HTTP 400")
        port.claims += ClaimResult.Joined(false, HOST.host)
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(RulesStep(newer, problem = JoinProblem.POLICY_CHANGED), vm.state.value.rules)

        vm.accept(true)
        advanceUntilIdle()
        assertEquals(listOf("accept AA v2 age=true", "claim AA receipt-AA", "joined askName=true"), port.calls.takeLast(3))
    }

    @Test
    fun aClaimThatAsksForTheRules_showsThemAgain() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims += refused(ClaimRefusal.POLICY_REQUIRED)
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(JoinProblem.POLICY_CHANGED, vm.state.value.rules?.problem)
    }

    @Test
    fun alreadyMemberComesFirst_afterAlreadyAMemberInTheBugReportHint() = runTest(main) {
        val vm = viewModel()
        assertFalse(vm.state.value.memberFirst)
        port.saidAlreadyMember.value = true
        runCurrent()
        assertTrue(vm.state.value.memberFirst)
    }

    @Test
    fun alreadyAMember_connectsAMemberKey_orTakesTheBuzzKey() = runTest(main) {
        val vm = viewModel()
        vm.importAccount("nsec1made-up", null)
        advanceUntilIdle()
        assertEquals(listOf("enabled=true", "import"), port.calls)
        assertEquals(1, vm.state.value.account.importedCount)

        port.importResult = AccountImportError.INVALID
        vm.importAccount("nonsense", null)
        advanceUntilIdle()
        assertEquals(AccountImportError.INVALID, vm.state.value.account.importError)

        vm.connectAsMember()
        advanceUntilIdle()
        assertEquals("connect", port.calls.last())
        assertTrue(vm.state.value.joined)
    }

    /** The start screen confirms the key brought in until the user joins or picks another key; a failed import changes nothing. */
    @Test
    fun anImportedKey_isConfirmed_untilTheUserJoinsOrPicksAnother() = runTest(main) {
        val vm = viewModel()
        assertNull(vm.state.value.account.importedKey)
        vm.importAccount("nsec1made-up", null)
        advanceUntilIdle()
        assertEquals(HomeFixtures.ME, vm.state.value.account.importedKey)

        port.importResult = AccountImportError.WRONG_PASSWORD
        vm.importAccount("ncryptsec1made-up", "wrong")
        advanceUntilIdle()
        assertEquals(HomeFixtures.ME, vm.state.value.account.importedKey, "the key brought in before is still the one")

        vm.join()
        advanceUntilIdle()
        assertNull(vm.state.value.account.importedKey)

        port.importResult = null
        vm.importAccount("nsec1made-up", null)
        advanceUntilIdle()
        assertEquals(HomeFixtures.ME, vm.state.value.account.importedKey)
        vm.useEarlierAccount()
        advanceUntilIdle()
        assertNull(vm.state.value.account.importedKey)
    }

    /**
     * The confirmation names only the key in use: the CruxCoach identity chosen on the account
     * screen, or the key removed from the device (leaving the community removes it too), and it goes.
     */
    @Test
    fun anImportedKey_isNoLongerConfirmed_onceItIsNotTheKeyInUse() = runTest(main) {
        val vm = viewModel()
        vm.importAccount("nsec1made-up", null)
        advanceUntilIdle()
        assertEquals(HomeFixtures.ME, vm.state.value.account.importedKey)
        // Another connect of the same key keeps it.
        port.setup.update { it.copy(joined = null) }
        advanceUntilIdle()
        assertEquals(HomeFixtures.ME, vm.state.value.account.importedKey)

        port.setup.update { it.copy(mode = CommunityAccountMode.APP_IDENTITY, pubkey = "a1".repeat(32)) }
        advanceUntilIdle()
        assertNull(vm.state.value.account.importedKey)

        port.setup.update { it.copy(mode = CommunityAccountMode.OWN, pubkey = null) }
        vm.importAccount("nsec1made-up", null)
        advanceUntilIdle()
        assertEquals(HomeFixtures.ME, vm.state.value.account.importedKey)
        port.removeFromDevice()
        advanceUntilIdle()
        assertNull(vm.state.value.account.importedKey)
    }

    @Test
    fun aKeyTheRelayDoesNotKnow_joinsAgain() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = true, joined = HOST, pubkey = HomeFixtures.ME, earlierKeys = 1)
        port.member.session.value = SessionState.NotMember("restricted: not a relay member")
        port.invites += invite(CODE_A)
        val vm = viewModel()
        // An own key never let in on this device: the refusal on opening drops its joined state.
        assertNull(port.setup.value.joined)
        assertTrue(vm.state.value.notMember)
        vm.join()
        advanceUntilIdle()
        assertEquals(listOf("forget", "fetch", "rules"), port.calls)
        assertNotNull(vm.state.value.rules)
    }

    @Test
    fun aJoinedKeyThatWasSwitchedOff_justConnects() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = false, joined = HOST, pubkey = HomeFixtures.ME)
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        assertEquals(listOf("enabled=true"), port.calls)
        assertTrue(vm.state.value.joined)
    }

    @Test
    fun closingTheRules_forgetsThePublicInvite() = runTest(main) {
        port.invites.addAll(listOf(invite(CODE_A), invite(CODE_B)))
        port.claims += ClaimResult.Joined(false, HOST.host)
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.closeRules()
        runCurrent()
        assertNull(vm.state.value.rules)
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals("claim BB receipt-BB", port.calls[port.calls.size - 2], "a new pass fetches a new invite")
    }

    @Test
    fun aClaimWhoseAnswerWasLost_stillAsksForTheNickname_whenTheRetryFindsAMember() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims.addAll(listOf(java.io.IOException("connection reset"), ClaimResult.Joined(alreadyMember = true, host = HOST.host)))
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(JoinProblem.OFFLINE, vm.state.value.rules?.problem)
        vm.retry()
        advanceUntilIdle()
        assertEquals("joined askName=true", port.calls.last(), "the first claim may have let the key in")
    }

    @Test
    fun aRefusedSignature_thenAMember_asksForTheNickname() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims.addAll(listOf(refused(ClaimRefusal.AUTH_FAILED, 401), ClaimResult.Joined(alreadyMember = true, host = HOST.host)))
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(JoinProblem.SERVER, vm.state.value.rules?.problem)
        vm.retry()
        advanceUntilIdle()
        assertEquals("joined askName=true", port.calls.last())
    }

    @Test
    fun closingTheRulesWhileWaiting_keepsTheWaitNextToJoin() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims += refused(ClaimRefusal.RATE_LIMITED, 429)
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        runCurrent()
        vm.closeRules()
        runCurrent()
        assertNull(vm.state.value.rules)
        assertEquals(JoinProblem.RATE_LIMITED, vm.state.value.problem)
        assertEquals(60, vm.state.value.waitSeconds)
        advanceTimeBy(61_000)
        assertEquals(0, vm.state.value.waitSeconds)
        assertEquals(JoinProblem.RATE_LIMITED, vm.state.value.problem, "the line stays with its retry")
    }

    @Test
    fun alreadyAMember_connectsWithThisDevicesKey_whenItMayBeTheMember() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = false, joined = null, canConnect = true)
        port.member.session.value = SessionState.Idle
        val vm = viewModel()
        assertTrue(vm.state.value.canConnect)
        vm.connectAsMember()
        runCurrent()
        assertEquals(listOf("enabled=true", "connect"), port.calls)
        // The relay does not know it: the probe leaves no joined state, so nothing signs in on its own later,
        // and the start screen shows again, with the Buzz key and earlier keys as fixes.
        port.member.session.value = SessionState.NotMember("restricted: not a relay member")
        runCurrent()
        assertEquals(listOf("enabled=true", "connect", "forget"), port.calls)
        assertNull(port.setup.value.joined)
        assertFalse(vm.state.value.joined)
        assertTrue(vm.state.value.notMember)
    }

    @Test
    fun aBuzzKeyOrEarlierKeyTheRelayRefuses_leavesNoJoinedState() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = true, joined = null, earlierKeys = 1)
        port.member.session.value = SessionState.Idle
        val vm = viewModel()
        vm.importAccount("nsec1made-up", null)
        advanceUntilIdle()
        assertEquals(HOST, port.setup.value.joined)
        port.member.session.value = SessionState.NotMember("restricted: not a relay member")
        runCurrent()
        assertNull(port.setup.value.joined)
        assertTrue(vm.state.value.notMember)

        // The earlier key: a new try, the line goes until the relay answers.
        port.member.session.value = SessionState.Idle
        vm.useEarlierAccount()
        runCurrent()
        assertFalse(vm.state.value.notMember)
        port.member.session.value = SessionState.NotMember("restricted: not a relay member")
        runCurrent()
        assertEquals(listOf("import", "forget", "earlier", "forget"), port.calls)
        assertNull(port.setup.value.joined)
        assertTrue(vm.state.value.notMember)
    }

    @Test
    fun aConfirmedMemberThatLosesMembership_keepsItsJoinedState() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = true, joined = HOST, pubkey = HomeFixtures.ME, ownIsMember = true, canConnect = true)
        val vm = viewModel()
        port.member.session.value = SessionState.NotMember("restricted: not a relay member")
        runCurrent()
        assertEquals(emptyList<String>(), port.calls)
        assertEquals(HOST, port.setup.value.joined)
        assertTrue(vm.state.value.joined)
        assertTrue(vm.state.value.notMember)
    }

    @Test
    fun aProbeThatWasLetIn_keepsItsJoinedState_whenRefusedLater() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = true, joined = null, canConnect = true)
        port.member.session.value = SessionState.Idle
        val vm = viewModel()
        vm.connectAsMember()
        runCurrent()
        port.member.session.value = SessionState.Ready
        runCurrent()
        port.member.session.value = SessionState.NotMember("restricted: not a relay member")
        runCurrent()
        assertEquals(listOf("connect"), port.calls)
        assertEquals(HOST, port.setup.value.joined)
        assertTrue(vm.state.value.notMember)
    }

    @Test
    fun theAppIdentity_joinedBefore_isNotDroppedOnOpening() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = true, joined = HOST, pubkey = HomeFixtures.ME, mode = CommunityAccountMode.APP_IDENTITY)
        port.member.session.value = SessionState.NotMember("restricted: not a relay member")
        val vm = viewModel()
        assertEquals(emptyList<String>(), port.calls)
        assertTrue(vm.state.value.joined)
        assertTrue(vm.state.value.notMember)
    }

    // ── The account in Amber ─────────────────────────────────────────────────

    private val identity = CommunityAccountMode.APP_IDENTITY

    /** Chosen before anything is sent, so the first key the community sees is Amber's; an invite link still counts. */
    @Test
    fun theAccountInAmber_isChosenHere_andJoinsInOnePass() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = false, joined = null, amber = true)
        port.outsideInvite.value = link("https://community.example/invite/$CODE_A")
        port.claims += ClaimResult.Joined(alreadyMember = false, host = HOST.host)
        val vm = viewModel()
        assertTrue(vm.state.value.choosesAccount)
        assertEquals(CommunityAccountMode.OWN, vm.state.value.mode, "the own account unless the user says otherwise")

        vm.useAccount(identity)
        runCurrent()
        assertEquals(listOf("mode=APP_IDENTITY"), port.calls, "a choice sends nothing")
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(
            listOf("mode=APP_IDENTITY", "enabled=true", "rules", "accept AA v1 age=true", "claim AA receipt-AA", "joined askName=true"),
            port.calls,
        )
    }

    @Test
    fun theChoice_goesBack_andNotWhileJoining() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = true, joined = null, amber = true)
        val vm = viewModel()
        vm.useAccount(identity)
        vm.useAccount(identity)
        vm.useAccount(CommunityAccountMode.OWN)
        runCurrent()
        assertEquals(listOf("mode=APP_IDENTITY", "mode=OWN"), port.calls)
        assertEquals(CommunityAccountMode.OWN, vm.state.value.mode)

        port.invites += invite(CODE_A)
        vm.join()
        vm.useAccount(identity)
        advanceUntilIdle()
        vm.useAccount(identity)
        vm.connectWithAmber()
        runCurrent()
        assertNotNull(vm.state.value.rules)
        assertEquals(CommunityAccountMode.OWN, vm.state.value.mode, "the rules on screen are for the account they were opened with")
    }

    /** The CruxCoach identity without Amber, chosen on the account page: the way back is here too. */
    @Test
    fun withoutAmber_thereIsAChoiceOnlyWithTheIdentityInUse() = runTest(main) {
        val vm = viewModel()
        assertFalse(vm.state.value.choosesAccount)
        port.setup.value = CommunitySetup(enabled = true, joined = null, mode = identity)
        runCurrent()
        assertTrue(vm.state.value.choosesAccount)
    }

    @Test
    fun alreadyAMemberWithAmber_connects_andARefusalNamesNoMember() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = false, joined = null, amber = true)
        port.member.session.value = SessionState.Authenticating
        val vm = viewModel()
        vm.connectWithAmber()
        runCurrent()
        assertEquals(listOf("mode=APP_IDENTITY", "enabled=true", "connect"), port.calls)
        assertTrue(vm.state.value.joined)
        port.member.session.value = SessionState.NotMember("restricted: not a relay member")
        runCurrent()
        assertTrue(vm.state.value.notMember)
        assertFalse(vm.state.value.joined)
        // Back to the own account: the line was about Amber's.
        vm.useAccount(CommunityAccountMode.OWN)
        runCurrent()
        assertFalse(vm.state.value.notMember)
    }

    @Test
    fun aSignInAmberDidNotSign_isBackOnTheStartScreen_andRetryConnectsAgain() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = true, joined = null, amber = true)
        port.member.session.value = SessionState.Authenticating
        val vm = viewModel()
        vm.connectWithAmber()
        runCurrent()
        port.member.session.value = SessionState.Offline("no answer", null, SignerProblem.NO_ANSWER)
        runCurrent()
        assertEquals(JoinProblem.SIGN_NO_ANSWER, vm.state.value.problem)
        assertFalse(vm.state.value.joined, "nothing signs in on its own later")

        port.member.session.value = SessionState.Authenticating
        vm.retry()
        runCurrent()
        assertNull(vm.state.value.problem)
        port.member.session.value = SessionState.Offline("refused", null, SignerProblem.REFUSED)
        runCurrent()
        assertEquals(JoinProblem.SIGN_REFUSED, vm.state.value.problem)
        assertEquals(listOf("mode=APP_IDENTITY", "connect", "forget", "connect", "forget"), port.calls)

        // "Join" is another way on: its line goes, and its "Retry" joins.
        port.invites += JoinRedirect.Paused
        port.invites += JoinRedirect.Paused
        vm.join()
        advanceUntilIdle()
        assertEquals(JoinProblem.PAUSED, vm.state.value.problem)
        vm.retry()
        advanceUntilIdle()
        assertEquals(listOf("fetch", "fetch"), port.calls.takeLast(2))
    }

    /** A connection that is only offline is no answer of the user: the probe goes on. */
    @Test
    fun anOfflineProbe_keepsWaiting() = runTest(main) {
        port.setup.value = CommunitySetup(enabled = true, joined = null, amber = true)
        port.member.session.value = SessionState.Offline("network down", 5)
        val vm = viewModel()
        vm.connectWithAmber()
        runCurrent()
        assertTrue(vm.state.value.joined)
        assertNull(vm.state.value.problem)
    }

    @Test
    fun aSignerThatNeverAnswers_isNamed() = runTest(main) {
        port.invites += invite(CODE_A)
        port.claims += SignerNoAnswerException()
        val vm = viewModel()
        vm.join()
        advanceUntilIdle()
        vm.accept(true)
        advanceUntilIdle()
        assertEquals(JoinProblem.SIGN_NO_ANSWER, vm.state.value.rules?.problem)
    }
}
