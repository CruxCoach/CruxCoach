package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ui.paintbox.detectPaintGestures
import com.cruxcoach.android.ui.theme.rgb332ToComposeColor
import androidx.compose.ui.graphics.graphicsLayer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.android.ui.theme.rgb332ToComposeColor
import com.cruxcoach.domain.board.MoonBoardFrameEncoder
import com.cruxcoach.domain.board.MoonBoardVariant
import kotlin.math.min
import kotlin.math.roundToInt

// Role codes carried in a MoonBoard climb's `frames` string
// (p{holdId}r{roleCode} pairs) — Aurora-aligned, see MoonBoardFrameEncoder.
private const val MB_ROLE_START = 42
private const val MB_ROLE_HAND = 43
private const val MB_ROLE_FINISH = 44

// MoonBoard problem-marking convention: green start, blue hand, red finish.
private val MoonBoardStartColor = Color(0xFF2FB84A)
private val MoonBoardHandColor = Color(0xFF2F6BE0)
private val MoonBoardFinishColor = Color(0xFFE23B36)

// Generic (no-photo) raster palette.
private val MoonBoardPanelColor = Color(0xFFEAE1CC)
private val MoonBoardGridDotColor = Color(0x40202020)

/** Board card aspect (width / height) for the generic (no-photo) raster. */
internal const val BOARD_ASPECT_RATIO = 0.65f

/** Ring radius for a climb hold on a real board image, as a fraction of
 *  the image width — sized to encircle a physical MoonBoard hold. */
internal const val IMAGE_HOLD_RADIUS_FRACTION = 0.028f

/**
 * MoonBoard climb visualization (FEAT-027).
 *
 * [MoonBoardAssetState.Ready] draws the real board image full-bleed and
 * highlights each climb hold at its measured position from the asset's
 * coordinate map. [MoonBoardAssetState.Unavailable] draws a generic,
 * procedurally-rendered 11×N grid when a bundle cannot decode (N = 18 for a
 * standard board, 12 for a Mini). [MoonBoardAssetState.Loading] draws a blank
 * card, so the procedural grid never flashes before the real image decodes.
 *
 * When [onHoldTapped] is supplied the board becomes INTERACTIVE (the climb
 * editor): a tap maps to the nearest lattice hold and is reported back so the
 * caller can cycle its role; [editable] also draws a faint tappable lattice
 * over the photo. Without [onHoldTapped] it is display-only (detail screen).
 */
