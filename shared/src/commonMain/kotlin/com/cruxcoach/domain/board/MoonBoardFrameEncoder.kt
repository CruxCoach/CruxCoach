package com.cruxcoach.domain.board

/**
 * Encodes a MoonBoard climb into the BLE wire frame the board's LED
 * controller expects (FEAT-027). Pure logic — JVM-testable, no Android
 * BLE dependency. The transport (scan / connect / chunked write) lives
 * in the androidApp BLE layer; this object owns only the byte format.
 *
 * Wire format:
 *
 *     l#<token><serialPos>,<token><serialPos>,...#
 *
 * `l#` is the lights payload prefix. [MoonBoardLedMode] controls whether each
 * token targets the known strip LED below the hold, the adjacent LED above it,
 * or both. Finish holds always retain their below-hold LED because the upper
 * position is intentionally unavailable for them. Holds are comma-separated;
 * the frame is terminated by `#`.
 *
 * Roles: the catalogue carries only start / hand / finish, so the
 * encoder emits 3 tokens (S / P / E). The board's decoder accepts a
 * wider set (S/R/P/L/M/F/E) but the extra roles never appear in a
 * MoonBoard climb's `frames`.
 *
 * Per-variant: the serpentine arithmetic walks `variant.gridRows` per
 * column — 18 for standard 11×18 boards, 12 for Mini boards. The base
 * format is identical across variants. The official LED installation
 * sequence starts at A1, snakes column-by-column and uses 198 active
 * standard or 132 active Mini positions; physical-controller integration
 * remains a separate hardware test from this deterministic mapping.
 */
enum class MoonBoardLedMode {
    BELOW,
    ABOVE,
    BOTH;

    companion object {
        fun fromWire(value: String?): MoonBoardLedMode =
            entries.firstOrNull { it.name == value } ?: BELOW
    }
}

object MoonBoardFrameEncoder {

    /** One below-hold position per displayed hold, regardless of dual LEDs.
     * Cleaning uses these canonical positions so a finish hold and a hand hold
     * at the same location are counted once and marked consistently. */
    fun cleaningPositions(frames: String, variant: MoonBoardVariant): Set<Int> =
        parseHolds(frames).mapNotNull { (hold, role) ->
            if (roleToken(role) == null || hold !in 1..(COLS * variant.gridRows)) null
            else serialPosition(hold, variant)
        }.toSet()

    fun encodeCleaning(positions: Set<Int>): ByteArray =
        (FRAME_PREFIX + positions.sorted().joinToString(",") { "P$it" } + FRAME_SUFFIX).encodeToByteArray()

    /**
     * What one frame may carry. A MoonBoard box lit a frame of 52 LEDs and showed
     * a single LED for 53 (field report, November 2026). Whether the box counts
     * the entries or the bytes is not measured yet. Every frame of 52 entries is
     * at least 200 bytes long ("l#", 52 tokens on distinct positions, 51 commas,
     * "#"), so a frame within both limits is one the box has shown.
     */
    const val MAX_FRAME_LEDS = 52
    const val MAX_FRAME_BYTES = 200

    /** LED entries in an `l#…#` frame. */
    fun ledCount(frame: ByteArray): Int =
        frame.decodeToString().removePrefix(FRAME_PREFIX).removeSuffix(FRAME_SUFFIX)
            .split(',').count { it.isNotEmpty() }

    /** Whether the box takes [frame] whole. Every MoonBoard sender refuses a frame
     *  that doesn't fit instead of sending one the box would garble. */
    fun fitsController(frame: ByteArray): Boolean =
        frame.size <= MAX_FRAME_BYTES && ledCount(frame) <= MAX_FRAME_LEDS

    /** Whether a climb's [frames] fit one frame of the box ([fitsController]), as [encode] builds it. */
    fun fits(
        frames: String,
        variant: MoonBoardVariant,
        ledMode: MoonBoardLedMode = MoonBoardLedMode.BELOW,
    ): Boolean = fitsController(encode(frames, variant, ledMode))

