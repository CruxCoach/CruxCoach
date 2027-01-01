package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ble.BoardBleConnection
import com.cruxcoach.android.ble.BoardConnectionCapacity
import com.cruxcoach.android.ble.BoardControllerProfiles
import com.cruxcoach.android.ble.WallClimb
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.data.repository.BoardRepository
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardClimbParser
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.BoardPacketEncoder
import com.cruxcoach.domain.board.MoonBoardFrameEncoder
import com.cruxcoach.domain.board.MoonBoardLedMode
import com.cruxcoach.domain.board.MoonBoardVariant
import com.cruxcoach.domain.board.ShinyWallVariant
import com.cruxcoach.domain.board.WallClimbPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.WeakHashMap

/** The connected board as several climbs at once need it: which LEDs a climb
 *  takes, how many climbs have room, and what the controller accepts. */
internal class WallClimbBoard(
    val brand: BoardBrand,
    /** Null on boards without sizes. */
    val productSizeId: Long?,
    val placementToLed: Map<Int, Int>,
    val ledMode: MoonBoardLedMode,
    private val apiLevel: Int?,
    private val boardWidth: Long?,
    private val anotherPhoneMayWrite: Boolean,
) {
    fun ledsByHold(holds: List<BoardHold>, frames: String, layoutId: Long?): Map<Int, Set<Int>> = when {
        brand == BoardBrand.MOONBOARD ->
            MoonBoardFrameEncoder.ledsByHold(frames, moonBoardVariant(layoutId), ledMode)
        brand == BoardBrand.SHINYWALL -> holds.associate { it.placementId to setOf(it.placementId) }
        else -> holds.mapNotNull { hold -> placementToLed[hold.placementId]?.let { hold.placementId to setOf(it) } }.toMap()
    }

    fun limits(layoutId: Long?) = WallLimits(
        maxClimbs = WallClimbPolicy.maxClimbs(brand, boardWidth, apiLevel, layoutId),
        lampTurnsOffAlone = !anotherPhoneMayWrite,
        leds = { climb ->
            // The LED setting may have changed since the climb was lit; the next picture uses the new one.
            if (brand == BoardBrand.MOONBOARD) {
                ledsByHold(climb.holds, climb.frames, climb.layoutId).values.flatten().toSet()
            } else climb.leds
        },
        takes = ::takes,
    )

    private fun takes(climbs: List<WallClimb>): Boolean = when {
        brand == BoardBrand.MOONBOARD -> MoonBoardFrameEncoder
            .encodeClimbs(climbs.map { it.frames to it.color }, moonBoardVariant(climbs.first().layoutId), ledMode)
            ?.let(MoonBoardFrameEncoder::fitsController) == true
        brand.usesAuroraProtocol && apiLevel != null -> {
            val colors = holdColors(climbs, apiLevel)
            !BoardPacketEncoder(apiLevel, BoardPacketEncoder.ledsPerHoldFor(brand)).litNothing(
                climbs.flatMap { it.holds }.mapNotNull { hold ->
                    placementToLed[hold.placementId]?.let { it to colors.getValue(hold.placementId) }
                },
            )
        }
        else -> true
    }

    companion object {
        fun moonBoardVariant(layoutId: Long?): MoonBoardVariant =
            layoutId?.let(MoonBoardVariant::fromLayoutId) ?: MoonBoardVariant.MOONBOARD_2016

        /** The colour byte of every hold in a picture of several climbs. */
        fun holdColors(climbs: List<WallClimb>, apiLevel: Int): Map<Int, Int> = buildMap {
            climbs.forEach { climb ->
                climb.holds.forEach { put(it.placementId, WallClimbPolicy.ledColor(climb.brand, climb.color, it.roleId, apiLevel)) }
            }
        }
    }
}

/** Reads [WallClimbBoard]; the LED map of a board size is kept for all pages, each asks for it on every swipe. */
internal class WallClimbBoards(
    private val boardRepository: BoardRepository,
    private val userPreferences: UserPreferences,
    private val bleConnection: BoardBleConnection,
    private val ioDispatcher: CoroutineDispatcher,
) {
    private data class Size(val brand: BoardBrand, val id: Int)
    private data class SizeData(val size: Size, val leds: Map<Int, Int>, val width: Long?)

    /** Reads the LED map ahead: later it would wait behind the list's search, seconds on a slow phone. */
    suspend fun prepare(brand: BoardBrand) {
        if (!brand.usesAuroraProtocol) return
        try {
            load(Size(brand, userPreferences.boardProductSizeId.first()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Only ahead of time: [board] reads it again and says what is wrong.
        }
    }

    suspend fun board(brand: BoardBrand): WallClimbBoard {
        val connected = bleConnection.connectedBoard
        val sizeId = if (brand.usesAuroraProtocol) userPreferences.boardProductSizeId.first() else null
        val data = sizeId?.let { load(Size(brand, it)) }
        return WallClimbBoard(
            brand = brand,
            productSizeId = sizeId?.toLong(),
            placementToLed = data?.leds.orEmpty(),
            ledMode = if (brand == BoardBrand.MOONBOARD) userPreferences.moonBoardLedMode.first() else MoonBoardLedMode.BELOW,
            apiLevel = connected?.apiLevel,
            boardWidth = data?.width,
            anotherPhoneMayWrite =
                BoardControllerProfiles.forBoard(connected).connectionCapacity == BoardConnectionCapacity.MULTIPLE,
        )
    }

    private suspend fun load(size: Size): SizeData {
        cache[boardRepository]?.takeIf { it.size == size && it.leds.isNotEmpty() }?.let { return it }
        return withContext(ioDispatcher) {
            SizeData(
                size = size,
                leds = boardRepository.getPlacementLedMap(size.id, size.brand.wireValue),
                width = boardRepository.getProductSize(size.id, size.brand.wireValue)?.let { it.edgeRight - it.edgeLeft },
            )
        }.also { cache[boardRepository] = it }
    }

    private companion object {
        /** The size read last, per catalogue. */
        val cache: MutableMap<BoardRepository, SizeData> = Collections.synchronizedMap(WeakHashMap())
    }
}

/** The holds of a stored climb; a MoonBoard climb is read from its frames alone. */
internal fun wallHolds(brand: BoardBrand, frames: String): List<BoardHold> =
    if (brand == BoardBrand.MOONBOARD) emptyList() else BoardClimbParser.parseFrames(frames)

/** Whether [frames] are one picture: a boulder, not a route. */
internal fun isOnePicture(brand: BoardBrand, frames: String): Boolean =
    brand == BoardBrand.MOONBOARD || BoardClimbParser.parseMultiFrames(frames).size <= 1
