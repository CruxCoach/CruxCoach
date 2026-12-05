package com.cruxcoach.android.data

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.data.repository.BoardRepositoryImpl
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.domain.board.FramesBinaryCodec
import com.cruxcoach.domain.board.QuantumBoardPacketEncoder
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A climb made in the app, lit on a Quantum board.
 *
 * Its id has no hyphens (`36920c7e5bf7…`); the board reports the route it plays
 * as `36920c7e-5bf7-…`. Compared as text the two never matched: the rack showed
 * "replacement planned, previous climb still on the board: 36920c7e" for the
 * climb that was just lit, and no start/finish hold types were sent. Catalogue
 * climbs play under the vendor's hyphenated route id and were not affected.
 */
class QuantumOwnClimbRouteTest {

    private lateinit var dbFile: java.io.File
    private lateinit var driver: SqlDriver
    private lateinit var db: BoardDatabase
    private lateinit var repo: BoardRepositoryImpl

    private val framesAdapter = object : ColumnAdapter<String, ByteArray> {
        override fun decode(databaseValue: ByteArray): String = FramesBinaryCodec.decode(databaseValue)
        override fun encode(value: String): ByteArray = FramesBinaryCodec.encode(value)
    }

    private val ownId = "36920c7e5bf7469eb6e6b2869c45ce36"
    private val asTheBoardReportsIt = "36920c7e-5bf7-469e-b6e6-b2869c45ce36"

    @BeforeTest
    fun setUp() {
        val tmp = Files.createTempDirectory("cruxcoach-quantum-own-route-")
        dbFile = tmp.resolve("board.db").toFile()
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        BoardDatabase.Schema.create(driver)
        db = BoardDatabase(driver, climbsAdapter = Climbs.Adapter(framesAdapter = framesAdapter))
        repo = BoardRepositoryImpl(db)

        // The draft from the device test: made on a Quantum M (layout 9103).
        db.boardQueries.insertLocalDraft(
            uuid = ownId,
            layout_id = 9103L,
            setter_username = "setter",
            name = "QMarkTest2",
            frames = "p3003015r12p3005083r14p3006053r13p3006076r13",
            edge_left = 0L,
            edge_right = 144L,
            edge_bottom = 0L,
            edge_top = 156L,
            created_at = "2026-11-30T00:00:00Z",
            description = "",
            move_count = 3L,
            hsm = 0L,
            created_by_pubkey = "pk",
            frames_hash = "hash",
            board_brand = "quantum",
        )
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
    }

    @Test
    fun `the route id is spelled the way the board reports it`() {
        assertEquals(asTheBoardReportsIt, QuantumBoardPacketEncoder.canonicalUuid(ownId))
        assertEquals(asTheBoardReportsIt, QuantumBoardPacketEncoder.canonicalUuid(ownId.uppercase()))
        assertEquals(asTheBoardReportsIt, QuantumBoardPacketEncoder.canonicalUuid(asTheBoardReportsIt))
        // The same sixteen bytes go on the wire either way.
        assertEquals(
            QuantumBoardPacketEncoder.uuidBytes(ownId).toList(),
            QuantumBoardPacketEncoder.uuidBytes(QuantumBoardPacketEncoder.canonicalUuid(ownId)).toList(),
        )
        // Not an id: left alone rather than guessed at.
        assertEquals("draft-7", QuantumBoardPacketEncoder.canonicalUuid("draft-7"))
        assertEquals("", QuantumBoardPacketEncoder.canonicalUuid(""))
    }

    @Test
    fun `the board's route id finds the own climb again`() {
        val found = repo.getQuantumClimbByExternalRoute(
            routeUuid = asTheBoardReportsIt,
            model = "m",
            allowDirectUuidFallback = true,
        )
        assertEquals(ownId, found?.uuid)
    }

    @Test
    fun `only for this installation's own player and on the model the climb is for`() {
        // Another app's player: its route id is taken from the official bridge only.
        assertNull(repo.getQuantumClimbByExternalRoute(asTheBoardReportsIt, "m", allowDirectUuidFallback = false))
        // The same id reported by an XL: not this climb.
        assertNull(repo.getQuantumClimbByExternalRoute(asTheBoardReportsIt, "xl", allowDirectUuidFallback = true))
        assertNull(
            repo.getQuantumClimbByExternalRoute(
                "ffffffff-5bf7-469e-b6e6-b2869c45ce36", "m", allowDirectUuidFallback = true,
            ),
        )
    }
}
