package com.cruxcoach.domain.board

/**
 * The colour a climb has while several climbs are lit at once.
 *
 * [CYAN], [MAGENTA], [YELLOW] and [GREEN] are the four colours of the Quantum
 * board. A MoonBoard box only has the three role colours, so it uses [BLUE] and
 * [RED].
 */
enum class WallClimbColor(
    val argb: Int,
    /** RGB332 for boards that take a colour per LED. */
    val led: Int,
    /** The same hue, darker: a foot hold, which is not for the hands. */
    val footLed: Int,
) {
    CYAN(0xFF00FFFF.toInt(), 0x1F, 0x0D),
    MAGENTA(0xFFFF00FF.toInt(), 0xE3, 0x61),
    YELLOW(0xFFFFFF00.toInt(), 0xFC, 0x6C),
    GREEN(0xFF00FF00.toInt(), 0x1C, 0x0C),
    BLUE(0xFF3B7DFF.toInt(), 0x03, 0x01),
    RED(0xFFFF3B3B.toInt(), 0xE0, 0x60),
}

/**
 * A start or a top hold while several climbs are lit: the same colour for every
 * climb, and never the colour of one.
 */
enum class WallHoldMark(
    val argb: Int,
    /** RGB332 for boards that take a colour per LED. */
    val led: Int,
) {
    WHITE(0xFFFFFFFF.toInt(), 0xFF),
    GREEN(0xFF00FF00.toInt(), 0x1C),
    RED(0xFFFF3B3B.toInt(), 0xE0),
}

/**
 * Several climbs lit at once on boards that show one picture (every family but
 * Quantum, whose controller keeps its own layers).
 *
 * - Two climbs fit when no LED belongs to both.
 * - One climb alone keeps its role colours; from two on each has one colour, and
 *   only its start and top stand out ([holdMark]).
 */
object WallClimbPolicy {

    /** Board widths in inches, the unit of the catalogue's board edges. */
    const val WIDTH_FOR_THREE = 130L
    const val WIDTH_FOR_FOUR = 180L

    /**
     * How many climbs may be lit at once. The width decides: it says how many
     * climbers have room side by side, and the share of the catalogue that still
     * fits falls with it. Beside two popular climbs about a third fits on a
     * 12-foot wall and a quarter on an 8-foot one; see docs/CLIMBS_SIDE_BY_SIDE.md.
     *
     * [boardWidth] is null when the size is not known, [apiLevel] is the Aurora
     * controller's. An API-2 box dims the whole picture with every further hold.
     */
    fun maxClimbs(brand: BoardBrand, boardWidth: Long?, apiLevel: Int?, layoutId: Long?): Int = when {
        brand.usesAuroraProtocol -> when {
            apiLevel == null || apiLevel < 3 || boardWidth == null -> 2
            boardWidth >= WIDTH_FOR_FOUR -> 4
            boardWidth >= WIDTH_FOR_THREE -> 3
            else -> 2
        }
        brand == BoardBrand.MOONBOARD -> 2
        brand == BoardBrand.SHINYWALL ->
            if ((layoutId?.let(ShinyWallVariant::fromLayoutId)?.columns ?: 0) >= 18) 3 else 2
        else -> 1
    }

    /** The colours of [brand] in the order climbs get them. Cyan and magenta come
     *  first: they also differ for climbers who cannot tell red from green. */
    fun palette(brand: BoardBrand): List<WallClimbColor> = when {
        brand.usesAuroraProtocol ->
            listOf(WallClimbColor.CYAN, WallClimbColor.MAGENTA, WallClimbColor.YELLOW, WallClimbColor.GREEN)
        brand == BoardBrand.MOONBOARD -> listOf(WallClimbColor.BLUE, WallClimbColor.RED)
        // The controller's fixed colours of hand, foot and top holds.
        brand == BoardBrand.SHINYWALL ->
            listOf(WallClimbColor.CYAN, WallClimbColor.MAGENTA, WallClimbColor.YELLOW)
        else -> emptyList()
    }

    /** The first colour of [brand] that is not in [taken]; null when all are. */
    fun nextColor(brand: BoardBrand, taken: Collection<WallClimbColor>): WallClimbColor? =
        palette(brand).firstOrNull { it !in taken }

    /**
     * What a start or top hold shows beside other climbs; null for every other hold.
     *
     * Boards with a colour per LED: start white, top red, as on a Quantum board. A
     * MoonBoard box and a Shiny Wall have few fixed colours and the climbs need the
     * others, so start and top share the start colour; the top is the upper one.
     */
    fun holdMark(brand: BoardBrand, roleId: Int): WallHoldMark? {
        val role = HoldRole.roleClass(roleId)
        if (role != HoldRole.START && role != HoldRole.FINISH) return null
        return when {
            brand.usesAuroraProtocol -> if (role == HoldRole.START) WallHoldMark.WHITE else WallHoldMark.RED
            brand == BoardBrand.MOONBOARD -> WallHoldMark.GREEN
            brand == BoardBrand.SHINYWALL -> WallHoldMark.RED
            else -> null
        }
    }

    /** The colour byte of one hold on a board that takes a colour per LED. An
     *  API-2 box has two bits per channel, a darker foot hold would go out. */
    fun ledColor(brand: BoardBrand, color: WallClimbColor, roleId: Int, apiLevel: Int): Int =
        holdMark(brand, roleId)?.led
            ?: if (apiLevel >= 3 && HoldRole.roleClass(roleId) == HoldRole.FOOT) color.footLed else color.led

    /** [holds] with the role whose fixed colour on a Shiny Wall is [color], start and
     *  top with the role of a start; null when the controller has no such colour. */
    fun shinyWallHolds(holds: List<BoardHold>, color: WallClimbColor): List<BoardHold>? {
        val role = when (color) {
            WallClimbColor.CYAN -> HoldRole.HAND
            WallClimbColor.MAGENTA -> HoldRole.FOOT
            WallClimbColor.YELLOW -> HoldRole.FINISH
            else -> return null
        }
        return holds.map { it.copy(roleId = if (holdMark(BoardBrand.SHINYWALL, it.roleId) != null) HoldRole.START else role) }
    }

    /**
     * The holds of a climb that cannot light beside another one: those with an
     * LED in [taken]. [ledsByHold] is the climb's own holds with their LEDs.
     */
    fun blockedHolds(ledsByHold: Map<Int, Set<Int>>, taken: Set<Int>): Set<Int> =
        ledsByHold.filterValues { leds -> leds.any { it in taken } }.keys
}