@Composable
internal fun MoonBoardVisualization(
    frames: String,
    assetState: MoonBoardAssetState,
    modifier: Modifier = Modifier,
    editable: Boolean = false,
    onHoldTapped: ((holdId: Int) -> Unit)? = null,
    /** Resolved MoonBoard variant — supplies the per-variant grid row count
     *  for the procedural (no-photo) fallback: Mini variants have 12 rows,
     *  standard variants 18. Null falls back to the standard 18-row grid. */
    variant: MoonBoardVariant? = null,
    onPaint: ((Set<Int>) -> Unit)? = null,
    onPaintStart: () -> Unit = {},
    onPaintEnd: () -> Unit = {},
    paintableHolds: Set<Int>? = null,
    paintColors: Map<Int, Int>? = null,
    /** Optional horizontally disjoint second boulder displayed simultaneously. */
    secondaryFrames: String? = null,
    /** Optional distinct on-screen colors for [secondaryFrames]. */
    secondaryLedColors: LedHoldColors? = null,
    /** 0-based fractional column index (0..10) for the vertical separator between left and right boulders. */
    dualDividerColumn: Float? = null,
) {
    var paintZoom by remember { mutableStateOf(1f) }
    var paintPan by remember { mutableStateOf(Offset.Zero) }
    val currentPaint by androidx.compose.runtime.rememberUpdatedState(onPaint)
    val currentStart by androidx.compose.runtime.rememberUpdatedState(onPaintStart)
    val currentEnd by androidx.compose.runtime.rememberUpdatedState(onPaintEnd)
    val climbHolds = remember(frames) { MoonBoardFrameEncoder.parseHolds(frames) }
    val secondaryHolds = remember(secondaryFrames) {
        secondaryFrames?.let(MoonBoardFrameEncoder::parseHolds).orEmpty()
    }
    val gridRows = variant?.gridRows ?: MoonBoardVariant.GRID_ROWS
    val aspect = when (assetState) {
        is MoonBoardAssetState.Ready -> assetState.asset.imageAspect
        else -> BOARD_ASPECT_RATIO
    }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val showLattice = editable || onHoldTapped != null || onPaint != null

    Card(
        // Constrain the card itself to the board aspect. Putting aspectRatio
        // on a fillMaxWidth child lets the child grow taller than a weighted
        // detail-screen viewport; the parent then clips the overflow (on the
        // Nokia 6.1 this hid rows 18, 2 and 1). At the outer boundary Compose
        // can instead choose the largest width/height pair that fits fully.
        modifier = modifier.aspectRatio(aspect),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { boxSize = it }
                .let { base ->
                    if (onPaint != null) base.pointerInput(assetState, gridRows, paintableHolds) {
                        detectPaintGestures(
                            hit = { screen ->
                                val pivot = Offset(size.width / 2f, size.height / 2f)
                                holdIdAt((screen - pivot - paintPan) / paintZoom + pivot, size, assetState, gridRows)
                                    ?.takeIf { paintableHolds == null || it in paintableHolds }
                            },
                            begin = { currentStart() },
                            paint = { currentPaint?.invoke(it) },
                            end = { currentEnd() },
                            transform = { scale, pan ->
                                paintZoom = (paintZoom * scale).coerceIn(1f, 4f)
                                paintPan = if (paintZoom <= 1.001f) Offset.Zero else paintPan + pan
                            },
                        )
                    }
                    else if (onHoldTapped == null) base
                    else base.pointerInput(assetState, gridRows) {
                        detectTapGestures { offset ->
                            holdIdAt(offset, boxSize, assetState, gridRows)?.let(onHoldTapped)
                        }
                    }
                },
        ) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                scaleX = paintZoom; scaleY = paintZoom
                translationX = paintPan.x; translationY = paintPan.y
            }) {
            when (assetState) {
                is MoonBoardAssetState.Ready -> {
                    val asset = assetState.asset
                    Image(
                        bitmap = asset.image,
                        contentDescription = stringResource(R.string.cd_moonboard_image),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                    asset.overlays.forEach { overlay ->
                        Image(
                            bitmap = overlay,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    }
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        if (showLattice) drawTappableLatticeMapped(asset)
                        if (paintColors == null) {
                            if (dualDividerColumn != null && secondaryHolds.isNotEmpty()) {
                                drawMoonBoardDividerMapped(asset, dualDividerColumn)
                            }
                            drawClimbHoldsMapped(asset, climbHolds)
                            if (secondaryHolds.isNotEmpty()) {
                                drawClimbHoldsMapped(asset, secondaryHolds, secondaryLedColors)
                            }
                        } else paintColors.forEach { (id, color) ->
                            asset.holdXy[id]?.let { point ->
                                drawBoardColorOverlay(Offset(point.x * size.width, point.y * size.height),
                                    size.width * IMAGE_HOLD_RADIUS_FRACTION / 4f, rgb332ToComposeColor(color))
                            }
                        }
                    }
                }

                MoonBoardAssetState.Unavailable -> {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val grid = gridRect(size)
                        drawGenericRaster(grid, gridRows)
                        if (paintColors == null) {
                            if (dualDividerColumn != null && secondaryHolds.isNotEmpty()) {
                                drawMoonBoardDividerGrid(grid, dualDividerColumn)
                            }
                            drawClimbHolds(grid, climbHolds, gridRows)
                            if (secondaryHolds.isNotEmpty()) {
                                drawClimbHolds(grid, secondaryHolds, gridRows, secondaryLedColors)
                            }
                        } else paintColors.forEach { (id, color) ->
                            val column = (id - 1) % MoonBoardVariant.GRID_COLUMNS
                            val row = (id - 1) / MoonBoardVariant.GRID_COLUMNS
                            if (row in 0 until gridRows) drawBoardColorOverlay(
                                holdCentre(grid, column, row, gridRows), cellSpacing(grid, gridRows) * 0.34f / 4f,
                                rgb332ToComposeColor(color))
                        }
                    }
                }

                // Loading: blank card — the real image follows within a
                // frame or two; no procedural-grid flash.
                MoonBoardAssetState.Loading -> Unit
            }
            }
        }
    }
}

/**
 * Map a tap (in [boxSize] pixel space) to the nearest MoonBoard hold id, or
 * null if the tap is too far from any lattice point. Ready → nearest measured
 * coordinate from the asset map; Unavailable → nearest 11xN lattice point.
 */
