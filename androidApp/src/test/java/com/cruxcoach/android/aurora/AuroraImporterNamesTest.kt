package com.cruxcoach.android.aurora

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.cruxcoach.data.repository.BoardRepositoryImpl
import com.cruxcoach.db.board.BoardDatabase
import com.cruxcoach.db.board.Climbs
import com.cruxcoach.db.secure.SecureDatabase
import com.cruxcoach.domain.board.FramesBinaryCodec
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** An export names its climbs, in whatever casing the user typed; the import finds them in the catalogue. */
class AuroraImporterNamesTest {

    private lateinit var boardDriver: SqlDriver
    private lateinit var secureDriver: SqlDriver
    private lateinit var importer: AuroraImporter

    private val framesAdapter = object : ColumnAdapter<String, ByteArray> {
        override fun decode(databaseValue: ByteArray): String = FramesBinaryCodec.decode(databaseValue)
        override fun encode(value: String): ByteArray = FramesBinaryCodec.encode(value)
    }

    @BeforeTest
    fun setUp() {
        boardDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { BoardDatabase.Schema.create(it) }
        secureDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { SecureDatabase.Schema.create(it) }
        val board = BoardDatabase(boardDriver, Climbs.Adapter(framesAdapter = framesAdapter))
        importer = AuroraImporter(
            SecureDatabase(secureDriver), board, BoardRepositoryImpl(board, boardDriver),
            mockk(relaxed = true), AuroraExportParser(),
        )
        climb("exact", "Swift", sends = 1)
        climb("other-case", "swift", sends = 900)
        climb("rare", "macrodre", sends = 2)
        climb("popular", "MACRODRE", sends = 50)
        climb("elsewhere", "Only On Tension", sends = 5, brand = "tension")
        climb("deleted", "Gone", sends = 5, deleted = 1)
    }

    @AfterTest
    fun tearDown() {
        boardDriver.close()
        secureDriver.close()
    }

    @Test
    fun `an exact name wins, any other casing takes the most climbed`() = runTest {
        val result = importer.import(export("Swift", "MacroDre", "macroDRE", "Only on Tension", "Gone"))

        assertEquals(listOf("Gone", "Only on Tension"), result.unresolvedClimbNames)
        assertEquals(
            mapOf("Swift" to "exact", "MacroDre" to "popular", "macroDRE" to "popular"),
            logged(),
        )
    }

    private fun climb(uuid: String, name: String, sends: Int, brand: String = "kilter", deleted: Int = 0) {
        boardDriver.execute(
            null,
            "INSERT INTO climbs(uuid, layout_id, name, frames, board_brand, is_deleted) VALUES ('$uuid', 1, '$name', x'00', '$brand', $deleted)",
            0,
        )
        boardDriver.execute(
            null,
            "INSERT INTO climb_stats(climb_uuid, angle, ascensionist_count, layout_id) VALUES ('$uuid', 40, $sends, 1)",
            0,
        )
    }

    private fun export(vararg names: String) = names.withIndex().joinToString(
        prefix = """{"user": {"username": "someone"}, "ascents": [""", postfix = "]}",
    ) { (n, name) ->
        """{"climb": "$name", "angle": 40, "count": 1, "stars": 3, "grade": "6A",
            "climbed_at": "2024-01-1$n 10:30:00", "created_at": "2024-01-1${n}T10:30:00Z"}"""
    }

    private fun logged(): Map<String, String> = secureDriver.executeQuery(
        null, "SELECT climb_name, climb_uuid FROM ascents",
        { cursor ->
            val out = HashMap<String, String>()
            while (cursor.next().value) out[cursor.getString(0)!!] = cursor.getString(1)!!
            app.cash.sqldelight.db.QueryResult.Value(out)
        },
        0,
    ).value
}
