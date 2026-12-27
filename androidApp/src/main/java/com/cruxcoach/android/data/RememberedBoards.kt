package com.cruxcoach.android.data

import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.domain.board.BoardBrand
import java.text.BreakIterator
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Physical boards kept per family; the one not used for the longest time makes room. */
internal const val MAX_REMEMBERED_BOARDS_PER_BRAND = 10

/** Longest name a climber can give a board, in UTF-16 units. */
internal const val MAX_BOARD_NAME_LENGTH = 40

/**
 * Layout and size the climber uses on one physical board. Bluetooth does not
 * tell them apart (a Tension Board 2 Mirror and a Spray both advertise "Tension
 * Board"), so the app remembers what was chosen there.
 */
data class BoardSetup(val brand: BoardBrand, val layoutId: Int, val productSizeId: Int?) {
    /** A size that is not known (a MoonBoard has none) is no difference. */
    fun sameAs(other: BoardSetup): Boolean = brand == other.brand && layoutId == other.layoutId &&
        (productSizeId == null || other.productSizeId == null || productSizeId == other.productSizeId)
}

/** What the app shows for this board: the climber's own name, else the Bluetooth name. */
val RememberedBoardController.shownName: String get() = customName ?: displayName

/** Null until a layout was used on this board. */
val RememberedBoardController.setup: BoardSetup?
    get() = layoutId?.let { BoardSetup(boardBrand, it, productSizeId) }

/**
 * The same physical board: by serial where both have one, else by address, as in
 * [com.cruxcoach.android.ble.PhysicalBoardIdentity]. Never by name, model or
 * signal strength, which two boards in one gym can share.
 */
internal fun RememberedBoardController.isBoard(brand: BoardBrand, serial: String, address: String): Boolean =
    boardBrand == brand && if (this.serial.isNotBlank() && serial.isNotBlank()) {
        this.serial.equals(serial, ignoreCase = true)
    } else {
        this.address.equals(address, ignoreCase = true)
    }

internal fun RememberedBoardController.isSameBoard(other: RememberedBoardController): Boolean =
    isBoard(other.boardBrand, other.serial, other.address)

/** One address is one radio: a controller that reports a new serial replaces its old record. */
private fun RememberedBoardController.isReplacedBy(other: RememberedBoardController): Boolean =
    isSameBoard(other) || (boardBrand == other.boardBrand && address.equals(other.address, ignoreCase = true))

/** The stored record of [board]. Another phone's relay is not a board of its own. */
fun List<RememberedBoardController>.recordOf(board: DiscoveredBoard?): RememberedBoardController? =
    board?.takeUnless { it.isCruxRelay }
        ?.let { firstOrNull { known -> known.isBoard(it.boardBrand, it.serial, it.address) } }

/** The name to show for [board]. The Bluetooth name stays what protocol and logic read. */
fun List<RememberedBoardController>.shownNameOf(board: DiscoveredBoard): String =
    recordOf(board)?.shownName ?: board.displayName

fun DiscoveredBoard.toRemembered() = RememberedBoardController(
    displayName = displayName,
    serial = serial,
    apiLevel = apiLevel,
    address = address,
    boardBrand = boardBrand,
)

/** For a direct connect. The climber's own name deliberately does not travel along. */
fun RememberedBoardController.toDiscoveredBoard() = DiscoveredBoard(
    displayName = displayName,
    serial = serial,
    apiLevel = apiLevel,
    address = address,
    rssi = 0,
    boardBrand = boardBrand,
    // Carry the stored positive observation over: a controller proven to
    // take several clients must not fall back to "exclusive" just because
    // this connection came from a reconnect rather than a scan.
    advertisesWhileConnected = advertisesWhileConnected,
)

/**
 * A name as it is stored: one line, no surrounding blanks, no direction
 * overrides that could turn the text around it. Null = show the Bluetooth name.
 */