private fun holdIdAt(offset: Offset, boxSize: IntSize, assetState: MoonBoardAssetState, gridRows: Int): Int? {
    if (boxSize.width <= 0 || boxSize.height <= 0) return null
    val nx = offset.x / boxSize.width
    val ny = offset.y / boxSize.height
    if (nx !in 0f..1f || ny !in 0f..1f) return null
    return when (assetState) {
        is MoonBoardAssetState.Ready -> {
            // Nearest measured hold within ~1.6× the marker radius.
            val threshold = IMAGE_HOLD_RADIUS_FRACTION * 1.6f
            assetState.asset.holdXy.minByOrNull { (_, p) ->
                val dx = p.x - nx; val dy = p.y - ny; dx * dx + dy * dy
            }?.takeIf { (_, p) ->
                val dx = p.x - nx; val dy = p.y - ny
                kotlin.math.sqrt(dx * dx + dy * dy) <= threshold
            }?.key
        }
        else -> {
            // Invert the linear lattice (generic raster). holdId uses the
            // universal (row-1)*11 + col + 1 numbering.
            val grid = gridRect(Size(boxSize.width.toFloat(), boxSize.height.toFloat()))
            val colStep = grid.width / (MoonBoardVariant.GRID_COLUMNS - 1)
            val rowStep = grid.height / (gridRows - 1)
            val px = offset.x; val py = offset.y
            val col = ((px - grid.left) / colStep).roundToInt()
            val rowIndex = (gridRows - 1) - ((py - grid.top) / rowStep).roundToInt()
            if (col !in 0 until MoonBoardVariant.GRID_COLUMNS ||
                rowIndex !in 0 until gridRows
            ) return null
            // Reject taps that land between lattice points (> half a cell away).
            val centre = holdCentre(grid, col, rowIndex, gridRows)
            if (kotlin.math.abs(px - centre.x) > colStep / 2 ||
                kotlin.math.abs(py - centre.y) > rowStep / 2
            ) return null
            rowIndex * MoonBoardVariant.GRID_COLUMNS + col + 1
        }
    }
}

/** Faint tappable dot at each measured hold position — editor affordance so
 *  the user sees where holds can be toggled on the photo. */
private fun DrawScope.drawTappableLatticeMapped(asset: MoonBoardRenderAsset) {
    val radius = size.width * IMAGE_HOLD_RADIUS_FRACTION * 0.4f
    asset.holdXy.values.forEach { p ->
        drawCircle(
            color = MoonBoardGridDotColor,
            radius = radius,
            center = Offset(p.x * size.width, p.y * size.height),
            style = Fill,
        )
    }
}

/**
 * Bounding box of the 11x18 hold lattice (centre of A1 to centre of
 * K18) for the generic raster — inset from the card edges.
 */
internal fun gridRect(size: Size): Rect = Rect(
    left = size.width * 0.09f,
    top = size.height * 0.055f,
    right = size.width * 0.94f,
    bottom = size.height * 0.955f,
)

/**
 * Pixel centre of the hold at [column] (0 = A .. 10 = K) and [rowIndex]
 * (0 = row 1 at the bottom .. [gridRows]-1 = top row). [gridRows] is the
 * variant's row count (18 standard, 12 for Mini MoonBoard 2020).
 */
internal fun holdCentre(grid: Rect, column: Int, rowIndex: Int, gridRows: Int): Offset {
    val x = grid.left + column * grid.width / (MoonBoardVariant.GRID_COLUMNS - 1)
    val y = grid.top + (gridRows - 1 - rowIndex) *
        grid.height / (gridRows - 1)
    return Offset(x, y)
}

/** Spacing between adjacent lattice points (smaller of the two axes). */
internal fun cellSpacing(grid: Rect, gridRows: Int): Float = min(
    grid.width / (MoonBoardVariant.GRID_COLUMNS - 1),
    grid.height / (gridRows - 1),
)

/** Light board panel + a faint dot at each of the 11x[gridRows] lattice points. */
private fun DrawScope.drawGenericRaster(grid: Rect, gridRows: Int) {
    drawRect(color = MoonBoardPanelColor)
    val dotRadius = cellSpacing(grid, gridRows) * 0.13f
    for (column in 0 until MoonBoardVariant.GRID_COLUMNS) {
        for (rowIndex in 0 until gridRows) {
            drawCircle(
                color = MoonBoardGridDotColor,
                radius = dotRadius,
                center = holdCentre(grid, column, rowIndex, gridRows),
                style = Fill,
            )
        }
    }
}

/** Role colour for a climb hold's role code, or null to skip. */
private fun roleColor(roleCode: Int, overrideColors: LedHoldColors? = null): Color? {
    if (overrideColors != null) {
        return when (roleCode) {
            MB_ROLE_START -> rgb332ToComposeColor(overrideColors.start)
            MB_ROLE_HAND -> rgb332ToComposeColor(overrideColors.hand)
            MB_ROLE_FINISH -> rgb332ToComposeColor(overrideColors.finish)
            else -> null
        }
    }
    return when (roleCode) {
        MB_ROLE_START -> MoonBoardStartColor
        MB_ROLE_HAND -> MoonBoardHandColor
        MB_ROLE_FINISH -> MoonBoardFinishColor
        else -> null
    }
}

