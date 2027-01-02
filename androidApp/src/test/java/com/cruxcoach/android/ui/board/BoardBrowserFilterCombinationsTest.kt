package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardLayerManager
import com.cruxcoach.android.ble.BoardLayerState
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.WallChoice
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.android.data.BoardFilterSnapshot
import com.cruxcoach.android.data.BoardSessionManager
import com.cruxcoach.android.data.BoardSessionState
import com.cruxcoach.android.data.BoardSyncManager
import com.cruxcoach.android.data.BoardSyncState
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.data.IntensityZoneManager
import com.cruxcoach.android.data.SessionQueueManager
import com.cruxcoach.android.data.SessionQueueState
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.fakes.FakeBoardRepository
import com.cruxcoach.android.fakes.FakePersonalBoardRepository
import com.cruxcoach.android.fakes.TestClimb
import com.cruxcoach.android.nostr.NostrIdentity
import com.cruxcoach.android.ui.navigation.ClimbNavigationState
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.data.repository.ClimbSortField
import com.cruxcoach.data.repository.ClimbTypeFilter
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.SortDirection
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.MoonBoardLedMode
import com.cruxcoach.domain.board.WallClimbColor
import com.cruxcoach.util.GradeConverter
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Every way the browser builds its list applies the hold search and the text search together
 * with the filter that chose that way (#135).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BoardBrowserFilterCombinationsTest {

    private val fake = FakeBoardRepository()
    private var ownClimbs = emptyList<ClimbWithStats>()
    private var cruxCoachClimbs = emptyList<ClimbWithStats>()
    private var boardSeshClimbs = emptyList<ClimbWithStats>()
    private var aliases = emptyMap<String, String>()
    private val searches = AtomicInteger()
    private val holdReads = AtomicInteger()
    private val counts = AtomicInteger()
    private val climbChanges = MutableSharedFlow<Unit>()
    private var hasSize = true

    /** Runs after logged uuids were read and before they are mapped to their climbs. */
    @Volatile private var beforeMapping: () -> Unit = {}

    /** Runs while the climbs are being counted. */
    @Volatile private var duringCount: () -> Unit = {}

    /** The whole-set queries as in SQL: rows without frames, at any angle, with or without a grade. */
    private val repository = object : BoardRepository by fake {
        override fun hasAnyClimbs() = true
        override fun hasClimbsForBrand(boardBrand: String) = true
        override fun getProductSize(id: Int, boardBrand: String) =
            if (hasSize) BoardSize(id.toLong(), 1L, "Size", -1000L, 1000L, -1000L, 1000L, null) else null
        override fun getPlacementLedMap(productSizeId: Int, boardBrand: String) = (1000..1300).associateWith { it }
        override fun canonicalizeClimbUuids(uuids: Collection<String>): Set<String> {
            beforeMapping()
            return uuids.mapTo(linkedSetOf()) { aliases[it] ?: it }
        }
        override fun searchClimbsSorted(
            angle: Int, layoutId: Int, boardBrand: String, minDifficulty: Double, maxDifficulty: Double,
            minAscensionists: Int, sortField: ClimbSortField, sortDirection: SortDirection, limit: Int, offset: Int,
            climbType: ClimbTypeFilter, selProductSizeId: Int, hsmExcludedMask: Long, showUngraded: Boolean,
        ): List<ClimbWithStats> {
            searches.incrementAndGet()
            return fake.searchClimbsSorted(
                angle, layoutId, boardBrand, minDifficulty, maxDifficulty, minAscensionists, sortField,
                sortDirection, limit, offset, climbType, selProductSizeId, hsmExcludedMask, showUngraded,
            )
        }
        override fun forEachFramesForHeatmap(
            angle: Int, layoutId: Int, boardBrand: String, minDifficulty: Double, maxDifficulty: Double,
            minAscensionists: Int, climbType: ClimbTypeFilter, selProductSizeId: Int, hsmExcludedMask: Long,
            onClimb: (uuid: String, frames: String) -> Unit,
        ) {
            holdReads.incrementAndGet()
            super.forEachFramesForHeatmap(
                angle, layoutId, boardBrand, minDifficulty, maxDifficulty, minAscensionists, climbType, selProductSizeId,
                hsmExcludedMask, onClimb,
            )
        }
        override fun countFilteredClimbs(
            angle: Int, layoutId: Int, boardBrand: String, minDifficulty: Double, maxDifficulty: Double,
            minAscensionists: Int, climbType: ClimbTypeFilter, selProductSizeId: Int, hsmExcludedMask: Long,
            showUngraded: Boolean,
        ): Long {
            counts.incrementAndGet()
            duringCount()
            return fake.countFilteredClimbs(
                angle, layoutId, boardBrand, minDifficulty, maxDifficulty, minAscensionists, climbType, selProductSizeId,
                hsmExcludedMask, showUngraded,
            )
        }
        override fun climbChanges() = climbChanges
        override fun getOwnClimbsForBrowse(pubkey: String, layoutId: Int, preferredAngle: Int, boardBrand: String) =
            ownClimbs.map { it.copy(frames = "") }
        override fun getCruxCoachClimbs(
            layoutId: Int, boardBrand: String, angle: Int, minDifficulty: Double, maxDifficulty: Double,
            minAscensionists: Int, climbType: ClimbTypeFilter, selProductSizeId: Int,
            hsmExcludedMask: Long, showUngraded: Boolean,
        ) = cruxCoachClimbs.map { it.copy(frames = "") }
        override fun getBoardSeshClimbs(
            layoutId: Int, boardBrand: String, angle: Int, minDifficulty: Double, maxDifficulty: Double,
            minAscensionists: Int, climbType: ClimbTypeFilter, selProductSizeId: Int,
            hsmExcludedMask: Long, showUngraded: Boolean,
        ) = boardSeshClimbs.map { it.copy(frames = "") }
    }
    private val personal = FakePersonalBoardRepository()

    private val main = UnconfinedTestDispatcher()
    private val built = mutableListOf<BoardBrowserViewModel>()

    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() {
        endViewModels(built)
        Dispatchers.resetMain()
    }

    @Test
    fun `my climbs apply the hold search and the text search`() {
        ownClimbs = fourClimbs(origin = "cruxcoach")
        assertSearchesApply { updateMyClimbsFilter(true) }
    }

    @Test
    fun `CruxCoach climbs apply the hold search and the text search`() {
        cruxCoachClimbs = fourClimbs(origin = "cruxcoach")
        assertSearchesApply { updateOriginFilter(OriginFilter.CRUXCOACH) }
    }

    @Test
    fun `BoardSesh climbs apply the hold search and the text search`() {
        boardSeshClimbs = fourClimbs(origin = "boardsesh")
        assertSearchesApply { updateOriginFilter(OriginFilter.BOARDSESH) }
    }

    @Test
    fun `sent climbs apply the hold search and the text search`() {
        fourClimbs().forEach { personal.markSent(it.uuid) }
        assertSearchesApply { updateStatusFilter(setOf(ClimbStatusFilter.SENT)) }
    }

    @Test
    fun `the hold search alone keeps the text search`() {
        fourClimbs()
        assertSearchesApply { }
    }

    @Test
    fun `an own climb without a grade is found by its holds`() {
        ownClimbs = listOf(
            climb("draft", "Draft", USES_HOLD, difficulty = null, origin = "cruxcoach"),
            climb("other", "Other", OTHER_HOLDS, difficulty = null, origin = "cruxcoach"),
        )
        val viewModel = viewModel()
        viewModel.updateMyClimbsFilter(true)
        viewModel.applyHold(HOLD)
        viewModel.awaitClimbs("draft")
    }

    @Test
    fun `a hold picked but not applied yet does not filter`() {
        ownClimbs = fourClimbs(origin = "cruxcoach")
        val viewModel = viewModel()
        viewModel.updateMyClimbsFilter(true)
        viewModel.applyHold(HOLD)
        viewModel.awaitClimbs("name+hold", "hold")
        viewModel.toggleHoldSelection(9999)
        viewModel.commitFilterChange()
        settle()
        viewModel.awaitClimbs("name+hold", "hold")
    }

    @Test
    fun `a climb tried under an alias and sent under another is not among the attempted`() {
        fake.addClimbs(climb("canonical", "Sent", USES_HOLD), climb("tried", "Tried", USES_HOLD))
        aliases = mapOf("alias" to "canonical")
        personal.markAttempted("alias")
        personal.markSent("canonical")
        personal.markAttempted("tried")
        val viewModel = viewModel()
        viewModel.updateStatusFilter(setOf(ClimbStatusFilter.ATTEMPTED))
        viewModel.awaitClimbs("tried")
    }

    @Test
    fun `an entry deleted in the logbook takes its badge along`() {
        fourClimbs()
        personal.markAttempted("name")
        personal.markSent("hold")
        personal.markSent("neither", angle = 25)
        personal.markAttempted("name+hold", angle = 30)
        val viewModel = viewModel()
        viewModel.awaitClimbs("name+hold", "name", "hold", "neither")
        assertEquals(ClimbLogStatus.Attempted, viewModel.badge("name"))
        assertEquals(ClimbLogStatus.Sent, viewModel.badge("hold"))
        assertEquals(ClimbLogStatus.SentElsewhere(listOf(25), listOf(25)), viewModel.badge("neither"))
        assertEquals(ClimbLogStatus.TriedElsewhere(listOf(30), listOf(30)), viewModel.badge("name+hold"))
        settle()

        personal.attemptedLogs.removeAll { it.second == 30L }
        viewModel.refreshBoardData()
        await("the badge of the other angle to go") { viewModel.badge("name+hold") == null }
        assertEquals(ClimbLogStatus.Attempted, viewModel.badge("name"))
        settle()

        personal.attemptedLogs.clear()
        viewModel.refreshBoardData()
        await("the tried badge to go") { viewModel.badge("name") == null }
        assertEquals(ClimbLogStatus.Sent, viewModel.badge("hold"))
        settle()

        personal.sentLogs.clear()
        viewModel.refreshBoardData()
        await("the sent badges to go") { viewModel.badge("hold") == null && viewModel.badge("neither") == null }
        viewModel.awaitClimbs("name+hold", "name", "hold", "neither")
    }

    @Test
    fun `a climb logged while the logs are being read keeps its badge`() {
        fourClimbs()
        val viewModel = viewModel()
        viewModel.awaitClimbs("name+hold", "name", "hold", "neither")
        settle()
        // This read has the logs from before the send, and ends only after it.
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = AtomicBoolean(true)
        beforeMapping = {
            if (first.compareAndSet(true, false)) {
                reading.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        viewModel.refreshBoardData()
        assertTrue(reading.await(5, TimeUnit.SECONDS))
        personal.markSent("name")
        viewModel.refreshBoardData()
        await("the badge") { viewModel.badge("name") == ClimbLogStatus.Sent }
        release.countDown()
        settle()

        // The next list is put together from what was kept.
        viewModel.type("needle")
        viewModel.awaitClimbs("name+hold", "name")
        assertEquals(ClimbLogStatus.Sent, viewModel.badge("name"))
    }

    @Test
    fun `the status filter follows entries deleted in the logbook`() {
        fourClimbs()
        personal.markAttempted("name")
        personal.markAttempted("hold")
        val tried = viewModel()
        tried.updateStatusFilter(setOf(ClimbStatusFilter.ATTEMPTED))
        tried.awaitClimbs("name", "hold")
        val new = viewModel()
        new.updateStatusFilter(setOf(ClimbStatusFilter.NEW))
        new.awaitClimbs("name+hold", "neither")
        settle()

        personal.attemptedLogs.removeAll { it.first == "name" }
        tried.refreshBoardData()
        tried.awaitClimbs("hold")
        new.refreshBoardData()
        new.awaitClimbs("name+hold", "neither", "name")
    }

    @Test
    fun `returning to the list without a change in the logbook reads no climbs again`() {
        fourClimbs()
        personal.markAttempted("name")
        val viewModel = viewModel()
        viewModel.awaitClimbs("name+hold", "name", "hold", "neither")
        settle()
        val before = searches.get()
        viewModel.refreshBoardData()
        settle()
        assertEquals(before, searches.get())
        assertEquals(ClimbLogStatus.Attempted, viewModel.badge("name"))
    }

    @Test
    fun `hold after hold is searched with one read of the catalogue`() {
        fourClimbs()
        val viewModel = viewModel()
        viewModel.awaitClimbs("name+hold", "name", "hold", "neither")
        viewModel.toggleHoldSearchSheet()
        await("the read when the sheet opens") { holdReads.get() == 1 }
        viewModel.toggleHoldSelection(HOLD)
        await("the climbs with the hold") { viewModel.state.value.holdSearch.matchCount == 2 }
        viewModel.toggleHoldSelection(9999)
        await("no climb with both") { viewModel.state.value.holdSearch.run { !isSearching && matchCount == 0 } }
        viewModel.toggleHoldSelection(9999)
        await("the climbs with the hold again") { viewModel.state.value.holdSearch.matchCount == 2 }
        viewModel.setHeatmapMode(HeatmapMode.GLOBAL)
        await("the heat map") { viewModel.state.value.holdSearch.heatmapData.isNotEmpty() }
        assertEquals(1, holdReads.get())

        // A climb that came since is found.
        fake.addClimbs(climb("new", "New", USES_HOLD))
        runBlocking { climbChanges.emit(Unit) }
        viewModel.toggleHoldSelection(9999)
        viewModel.toggleHoldSelection(9999)
        await("the new climb too") { viewModel.state.value.holdSearch.matchCount == 3 }
        assertEquals(2, holdReads.get())
    }

    @Test
    fun `hidden and logged climbs are counted out without reading the whole list`() {
        fake.addClimbs(*(100 until 300).map { climb("c$it", "Climb $it", OTHER_HOLDS) }.toTypedArray())
        personal.markIgnored("c290")
        personal.markIgnored("c291")
        personal.markIgnored("not on this board")
        personal.markSent("c291")
        personal.markSent("c292")
        personal.markAttempted("c293")
        val viewModel = viewModel()
        await("the first page") { viewModel.state.value.climbs.size == 50 && !viewModel.state.value.isLoadingMore }
        assertEquals(198L, viewModel.count())
        viewModel.updateStatusFilter(setOf(ClimbStatusFilter.NEW))
        await("the first new climbs") { viewModel.state.value.run { climbs.size == 50 && !isLoadingMore && !isUpdating } }
        assertEquals(196L, viewModel.count())
        viewModel.updateStatusFilter(setOf(ClimbStatusFilter.NEW, ClimbStatusFilter.ATTEMPTED))
        await("the list with the tried climb") { viewModel.state.value.run { climbs.size == 50 && !isLoadingMore && !isUpdating } }
        assertEquals(197L, viewModel.count())
    }

    @Test
    fun `another order keeps the count and another filter counts anew`() {
        fake.addClimbs(*(100 until 300).map { climb("c$it", "Climb $it", OTHER_HOLDS) }.toTypedArray())
        personal.markSent("c290")
        val viewModel = viewModel()
        // Without the sent climb a random first page can be one short, and the list then holds a second one.
        fun awaitList() = await("the list") { viewModel.state.value.run { climbs.size >= 50 && !isLoadingMore && !isUpdating } }
        awaitList()
        assertEquals(200L, viewModel.count())
        val counted = counts.get()
        val orders = listOf<BoardBrowserViewModel.() -> Unit>(
            { updateSortField(ClimbSortField.NAME) }, { toggleSortDirection() },
            { updateSortField(ClimbSortField.RANDOM) }, { reshuffle() },
        )
        for (order in orders) {
            viewModel.order()
            assertEquals("the count stays while the list loads", 200L, viewModel.state.value.filteredCount)
            awaitList()
            assertEquals(200L, viewModel.count())
        }
        assertEquals("counts for another order", counted, counts.get())

        viewModel.updateStatusFilter(setOf(ClimbStatusFilter.NEW))
        awaitList()
        assertEquals(199L, viewModel.count())
        assertEquals(counted + 1, counts.get())
    }

    @Test
    fun `a count that has begun goes on in another order`() {
        fake.addClimbs(*(100 until 300).map { climb("c$it", "Climb $it", OTHER_HOLDS) }.toTypedArray())
        val viewModel = viewModel()
        await("the list") { viewModel.state.value.run { climbs.size == 50 && !isLoadingMore } }
        settle()
        val before = counts.get()
        val mayFinish = CountDownLatch(1)
        duringCount = { mayFinish.await(5, TimeUnit.SECONDS) }
        viewModel.requestFilteredCount()
        main.scheduler.advanceTimeBy(COUNT_PAUSE_MS)
        await("the count to begin") { counts.get() == before + 1 }
        viewModel.toggleSortDirection()
        await("the other order") { viewModel.state.value.run { !isLoadingMore && !isUpdating } }
        viewModel.requestFilteredCount()
        main.scheduler.advanceTimeBy(COUNT_PAUSE_MS)
        mayFinish.countDown()
        await("the count") { viewModel.state.value.filteredCount == 200L }
        assertEquals(before + 1, counts.get())
    }

    private fun BoardBrowserViewModel.count(): Long {
        settle()
        val before = searches.get()
        requestFilteredCount()
        main.scheduler.advanceTimeBy(COUNT_PAUSE_MS)
        await("the count") { state.value.filteredCount >= 0 }
        assertEquals("pages read to count", before, searches.get())
        return state.value.filteredCount
    }

    @Test
    fun `a board without a size keeps its list on the way back from a climb`() {
        hasSize = false
        fake.addClimbs(*(100 until 220).map { climb("c$it", "Climb $it", OTHER_HOLDS) }.toTypedArray())
        val viewModel = viewModel()
        await("the first page") { viewModel.state.value.run { climbs.size == 50 && !isLoadingMore } }
        viewModel.loadMore()
        await("the second page") { viewModel.state.value.run { climbs.size == 100 && !isLoadingMore } }
        settle()
        val before = searches.get()
        viewModel.refreshBoardData()
        settle()
        assertEquals(before, searches.get())
        assertEquals(100, viewModel.state.value.climbs.size)
    }

    @Test
    fun `random keeps to the benchmarks when only they are shown`() {
        fake.addClimbs(climb("plain", "Plain", USES_HOLD), climb("bench", "Bench", USES_HOLD, benchmark = 18.0))
        val viewModel = viewModel()
        viewModel.updateBenchmarkFilter(true)
        viewModel.awaitClimbs("bench")
        repeat(20) {
            viewModel.clearRandomClimb()
            viewModel.pickRandomClimb()
            await("a random climb") { viewModel.randomClimbEvent.value != null }
            assertEquals("bench", viewModel.randomClimbEvent.value?.uuid)
        }
    }

    @Test
    fun `with the plus on the list and random show only climbs that fit beside the lit one`() {
        fake.addClimbs(
            climb("lit", "A", "p1010r12p1011r14"),
            climb("fits", "B", "p1020r12p1021r14"),
            climb("shares a hold", "C", "p1030r12p1011r14"),
        )
        val viewModel = viewModel()
        viewModel.awaitClimbs("lit", "fits", "shares a hold")
        lit.value = listOf(litClimb("lit", 1010, 1011))
        settle()
        assertEquals("one lit climb changes nothing", null, viewModel.state.value.wallFit)
        assertEquals(3, viewModel.state.value.climbs.size)

        wallChoice.value = WallChoice(plus = true)
        viewModel.awaitClimbs("fits")
        assertEquals(BrowserWallFit(on = true, color = WallClimbColor.MAGENTA.argb), viewModel.state.value.wallFit)
        repeat(5) {
            viewModel.clearRandomClimb()
            viewModel.pickRandomClimb()
            await("a random climb") { viewModel.randomClimbEvent.value != null }
            assertEquals("fits", viewModel.randomClimbEvent.value?.uuid)
        }

        viewModel.toggleWallFit()
        viewModel.awaitClimbs("lit", "fits", "shares a hold")
        viewModel.toggleWallFit()
        viewModel.awaitClimbs("fits")

        wallChoice.value = WallChoice()
        viewModel.awaitClimbs("lit", "fits", "shares a hold")
        assertEquals("the chip goes with the plus", null, viewModel.state.value.wallFit)
    }

    @Test
    fun `with two lit the list keeps to climbs that can take the place of the last one`() {
        fake.addClimbs(
            climb("first", "A", "p1010r12p1011r14"),
            climb("second", "B", "p1020r12p1021r14"),
            climb("on the second", "C", "p1030r12p1021r14"),
            climb("on the first", "D", "p1040r12p1011r14"),
            climb("free", "E", "p1050r12p1051r14"),
        )
        val viewModel = viewModel()
        lit.value = listOf(litClimb("first", 1010, 1011))
        wallChoice.value = WallChoice(plus = true)
        viewModel.awaitClimbs("second", "on the second", "free")
        assertEquals(listOf("second", "on the second", "free"), navigation.climbsThatFit.value)

        lit.value = lit.value + litClimb("second", 1020, 1021).copy(color = WallClimbColor.MAGENTA)
        wallChoice.value = WallChoice(replaces = "second")
        viewModel.awaitClimbs("on the second", "free")
        assertEquals(BrowserWallFit(on = true, color = WallClimbColor.MAGENTA.argb), viewModel.state.value.wallFit)

        // All climbs are the climber's choice, and another lit climb does not take it back.
        viewModel.toggleWallFit()
        viewModel.awaitClimbs("first", "second", "on the second", "on the first", "free")
        await("no climbs for the swipe") { navigation.climbsThatFit.value.isEmpty() }
        wallChoice.value = wallChoice.value.copy(replaces = "first")
        settle()
        assertEquals(false, viewModel.state.value.wallFit?.on)
        assertEquals(5, viewModel.state.value.climbs.size)
        viewModel.toggleWallFit()
        viewModel.awaitClimbs("on the first", "free")
    }

    @Test
    fun `with the plus on the list reads past pages without a climb that fits`() {
        // Sorted by name, the first 120 share a hold with the lit climb: two pages and more.
        val shares = (100 until 220).map { climb("shares $it", "A $it", "p${1100 + it}r12p1011r14") }
        fake.addClimbs(*(shares + climb("fits", "Z", "p1020r12p1021r14")).toTypedArray())
        val viewModel = viewModel()
        await("the first page") { viewModel.state.value.climbs.size == 50 }
        lit.value = listOf(litClimb("lit", 1010, 1011))
        wallChoice.value = WallChoice(plus = true)
        viewModel.awaitClimbs("fits")
        assertFalse("nothing is left to load", viewModel.state.value.canLoadMore)
    }

    @Test
    fun `the plus ends the search that found the lit climb, no other`() {
        fake.addClimbs(climb("lit", "Alpha", "p1010r12p1011r14"), climb("fits", "Beta", "p1020r12p1021r14"))
        val viewModel = viewModel()
        viewModel.type("alph")
        viewModel.awaitClimbs("lit")
        lit.value = listOf(litClimb("lit", 1010, 1011).copy(name = "Alpha"))
        wallChoice.value = WallChoice(plus = true)
        viewModel.awaitClimbs("fits")
        assertEquals("", viewModel.state.value.filter.searchQuery)

        wallChoice.value = WallChoice()
        viewModel.type("beta")
        viewModel.awaitClimbs("fits")
        wallChoice.value = WallChoice(plus = true)
        settle()
        assertEquals("beta", viewModel.state.value.filter.searchQuery)
    }

    @Test
    fun `the plus sets the list to the angle of the wall`() {
        fake.addClimbs(climb("fits", "B", "p1020r12p1021r14"))
        val viewModel = viewModel()
        viewModel.awaitClimbs("fits")
        lit.value = listOf(litClimb("lit", 1010, 1011).copy(angle = 45))
        settle()
        assertEquals("one lit climb changes nothing", 40, viewModel.state.value.filter.angle)
        wallChoice.value = WallChoice(plus = true)
        await("the wall's angle") { viewModel.state.value.filter.angle == 45 }
        viewModel.setAngleExact(40)
        lit.value = lit.value + litClimb("second", 1050, 1051).copy(angle = 45)
        settle()
        assertEquals("a pick of the climber stays", 40, viewModel.state.value.filter.angle)
        lit.value = lit.value.map { it.copy(angle = 50) }
        await("the tilted wall's angle") { viewModel.state.value.filter.angle == 50 }
    }

    @Test
    fun `another board size ends the list beside the lit climbs, back it is there again`() {
        fake.addClimbs(climb("lit", "A", "p1010r12p1011r14"), climb("fits", "B", "p1020r12p1021r14"))
        val viewModel = viewModel()
        viewModel.awaitClimbs("lit", "fits")
        lit.value = listOf(litClimb("lit", 1010, 1011))
        wallChoice.value = WallChoice(plus = true)
        viewModel.awaitClimbs("fits")
        productSize.value = 1
        await("no list beside climbs of another size") { viewModel.state.value.wallFit == null }
        viewModel.awaitClimbs("lit", "fits")
        productSize.value = 0
        viewModel.awaitClimbs("fits")
    }

    private val productSize = MutableStateFlow(0)
    private val navigation = ClimbNavigationState()
    private val lit = MutableStateFlow<List<WallClimb>>(emptyList())
    private val wallChoice = MutableStateFlow(WallChoice())

    private fun needles() = fake.addClimbs(
        climb("easy", "Needle easy", OTHER_HOLDS, difficulty = 13.0),
        climb("middle", "Needle middle", OTHER_HOLDS, difficulty = 18.0),
        climb("rare", "Needle rare", OTHER_HOLDS, difficulty = 18.0).copy(ascensionistCount = 1),
        climb("other", "Something", OTHER_HOLDS, difficulty = 18.0),
        climb("hardest", "Needle hardest", OTHER_HOLDS, difficulty = 30.0),
    ).also { climb("open", "Needle open", OTHER_HOLDS, difficulty = null) }

    @Test
    fun `the text search keeps the chosen grades and sends`() {
        needles()
        val viewModel = viewModel()
        viewModel.setGradeRange(8, 14)
        viewModel.commitFilterChange()
        viewModel.awaitClimbs("middle", "rare", "other")
        viewModel.type("needle")
        viewModel.awaitClimbs("middle", "rare")
        assertEquals(2L, viewModel.count())

        viewModel.setMinAscensionists(5)
        viewModel.commitFilterChange()
        viewModel.awaitClimbs("middle")
        assertEquals(1L, viewModel.count())
        repeat(10) {
            viewModel.clearRandomClimb()
            viewModel.pickRandomClimb()
            await("a random climb") { viewModel.randomClimbEvent.value != null }
            assertEquals("middle", viewModel.randomClimbEvent.value?.uuid)
        }
        for (order in listOf(ClimbSortField.RANDOM, ClimbSortField.LAST_CLIMBED)) {
            viewModel.updateSortField(order)
            settle()
            viewModel.awaitClimbs("middle")
        }
    }

    @Test
    fun `without chosen grades the text search finds every grade and none`() {
        needles()
        val viewModel = viewModel()
        for (highest in listOf(BrowserFilterState.DEFAULT_MAX_GRADE_INDEX, GradeConverter.MAX_INDEX)) {
            viewModel.setGradeRange(0, highest)
            viewModel.commitFilterChange()
            viewModel.type("needle")
            viewModel.awaitClimbs("easy", "middle", "rare", "hardest", "open")
            assertFalse(viewModel.state.value.filter.narrowsSearch)
            viewModel.type("")
        }
    }

    @Test
    fun `a search the filters leave empty is repeated without them`() {
        needles()
        val viewModel = viewModel()
        viewModel.setGradeRange(8, 14)
        viewModel.setMinAscensionists(5)
        viewModel.commitFilterChange()
        viewModel.type("hardest")
        viewModel.awaitClimbs()
        assertTrue(viewModel.state.value.filter.narrowsSearch)

        viewModel.clearAllBrowseFilters(keepText = true)
        viewModel.awaitClimbs("hardest")
        assertEquals("hardest", viewModel.state.value.filter.searchQuery)
        assertFalse(viewModel.state.value.filter.narrowsSearch)

        viewModel.clearAllBrowseFilters()
        assertEquals("", viewModel.state.value.filter.searchQuery)
    }

    private fun litClimb(uuid: String, vararg holds: Int) = WallClimb(
        uuid = uuid, name = uuid, angle = 40, difficultyAverage = 18.0, brand = BoardBrand.KILTER, layoutId = 1,
        productSizeId = 0, holds = holds.map { BoardHold(it, 13) }, frames = "", color = WallClimbColor.CYAN,
        leds = holds.toSet(),
    )

    private fun assertSearchesApply(filter: BoardBrowserViewModel.() -> Unit) {
        val viewModel = viewModel()
        viewModel.filter()
        viewModel.awaitClimbs("name+hold", "name", "hold", "neither")

        viewModel.type("needle")
        viewModel.awaitClimbs("name+hold", "name")

        viewModel.applyHold(HOLD)
        viewModel.awaitClimbs("name+hold")

        viewModel.type("")
        viewModel.awaitClimbs("name+hold", "hold")
    }

    /** The search waits for a pause in typing, on the test clock of the main dispatcher. */
    private fun BoardBrowserViewModel.type(query: String) {
        updateSearchQuery(query)
        main.scheduler.advanceTimeBy(TYPING_PAUSE_MS)
    }

    private fun BoardBrowserViewModel.applyHold(placementId: Int) {
        toggleHoldSelection(placementId)
        applyHoldFilter()
        await("the hold filter") { state.value.holdSearch.holdFilterActive }
    }

    private fun BoardBrowserViewModel.awaitClimbs(vararg uuids: String) =
        await("${uuids.toList()}, shown: ${state.value.climbs.map { it.uuid }}") {
            !state.value.isLoading && !state.value.isLoadingMore &&
                state.value.climbs.map { it.uuid }.toSet() == uuids.toSet()
        }

    private fun BoardBrowserViewModel.badge(uuid: String): ClimbLogStatus? =
        state.value.logLookup.statusOf(state.value.climbs.first { it.uuid == uuid })

    private fun settle() = Thread.sleep(200)

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            assertTrue("Timed out waiting for $what", System.nanoTime() < deadline)
            Thread.sleep(10)
        }
    }

    private fun fourClimbs(origin: String = "kilter") = listOf(
        climb("name+hold", "The Needle", USES_HOLD, origin = origin),
        climb("name", "needle two", OTHER_HOLDS, origin = origin),
        climb("hold", "Something", USES_HOLD, origin = origin),
        climb("neither", "Else", OTHER_HOLDS, origin = origin),
    ).also { fake.addClimbs(*it.toTypedArray()) }

    private fun climb(
        uuid: String, name: String, frames: String, difficulty: Double? = 18.0,
        origin: String = "kilter", benchmark: Double = 0.0,
    ): ClimbWithStats {
        val climb = TestClimb.stats(
            uuid = uuid, name = name, frames = frames, difficulty = difficulty,
            origin = origin, benchmarkDifficulty = benchmark,
        )
        if (difficulty == null) fake.addClimb(climb)
        return climb
    }

    private fun viewModel(): BoardBrowserViewModel {
        val preferences = mockk<UserPreferences>(relaxed = true) {
            coEvery { getBoardFilterSnapshot() } returns BoardFilterSnapshot(
                angle = 40, layoutId = 1, minGrade = 0, maxGrade = 100, minAscensionists = 0,
                gradeScale = GradeScale.V_SCALE, sortField = "NAME", sortDirection = "ASC",
                statusFilter = "", climbType = "BOULDER", benchmarkOnly = false,
                originFilter = "ALL", myClimbsOnly = false,
            )
            every { boardBrand } returns flowOf("kilter")
            every { boardLayoutId } returns flowOf(1)
            every { boardProductSizeId } returns productSize
            every { moonBoardLedMode } returns flowOf(MoonBoardLedMode.BELOW)
            every { boardAngle } returns flowOf(40)
            every { gradeScale } returns flowOf(GradeScale.V_SCALE)
            every { easterAnimationsUnlocked } returns flowOf(false)
        }
        return BoardBrowserViewModel(
            boardRepository = repository,
            personalBoardRepo = personal,
            userPreferences = preferences,
            bleConnection = mockk<BoardBleConnection>(relaxed = true) {
                every { connectionState } returns MutableStateFlow(ConnectionState.DISCONNECTED)
                every { connectedBoardName } returns MutableStateFlow(null)
                every { wallClimbs } returns lit
                every { wallChoice } returns this@BoardBrowserFilterCombinationsTest.wallChoice
                every { chooseOnWall(any()) } answers { this@BoardBrowserFilterCombinationsTest.wallChoice.value = firstArg() }
            },
            boardLayerManager = mockk<BoardLayerManager>(relaxed = true) {
                every { state } returns MutableStateFlow(BoardLayerState())
            },
            sessionManager = mockk<BoardSessionManager>(relaxed = true) {
                every { state } returns MutableStateFlow(BoardSessionState())
            },
            zoneManager = IntensityZoneManager(personal),
            syncManager = mockk<BoardSyncManager>(relaxed = true) {
                every { state } returns MutableStateFlow(BoardSyncState())
            },
            gattBridge = mockk(relaxed = true),
            sessionQueueManager = mockk<SessionQueueManager>(relaxed = true) {
                every { state } returns MutableStateFlow(SessionQueueState())
            },
            bleShareManager = mockk(relaxed = true),
            nostrSigner = mockk<NostrIdentity>(relaxed = true) {
                every { getPublicKeyHex() } returns "a".repeat(64)
            },
            playbackCoordinator = mockk(relaxed = true),
            climbNavState = navigation,
            ledAnimationEngine = mockk(relaxed = true),
        ).also { built += it }
    }

    private companion object {
        const val COUNT_PAUSE_MS = 1_000L
        const val TYPING_PAUSE_MS = 500L
        const val HOLD = 1100
        const val USES_HOLD = "p1079r12p1100r13p1200r14"
        const val OTHER_HOLDS = "p1079r12p1150r13p1200r14"
    }
}