    // Aurora-aligned role codes as stored in the `frames` column
    // (p{holdId}r{roleCode}). Match HOLD_STATE_CODES in the board-DB
    // MoonBoard importer.
    private const val ROLE_START = 42
    private const val ROLE_HAND = 43
    private const val ROLE_FINISH = 44

    private const val FRAME_PREFIX = "l#"
    private const val FRAME_SUFFIX = "#"

    /** Universal hold-id column basis — every MoonBoard variant uses
     *  the same 11-column hold-id numbering. Only the row height varies. */
    private const val COLS = 11

    /** Wire token for a role code, or null for roles the board can't show. */
    private fun roleToken(roleCode: Int): Char? = when (roleCode) {
        ROLE_START -> 'S'
        ROLE_HAND -> 'P'
        ROLE_FINISH -> 'E'
        else -> null
    }

    /**
     * Convert a 1-based grid hold id — `(row-1)*11 + colIndex + 1`,
     * column A-K, row 1 at the bottom — to the 0-indexed serpentine
     * LED-strip position for the given [variant]. The strip snakes
     * column by column: even columns run bottom-to-top, odd columns
     * top-to-bottom. The per-column height is [MoonBoardVariant.gridRows]
     * (18 for the standard 11×18 boards, 12 for Mini boards).
     *
     * Inverse of the board-protocol decoder's serial→hold mapping.
     *
     * @throws IllegalArgumentException if [holdId] is outside the
     *   variant's valid range (1..variant.gridRows*11).
     */
    fun serialPosition(holdId: Int, variant: MoonBoardVariant): Int {
        val maxHoldId = COLS * variant.gridRows
        require(holdId in 1..maxHoldId) {
            "MoonBoard hold id out of range (1..$maxHoldId) for ${variant.name}: $holdId"
        }
        val zeroBased = holdId - 1
        val column = zeroBased % COLS
        val row = zeroBased / COLS
        return if (column % 2 == 0) {
            column * variant.gridRows + row
        } else {
            column * variant.gridRows + (variant.gridRows - 1 - row)
        }
    }

    /**
     * Encode a climb's `frames` string (`p{holdId}r{roleCode}` pairs,
     * no separator) into the MoonBoard BLE wire frame for [variant].
     *
     * Holds with an out-of-range id or a role the board can't render
     * are skipped — the wire frame can only carry what the hardware
     * understands, so a malformed entry must not abort the whole send.
     */
    fun encode(
        frames: String,
        variant: MoonBoardVariant,
        ledMode: MoonBoardLedMode = MoonBoardLedMode.BELOW,
    ): ByteArray = encodeToString(frames, variant, ledMode).encodeToByteArray()

    /** [encode] without the UTF-8 step — exposed for testing + logging. */
    fun encodeToString(
        frames: String,
        variant: MoonBoardVariant,
        ledMode: MoonBoardLedMode = MoonBoardLedMode.BELOW,
    ): String {
        val maxHoldId = COLS * variant.gridRows
        val tokens = parseHolds(frames).flatMap { (holdId, roleCode) ->
            val token = roleToken(roleCode) ?: return@flatMap emptyList()
            if (holdId !in 1..maxHoldId) return@flatMap emptyList()
            val positions = ledPositionsOf(holdId, roleCode, variant, ledMode)
            positions.map { position -> "$token$position" }
        }
        return FRAME_PREFIX + tokens.joinToString(",") + FRAME_SUFFIX
    }

    /** The strip LEDs one hold lights, in the order [encode] writes them. */
    private fun ledPositionsOf(
        holdId: Int,
        roleCode: Int,
        variant: MoonBoardVariant,
        ledMode: MoonBoardLedMode,
    ): List<Int> {
        val below = serialPosition(holdId, variant)
        val above = abovePosition(below, variant, roleCode)
        return when (ledMode) {
            MoonBoardLedMode.BELOW -> listOf(below)
            MoonBoardLedMode.ABOVE -> listOf(above ?: below)
            MoonBoardLedMode.BOTH -> listOfNotNull(below, above).distinct()
        }
    }

