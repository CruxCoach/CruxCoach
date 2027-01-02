package com.cruxcoach.android.ui.board

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.delay
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cruxcoach.android.data.LedHoldColors
import com.cruxcoach.domain.board.HoldRole
import androidx.compose.ui.res.stringResource
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.BrandOrange
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.android.ui.theme.rgb332ToComposeColor
import com.cruxcoach.data.repository.BoardPlacement
import com.cruxcoach.data.repository.BoardImage
import com.cruxcoach.data.repository.BoardSize
import com.cruxcoach.domain.board.BoardBrand
import com.cruxcoach.domain.board.BoardHold
import com.cruxcoach.domain.board.BoardZone
import com.cruxcoach.domain.board.BoardZoneFilter
import com.cruxcoach.domain.board.QuantumBoardModel
import com.cruxcoach.android.ble.BoardClimbLayer
import com.cruxcoach.android.ble.ExternalBoardLayer
import com.cruxcoach.android.ble.quantumLayerHoldArgb
import com.cruxcoach.android.ble.showsQuantumHoldTypes
import kotlinx.coroutines.withTimeoutOrNull
import com.cruxcoach.android.ui.paintbox.detectPaintGestures

/** Bundled board-size IDs that have a WebP asset in board_images/.
 *  Original Kilter sizes: 7, 8, 10, 14, 27, 28 (product_id=1).
 *  Homewall sizes: 17, 18, 19, 21, 22, 23, 24, 25, 26, 29 (product_id=7). */
private val BUNDLED_BOARD_SIZES = setOf(
    7L, 8L, 10L, 14L, 27L, 28L,
    17L, 18L, 19L, 21L, 22L, 23L, 24L, 25L, 26L, 29L,
)

/**
 * Single-entry bitmap cache keyed by the full asset path. Each board size has
 * one combined image: Kilter uses board_images/board_<id>.webp, while the other
 * Aurora-family boards are namespaced board_images/<brand>/board_<id>.webp.
 * product_size ids collide across brands, so the path — not the id — is the key.
 */
internal object BoardImageCache {
    @Volatile
    private var cachedPath: String = ""
    @Volatile
    private var cachedBitmap: ImageBitmap? = null

    fun get(path: String): ImageBitmap? =
        if (path == cachedPath) cachedBitmap else null

    /**
     * Decode the first [candidates] path that resolves to an asset, keyed in
     * the cache by the first (most-specific) candidate. The renderer passes
     * the layout-specific composite first and the size-only image as a
     * fallback, so a board not yet regenerated still loads its old asset.
     */
    suspend fun getOrDecode(
        candidates: List<String>,
        assetManager: android.content.res.AssetManager
    ): ImageBitmap? {
        val key = candidates.firstOrNull() ?: return null
        if (key == cachedPath) return cachedBitmap
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            val bitmap = candidates.firstNotNullOfOrNull { tryDecodeAsset(assetManager, it) }
            cachedPath = key
            cachedBitmap = bitmap
            bitmap
        }
    }

    private fun tryDecodeAsset(
        assetManager: android.content.res.AssetManager,
        path: String
    ): ImageBitmap? = try {
        assetManager.open(path).use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
    } catch (_: java.io.FileNotFoundException) {
        null
    }
}


// Mounting-hole grid dot. The official Aurora apps draw a dot at EVERY
// board position (the `holes`/`placements` grid), which is what makes their
// board read as a complete, full surface; drawing only the climb's holds
// leaves big gaps and looks unfinished. Light + semi-transparent so it sits
// quietly under the LED hold rings on the dark board image (FEAT-031).
private val MountingDotColor = Color(0x40FFFFFF)

/** How long an empty hold layout may still be loading before the note shows. */
private const val MISSING_LAYOUT_NOTE_DELAY_MS = 800L

// Heatmap color gradient: green → yellow → orange → red
private val HEATMAP_COLORS = listOf(
    Color(0xFF1B5E20), // deep green
    Color(0xFF4CAF50), // green
    Color(0xFFCDDC39), // lime
    Color(0xFFFFEB3B), // yellow
    Color(0xFFFFC107), // amber
    Color(0xFFFF9800), // orange
    Color(0xFFFF5722), // deep orange
    Color(0xFFF44336), // red
    Color(0xFFD32F2F), // dark red
    Color(0xFFB71C1C)  // deepest red
)

/**
 * Climbdex-style Kilter Board visualization with optional heatmap and touch interaction.
 *
 * Layers (bottom to top):
 * 1. Board background (dark)
 * 2. Board photo(s) loaded from bundled assets
 * 3. Heatmap overlay (when heatmapData provided)
 * 4. Canvas overlay with hold circles at correct x/y positions
 * 5. Selected hold highlights (when interactiveMode)
 */