internal fun cleanBoardName(raw: String?): String? = raw.orEmpty()
    .map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }
    .filterNot { it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
    .joinToString("")
    .trim()
    .replace(Regex(" {2,}"), " ")
    .let(::limitBoardName)
    .trim()
    // Joiners and marks alone would be a name nobody can see.
    .takeUnless { name -> name.all { it == ' ' || it.category == CharCategory.FORMAT } }

/** Cuts at a whole character, so an emoji or an accent is never split. */
internal fun limitBoardName(text: String): String {
    if (text.length <= MAX_BOARD_NAME_LENGTH) return text
    val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
    val end = if (characters.isBoundary(MAX_BOARD_NAME_LENGTH)) MAX_BOARD_NAME_LENGTH
    else characters.preceding(MAX_BOARD_NAME_LENGTH)
    return text.substring(0, end.coerceAtLeast(0))
}

/** All operations on the stored list; the board used last comes first. */
internal object RememberedBoards {

    /**
     * [connected] was just connected: it moves to the front and keeps its name,
     * its layout and what is known about it. [active] is stored for a board that
     * has no layout yet, and for one whose layout was corrected while it was
     * connected ([withSetupChanged]) if no other board was used in between.
     */
    fun used(
        boards: List<RememberedBoardController>,
        connected: RememberedBoardController,
        active: BoardSetup?,
    ): List<RememberedBoardController> {
        val known = boards.firstOrNull { it.isSameBoard(connected) }
        // The observation belongs to the radio that was seen, not to a serial.
        val observed = known?.advertisesWhileConnected
            ?.takeIf { known.address.equals(connected.address, ignoreCase = true) }
        val corrected = active?.takeIf { known?.setupChanged == true && it.brand == connected.boardBrand }
        val updated = connected.copy(
            // A connect without scan permission carries no observation and must
            // not discard one that an earlier connection made.
            advertisesWhileConnected = connected.advertisesWhileConnected?.takeIf { it } ?: observed,
            customName = known?.customName ?: connected.customName,
            // The change may have been meant for another wall and this one connected on its own.
            setupConfirmed = corrected == null && known?.setupConfirmed == true,
        ).withSetupOf(corrected ?: known?.setup ?: active)
        // The layout was changed for this wall, not to correct the one before.
        val others = boards.filterNot { it.isReplacedBy(connected) }.map { it.copy(setupChanged = false) }
        return limited(listOf(updated) + others)
    }

    /**
     * The climber chose another layout or size while [board] was connected, which
     * releases the link ([com.cruxcoach.android.ble.releaseLinkOnBoardSwitch]).
     * Either that corrects this board or they walk to another one; the next
     * board to connect tells, see [used].
     */
    fun withSetupChanged(
        boards: List<RememberedBoardController>,
        board: RememberedBoardController,
    ): List<RememberedBoardController> =
        boards.map { if (it.isSameBoard(board)) it.copy(setupChanged = true) else it }

    fun withName(
        boards: List<RememberedBoardController>,
        board: RememberedBoardController,
        name: String?,
    ): List<RememberedBoardController> {
        val clean = cleanBoardName(name)
        // Connected, but forgotten meanwhile: naming it remembers it again.
        if (boards.none { it.isSameBoard(board) }) {
            return if (clean == null) boards
            else limited(listOf(board.copy(customName = clean)) + boards.filterNot { it.isReplacedBy(board) })
        }
        return boards.map { if (it.isSameBoard(board)) it.copy(customName = clean) else it }
    }

    /** The climber's choice for [board]. Only for one that is remembered: a forgotten one stays forgotten. */
    fun withSetup(
        boards: List<RememberedBoardController>,
        board: RememberedBoardController,
        setup: BoardSetup,
    ): List<RememberedBoardController> =
        boards.map {
            if (it.isSameBoard(board) && it.boardBrand == setup.brand) it.withSetupOf(setup).copy(setupConfirmed = true) else it
        }

    fun without(
        boards: List<RememberedBoardController>,
        board: RememberedBoardController,
    ): List<RememberedBoardController> = boards.filterNot { it.isSameBoard(board) }

    /** A Quantum controller reports its own model, so nothing is stored for one. */
    private fun RememberedBoardController.withSetupOf(setup: BoardSetup?): RememberedBoardController =
        if (setup == null || setup.brand != boardBrand || boardBrand == BoardBrand.QUANTUM) this
        else copy(
            layoutId = setup.layoutId,
            productSizeId = setup.productSizeId.takeIf { boardBrand != BoardBrand.MOONBOARD },
            setupChanged = false,
        )

    /** A board with a name was named on purpose: unnamed ones go first. */
    private fun limited(boards: List<RememberedBoardController>): List<RememberedBoardController> {
        val kept = boards.toMutableList()
        boards.groupBy { it.boardBrand }.forEach { (_, ofBrand) ->
            val newestFirst = ofBrand.toMutableList()
            while (newestFirst.size > MAX_REMEMBERED_BOARDS_PER_BRAND) {
                val leaving = newestFirst.drop(1).lastOrNull { it.customName == null } ?: newestFirst.last()
                newestFirst.remove(leaving)
                kept.remove(leaving)
            }
        }
        return kept
    }

    fun encode(boards: List<RememberedBoardController>): String =
        json.encodeToString(ListSerializer(StoredBoard.serializer()), boards.map(::StoredBoard))

    /** Unreadable content counts as "nothing remembered". */
    fun decode(stored: String): List<RememberedBoardController> =
        runCatching { json.decodeFromString(ListSerializer(StoredBoard.serializer()), stored) }
            .getOrDefault(emptyList())
            .mapNotNull(StoredBoard::toRemembered)
            // The lists on screen are keyed by address.
            .distinctBy { it.boardBrand to it.address.uppercase() }

    private val json = Json { ignoreUnknownKeys = true }
}

@Serializable
private data class StoredBoard(
    val brand: String,
    val address: String,
    val name: String,
    val serial: String = "",
    @SerialName("api") val apiLevel: Int = 0,
    @SerialName("multi") val advertisesWhileConnected: Boolean? = null,
    @SerialName("own") val customName: String? = null,
    @SerialName("layout") val layoutId: Int? = null,
    @SerialName("size") val productSizeId: Int? = null,
    @SerialName("changed") val setupChanged: Boolean = false,
    @SerialName("chosen") val setupConfirmed: Boolean = false,
) {
    constructor(board: RememberedBoardController) : this(
        brand = board.boardBrand.wireValue,
        address = board.address,
        name = board.displayName,
        serial = board.serial,
        apiLevel = board.apiLevel,
        advertisesWhileConnected = board.advertisesWhileConnected,
        customName = board.customName,
        layoutId = board.layoutId,
        productSizeId = board.productSizeId,
        setupChanged = board.setupChanged,
        setupConfirmed = board.setupConfirmed,
    )

    fun toRemembered(): RememberedBoardController? {
        val family = BoardBrand.fromWireOrNull(brand)?.takeIf { it.isInteractive } ?: return null
        if (address.isBlank() || name.isBlank() || apiLevel < 0) return null
        return RememberedBoardController(
            displayName = name,
            serial = serial,
            apiLevel = apiLevel,
            address = address,
            boardBrand = family,
            advertisesWhileConnected = advertisesWhileConnected,
            customName = cleanBoardName(customName),
            layoutId = layoutId,
            productSizeId = productSizeId,
            setupChanged = setupChanged,
            setupConfirmed = setupConfirmed,
        )
    }
}
