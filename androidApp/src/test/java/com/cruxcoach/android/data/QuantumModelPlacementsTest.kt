package com.cruxcoach.android.data

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.data.repository.BoardPlacement
import com.cruxcoach.data.repository.BoardRepositoryImpl
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.domain.board.FramesBinaryCodec
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The holds a board view may offer for tapping.
 *
 * Quantum keeps the holds of all its models in one hold set. The editor on a
 * Quantum M took the nearest hold of any model: a draft stored `p4…` and `p5…`
 * placements (S Fitness, Belay Board) and could not be lit ("no LED data").
 * The holds of one model are those its product size has a diode for.
 */
class QuantumModelPlacementsTest {

    private lateinit var dbFile: java.io.File
    private lateinit var driver: SqlDriver
    private lateinit var repo: BoardRepositoryImpl

    private val framesAdapter = object : ColumnAdapter<String, ByteArray> {
        override fun decode(databaseValue: ByteArray): String = FramesBinaryCodec.decode(databaseValue)
        override fun encode(value: String): ByteArray = FramesBinaryCodec.encode(value)
    }

    @BeforeTest
    fun setUp() {
        val tmp = Files.createTempDirectory("cruxcoach-quantum-model-placements-")
        dbFile = tmp.resolve("board.db").toFile()
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        BoardDatabase.Schema.create(driver)
        repo = BoardRepositoryImpl(BoardDatabase(driver, climbsAdapter = Climbs.Adapter(framesAdapter = framesAdapter)))

        // Quantum: one hold set for every model; M is size 9203, S Fitness 9204.
        placement("quantum", 3001018, hole = 31018, set = 1)
        placement("quantum", 3006021, hole = 36021, set = 1)
        placement("quantum", 4001112, hole = 41112, set = 1)
        placement("quantum", 5003031, hole = 53031, set = 1)
        led("quantum", hole = 31018, size = 9203, position = 1018)
        led("quantum", hole = 36021, size = 9203, position = 6021)
        led("quantum", hole = 41112, size = 9204, position = 1112)
        boardImage("quantum", id = 1, size = 9203, layout = 9103, set = 1)
        boardImage("quantum", id = 2, size = 9204, layout = 9104, set = 1)
        boardImage("quantum", id = 3, size = 9205, layout = 9105, set = 1)

        // Kilter: sets separate what a layout shows; a hold without a diode stays.
        placement("kilter", 1073, hole = 73, set = 1)
        placement("kilter", 1074, hole = 74, set = 1)
        placement("kilter", 4117, hole = 117, set = 20)
        led("kilter", hole = 73, size = 10, position = 5)
        boardImage("kilter", id = 1, size = 10, layout = 1, set = 1)
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
    }

    @Test
    fun `a Quantum model offers only its own holds`() {
        assertEquals(setOf(3001018L, 3006021L), ids(repo.getPlacementsForLayout(9203, 9103, "quantum")))
        assertEquals(setOf(4001112L), ids(repo.getPlacementsForLayout(9204, 9104, "quantum")))
    }

    @Test
    fun `a Quantum model without diode data keeps the set as before`() {
        assertEquals(
            setOf(3001018L, 3006021L, 4001112L, 5003031L),
            ids(repo.getPlacementsForLayout(9205, 9105, "quantum")),
        )
    }

    @Test
    fun `other boards are filtered by hold set only`() {
        assertEquals(setOf(1073L, 1074L), ids(repo.getPlacementsForLayout(10, 1, "kilter")))
    }

    private fun ids(placements: List<BoardPlacement>) = placements.map { it.placementId }.toSet()

    private fun placement(brand: String, id: Int, hole: Int, set: Int) = sql(
        "INSERT INTO placements(board_brand, placement_id, hole_id, set_id, x, y) " +
            "VALUES ('$brand', $id, $hole, $set, 0, 0)",
    )

    private fun led(brand: String, hole: Int, size: Int, position: Int) = sql(
        "INSERT INTO leds(board_brand, hole_id, product_size_id, position) VALUES ('$brand', $hole, $size, $position)",
    )

    private fun boardImage(brand: String, id: Int, size: Int, layout: Int, set: Int) = sql(
        "INSERT INTO board_images(board_brand, id, product_size_id, layout_id, set_id, image_filename) " +
            "VALUES ('$brand', $id, $size, $layout, $set, 'board.png')",
    )

    private fun sql(statement: String) {
        driver.execute(null, statement, 0)
    }
}
