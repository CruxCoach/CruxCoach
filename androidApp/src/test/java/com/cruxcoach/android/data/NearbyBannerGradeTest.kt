package com.cruxcoach.android.data

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.android.ble.ClimbBleAdvertiser
import com.cruxcoach.android.ble.NearbyClimb
import com.cruxcoach.android.ble.NearbyClimbScanner
import com.cruxcoach.android.ble.NearbySession
import com.cruxcoach.android.ble.QueueItem
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.data.repository.BoardRepositoryImpl
import com.cruxcoach.data.repository.LocalClimbDraft
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardClimbParser
import com.cruxcoach.domain.board.BoardPacketEncoder
import com.cruxcoach.domain.board.FramesBinaryCodec
import com.cruxcoach.domain.relay.CompleteClimb
import com.cruxcoach.domain.relay.RelayFrameReassembler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * What the nearby banner says about a climb, from a real catalogue to the state the chip draws.
 * Only the radio, the settings and the session queue are stand-ins.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NearbyBannerGradeTest {
    /** Runs only inside [await], on the test's own thread. */
    private val main: TestDispatcher = StandardTestDispatcher()
    private val dir = Files.createTempDirectory("cruxcoach-banner-").toFile()
    private lateinit var driver: SqlDriver
    private lateinit var db: BoardDatabase
    private lateinit var repo: BoardRepository

    private val nearbyClimbs = MutableStateFlow<List<NearbyClimb>>(emptyList())
    private val nearbySessions = MutableStateFlow<List<NearbySession>>(emptyList())
    private val scanner = mockk<NearbyClimbScanner>(relaxed = true) {
        every { nearbyClimbs } returns this@NearbyBannerGradeTest.nearbyClimbs
        every { nearbySessions } returns this@NearbyBannerGradeTest.nearbySessions
        every { disconnectResponses } returns MutableSharedFlow()
    }
    private var advertising = false
    private val advertiser = mockk<ClimbBleAdvertiser>(relaxed = true) {
        every { hasActiveClimb() } answers { advertising }
        every { clearActiveClimb() } answers { advertising = false }
        every { advertiseClimb(any(), any(), any(), any(), any()) } answers { advertising = true; "started" }
    }
    private val queue = MutableStateFlow(SessionQueueState())
    private val queueManager = mockk<SessionQueueManager>(relaxed = true) {
        every { state } returns queue
        every { currentClimbInfo } returns MutableStateFlow(null)
        every { markExternalBoardWrite(any(), any(), any()) } answers {
            queue.value = queue.value.copy(
                externalBoardOverride = true,
                externalBoardClimb = firstArg<String?>()?.let { QueueItem(it, secondArg()) },
                externalBoardClimbShared = thirdArg(),
            )
        }
    }
    private val scale = MutableStateFlow(GradeScale.FRENCH)
    private val angleSetInApp = MutableStateFlow(40)
    private val brand = MutableStateFlow("kilter")
    private val layout = MutableStateFlow(1)
    private val preferences = mockk<UserPreferences>(relaxed = true) {
        every { gradeScale } returns scale
        every { boardBrand } returns brand
        every { boardLayoutId } returns layout
        every { boardProductSizeId } returns flowOf(10)
        every { boardAngle } returns angleSetInApp
        every { nearbyClimbSharing } returns flowOf(true)
        every { lastClimbUuid } returns flowOf(null)
        coEvery { setLastClimb(any(), any(), any(), any(), any()) } returns Unit
    }
    private val revision = MutableStateFlow(0)
    private val scope = CoroutineScope(Job() + main)

    private lateinit var boardState: BoardStateManager
    private lateinit var share: BleShareManager
    private lateinit var coordinator: BoardProjectionCoordinator

    @Before fun setUp() {
        Dispatchers.setMain(main)
        driver = JdbcSqliteDriver("jdbc:sqlite:${dir.resolve("board.db").absolutePath}")
        BoardDatabase.Schema.create(driver)
        db = BoardDatabase(driver, climbsAdapter = Climbs.Adapter(object : ColumnAdapter<String, ByteArray> {
            override fun decode(databaseValue: ByteArray) = FramesBinaryCodec.decode(databaseValue)
            override fun encode(value: String) = FramesBinaryCodec.encode(value)
        }))
        val real = BoardRepositoryImpl(db, driver)
        repo = object : BoardRepository by real {
            override fun getPlacementLedMap(productSizeId: Int, boardBrand: String) = LEDS
        }
        // 6c at 40°, 6a at 25°, nothing at 50°.
        climb(ALPHA, "Alpha", 40 to 20.0, 25 to 16.0)
    }

    @After fun tearDown() {
        scope.cancel()
        main.scheduler.runCurrent()
        Dispatchers.resetMain()
        driver.close()
        dir.deleteRecursively()
    }

    private fun start() {
        val resolver = ClimbNameResolver(repo)
        boardState = BoardStateManager(preferences, resolver)
        val presence = NearbyPresenceManager(
            scanner, resolver, boardState, queueManager, revision, repo.climbChanges(), scope, main,
        )
        share = BleShareManager(
            boardState, presence, scanner,
            mockk(relaxed = true) { every { sharingEnabled } returns MutableStateFlow(true) },
            advertiser, queueManager,
            mockk(relaxed = true) { every { state } returns MutableStateFlow(BoardSessionState()) },
            preferences,
            mockk(relaxed = true) { every { state } returns MutableStateFlow(com.cruxcoach.android.ble.BoardLayerState()) },
        )
        coordinator = BoardProjectionCoordinator(
            queueManager, boardState, RelayClimbIdentifier(repo, preferences), advertiser, preferences,
        )
    }

    private fun climb(uuid: String, name: String, vararg grades: Pair<Int, Double>, boardBrand: String = "kilter", layoutId: Long = 1) {
        db.boardQueries.insertClimbRow(
            uuid = uuid, layout_id = layoutId, setter_username = "s", name = name, frames = FRAMES, frames_count = 1,
            is_listed = 1, edge_left = null, edge_right = null, edge_bottom = null, edge_top = null, created_at = null,
            description = "", is_nomatch = 0, frames_pace = 0, hsm = 0, move_count = 1,
        )
        // The importer stores frames as text, not in the adapter's binary form.
        driver.execute(null, "UPDATE climbs SET board_brand = '$boardBrand', frames = '$FRAMES' WHERE uuid = '$uuid'", 0)
        grades.forEach { (angle, difficulty) -> grade(uuid, angle, difficulty) }
    }

    private fun grade(uuid: String, angle: Int, difficulty: Double) = db.boardQueries.upsertClimbStat(
        climb_uuid = uuid, angle = angle.toLong(), display_difficulty = difficulty, difficulty_average = difficulty,
        quality_average = null, ascensionist_count = 5, benchmark_difficulty = null, fa_username = null, fa_at = null,
        official_kilter_difficulty = null,
    )

    private fun sendOwn(uuid: String, angle: Int, connected: Boolean = false, board: ProjectedBoard? = null) = runBlocking {
        advertising = connected
        boardState.setLastClimb(uuid, angle, board = board)
    }

    private fun nearby(uuid: String, angle: Int, last: Boolean = false) =
        NearbyClimb(uuid, angle, -50, 0L, "AA:01", connectedOnly = false, isLastClimb = last)

    private fun banner(): String? = share.uiState.value.onBoardClimb?.let { "${it.source} ${it.name} ${it.grade} ${it.angle}" }

    /** Lookups run on background threads, so the banner is waited for; a pause ends in virtual time. */
    private fun awaitBanner(expected: String?) = await(expected) { banner() }

    private fun await(expected: String?, actual: () -> String?) {
        val end = System.nanoTime() + 5_000_000_000
        while (actual() != expected && System.nanoTime() < end) {
            main.scheduler.advanceTimeBy(1_000)
            main.scheduler.runCurrent()
            if (actual() != expected) Thread.sleep(5)
        }
        assertEquals(expected, actual())
    }

    // ── the own last climb ──────────────────────────────────────────────────

    @Test fun `the own climb shows its grade while connected and afterwards`() {
        start()
        sendOwn(ALPHA, 40, connected = true)
        awaitBanner("LOCAL_ACTIVE Alpha 6c 40")
        sendOwn(ALPHA, 25)
        awaitBanner("LOCAL_MANAGER Alpha 6a 25")
    }

    @Test fun `the climb of the last run shows its grade after a restart`() {
        every { preferences.lastClimbUuid } returns flowOf(ALPHA)
        every { preferences.lastClimbAngle } returns flowOf(40)
        every { preferences.lastClimbTimestamp } returns flowOf(System.currentTimeMillis() - 60_000)
        every { preferences.lastClimbProjectionSurvivesDisconnect } returns flowOf(true)
        every { preferences.lastClimbBoardBrand } returns flowOf(null)
        every { preferences.lastClimbBoardLayoutId } returns flowOf(null)
        start()
        awaitBanner("LOCAL_MANAGER Alpha 6c 40")
    }

    @Test fun `the climb kept when a playlist ends shows its grade`() {
        start()
        boardState.setLastClimbQuick(ALPHA, 40, board = null)
        awaitBanner("LOCAL_MANAGER Alpha 6c 40")
        boardState.setLastClimbQuick(ALPHA, 25, board = null)
        awaitBanner("LOCAL_MANAGER Alpha 6a 25")
    }

    @Test fun `another grade scale applies at once`() {
        start()
        sendOwn(ALPHA, 40)
        awaitBanner("LOCAL_MANAGER Alpha 6c 40")
        scale.value = GradeScale.V_SCALE
        awaitBanner("LOCAL_MANAGER Alpha V5 40")
    }

    @Test fun `a climb without a grade at this angle says so, and nothing is made up`() {
        start()
        sendOwn(ALPHA, 50)
        awaitBanner("LOCAL_MANAGER Alpha ? 50")
        sendOwn("not-in-the-catalogue", 40)
        awaitBanner("LOCAL_MANAGER null null 40")
        runBlocking { boardState.clearLastClimb() } // a PaintBox picture took the board
        awaitBanner(null)
    }

    @Test fun `an own draft shows the grade its setter gave it, also a changed one`() {
        fun save(grade: Int?) = repo.insertLocalDraft(
            LocalClimbDraft("draft", "Mine", "", FRAMES, "hash", "2026-12-01T10:00:00Z", null, 3), 1, 40, grade, null, "kilter",
        )
        save(null)
        start()
        sendOwn("draft", 40)
        awaitBanner("LOCAL_MANAGER Mine ? 40")
        save(20)
        awaitBanner("LOCAL_MANAGER Mine 6c 40")
        save(22)
        awaitBanner("LOCAL_MANAGER Mine 7a 40")
    }

    @Test fun `name and grade arrive once the catalogue is loaded`() {
        start()
        sendOwn("later", 40)
        awaitBanner("LOCAL_MANAGER null null 40")
        climb("later", "Later", 40 to 18.0)
        revision.value++
        awaitBanner("LOCAL_MANAGER Later 6b 40")
    }

    @Test fun `MoonBoard and Tension climbs show theirs`() {
        climb("moon-1", "Moon", 25 to 21.0, 40 to 24.0, boardBrand = "moonboard", layoutId = 2016)
        driver.execute(null, "INSERT INTO moonboard_climb_aliases(alias_uuid,canonical_uuid,match_kind) VALUES('moon-2','moon-1','legacy-exact-duplicate')", 0)
        climb("tension-1", "Tension", 35 to 17.0, 45 to 19.0, boardBrand = "tension", layoutId = 10)
        start()
        brand.value = "moonboard"
        layout.value = 2016
        sendOwn("moon-2", 25, board = ProjectedBoard(BoardBrand.MOONBOARD, 2016))
        awaitBanner("LOCAL_MANAGER Moon 6c+ 25")
        brand.value = "tension"
        layout.value = 10
        sendOwn("tension-1", 45, board = ProjectedBoard(BoardBrand.TENSION, 10))
        awaitBanner("LOCAL_MANAGER Tension 6b+ 45")
    }

    // ── a relayed app ───────────────────────────────────────────────────────

    private fun relayed(frames: String): CompleteClimb = RelayFrameReassembler().let { reassembler ->
        BoardPacketEncoder(apiLevel = 3).encodeClimbFromHolds(BoardClimbParser.parseFrames(frames), LEDS)
            .flatMap { reassembler.offer(it) }.single()
    }

    private fun relaySend(frames: String = FRAMES) = runBlocking { coordinator.onExternalBoardWrite(relayed(frames)) }

    private fun draft(uuid: String, name: String, frames: String, layoutId: Long = 1) = repo.insertLocalDraft(
        LocalClimbDraft(uuid, name, "", frames, "hash", "2026-12-01T10:00:00Z", null, 3), layoutId, 40, 20, null, "kilter",
    )

    @Test fun `a relayed own draft is named, also when it was saved after the first try`() {
        start()
        relaySend(SHORT_FRAMES)
        repeat(20) { main.scheduler.runCurrent(); Thread.sleep(5) }
        assertNull(banner())
        draft("draft", "Mine", SHORT_FRAMES)
        // Same length, same first and last hold, one other hold between them.
        draft("other", "Other", SHORT_FRAMES.replace("p1131", "p1146"))
        relaySend(SHORT_FRAMES)
        awaitBanner("LOCAL_ACTIVE Mine 6c 40")
    }

    @Test fun `the same lights on another layout are another climb`() {
        draft("first", "First", SHORT_FRAMES)
        draft("second", "Second", SHORT_FRAMES, layoutId = 8)
        start()
        relaySend(SHORT_FRAMES)
        awaitBanner("LOCAL_ACTIVE First 6c 40")
        layout.value = 8
        relaySend(SHORT_FRAMES)
        awaitBanner("LOCAL_ACTIVE Second 6c 40")
    }

    private fun wall(): String? = share.uiState.value.boardShowsInstead?.let { "${it.name} ${it.grade} ${it.angle}" }

    @Test fun `during a playlist the relayed climb is named beside the playlist's own`() {
        climb("next", "Next", 40 to 16.0)
        queue.value = SessionQueueState(role = SessionRole.HOST, isPlaylist = true, queue = listOf(QueueItem("next", 40)), currentIndex = 0)
        start()
        relaySend()
        await("Alpha 6c 40") { wall() }
        assertNull(banner())
        // A picture nobody can name: the wall shows neither the playlist's climb nor the last one.
        relaySend(SHORT_FRAMES)
        await(null) { wall() }
        assertNull(banner())
        // The playlist lights its climb again.
        queue.value = queue.value.copy(externalBoardOverride = false, externalBoardClimb = null)
        await("Next 6a") { share.uiState.value.ownSession?.let { "${it.currentClimbName} ${it.currentClimbGrade}" } }
        assertNull(wall())
    }

    @Test fun `with sharing off the relayed climb is named here and kept from phones nearby`() {
        every { preferences.nearbyClimbSharing } returns flowOf(false)
        climb("next", "Next", 40 to 16.0)
        queue.value = SessionQueueState(role = SessionRole.HOST, queue = listOf(QueueItem("next", 40)), currentIndex = 0)
        start()
        relaySend()
        await("Alpha 6c 40") { wall() }
        assertNull(queue.value.advertisedClimb)
    }

    @Test fun `the sharing phone shows the grade of a climb another app sent, at the angle set now`() {
        start()
        relaySend()
        awaitBanner("LOCAL_ACTIVE Alpha 6c 40")
        // The board is tilted and the same climb sent again.
        angleSetInApp.value = 25
        relaySend()
        awaitBanner("LOCAL_ACTIVE Alpha 6a 25")
        advertising = false
        sendOwn(ALPHA, 25)
        scale.value = GradeScale.V_SCALE
        awaitBanner("LOCAL_MANAGER Alpha V3 25")
    }

    @Test fun `a relayed climb shows its grade beside a session with an empty queue`() {
        queue.value = SessionQueueState(role = SessionRole.HOST)
        start()
        relaySend()
        awaitBanner("LOCAL_ACTIVE Alpha 6c 40")
    }

    @Test fun `a guest sees the grade of what they sent through the shared board`() {
        start()
        sendOwn(ALPHA, 40, connected = true)
        // The sharing phone advertises the same climb.
        nearbyClimbs.value = listOf(nearby(ALPHA, 40))
        awaitBanner("REMOTE_ACTIVE Alpha 6c 40")
        nearbyClimbs.value = emptyList()
        sendOwn(ALPHA, 25, connected = true)
        awaitBanner("LOCAL_ACTIVE Alpha 6a 25")
    }

    // ── other phones ────────────────────────────────────────────────────────

    @Test fun `a phone nearby shows the grade at the angle it was told`() {
        start()
        nearbyClimbs.value = listOf(nearby(ALPHA, 40))
        awaitBanner("REMOTE_ACTIVE Alpha 6c 40")
        nearbyClimbs.value = listOf(nearby(ALPHA, 25))
        awaitBanner("REMOTE_ACTIVE Alpha 6a 25")
        nearbyClimbs.value = listOf(nearby(ALPHA, 25, last = true))
        awaitBanner("REMOTE_LAST Alpha 6a 25")
        nearbyClimbs.value = emptyList()
        awaitBanner("LOCAL_MANAGER Alpha 6a 25")
    }

    @Test fun `a nearby climb the catalogue does not know is recorded once`() {
        start()
        nearbyClimbs.value = listOf(nearby("stranger", 40))
        awaitBanner("REMOTE_ACTIVE null null 40")
        repeat(20) { main.scheduler.runCurrent(); Thread.sleep(10) }
        coVerify(exactly = 1) { preferences.setLastClimb("stranger", any(), any(), any(), any()) }
        assertNull(boardState.lastClimb.value?.name)
    }

    @Test fun `a session nearby and the own session show the grade at their angle`() {
        start()
        nearbySessions.value = listOf(NearbySession(7, 1, "Host", -50, 0L, "BB:01", null, ALPHA, 25))
        awaitBanner("SESSION_REMOTE Alpha 6a 25")
        fun own() = share.uiState.value.ownSession?.let { "${it.currentClimbName} ${it.currentClimbGrade}" }
        queue.value = SessionQueueState(role = SessionRole.HOST, queue = listOf(QueueItem(ALPHA, 40), QueueItem(ALPHA, 25)), currentIndex = 0)
        await("Alpha 6c") { own() }
        queue.value = queue.value.copy(currentIndex = 1)
        await("Alpha 6a") { own() }
        scale.value = GradeScale.V_SCALE
        await("Alpha V3") { own() }
    }

    private companion object {
        const val ALPHA = "AC9FCF7F01FC44BD835CFC41CB2224DA"
        const val FRAMES = "p1080r15p1110r15p1131r12p1146r12p1164r13p1202r13p1246r13p1250r13p1282r13p1331r13p1351r13p1385r14"
        const val SHORT_FRAMES = "p1080r15p1131r12p1164r13p1385r14"
        val LEDS = mapOf(
            1080 to 15, 1110 to 143, 1131 to 244, 1146 to 191, 1164 to 203, 1202 to 308,
            1246 to 131, 1250 to 233, 1282 to 179, 1331 to 124, 1351 to 219, 1385 to 221,
        )
    }
}