@Composable
internal fun KilterBoardVisualization(
    holds: List<BoardHold>,
    placements: Map<Int, BoardPlacement>,
    boardSize: BoardSize?,
    boardImages: List<BoardImage> = emptyList(),
    ledColors: LedHoldColors = LedHoldColors(),
    previewMode: Boolean = false,
    currentFrameHolds: List<BoardHold>? = null,
    /** Independent physical-board projections. Quantum renders shared holds
     * as adjacent colour segments instead of blending them. */
    projectionLayers: List<BoardClimbLayer> = emptyList(),
    /** Other apps' Quantum routes whose holds are known, drawn in their layer colour. */
    externalProjectionLayers: List<ExternalBoardLayer> = emptyList(),
    /** This phone's Quantum route the wall shows with start/finish hold types: its
     *  start holds are drawn white and its finish holds red, as on the wall. */
    markedProjectionRouteUuid: String? = null,
    /** Words at holds, by placement: "START" and "TOP" on a board whose lamps
     *  show a route in one colour. See [startFinishHoldLabels]. */
    holdLabels: Map<Int, BoardHoldLabel> = emptyMap(),
    /** Holds of this climb that another lit route holds, by placement, with
     *  that route's colour: drawn as a second ring around the hold, so the
     *  picture says what is in the way. */
    blockedPlacements: Map<Int, Int> = emptyMap(),
    /** One colour for every hold of this climb while it is not lit, instead of
     *  the role colours: on a wall that shows each route in one colour, a
     *  colour in the picture means "lit" and nothing else. Start and top keep
     *  their words ([holdLabels]). Null: role colours as everywhere. */
    unlitHoldColor: Color? = null,
    /** Holds of other climbs that are lit beside this one, on boards that show one
     *  picture, by placement and in the colour each climb has on the wall. */
    litHolds: Map<Int, Color> = emptyMap(),
    /** Those of [litHolds] that are feet only: smaller rings. */
    litFeet: Set<Int> = emptySet(),
    /** Start and top holds of lit climbs, this one's too: the ring has the colour the hold has on the
     *  wall, the climb's own colour is inside it. */
    litMarks: Map<Int, Color> = emptyMap(),
    // Heatmap support
    heatmapData: Map<Int, Float>? = null,
    // Interactive hold selection
    selectedHolds: Set<Int> = emptySet(),
    onHoldTapped: ((Int) -> Unit)? = null,
    /**
     * Editor-specific drag callback. When provided, long-press + drag MOVES
     * the role from `fromId` to `toId` (atomic). Without this, the
     * fallback two-tap-cycle behavior runs.
     */
    onHoldMoved: ((fromId: Int, toId: Int) -> Unit)? = null,
    paintColors: Map<Int, Int> = emptyMap(),
    onPaint: ((Set<Int>) -> Unit)? = null,
    onPaintStart: () -> Unit = {},
    onPaintEnd: () -> Unit = {},
    /**
     * Editor mode: draw active holds as solid role-colored discs instead of
     * rings, and suppress the orange selection overlay. The role color IS
     * the selection indicator.
     */
    solidHoldFill: Boolean = false,
    /**
     * Two-finger pinch-to-zoom + pan. Single-finger taps and long-press
     * drags continue to work; tap positions are inverse-transformed so the
     * editor can hit the visually-tapped hold even when zoomed in.
     */
    allowZoom: Boolean = false,
    /** Zone-box overlay (hold search): translucent rectangle in placement
     *  coordinate space. */
    zone: BoardZone? = null,
    /**
     * Zone selection: while true, a one-finger drag frames a rectangle with
     * live preview and [onZoneSelected] fires on release. Replaces hold
     * tapping for the duration of the mode.
     */
    zoneSelectMode: Boolean = false,
    onZoneSelected: ((BoardZone) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current

    val activeHoldMap = remember(holds) {
        holds.associateBy { it.placementId }
    }
    val currentPlacementSet = remember(holds) { holds.mapTo(HashSet()) { it.placementId } }
    val layerColorsByPlacement = remember(
        projectionLayers, externalProjectionLayers, markedProjectionRouteUuid, currentPlacementSet,
    ) {
        buildMap<Int, List<Color>> {
            projectionLayers.forEach { layer ->
                // The climb this picture is about is drawn at full strength, with
                // white starts and red finishes while the wall shows it so. Every
                // other route on the wall is context: its layer colour, held back,
                // so its rings do not read as this climb's start or top.
                val shown = currentPlacementSet.isEmpty() ||
                    layer.holds.mapTo(HashSet()) { it.placementId } == currentPlacementSet
                val marked = shown && layer.showsQuantumHoldTypes(markedProjectionRouteUuid)
                layer.holds.forEach { hold ->
                    val color = Color(quantumLayerHoldArgb(layer.color, hold.roleId, marked))
                    put(
                        hold.placementId,
                        get(hold.placementId).orEmpty() +
                            if (shown) color else color.copy(alpha = OTHER_ROUTE_RING_ALPHA),
                    )
                }
            }
            externalProjectionLayers.forEach { layer ->
                // Another climber has lit this very climb: it is on the wall,
                // so the picture shows it lit, in their colour at full strength.
                val shown = currentPlacementSet.isEmpty() ||
                    layer.holds.orEmpty().mapTo(HashSet()) { it.placementId } == currentPlacementSet
                val color = Color(layer.color).let {
                    if (shown) it else it.copy(alpha = OTHER_ROUTE_RING_ALPHA)
                }
                layer.holds.orEmpty().forEach { hold ->
                    put(hold.placementId, get(hold.placementId).orEmpty() + color)
                }
            }
        }
    }
    val measuredHoldLabels = rememberMeasuredHoldLabels(holdLabels)
    val currentClimbIsLayered = projectionLayers.any { layer ->
        layer.holds.mapTo(HashSet()) { it.placementId } == currentPlacementSet
    } || (currentPlacementSet.isNotEmpty() && externalProjectionLayers.any { layer ->
        layer.holds.orEmpty().mapTo(HashSet()) { it.placementId } == currentPlacementSet
    })

    val brand = boardSize?.boardBrand ?: BoardBrand.KILTER
    val isQuantum = brand == BoardBrand.QUANTUM
    val quantumModel = if (isQuantum) {
        boardSize?.id?.let(QuantumBoardModel::fromProductSizeId)
            ?: boardImages.firstOrNull()?.layoutId?.let(QuantumBoardModel::fromLayoutId)
    } else null
    val compactQuantumPhone = configuration.screenWidthDp < 360
    val quantumTablet = configuration.smallestScreenWidthDp >= 600
    val edgeLeft = boardSize?.edgeLeft?.toFloat() ?: 0f
    val edgeRight = boardSize?.edgeRight?.toFloat() ?: 144f
    val edgeBottom = boardSize?.edgeBottom?.toFloat() ?: 0f
    val edgeTop = boardSize?.edgeTop?.toFloat() ?: 156f
    val boardWidth = edgeRight - edgeLeft
    val boardHeight = edgeTop - edgeBottom
    val aspectRatio = if (isQuantum) 1f else boardWidth / boardHeight

    val sizeId = boardSize?.id ?: 10L
    // Kilter's bundled set is enumerated; the other Aurora-family boards
    // attempt-and-fallback — the asset is present for listed sizes, and a miss
    // decodes to null (placements-only), never a crash or a blank lock-up.
    val hasBundledImage = when {
        brand == BoardBrand.KILTER -> sizeId in BUNDLED_BOARD_SIZES
        brand.usesAuroraProtocol || isQuantum -> true
        // Composed from the hold photos (board_images/shinywall); a missing
        // file falls back to the dots like any other brand.
        brand == BoardBrand.SHINYWALL -> true
        else -> false
    }
    // The active layout (from the size's set images) picks the layout-specific
    // composite — Tension TB2 Mirror vs Spray share a size but not their holds.
    val layoutId = boardImages.firstOrNull()?.layoutId
    val boardImageCandidates = boardImageCandidatePaths(brand, sizeId, layoutId)
    val boardImagePath = boardImageCandidates.first()

    // Two-finger zoom/pan state. Kept at composable scope so taps in the
    // child pointerInput can inverse-transform their positions to canvas
    // space — the touch grid stays accurate at any zoom level.
    var zoomScale by remember { mutableStateOf(1f) }
    var zoomOffset by remember { mutableStateOf(Offset.Zero) }
    val zoomState by rememberUpdatedState(zoomScale to zoomOffset)

    val currentPaint by rememberUpdatedState(onPaint)
    val currentPaintStart by rememberUpdatedState(onPaintStart)
    val currentPaintEnd by rememberUpdatedState(onPaintEnd)
    val zoomModifier: Modifier = if (onPaint != null) {
        Modifier.pointerInput(placements, boardSize) {
            detectPaintGestures(
                hit = { screen ->
                    val pivot = Offset(size.width / 2f, size.height / 2f)
                    val pos = (screen - pivot - zoomOffset) / zoomScale + pivot
                    val xs = size.width.toFloat() / boardWidth
                    val ys = size.height.toFloat() / boardHeight
                    val radius = quantumModel?.let { quantumHitRadiusDp(it).dp.toPx() }
                        ?: boardMarkerScale(brand, xs, boardWidth) * 6f
                    placements.values.map { p ->
                        val point = quantumModel?.let {
                            quantumBoardPoint(it, p.x, p.y, size.width.toFloat(), compactQuantumPhone, quantumTablet)
                                .let { point -> Offset(point.x, point.y) }
                        } ?: Offset((p.x - edgeLeft) * xs, size.height - (p.y - edgeBottom) * ys)
                        p.placementId.toInt() to (point - pos).getDistance()
                    }.minByOrNull { it.second }?.takeIf { it.second <= radius }?.first
                },
                begin = { currentPaintStart() },
                paint = { currentPaint?.invoke(it) },
                end = { currentPaintEnd() },
                transform = { scale, pan ->
                    zoomScale = (zoomScale * scale).coerceIn(1f, 4f)
                    zoomOffset = if (zoomScale <= 1.001f) Offset.Zero else zoomOffset + pan
                },
            )
        }
    } else if (allowZoom) {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.count { it.pressed }
                    if (pressed >= 2) {
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        if (zoom != 1f) {
                            zoomScale = (zoomScale * zoom).coerceIn(1f, 4f)
                        }
                        if (pan != Offset.Zero) {
                            zoomOffset += pan
                        }
                        // Reset translation when fully zoomed out so the
                        // board snaps back to its centered home position.
                        if (zoomScale <= 1.001f) zoomOffset = Offset.Zero
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
    } else Modifier

    Card(
        // Keep the aspect constraint at the component boundary. An inner
        // fillMaxWidth().aspectRatio(...) can exceed a height-constrained
        // detail viewport and be clipped vertically instead of fitting.
        modifier = modifier.aspectRatio(aspectRatio),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(zoomModifier)
        ) {
            // Layer 1: Board image — loaded from bundled WebP asset
            val assetManager = context.assets
            var boardBitmap by remember(boardImagePath) {
                mutableStateOf(if (hasBundledImage) BoardImageCache.get(boardImagePath) else null)
            }
            if (hasBundledImage) {
                LaunchedEffect(boardImagePath) {
                    if (boardBitmap == null) {
                        boardBitmap = BoardImageCache.getOrDecode(boardImageCandidates, assetManager)
                    }
                }
            }

            // graphicsLayer applies the zoom/pan transform to both the
            // board photo and the holds canvas so they stay aligned.
            val zoomLayer: Modifier = if (allowZoom) {
                Modifier.graphicsLayer(
                    scaleX = zoomScale,
                    scaleY = zoomScale,
                    translationX = zoomOffset.x,
                    translationY = zoomOffset.y,
                )
            } else Modifier

            boardBitmap?.let { bitmap ->
                Image(
                    bitmap = bitmap,
                    contentDescription = stringResource(R.string.cd_board_image),
                    modifier = Modifier.fillMaxSize().then(zoomLayer),
                    contentScale = ContentScale.Fit
                )
            }

            // Layer 3+4+5: Heatmap + holds + selection overlay
            val currentFrameSet = remember(currentFrameHolds) {
                currentFrameHolds?.map { it.placementId }?.toSet()
            }
            // On a board photo (no transparency) the rings take the bright orange in both themes.
            // Hold pictures without a backdrop sit on the card, where the theme's orange reads.
            val selectedColor = if (boardBitmap?.hasAlpha == false) BrandOrange else OrangeAccent

            // Drag-preview state: hold ID highlighted during long-press drag
            var dragPreviewHoldId by remember { mutableStateOf<Int?>(null) }
            // Origin hold being moved (hide its selection circle during drag)
            var dragOriginHoldId by remember { mutableStateOf<Int?>(null) }
            // Keep fresh reference to selectedHolds for gesture coroutine
            val currentSelectedHolds by rememberUpdatedState(selectedHolds)

            // Live zone-drag preview (board coordinate space)
            var dragZone by remember { mutableStateOf<BoardZone?>(null) }

            // Touch handler (only when interactive)
            val touchModifier = if (zoneSelectMode && onZoneSelected != null) {
                Modifier.pointerInput(zoneSelectMode, boardSize) {
                    val toCanvasSpace: (Offset) -> Offset = { screen ->
                        val (s, off) = zoomState
                        if (!allowZoom || s == 1f) {
                            screen
                        } else {
                            val pivotX = size.width / 2f
                            val pivotY = size.height / 2f
                            Offset(
                                x = (screen.x - pivotX - off.x) / s + pivotX,
                                y = (screen.y - pivotY - off.y) / s + pivotY,
                            )
                        }
                    }
                    // Canvas position → board placement coordinates
                    val toZone: (Offset, Offset) -> BoardZone = { a, b ->
                        val xS = size.width.toFloat() / boardWidth
                        val yS = size.height.toFloat() / boardHeight
                        val ax = (a.x / xS + edgeLeft).toLong()
                        val ay = ((size.height - a.y) / yS + edgeBottom).toLong()
                        val bx = (b.x / xS + edgeLeft).toLong()
                        val by = ((size.height - b.y) / yS + edgeBottom).toLong()
                        BoardZoneFilter.zoneFromCorners(ax, ay, bx, by)
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val start = toCanvasSpace(down.position)
                        var current = start
                        do {
                            val event = awaitPointerEvent()
                            // Hand off to zoom/pan on a second finger.
                            if (event.changes.count { it.pressed } >= 2) {
                                dragZone = null
                                return@awaitEachGesture
                            }
                            event.changes.forEach { it.consume() }
                            event.changes.firstOrNull()?.let { current = toCanvasSpace(it.position) }
                            dragZone = toZone(start, current)
                        } while (event.changes.any { it.pressed })
                        val moved = (current - start).getDistance() > viewConfiguration.touchSlop * 2
                        val result = toZone(start, current)
                        dragZone = null
                        if (moved) onZoneSelected(result)
                    }
                }
            } else if (onHoldTapped != null) {
                Modifier.pointerInput(placements, boardSize) {
                    // Inverse the screen-space tap by the active zoom/pan
                    // transform so findNearest works in canvas-space (which
                    // is where the placements live). Pivot defaults to the
                    // center of the composable for graphicsLayer.
                    val toCanvasSpace: (Offset) -> Offset = { screen ->
                        val (s, off) = zoomState
                        if (!allowZoom || s == 1f) {
                            screen
                        } else {
                            val pivotX = size.width / 2f
                            val pivotY = size.height / 2f
                            Offset(
                                x = (screen.x - pivotX - off.x) / s + pivotX,
                                y = (screen.y - pivotY - off.y) / s + pivotY,
                            )
                        }
                    }
                    val findNearest: (Offset) -> Int? = { offset ->
                        val pos = toCanvasSpace(offset)
                        val xS = size.width.toFloat() / boardWidth
                        val yS = size.height.toFloat() / boardHeight
                        val tapRadius = quantumModel?.let { quantumHitRadiusDp(it).dp.toPx() }
                            ?: boardMarkerScale(brand, xS, boardWidth) * 6f
                        var nearest: Int? = null
                        var nearestDist = Float.MAX_VALUE
                        placements.values.forEach { placement ->
                            val point = quantumModel?.let {
                                quantumBoardPoint(
                                    model = it,
                                    sourceXMilli = placement.x,
                                    sourceYMilli = placement.y,
                                    boardPixels = size.width.toFloat(),
                                    compactPhone = compactQuantumPhone,
                                    tablet = quantumTablet,
                                )
                            }
                            val px = point?.x ?: (placement.x.toFloat() - edgeLeft) * xS
                            val py = point?.y ?: size.height - (placement.y.toFloat() - edgeBottom) * yS
                            val dist = kotlin.math.sqrt(
                                (pos.x - px) * (pos.x - px) +
                                (pos.y - py) * (pos.y - py)
                            )
                            if (dist < tapRadius && dist < nearestDist) {
                                nearestDist = dist
                                nearest = placement.placementId.toInt()
                            }
                        }
                        nearest
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val upOrNull = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            waitForUpOrCancellation()
                        }

                        if (upOrNull != null) {
                            // Short tap → toggle hold.
                            findNearest(down.position)?.let { onHoldTapped(it) }
                        } else {
                            // Long press → show preview, allow drag
                            val originHold = findNearest(down.position)
                            val isMoving = originHold != null && originHold in currentSelectedHolds
                            var currentHold = originHold
                            dragPreviewHoldId = currentHold
                            if (isMoving) dragOriginHoldId = originHold

                            do {
                                val event = awaitPointerEvent()
                                // Hand off to the zoom/pan handler if a
                                // second finger lands during the drag.
                                if (event.changes.count { it.pressed } >= 2) {
                                    dragPreviewHoldId = null
                                    dragOriginHoldId = null
                                    return@awaitEachGesture
                                }
                                event.changes.forEach { it.consume() }
                                val pos = event.changes.firstOrNull()?.position ?: break
                                val newHold = findNearest(pos)
                                if (newHold != null) currentHold = newHold
                                dragPreviewHoldId = currentHold
                            } while (event.changes.any { it.pressed })

                            if (isMoving && currentHold != null && currentHold != originHold) {
                                // Move: prefer the atomic onHoldMoved callback when
                                // the host supplies one (editor mode). Without it,
                                // fall back to two-tap-cycle which only works
                                // sensibly for the legacy non-editor browse case.
                                if (onHoldMoved != null) {
                                    onHoldMoved(originHold!!, currentHold)
                                } else {
                                    onHoldTapped(originHold!!)
                                    onHoldTapped(currentHold)
                                }
                            } else if (!isMoving && currentHold != null) {
                                // New selection
                                onHoldTapped(currentHold)
                            }
                            // If moving but released on same hold → no change
                            dragPreviewHoldId = null
                            dragOriginHoldId = null
                        }
                    }
                }
            } else Modifier

            Canvas(modifier = Modifier.fillMaxSize().then(touchModifier).then(zoomLayer)) {
                if (placements.isEmpty()) return@Canvas

                val xScale = size.width / boardWidth
                val yScale = size.height / boardHeight
                // eWalls uses a fixed 20dp diode and 4dp border. Other boards
                // retain the historical coordinate-relative CruxCoach sizes.
                val markerScale = if (quantumModel != null) {
                    (QUANTUM_DIODE_DIAMETER_DP / 8f).dp.toPx()
                } else {
                    boardMarkerScale(brand, xScale, boardWidth)
                }

                // Zone-box overlay: below the hold circles so selections stay
                // readable on top. Live drag preview wins over the committed
                // zone. Padded by one hold radius so the boundary holds sit
                // visually inside the rectangle.
                val zoneToDraw = dragZone ?: zone
                if (zoneToDraw != null) {
                    val pad = markerScale * 5f
                    val quantumCorners = quantumModel?.let { model ->
                        listOf(
                            quantumBoardPoint(model, zoneToDraw.minX, zoneToDraw.minY, size.width, compactQuantumPhone, quantumTablet),
                            quantumBoardPoint(model, zoneToDraw.minX, zoneToDraw.maxY, size.width, compactQuantumPhone, quantumTablet),
                            quantumBoardPoint(model, zoneToDraw.maxX, zoneToDraw.minY, size.width, compactQuantumPhone, quantumTablet),
                            quantumBoardPoint(model, zoneToDraw.maxX, zoneToDraw.maxY, size.width, compactQuantumPhone, quantumTablet),
                        )
                    }
                    val left = (quantumCorners?.minOf { it.x }
                        ?: (zoneToDraw.minX.toFloat() - edgeLeft) * xScale).minus(pad).coerceAtLeast(0f)
                    val right = (quantumCorners?.maxOf { it.x }
                        ?: (zoneToDraw.maxX.toFloat() - edgeLeft) * xScale).plus(pad).coerceAtMost(size.width)
                    val top = (quantumCorners?.minOf { it.y }
                        ?: size.height - (zoneToDraw.maxY.toFloat() - edgeBottom) * yScale).minus(pad).coerceAtLeast(0f)
                    val bottom = (quantumCorners?.maxOf { it.y }
                        ?: size.height - (zoneToDraw.minY.toFloat() - edgeBottom) * yScale).plus(pad).coerceAtMost(size.height)
                    drawRect(
                        color = selectedColor.copy(alpha = 0.15f),
                        topLeft = Offset(left, top),
                        size = androidx.compose.ui.geometry.Size(right - left, bottom - top)
                    )
                    drawRect(
                        color = selectedColor,
                        topLeft = Offset(left, top),
                        size = androidx.compose.ui.geometry.Size(right - left, bottom - top),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
                placements.values.forEach { placement ->
                    val point = paintBoardPoint(placement, size, edgeLeft, edgeBottom,
                        boardWidth, boardHeight, quantumModel, compactQuantumPhone, quantumTablet)
                    val px = point.x
                    val py = point.y

                    if (px !in 0f..size.width || py !in 0f..size.height) return@forEach

                    val pid = placement.placementId.toInt()

                    // Layer 2.5: Mounting-hole grid — a faint dot at every
                    // placement so a board WITHOUT a bundled composite still
                    // reads as a full surface instead of a few floating holds.
                    // When the composite is present it already shows every
                    // hold, so the dots would just be noise — skip them.
                    if (boardBitmap == null) {
                        drawCircle(
                            color = MountingDotColor,
                            radius = markerScale * 1.25f,
                            center = Offset(px, py),
                            style = Fill,
                        )
                    }

                    // Layer 3: Heatmap markers — small tinted dots that
                    // hint at popularity without obscuring the hold image.
                    // Skip very faint placements so the board doesn't get
                    // washed out by every climb that ever used the layout.
                    if (heatmapData != null) {
                        val intensity = heatmapData[pid]
                        if (intensity != null && intensity >= 0.15f) {
                            val heatColor = heatmapColor(intensity)
                            drawBoardColorOverlay(Offset(px, py), markerScale, heatColor, intensity)
                        }
                    }

                    paintColors[pid]?.let { color ->
                        drawBoardColorOverlay(Offset(px, py), markerScale, rgb332ToComposeColor(color))
                    }
                    // A climb lit beside this one. A hold both need belongs to this
                    // picture's climb; the ring of [blockedPlacements] names the other.
                    litHolds[pid]?.takeIf { pid !in activeHoldMap }?.let { color ->
                        val radius = markerScale * 4f * if (pid in litFeet) FOOT_RING_SCALE else 1f
                        val mark = litMarks[pid]?.copy(alpha = color.alpha)
                        drawHoldRing(Offset(px, py), mark ?: color, radius, markerScale * 1.2f)
                        if (mark != null) drawMarkedClimb(Offset(px, py), color, markerScale)
                    }
                    // Layer 4: Active hold circles (existing behavior — colored ring).
                    if (holds.isNotEmpty() && !(quantumModel != null && currentClimbIsLayered)) {
                        val activeHold = activeHoldMap[pid]
                        if (activeHold != null) {
                            val alpha = if (previewMode && currentFrameSet != null) {
                                if (activeHold.placementId in currentFrameSet) 1.0f else 0.3f
                            } else 1.0f
                            // Drag origin hold is hidden during a long-press move.
                            val skip = solidHoldFill && pid == dragOriginHoldId
                            val mark = litMarks[pid].takeIf { unlitHoldColor != null }
                            if (!skip) drawActiveHold(
                                px,
                                py,
                                activeHold.roleId,
                                markerScale,
                                ledColors,
                                alpha,
                                strokeWidth = if (quantumModel != null) {
                                    QUANTUM_DIODE_STROKE_DP.dp.toPx()
                                } else {
                                    markerScale * 1.2f
                                },
                                oneColor = mark ?: unlitHoldColor,
                            )
                            if (!skip && mark != null && unlitHoldColor != null) {
                                drawMarkedClimb(Offset(px, py), unlitHoldColor.copy(alpha = alpha), markerScale)
                            }
                        }
                    }

                    // Physical multi-climb overlay. A shared hold is a ring
                    // split into one equal segment per layer, preserving every
                    // climber's identity even for colour-blind users who use
                    // the numbered rack directly below the board.
                    if (quantumModel != null) {
                        val colors = layerColorsByPlacement[pid].orEmpty().distinct()
                        if (colors.isNotEmpty()) {
                            val radius = markerScale * 4f
                            val stroke = QUANTUM_DIODE_STROKE_DP.dp.toPx()
                            val sweep = 360f / colors.size
                            val segment = sweep - if (colors.size > 1) 3f else 0f
                            // The same dark halo as a role ring, per segment so
                            // the gaps between layers stay open.
                            colors.indices.forEach { index ->
                                drawArc(
                                    color = RingHaloColor.copy(alpha = RingHaloColor.alpha * colors[index].alpha),
                                    startAngle = -90f + index * sweep,
                                    sweepAngle = segment,
                                    useCenter = false,
                                    topLeft = Offset(px - radius, py - radius),
                                    size = Size(radius * 2, radius * 2),
                                    style = Stroke(width = stroke + RING_HALO_EXTRA_DP.dp.toPx()),
                                )
                            }
                            colors.forEachIndexed { index, color ->
                                drawArc(
                                    color = color,
                                    startAngle = -90f + index * sweep,
                                    sweepAngle = segment,
                                    useCenter = false,
                                    topLeft = Offset(px - radius, py - radius),
                                    size = Size(radius * 2, radius * 2),
                                    style = Stroke(width = stroke),
                                )
                            }
                        }
                    }

                    // A hold of this climb that another lit route holds: that
                    // route's colour around it, at full strength.
                    blockedPlacements[pid]?.let { argb ->
                        val radius = markerScale * 4f * 1.6f
                        val stroke = if (quantumModel != null) QUANTUM_DIODE_STROKE_DP.dp.toPx() else markerScale * 1.2f
                        drawCircle(
                            color = RingHaloColor,
                            radius = radius,
                            center = Offset(px, py),
                            style = Stroke(width = stroke + RING_HALO_EXTRA_DP.dp.toPx()),
                        )
                        drawCircle(
                            color = Color(argb),
                            radius = radius,
                            center = Offset(px, py),
                            style = Stroke(width = stroke),
                        )
                    }

                    // Layer 5: Selected hold highlight (thick orange ring + filled dot).
                    // Suppressed in `solidHoldFill` (editor) mode — the role-color disc
                    // already conveys "this hold is selected" without an extra overlay.
                    // Hide origin hold during move-drag regardless (it's being relocated).
                    if (!solidHoldFill && pid in selectedHolds && pid != dragOriginHoldId) {
                        drawCircle(
                            color = selectedColor,
                            radius = markerScale * 5f,
                            center = Offset(px, py),
                            style = Stroke(width = markerScale * 1.2f)
                        )
                        drawCircle(
                            color = selectedColor.copy(alpha = 0.4f),
                            radius = markerScale * 3f,
                            center = Offset(px, py),
                            style = Fill
                        )
                    }

                    // Layer 6: Long-press drag preview. In editor mode, show
                    // the role-color of the hold being moved as a translucent
                    // disc at the drop target — gives the user a "where will
                    // it land + with which role" cue without orange noise.
                    // In legacy mode (browse), keep the orange indicator.
                    if (dragPreviewHoldId == pid) {
                        if (solidHoldFill && dragOriginHoldId != null) {
                            val movingRole = activeHoldMap[dragOriginHoldId!!]?.roleId
                            val previewColor = movingRole
                                ?.let { holdColorForRole(it, ledColors) }
                                ?: selectedColor
                            drawCircle(
                                color = previewColor.copy(alpha = 0.55f),
                                radius = markerScale * 5f,
                                center = Offset(px, py),
                                style = Fill,
                            )
                        } else {
                            drawCircle(
                                color = selectedColor,
                                radius = markerScale * 6f,
                                center = Offset(px, py),
                                style = Stroke(width = markerScale * 1.5f)
                            )
                            drawCircle(
                                color = selectedColor.copy(alpha = 0.3f),
                                radius = markerScale * 4f,
                                center = Offset(px, py),
                                style = Fill
                            )
                        }
                    }
                }
                // Layer 7: words at holds, over every ring. Each goes to the
                // side of its hold where it covers no ring of the routes shown.
                if (measuredHoldLabels.isNotEmpty()) {
                    val rings = (activeHoldMap.keys + layerColorsByPlacement.keys + litHolds.keys).mapNotNull { pid ->
                        placements[pid]?.let { placement ->
                            pid to paintBoardPoint(placement, size, edgeLeft, edgeBottom,
                                boardWidth, boardHeight, quantumModel, compactQuantumPhone, quantumTablet)
                        }
                    }
                    val stroke = if (quantumModel != null) QUANTUM_DIODE_STROKE_DP.dp.toPx() else markerScale * 1.2f
                    drawHoldLabels(measuredHoldLabels, rings.toMap(), markerScale * 4f + stroke)
                }
            }

            // Hold positions arrive with the board's catalogue. Community
            // climbs stay listed without it, and their wall used to render
            // empty, as if the climb had no holds. The short wait keeps the
            // note from flashing while the layout is still being read.
            if (placements.isEmpty() && holds.isNotEmpty()) {
                val showNote by produceState(false) {
                    delay(MISSING_LAYOUT_NOTE_DELAY_MS)
                    value = true
                }
                if (showNote) {
                    Text(
                        stringResource(R.string.board_holds_need_catalogue),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                            .background(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                                RoundedCornerShape(8.dp),
                            )
                            .padding(12.dp),
                    )
                }
            }
        }
    }
}

/** Whose start or top it is: the climb's colour inside the ring that has the wall's. */
private fun DrawScope.drawMarkedClimb(center: Offset, color: Color, xScale: Float) =
    drawHoldRing(center, color, xScale * 4f * MARKED_CLIMB_SCALE, xScale * 0.8f)

internal const val MARKED_CLIMB_SCALE = 0.6f

/** A foot hold where the ring's colour does not say so. */
private const val FOOT_RING_SCALE = 0.68f

/**
 * Draw an active hold — climbdex-style colored ring with a transparent
 * fill so the board image shows through. The role colour itself is the
 * "selected" affordance; in editor mode the orange selection ring overlay
 * (Layer 5) is suppressed via `solidHoldFill = true` on the parent.
 */
private fun DrawScope.drawActiveHold(
    x: Float,
    y: Float,
    roleId: Int,
    xScale: Float,
    ledColors: LedHoldColors,
    alpha: Float = 1.0f,
    strokeWidth: Float = xScale * 1.2f,
    /** Instead of the role's colour. */
    oneColor: Color? = null,
) {
    val color = (oneColor ?: holdColorForRole(roleId, ledColors)).copy(alpha = alpha)
    // Without role colours a foot hold is told by its size: a smaller ring.
    val foot = oneColor != null && HoldRole.roleClass(roleId) == HoldRole.FOOT
    val radius = xScale * 4f * if (foot) FOOT_RING_SCALE else 1f
    // Dark halo first, slightly wider than the ring at the same centre and
    // radius: a white or light ring (Quantum's start) stays visible on the
    // white S Fitness / Belay pictures, and every colour gains contrast on a
    // busy photo. Drawing only, so tap areas and layout are untouched.
    drawCircle(
        color = RingHaloColor.copy(alpha = RingHaloColor.alpha * alpha),
        radius = radius,
        center = Offset(x, y),
        style = Stroke(width = strokeWidth + RING_HALO_EXTRA_DP.dp.toPx()),
    )
    drawCircle(
        color = color,
        radius = radius,
        center = Offset(x, y),
        style = Stroke(width = strokeWidth),
    )
}

/** A word at a hold, on a tag in the colour of the hold's role. [above]: the side tried
 *  first (a top reads from above, a start from below). */
internal data class BoardHoldLabel(
    val text: String,
    val above: Boolean,
    val background: Color,
    val content: Color,
)

/**
 * "START" at the start holds and "TOP" at the finish holds of [holds].
 *
 * A Quantum board lights a route in one colour as soon as a second route is on
 * the wall, and then nothing on it tells a start from a finish. The picture
 * still can, and a word does it also for a climber who cannot tell the white
 * and red rings of a route that is alone from its layer colour.
 */
@Composable
internal fun startFinishHoldLabels(holds: List<BoardHold>): Map<Int, BoardHoldLabel> {
    val start = stringResource(R.string.board_hold_label_start)
    val finish = stringResource(R.string.board_hold_label_finish)
    return remember(holds, start, finish) {
        buildMap {
            holds.forEach { hold ->
                when (HoldRole.roleClass(hold.roleId)) {
                    // White and red: the colours a Quantum start and top have
                    // on the wall and in the picture when the route is alone.
                    HoldRole.START -> put(
                        hold.placementId,
                        BoardHoldLabel(start, above = false, background = Color.White, content = Color(0xFF10131A)),
                    )
                    HoldRole.FINISH -> put(
                        hold.placementId,
                        BoardHoldLabel(finish, above = true, background = Color(0xFFE5202A), content = Color.White),
                    )
                }
            }
        }
    }
}

private val HoldLabelStyle = TextStyle(
    color = Color.White,
    fontSize = 8.sp,
    fontWeight = FontWeight.Bold,
    letterSpacing = 0.4.sp,
)

/**
 * Groups labelled holds that carry the same word and lie within [reach] of one
 * another (chained: a row of three is one group), in the order given. Each
 * entry is placement, word, centre; each group lists its placements.
 */
internal fun groupNeighbouringLabels(
    labelled: List<Triple<Int, String, Offset>>,
    reach: Float,
): List<List<Int>> {
    val groups = mutableListOf<MutableList<Triple<Int, String, Offset>>>()
    labelled.forEach { hold ->
        val near = groups.filter { group ->
            group.first().second == hold.second && group.any { (it.third - hold.third).getDistance() <= reach }
        }
        if (near.isEmpty()) {
            groups += mutableListOf(hold)
        } else {
            // The hold may bridge two groups that were apart until now.
            val merged = near.first()
            near.drop(1).forEach { other ->
                merged += other
                groups.remove(other)
            }
            merged += hold
        }
    }
    return groups.map { group -> group.map { it.first } }
}

/**
 * The words of [labels] at their holds. [rings] are the centres of every ring in the
 * picture: each word goes to the side of its hold where it covers none of them.
 */
internal fun DrawScope.drawHoldLabels(
    labels: Map<Int, Pair<BoardHoldLabel, TextLayoutResult>>,
    rings: Map<Int, Offset>,
    ringRadius: Float,
) {
    val placed = mutableListOf<Rect>()
    // Holds side by side that carry the same word (two start holds for two hands)
    // get it once, for the pair.
    val groups = groupNeighbouringLabels(
        labelled = labels.mapNotNull { (pid, labelled) -> rings[pid]?.let { Triple(pid, labelled.first.text, it) } },
        reach = ringRadius * 3f,
    )
    groups.forEach { members ->
        val (label, layout) = labels.getValue(members.first())
        val points = members.mapNotNull(rings::get)
        placed += drawHoldLabel(
            background = label.background,
            anchor = Rect(
                left = points.minOf { it.x } - ringRadius,
                top = points.minOf { it.y } - ringRadius,
                right = points.maxOf { it.x } + ringRadius,
                bottom = points.maxOf { it.y } + ringRadius,
            ),
            layout = layout,
            above = label.above,
            otherRings = rings.filter { it.key !in members }.map { it.value },
            ringRadius = ringRadius,
            placedLabels = placed,
        )
    }
}

/** [holdLabels] with their text laid out, for [drawHoldLabels]. */
@Composable
internal fun rememberMeasuredHoldLabels(
    holdLabels: Map<Int, BoardHoldLabel>,
): Map<Int, Pair<BoardHoldLabel, TextLayoutResult>> {
    val measurer = rememberTextMeasurer()
    return remember(holdLabels, measurer) {
        holdLabels.mapValues { (_, label) ->
            label to measurer.measure(label.text, HoldLabelStyle.copy(color = label.content))
        }
    }
}

/** A ring in [color] on the dark halo every hold ring has. */
private fun DrawScope.drawHoldRing(center: Offset, color: Color, radius: Float, strokeWidth: Float) {
    drawCircle(RingHaloColor.copy(alpha = RingHaloColor.alpha * color.alpha), radius, center, style = Stroke(width = strokeWidth + RING_HALO_EXTRA_DP.dp.toPx()))
    drawCircle(color, radius, center, style = Stroke(width = strokeWidth))
}

/** How strongly a route that is not the picture's own climb is drawn. */
private const val OTHER_ROUTE_RING_ALPHA = 0.45f

/**
 * Draws a word on a dark tag next to its ring(s) and returns the tag's
 * rectangle. Of the four sides the first is taken that stays on the picture
 * and covers neither another ring of the routes shown nor an earlier tag;
 * with none free, the preferred side that stays on the picture.
 */
private fun DrawScope.drawHoldLabel(
    background: Color,
    /** The ring, or the rings of holds side by side, the word belongs to. */
    anchor: Rect,
    layout: TextLayoutResult,
    above: Boolean,
    ringRadius: Float,
    otherRings: List<Offset>,
    placedLabels: List<Rect>,
): Rect {
    val padH = 3.dp.toPx()
    val padV = 1.dp.toPx()
    val gap = 2.dp.toPx()
    val w = layout.size.width + 2 * padH
    val h = layout.size.height + 2 * padV
    val below = Offset(anchor.center.x - w / 2, anchor.bottom + gap)
    val over = Offset(anchor.center.x - w / 2, anchor.top - gap - h)
    val right = Offset(anchor.right + gap, anchor.center.y - h / 2)
    val left = Offset(anchor.left - gap - w, anchor.center.y - h / 2)
    val sides = if (above) listOf(over, right, left, below) else listOf(below, right, left, over)
    fun rect(topLeft: Offset) = Rect(topLeft, Size(w, h))
    fun onPicture(r: Rect) = r.left >= 0f && r.top >= 0f && r.right <= size.width && r.bottom <= size.height
    fun free(r: Rect) = placedLabels.none { it.overlaps(r) } &&
        otherRings.none { ring -> r.inflate(ringRadius).contains(ring) }
    val candidates = sides.map(::rect)
    val tag = candidates.firstOrNull { onPicture(it) && free(it) }
        ?: candidates.firstOrNull(::onPicture)
        ?: candidates.first()
    val corner = CornerRadius(3.dp.toPx())
    drawRoundRect(color = background, topLeft = tag.topLeft, size = tag.size, cornerRadius = corner)
    // The same dark edge as the rings: a white tag stays a tag on the white
    // S Fitness and Belay pictures.
    drawRoundRect(
        color = RingHaloColor,
        topLeft = tag.topLeft,
        size = tag.size,
        cornerRadius = corner,
        style = Stroke(width = 1.dp.toPx()),
    )
    drawText(layout, topLeft = tag.topLeft + Offset(padH, padV))
    return tag
}

/** Underlay of every hold ring: black at half opacity, [RING_HALO_EXTRA_DP] wider than the ring. */
private val RingHaloColor = Color.Black.copy(alpha = 0.5f)
private const val RING_HALO_EXTRA_DP = 1.75f

/** Resolve hold color from user's LED settings via RGB332 palette. */
private fun holdColorForRole(roleId: Int, ledColors: LedHoldColors): Color {
    return rgb332ToComposeColor(ledColors.colorForRole(roleId))
}

/** Map normalized intensity (0..1) to heatmap color gradient. */
private fun heatmapColor(intensity: Float): Color {
    val idx = (intensity * (HEATMAP_COLORS.size - 1)).toInt().coerceIn(0, HEATMAP_COLORS.size - 1)
    return HEATMAP_COLORS[idx]
}