/** A translucent fill and role-coloured ring with light/dark outlines.
 * Both edges remain visible on blue holds, dark holds and the light panel.
 * Only display strokes change; frames and the controller's role tokens do not. */
internal fun DrawScope.drawMoonBoardHoldMarker(centre: Offset, color: Color, radius: Float) {
    drawCircle(color = color.copy(alpha = 0.22f), radius = radius, center = centre, style = Fill)
    drawCircle(color = Color.Black, radius = radius, center = centre, style = Stroke(radius * 0.72f))
    drawCircle(color = Color.White, radius = radius, center = centre, style = Stroke(radius * 0.52f))
    drawCircle(
        color = color,
        radius = radius,
        center = centre,
        style = Stroke(width = radius * 0.32f),
    )
}

/** Role-coloured ring at each climb hold — generic raster (linear grid). */
private fun DrawScope.drawClimbHolds(
    grid: Rect,
    holds: List<Pair<Int, Int>>,
    gridRows: Int,
    overrideColors: LedHoldColors? = null,
) {
    val maxHoldId = MoonBoardVariant.GRID_COLUMNS * gridRows
    val radius = cellSpacing(grid, gridRows) * 0.34f
    holds.forEach { (holdId, roleCode) ->
        val color = roleColor(roleCode, overrideColors) ?: return@forEach
        if (holdId !in 1..maxHoldId) return@forEach
        val column = (holdId - 1) % MoonBoardVariant.GRID_COLUMNS
        val rowIndex = (holdId - 1) / MoonBoardVariant.GRID_COLUMNS
        drawMoonBoardHoldMarker(holdCentre(grid, column, rowIndex, gridRows), color, radius)
    }
}

/** Role-coloured ring at each climb hold — real board image: positions
 *  come from the asset's measured per-hold coordinate map. */
private fun DrawScope.drawClimbHoldsMapped(
    asset: MoonBoardRenderAsset,
    holds: List<Pair<Int, Int>>,
    overrideColors: LedHoldColors? = null,
) {
    val radius = size.width * IMAGE_HOLD_RADIUS_FRACTION
    holds.forEach { (holdId, roleCode) ->
        val color = roleColor(roleCode, overrideColors) ?: return@forEach
        val norm = asset.holdXy[holdId] ?: return@forEach
        drawMoonBoardHoldMarker(Offset(norm.x * size.width, norm.y * size.height), color, radius)
    }
}

private fun DrawScope.drawMoonBoardDividerMapped(
    asset: MoonBoardRenderAsset,
    dividerColumn: Float,
) {
    val leftCol = kotlin.math.floor(dividerColumn).toInt().coerceIn(0, MoonBoardVariant.GRID_COLUMNS - 1)
    val rightCol = kotlin.math.ceil(dividerColumn).toInt().coerceIn(0, MoonBoardVariant.GRID_COLUMNS - 1)
    val leftXs = asset.holdXy.entries
        .filter { (holdId, _) -> (holdId - 1) % MoonBoardVariant.GRID_COLUMNS == leftCol }
        .map { it.value.x }
    val rightXs = asset.holdXy.entries
        .filter { (holdId, _) -> (holdId - 1) % MoonBoardVariant.GRID_COLUMNS == rightCol }
        .map { it.value.x }
    val normX = when {
        leftXs.isNotEmpty() && rightXs.isNotEmpty() -> (leftXs.average() + rightXs.average()).toFloat() / 2f
        else -> (dividerColumn / (MoonBoardVariant.GRID_COLUMNS - 1)).coerceIn(0f, 1f)
    }
    val px = (normX * size.width).coerceIn(0f, size.width)
    drawLine(
        color = Color.White.copy(alpha = 0.7f),
        start = Offset(px, 0f),
        end = Offset(px, size.height),
        strokeWidth = 2.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f),
    )
}

private fun DrawScope.drawMoonBoardDividerGrid(
    grid: Rect,
    dividerColumn: Float,
) {
    val colFraction = (dividerColumn / (MoonBoardVariant.GRID_COLUMNS - 1)).coerceIn(0f, 1f)
    val px = grid.left + colFraction * grid.width
    drawLine(
        color = Color.Black.copy(alpha = 0.45f),
        start = Offset(px, grid.top),
        end = Offset(px, grid.bottom),
        strokeWidth = 2.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f),
    )
}
