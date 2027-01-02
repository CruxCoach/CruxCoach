package com.cruxcoach.android.data

import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.QuantumBoardModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RememberedBoardsTest {
    private fun board(
        address: String,
        serial: String = "",
        brand: BoardBrand = BoardBrand.TENSION,
        name: String = "Tension Board",
        own: String? = null,
    ) = RememberedBoardController(name, serial, 3, address, brand, customName = own)

    private fun discovered(address: String, serial: String = "", relay: Boolean = false) =
        DiscoveredBoard("Tension Board", serial, 3, address, -50, BoardBrand.TENSION, isCruxRelay = relay)

    private val mirror = BoardSetup(BoardBrand.TENSION, 10, 6)
    private val spray = BoardSetup(BoardBrand.TENSION, 11, 6)

    @Test
    fun `two boards with one Bluetooth name keep their own names`() {
        var boards = RememberedBoards.used(emptyList(), board("AA:01"), mirror)
        boards = RememberedBoards.used(boards, board("AA:02"), mirror)
        boards = RememberedBoards.withName(boards, board("AA:01"), "Mirror")
        boards = RememberedBoards.withName(boards, board("AA:02"), "Spray")

        assertEquals("Mirror", boards.shownNameOf(discovered("aa:01")))
        assertEquals("Spray", boards.shownNameOf(discovered("AA:02")))
        // A third one that nobody named is not mistaken for either.
        assertEquals("Tension Board", boards.shownNameOf(discovered("AA:03")))
    }

    @Test
    fun `a serial identifies the board even when its address changed`() {
        val boards = RememberedBoards.withName(
            RememberedBoards.used(emptyList(), board("AA:01", serial = "12a"), mirror), board("AA:01", serial = "12a"), "Cave",
        )
        assertEquals("Cave", boards.shownNameOf(discovered("AA:09", serial = "12A")))
        // Another serial at the old address is another board.
        assertEquals("Tension Board", boards.shownNameOf(discovered("AA:01", serial = "77")))

        val moved = RememberedBoards.used(boards, board("AA:09", serial = "12A"), spray)
        assertEquals(1, moved.size)
        assertEquals("AA:09", moved.single().address)
        assertEquals("Cave", moved.single().customName)
    }

    @Test
    fun `boards of two families never share a record`() {
        val tension = board("AA:01", serial = "1", own = "Mine")
        val kilter = DiscoveredBoard("Kilter Board", "1", 3, "AA:01", -50, BoardBrand.KILTER)
        assertNull(listOf(tension).recordOf(kilter))
    }

    @Test
    fun `another phone's relay is never taken for the remembered board`() {
        val boards = listOf(board("AA:01", own = "Mine"))
        assertNull(boards.recordOf(discovered("AA:01", relay = true)))
        assertEquals("Tension Board", boards.shownNameOf(discovered("AA:01", relay = true)))
    }

    @Test
    fun `clearing the name brings the Bluetooth name back`() {
        val named = listOf(board("AA:01", own = "Mirror"))
        for (blank in listOf("", "   ", "\n", "\u200D", "\u2067\u2069")) {
            val cleared = RememberedBoards.withName(named, board("AA:01"), blank).single()
            assertNull(cleared.customName)
            assertEquals("Tension Board", cleared.shownName)
        }
    }

    @Test
    fun `the board used last comes first and keeps name, layout and capacity`() {
        val first = board("AA:01", own = "Mirror").copy(layoutId = 10, productSizeId = 6, advertisesWhileConnected = true)
        val boards = RememberedBoards.used(listOf(board("AA:02"), first), board("AA:01"), spray)
        assertEquals(listOf("AA:01", "AA:02"), boards.map { it.address })
        // What the app was set to does not replace what was used on this board.
        assertEquals(first, boards.first())
    }

    @Test
    fun `a layout corrected while connected is taken at the next connect of that board`() {
        val stored = listOf(board("AA:01").copy(layoutId = 10, productSizeId = 6))
        val corrected = RememberedBoards.withSetupChanged(stored, board("AA:01"))
        assertTrue(corrected.single().setupChanged)
        assertEquals(corrected, RememberedBoards.decode(RememberedBoards.encode(corrected)))

        val again = RememberedBoards.used(corrected, board("AA:01"), spray).single()
        assertEquals(spray, again.setup)
        assertFalse(again.setupChanged)
        // Under another family nothing fits; the old layout stays.
        assertEquals(mirror, RememberedBoards.used(corrected, board("AA:01"), BoardSetup(BoardBrand.KILTER, 1, 10)).single().setup)
    }

    @Test
    fun `a layout changed to walk to another board leaves the first one alone`() {
        val stored = listOf(board("AA:01").copy(layoutId = 10, productSizeId = 6))
        val changed = RememberedBoards.withSetupChanged(stored, board("AA:01"))
        val walked = RememberedBoards.used(changed, board("AA:02"), spray)
        // Nothing says the second one is a Spray, only that the app is set to it.
        assertEquals(listOf(null, mirror), walked.map { it.setup })
        // Back at the first board its own layout still counts.
        assertEquals(mirror, RememberedBoards.used(walked, board("AA:01"), spray).first().setup)
    }

    @Test
    fun `one address is kept once, also with a new serial`() {
        val old = listOf(board("AA:01", serial = "1", own = "Mine"))
        val replaced = RememberedBoards.used(old, board("aa:01", serial = "2"), null)
        assertEquals(listOf("2"), replaced.map { it.serial })
        assertNull(replaced.single().customName)
        assertEquals(1, RememberedBoards.withName(old, board("AA:01", serial = "2"), "Other").size)
        val doubled = RememberedBoards.encode(listOf(board("AA:01", serial = "1"), board("aa:01", serial = "2")))
        assertEquals(1, RememberedBoards.decode(doubled).size)
    }

    @Test
    fun `a capacity seen on one address does not move to another`() {
        val seen = board("AA:01", serial = "12").copy(advertisesWhileConnected = true)
        assertNull(RememberedBoards.used(listOf(seen), board("AA:09", serial = "12"), null).single().advertisesWhileConnected)
    }

    @Test
    fun `a new board has no layout, whatever the app is set to`() {
        assertNull(RememberedBoards.used(emptyList(), board("AA:01"), mirror).single().setup)
        assertNull(RememberedBoards.used(emptyList(), board("AA:01"), null).single().setup)
    }

    @Test
    fun `a Quantum board keeps the model it reported and takes no other`() {
        val quantum = board("QQ:01", brand = BoardBrand.QUANTUM, name = "QB_020000000001")
        val xl = QuantumBoardModel.XL.setup
        val model = quantum.withModel(QuantumBoardModel.XL)
        assertEquals(xl, model.setup)
        val boards = RememberedBoards.used(emptyList(), model, QuantumBoardModel.L.setup)
        assertEquals(xl, boards.single().setup)
        // Connected again without the answer at hand, and with another model set in the app meanwhile.
        val changed = RememberedBoards.withSetupChanged(boards, quantum)
        assertEquals(xl, RememberedBoards.used(changed, quantum, QuantumBoardModel.L.setup).single().setup)
        assertEquals(boards, RememberedBoards.withSetup(boards, quantum, QuantumBoardModel.L.setup))
        assertEquals(boards, RememberedBoards.decode(RememberedBoards.encode(boards)))
        // Only Quantum controllers say so.
        assertEquals(board("AA:01"), board("AA:01").withModel(QuantumBoardModel.XL))
    }

    @Test
    fun `a layout that an earlier build stored unasked is dropped, a chosen one stays`() {
        val stored = """[{"brand":"tension","address":"AA:01","name":"Tension Board","own":"Cave","layout":10,"size":6},""" +
            """{"brand":"tension","address":"AA:02","name":"Tension Board","layout":11,"size":6,"chosen":true}]"""
        val boards = RememberedBoards.decode(stored)
        assertEquals(listOf(null, spray), boards.map { it.setup })
        assertEquals("Cave", boards.first().customName)
    }

    @Test
    fun `name and layout are saved together, also for a connected board that was forgotten`() {
        val saved = RememberedBoards.withDetails(listOf(board("AA:01"), board("AA:02")), board("AA:02"), "Cave", spray)
        assertEquals(listOf(null, "Cave"), saved.map { it.customName })
        assertEquals(listOf(null, spray), saved.map { it.setup })
        assertTrue(saved.last().setupConfirmed)
        // Only the name was touched.
        assertEquals(spray, RememberedBoards.withDetails(saved, board("AA:02"), "", null).last().setup)

        val again = RememberedBoards.withDetails(emptyList(), board("AA:03"), "", spray).single()
        assertEquals(spray, again.setup)
        assertNull(again.customName)
    }

    @Test
    fun `a MoonBoard stores no size`() {
        val moon = board("AA:07", brand = BoardBrand.MOONBOARD, name = "MoonBoard")
        val stored = RememberedBoards.withSetup(listOf(moon), moon, BoardSetup(BoardBrand.MOONBOARD, 5, 17)).single()
        assertEquals(BoardSetup(BoardBrand.MOONBOARD, 5, null), stored.setup)
        assertTrue(stored.setup!!.sameAs(BoardSetup(BoardBrand.MOONBOARD, 5, 99)))
        assertFalse(stored.setup!!.sameAs(BoardSetup(BoardBrand.MOONBOARD, 4, null)))
    }

    @Test
    fun `a changed layout is stored for that board only, never for a forgotten one`() {
        val boards = listOf(
            board("AA:01").copy(layoutId = 10, productSizeId = 6),
            board("AA:02").copy(layoutId = 10, productSizeId = 6),
        )
        val changed = RememberedBoards.withSetup(boards, board("AA:02"), spray)
        assertEquals(listOf(mirror, spray), changed.map { it.setup })
        assertEquals(boards, RememberedBoards.withSetup(boards, board("AA:03"), spray))
    }

    @Test
    fun `only a layout the climber chose for a board counts as chosen`() {
        val first = RememberedBoards.used(emptyList(), board("AA:01"), mirror)
        assertNull(first.single().setup)
        assertNull(RememberedBoards.used(first, board("AA:01"), spray).single().setup)

        val chosen = RememberedBoards.withSetup(first, board("AA:01"), spray)
        assertTrue(chosen.single().setupConfirmed)
        assertTrue(RememberedBoards.used(chosen, board("AA:01"), mirror).single().setupConfirmed)
        assertEquals(chosen, RememberedBoards.decode(RememberedBoards.encode(chosen)))
        // Changed in the settings, then this board connected again: perhaps on its own, the change was for another wall.
        val again = RememberedBoards.used(RememberedBoards.withSetupChanged(chosen, board("AA:01")), board("AA:01"), mirror)
        assertEquals(mirror, again.single().setup)
        assertFalse(again.single().setupConfirmed)
        // Another family's layout says nothing about this board.
        assertEquals(first, RememberedBoards.withSetup(first, board("AA:01"), BoardSetup(BoardBrand.KILTER, 1, 10)))
    }

    @Test
    fun `forgetting removes one board`() {
        val boards = listOf(board("AA:01"), board("AA:02"))
        assertEquals(listOf("AA:02"), RememberedBoards.without(boards, board("aa:01")).map { it.address })
    }

    @Test
    fun `naming a forgotten but connected board remembers it again`() {
        assertEquals("Mirror", RememberedBoards.withName(emptyList(), board("AA:01"), " Mirror ").single().customName)
        assertTrue(RememberedBoards.withName(emptyList(), board("AA:01"), " ").isEmpty())
    }

    @Test
    fun `the limit drops the unnamed board that was not used for longest`() {
        var boards = emptyList<RememberedBoardController>()
        repeat(MAX_REMEMBERED_BOARDS_PER_BRAND) { boards = RememberedBoards.used(boards, board("AA:%02d".format(it)), null) }
        boards = RememberedBoards.withName(boards, board("AA:00"), "Home")
        boards = RememberedBoards.used(boards, board("KK:01", brand = BoardBrand.KILTER, name = "Kilter Board"), null)
        boards = RememberedBoards.used(boards, board("AA:99"), null)

        val tension = boards.filter { it.boardBrand == BoardBrand.TENSION }
        assertEquals(MAX_REMEMBERED_BOARDS_PER_BRAND, tension.size)
        assertEquals("AA:99", tension.first().address)
        assertTrue(tension.any { it.address == "AA:00" })
        assertFalse(tension.any { it.address == "AA:01" })
        // The limit counts per family.
        assertTrue(boards.any { it.address == "KK:01" })
    }

    @Test
    fun `with only named boards the oldest one leaves, never the one just connected`() {
        var boards = emptyList<RememberedBoardController>()
        repeat(MAX_REMEMBERED_BOARDS_PER_BRAND) {
            val next = board("AA:%02d".format(it))
            boards = RememberedBoards.withName(RememberedBoards.used(boards, next, null), next, "Wall $it")
        }
        boards = RememberedBoards.used(boards, board("AA:99"), null)
        assertEquals("AA:99", boards.first().address)
        assertFalse(boards.any { it.address == "AA:00" })
    }

    @Test
    fun `names are one trimmed line without direction overrides`() {
        assertEquals("Mirror left", cleanBoardName("  Mirror\n\t left \u202E"))
        assertEquals("קיר ימין", cleanBoardName("קיר ימין"))
        assertEquals("🧗🏽‍♀️ Wall", cleanBoardName("🧗🏽‍♀️ Wall"))
    }

    @Test
    fun `a long name is cut between characters`() {
        val cut = cleanBoardName("a".repeat(MAX_BOARD_NAME_LENGTH - 1) + "🧗 wall")!!
        assertEquals("a".repeat(MAX_BOARD_NAME_LENGTH - 1), cut)
        val accent = cleanBoardName("a".repeat(MAX_BOARD_NAME_LENGTH - 1) + "e\u0301x")!!
        assertFalse(accent.endsWith("e"), "the accent was cut off its letter")
        assertEquals(MAX_BOARD_NAME_LENGTH, cleanBoardName("b".repeat(200))!!.length)
    }

    @Test
    fun `the stored list reads back unchanged and survives damage`() {
        val boards = listOf(
            board("AA:01", serial = "12", own = "Mirror 🪞 \"links\"").copy(layoutId = 10, productSizeId = 6, advertisesWhileConnected = false),
            board("KK:01", brand = BoardBrand.KILTER, name = "Kilter Board"),
        )
        assertEquals(boards, RememberedBoards.decode(RememberedBoards.encode(boards)))
        assertTrue(RememberedBoards.decode("").isEmpty())
        assertTrue(RememberedBoards.decode("{broken").isEmpty())
        // A family a later version added, and a field it added.
        val newer = """[{"brand":"future","address":"X","name":"Y"},{"brand":"tension","address":"AA:01","name":"Tension Board","colour":3}]"""
        assertEquals(listOf("AA:01"), RememberedBoards.decode(newer).map { it.address })
    }

    @Test
    fun `the own name does not travel to the Bluetooth layer or into a log line`() {
        val named = board("AA:01", serial = "12", own = "Annas Keller")
        val connecting = named.toDiscoveredBoard()
        assertEquals("Tension Board", connecting.displayName)
        assertFalse("Annas" in connecting.toString())
        assertFalse("Annas" in named.toString())
        assertFalse("Annas" in listOf(named).toString())
    }
}