    /**
     * The LEDs each hold of [frames] lights, by hold id. The LED above a hold is
     * the one below the hold over it, so two climbs without a common hold can
     * still need the same LED.
     */
    fun ledsByHold(
        frames: String,
        variant: MoonBoardVariant,
        ledMode: MoonBoardLedMode = MoonBoardLedMode.BELOW,
    ): Map<Int, Set<Int>> = buildMap {
        parseHolds(frames).forEach { (holdId, roleCode) ->
            if (roleToken(roleCode) == null || holdId !in 1..(COLS * variant.gridRows)) return@forEach
            put(holdId, getOrElse(holdId) { emptySet() } + ledPositionsOf(holdId, roleCode, variant, ledMode))
        }
    }

    /**
     * Several climbs in one frame, each in one colour. The box knows colours only
     * as the tokens of the three roles; the LED a hold gets still follows its own
     * role, so a finish hold keeps its LED below. Null for a colour the box does
     * not have.
     */
    fun encodeClimbs(
        climbs: List<Pair<String, WallClimbColor>>,
        variant: MoonBoardVariant,
        ledMode: MoonBoardLedMode = MoonBoardLedMode.BELOW,
    ): ByteArray? {
        val tokens = climbs.flatMap { (frames, color) ->
            val token = when (color) {
                WallClimbColor.GREEN -> 'S'
                WallClimbColor.BLUE -> 'P'
                WallClimbColor.RED -> 'E'
                else -> return null
            }
            val roles = parseHolds(frames).toMap()
            ledsByHold(frames, variant, ledMode).flatMap { (hold, leds) ->
                // Start and top in the green of a start, whatever the climb's colour is.
                val marked = roles[hold]?.let { WallClimbPolicy.holdMark(BoardBrand.MOONBOARD, it) } != null
                leds.map { "${if (marked) roleToken(ROLE_START) else token}$it" }
            }
        }
        return (FRAME_PREFIX + tokens.joinToString(",") + FRAME_SUFFIX).encodeToByteArray()
    }

    /**
     * Adjacent strip position physically above [belowPosition]. The strip runs
     * in opposite directions in alternating columns, hence +1 / -1. The first
     * and last LED in a column have no safe partner. Finish holds deliberately
     * stay below, matching the MoonBoard dual-light behaviour for top holds.
     */
    private fun abovePosition(
        belowPosition: Int,
        variant: MoonBoardVariant,
        roleCode: Int,
    ): Int? {
        if (roleCode == ROLE_FINISH) return null
        val inColumn = belowPosition % variant.gridRows
        if (inColumn == 0 || inColumn == variant.gridRows - 1) return null
        val column = belowPosition / variant.gridRows
        return belowPosition + if (column % 2 == 0) 1 else -1
    }

    /**
     * Parse `p{holdId}r{roleCode}` pairs out of a `frames` string.
     * Tolerant of trailing separators / whitespace: each id/role is
     * read as its leading run of digits.
     *
     * Public: also consumed by the androidApp MoonBoard renderer to
     * resolve a climb's start / hand / finish holds for display.
     */
    fun parseHolds(frames: String): List<Pair<Int, Int>> =
        frames.split('p')
            .filter { it.isNotBlank() }
            .mapNotNull { segment ->
                val seg = segment.trim()
                val rIndex = seg.indexOf('r')
                if (rIndex <= 0) return@mapNotNull null
                val holdId = seg.substring(0, rIndex)
                    .takeWhile { it.isDigit() }
                    .toIntOrNull() ?: return@mapNotNull null
                val roleCode = seg.substring(rIndex + 1)
                    .takeWhile { it.isDigit() }
                    .toIntOrNull() ?: return@mapNotNull null
                holdId to roleCode
            }
}
