package com.cruxcoach.android.ui.board

import android.os.SystemClock
import androidx.annotation.ColorInt
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import kotlinx.coroutines.delay

/** Dark content on the four wall colours: all of them are bright. */
private val OnWallColour = Color(0xFF10131A)

/** A dark rim keeps the bright wall colours readable on a light surface. */
private val WallColourRim = Color.Black.copy(alpha = 0.45f)

/** Below this many seconds a route's dot blinks: it is about to go off. */
private const val LOW_SECONDS = 120

/** Smaller than this a dot no longer shows its ring and its mark. */
private val MIN_DOT = 16.dp

/** The dashed dot after the lit ones: a colour the plus has ready, or a climb that waits. */
internal data class QuantumWallGhost(
    /** Null while no colour is free (a climb waiting for a place). */
    @ColorInt val color: Int?,
    val waiting: Boolean,
)

/** "12:05" for a countdown; hours are not expected on a wall that plays 31 minutes. */
internal fun quantumWallTime(seconds: Int): String {
    val s = seconds.coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/**
 * Counts [seconds] down between two route lists (the wall is asked every ten
 * seconds), so a time on screen moves like a clock and not in jumps.
 */
@Composable
internal fun rememberQuantumCountdown(seconds: Int?, asOfElapsedMs: Long? = null): Int? {
    if (seconds == null) return null
    if (asOfElapsedMs != null) {
        // [seconds] was true at [asOfElapsedMs]: every place that shows the time
        // counts from that one moment, whenever it comes on screen.
        var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(1000)
                now = SystemClock.elapsedRealtime()
            }
        }
        return (seconds - ((now - asOfElapsedMs) / 1000L)).coerceIn(0L, seconds.toLong()).toInt()
    }
    var elapsed by remember(seconds) { mutableIntStateOf(0) }
    LaunchedEffect(seconds) {
        while (elapsed < seconds) {
            delay(1000)
            elapsed++
        }
    }
    return (seconds - elapsed).coerceAtLeast(0)
}

/**
 * Every lit route as a dot in its wall colour, in the climb page's title row.
 *
 * The ring around a dot is its remaining play time. A person marks another
 * climber's route, a question mark one that is not in the catalogue, a larger
 * dot the climb on the page, a bar under a dot the route the lamp replaces
 * next. The whole strip is one tap target and opens the overview: single dots
 * are too small to aim at with chalky fingers.
 */
@Composable
internal fun QuantumWallDotStrip(
    dots: List<QuantumWallDot>,
    playSeconds: Int,
    ghost: QuantumWallGhost?,
    /** The route list is read live; otherwise the dots are the last known wall. */
    live: Boolean,
    /** The climb on the page waits: the routes in its way pulse. */
    waitingOnPage: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    /** When the dots' times were true, see [rememberQuantumCountdown]. */
    asOfElapsedMs: Long? = null,
) {
    if (dots.isEmpty() && ghost == null) return
    val unknown = stringResource(R.string.quantum_wall_unknown_route)
    val others = stringResource(R.string.cd_quantum_wall_other)
    val waitingLabel = stringResource(R.string.quantum_wall_row_waiting)
    val newColour = stringResource(R.string.cd_quantum_wall_new_colour)
    val description = buildList {
        add(stringResource(R.string.quantum_wall_title_short))
        dots.forEach { add((it.name ?: unknown) + if (it.own) "" else " ($others)") }
        ghost?.let { add(if (it.waiting) waitingLabel else newColour) }
    }.joinToString(", ")
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onOpen)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val count = dots.size + if (ghost != null) 1 else 0
        val gap = 4.dp
        val room = (maxWidth - 4.dp).coerceAtLeast(0.dp)
        // Never wider than the row has: a dot the layout has to squeeze is drawn as an oval.
        val widest = min(26.dp, room)
        val dotSize = ((room - gap * (count - 1)) / count).coerceIn(min(MIN_DOT, widest), widest)
        // A narrow phone leaves the title little room. The dots first move
        // together until they touch; where even that does not fit they become
        // one dot with a slice per route. Which routes they are is one tap away.
        val step = if (count > 1) min(dotSize + gap, (room - dotSize).coerceAtLeast(0.dp) / (count - 1)) else dotSize
        if (count > 1 && step < dotSize * 0.7f) {
            WallPie(
                colors = dots.map { Color(it.color) },
                ghost = ghost,
                size = widest,
                modifier = Modifier.padding(horizontal = 2.dp).alpha(if (live) 1f else 0.5f),
            )
            return@BoxWithConstraints
        }
        Row(
            modifier = Modifier.padding(horizontal = 2.dp).alpha(if (live) 1f else 0.5f),
            horizontalArrangement = Arrangement.spacedBy(step - dotSize),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            dots.forEachIndexed { index, dot ->
                Box(Modifier.zIndex((count - index).toFloat())) {
                    WallDot(dot, playSeconds, dotSize, pulse = waitingOnPage && dot.blocking, asOfElapsedMs = asOfElapsedMs)
                }
            }
            ghost?.let { WallGhostDot(it, dotSize) }
        }
    }
}

@Composable
private fun WallDot(dot: QuantumWallDot, playSeconds: Int, size: Dp, pulse: Boolean, asOfElapsedMs: Long? = null) {
    val color = Color(dot.color)
    val remaining = if (asOfElapsedMs != null) rememberQuantumCountdown(dot.remainingSeconds, asOfElapsedMs) else dot.remainingSeconds
    val fraction = remaining?.let { (it.toFloat() / playSeconds.coerceAtLeast(1)).coerceIn(0f, 1f) } ?: 1f
    val low = remaining != null && remaining < LOW_SECONDS
    val blink = if (low) {
        rememberInfiniteTransition(label = "low").animateFloat(
            initialValue = 1f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(tween(500), RepeatMode.Reverse),
            label = "low",
        ).value
    } else 1f
    val scale = if (pulse) {
        rememberInfiniteTransition(label = "blocking").animateFloat(
            initialValue = 1f,
            targetValue = 1.22f,
            animationSpec = infiniteRepeatable(tween(450), RepeatMode.Reverse),
            label = "blocking",
        ).value
    } else 1f
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val bar = MaterialTheme.colorScheme.onSurface
    Box(Modifier.size(size).scale(scale).alpha(blink), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 2.4.dp.toPx()
            val rim = 1.dp.toPx()
            val ringSize = Size(this.size.width - stroke - rim, this.size.height - stroke - rim)
            val ringTopLeft = Offset((stroke + rim) / 2, (stroke + rim) / 2)
            // No ring at all for a route whose time is not known: an empty ring would read as "over".
            if (remaining != null) drawArc(track, 0f, 360f, false, ringTopLeft, ringSize, style = Stroke(stroke))
            if (remaining != null && fraction > 0f) {
                drawArc(WallColourRim, -90f, 360f * fraction, false, ringTopLeft, ringSize, style = Stroke(stroke + rim))
                drawArc(color, -90f, 360f * fraction, false, ringTopLeft, ringSize, style = Stroke(stroke, cap = StrokeCap.Butt))
            }
            val disc = this.size.minDimension * when {
                dot.onPage -> 0.66f
                !dot.own -> 0.60f
                else -> 0.46f
            } / 2
            drawCircle(WallColourRim, disc + rim / 2)
            drawCircle(color, disc)
            if (dot.lampTarget) {
                val y = this.size.height + 3.5.dp.toPx()
                drawLine(
                    bar,
                    Offset(this.size.width * 0.2f, y),
                    Offset(this.size.width * 0.8f, y),
                    strokeWidth = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
        when {
            dot.unknown -> Text(
                "?",
                color = OnWallColour,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.42f).sp,
                lineHeight = (size.value * 0.42f).sp,
            )
            !dot.own -> Icon(
                Icons.Default.Person,
                contentDescription = null,
                tint = OnWallColour,
                modifier = Modifier.size(size * 0.46f),
            )
        }
    }
}

@Composable
private fun WallGhostDot(ghost: QuantumWallGhost, size: Dp) {
    val color = ghost.color?.let(::Color) ?: MaterialTheme.colorScheme.onSurfaceVariant
    val icon = MaterialTheme.colorScheme.onSurface
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 2.dp.toPx()
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
            val radius = (this.size.minDimension - stroke - 1.dp.toPx()) / 2
            drawCircle(WallColourRim, radius, style = Stroke(stroke + 1.dp.toPx(), pathEffect = dash))
            drawCircle(color, radius, style = Stroke(stroke, pathEffect = dash))
        }
        Icon(
            if (ghost.waiting) Icons.Default.Schedule else Icons.Default.Add,
            contentDescription = null,
            tint = icon,
            modifier = Modifier.size(size * 0.56f),
        )
    }
}

/** Every lit route as a slice of one dot, for a title row too narrow for a dot each. */
@Composable
private fun WallPie(colors: List<Color>, ghost: QuantumWallGhost?, size: Dp, modifier: Modifier = Modifier) {
    val glyph = MaterialTheme.colorScheme.onSurface
    val hub = MaterialTheme.colorScheme.surface
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val rim = 1.dp.toPx()
            drawCircle(WallColourRim, this.size.minDimension / 2)
            val inner = Size(this.size.width - 2 * rim, this.size.height - 2 * rim)
            if (colors.isEmpty()) {
                drawCircle(hub, this.size.minDimension / 2 - rim)
            } else {
                val sweep = 360f / colors.size
                colors.forEachIndexed { index, color ->
                    drawArc(color, -90f + index * sweep, sweep, useCenter = true, topLeft = Offset(rim, rim), size = inner)
                }
                // Dark lines between the slices, so two bright colours do not run together.
                if (colors.size > 1) colors.indices.forEach { index ->
                    val angle = Math.toRadians((-90.0 + index * sweep))
                    val radius = this.size.minDimension / 2
                    drawLine(
                        WallColourRim.copy(alpha = 0.8f),
                        center,
                        Offset(center.x + radius * kotlin.math.cos(angle).toFloat(), center.y + radius * kotlin.math.sin(angle).toFloat()),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                }
            }
            if (ghost != null) drawCircle(hub, this.size.minDimension * 0.29f)
        }
        ghost?.let {
            Icon(
                if (it.waiting) Icons.Default.Schedule else Icons.Default.Add,
                contentDescription = null,
                tint = glyph,
                modifier = Modifier.size(size * 0.5f),
            )
        }
    }
}

/** A filled dot in a wall colour, with a dark rim so it reads on every surface. */
@Composable
internal fun QuantumColourPip(@ColorInt color: Int, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .background(OnWallColour, CircleShape)
            .padding(1.5.dp)
            .background(Color(color), CircleShape),
    )
}

/** What the Quantum lamp seat of the dock shows and does; see [QuantumLampPlan]. */
internal data class QuantumDockLamp(
    val plan: QuantumLampPlan,
    val plusOffered: Boolean,
    val plusArmed: Boolean,
    /** The colour a second route of this phone would get. */
    @ColorInt val plusColor: Int?,
    val onPlus: () -> Unit,
    val onStopWaiting: () -> Unit,
    /** When the plan's times were true, see [rememberQuantumCountdown]. */
    val asOfElapsedMs: Long? = null,
    /** The lit climb that goes off when this one lights, on boards whose lamp names that. */
    val swapsFor: String? = null,
)

/**
 * The lamp seat on a board with several colours: the lamp, and beside it the
 * plus while a second colour is on offer.
 *
 * The lamp says what a press does before it is pressed: a dot in the colour
 * the climb will have; a clock instead of the bulb when it cannot light now
 * and will wait; the route's own colour and "off" when it is lit; a frame in
 * another climber's colour when they have lit this very climb.
 */
@Composable
internal fun RowScope.QuantumDockLampSeat(
    lamp: QuantumDockLamp,
    enabled: Boolean,
    inProgress: Boolean,
    onLight: () -> Unit,
    onTurnOff: () -> Unit,
    lampModifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier.weight(if (lamp.plusOffered) 1.5f else 1.12f).height(64.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val seat = lampModifier.weight(1f).fillMaxHeight()
        when (val plan = lamp.plan) {
            is QuantumLampPlan.Theirs -> Surface(
                // A dark hairline outside the colour: yellow and cyan fade on a light surface.
                modifier = seat.testTag("boarddetail_lit_by_other").border(1.dp, WallColourRim, shape),
                shape = shape,
                color = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(3.5.dp, Color(plan.color)),
            ) {
                LampContent(
                    icon = Icons.Default.Person,
                    label = stringResource(R.string.quantum_wall_lamp_theirs),
                    description = stringResource(R.string.cd_quantum_wall_lamp_theirs),
                    pip = plan.color,
                )
            }
            is QuantumLampPlan.Waiting -> {
                val eta = rememberQuantumCountdown(plan.etaSeconds, lamp.asOfElapsedMs)
                val waits = stringResource(R.string.quantum_wall_lamp_waiting)
                Surface(
                    onClick = lamp.onStopWaiting,
                    enabled = enabled,
                    modifier = seat.testTag("boarddetail_waiting_climb_button"),
                    shape = shape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    LampContent(
                        icon = Icons.Default.Schedule,
                        label = if (eta != null) "$waits ${quantumWallTime(eta)}" else waits,
                        shortLabel = eta?.let(::quantumWallTime),
                        description = stringResource(R.string.cd_quantum_wall_stop_waiting),
                        pip = plan.color,
                    )
                }
            }
            is QuantumLampPlan.Off -> Surface(
                onClick = onTurnOff,
                enabled = enabled && !inProgress,
                modifier = seat.testTag("boarddetail_turn_off_climb_button"),
                shape = shape,
                color = Color(plan.color),
                contentColor = OnWallColour,
                border = BorderStroke(1.dp, WallColourRim),
                shadowElevation = 4.dp,
            ) {
                if (inProgress) LampSpinner(OnWallColour) else LampContent(
                    icon = Icons.Default.Lightbulb,
                    label = stringResource(R.string.board_dock_turn_off),
                    description = stringResource(R.string.cd_turn_off_climb_on_board),
                    pip = null,
                )
            }
            is QuantumLampPlan.Light -> Surface(
                onClick = onLight,
                enabled = enabled && !inProgress,
                modifier = seat.testTag(
                    if (plan.later) "boarddetail_light_later_button" else "boarddetail_light_climb_button",
                ),
                shape = shape,
                color = OrangeAccent,
                contentColor = CruxCoachDesign.colors.onBrandAccent,
                shadowElevation = 4.dp,
            ) {
                if (inProgress) LampSpinner(CruxCoachDesign.colors.onBrandAccent) else LampContent(
                    icon = when {
                        plan.later -> Icons.Default.Schedule
                        lamp.swapsFor != null -> Icons.Default.SwapHoriz
                        else -> Icons.Default.Lightbulb
                    },
                    label = stringResource(if (lamp.swapsFor != null) R.string.wall_climb_swap else R.string.board_dock_light),
                    description = when {
                        plan.later -> stringResource(R.string.cd_quantum_wall_light_later)
                        lamp.swapsFor != null -> stringResource(R.string.cd_wall_climb_swap, lamp.swapsFor)
                        else -> stringResource(R.string.cd_light_climb_on_board)
                    },
                    pip = plan.color,
                )
            }
            // Nothing to wait for: only another climb or turning one off helps.
            is QuantumLampPlan.NoFit -> Surface(
                onClick = onLight,
                enabled = enabled && !inProgress,
                modifier = seat.testTag("boarddetail_no_fit_button"),
                shape = shape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                LampContent(
                    icon = Icons.Default.Block,
                    label = stringResource(R.string.wall_climb_no_fit),
                    description = stringResource(R.string.cd_wall_climb_no_fit),
                    pip = null,
                )
            }
        }
        if (lamp.plusOffered) {
            val armed = lamp.plusArmed
            val newColour = stringResource(R.string.cd_quantum_wall_new_colour)
            val on = stringResource(R.string.quantum_wall_plus_on)
            val off = stringResource(R.string.quantum_wall_plus_off)
            Surface(
                onClick = lamp.onPlus,
                enabled = enabled && !inProgress,
                modifier = Modifier
                    .width(46.dp)
                    .fillMaxHeight()
                    .testTag("boarddetail_new_colour_toggle")
                    .then(if (armed) Modifier.border(1.dp, WallColourRim, shape) else Modifier)
                    .semantics {
                        contentDescription = newColour
                        stateDescription = if (armed) on else off
                        selected = armed
                        role = Role.Switch
                    },
                shape = shape,
                color = if (armed) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = if (armed && lamp.plusColor != null) {
                    BorderStroke(3.5.dp, Color(lamp.plusColor))
                } else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.height(3.dp))
                    lamp.plusColor?.let { QuantumColourPip(it, 11.dp) }
                }
            }
        }
    }
}

@Composable
private fun LampSpinner(color: Color) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        androidx.compose.material3.CircularProgressIndicator(
            modifier = Modifier.size(25.dp),
            strokeWidth = 2.5.dp,
            color = color,
        )
    }
}

/**
 * Icon, and under it the colour dot and the word. On a narrow seat with a
 * large font the word gives way before it is cut: first to [shortLabel], then
 * to nothing. Icon and colour say it alone; the word is for the first time.
 */
@Composable
private fun LampContent(
    icon: ImageVector,
    label: String,
    description: String,
    @ColorInt pip: Int?,
    shortLabel: String? = null,
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().semantics(mergeDescendants = true) { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        val style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val room = maxWidth - 8.dp - if (pip != null) 16.dp else 0.dp
        val shown = remember(label, shortLabel, style, density, room) {
            listOfNotNull(label, shortLabel).firstOrNull { text ->
                with(density) { measurer.measure(text, style, maxLines = 1, softWrap = false).size.width.toDp() } <= room
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(27.dp))
            Spacer(Modifier.height(1.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                pip?.let { QuantumColourPip(it, if (shown == null) 14.dp else 11.dp) }
                if (shown != null) {
                    Text(shown, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                }
            }
        }
    }
}

/** The climb that waits, as the overview names it. */
internal data class QuantumWaitingRow(
    val name: String,
    @ColorInt val color: Int?,
    val etaSeconds: Int?,
    /** It is the climb on the page: there is nowhere to jump. */
    val onPage: Boolean,
)

/**
 * Everything on the wall, as a list: a dot in the route's colour, its name and
 * how long it stays lit. A row of another climber's route opens that climb. A
 * row of this phone's route chooses it for the lamp and opens its three
 * actions: another colour, the full play time again, off. Clearing the whole
 * wall is last and takes two taps, because it turns off other climbers' routes.
 */
@Composable
internal fun QuantumWallOverview(
    dots: List<QuantumWallDot>,
    waiting: QuantumWaitingRow?,
    /** This phone's route whose actions are open. */
    focusSlot: Int?,
    /** Colours nobody uses: what an own route can change to. */
    freeColors: List<Int>,
    enabled: Boolean,
    onOpenClimb: (String) -> Unit,
    onFocus: (Int) -> Unit,
    onColor: (slot: Int, color: Int) -> Unit,
    /** Null on boards that count no play time. */
    onExtend: ((Int) -> Unit)?,
    onOff: (Int) -> Unit,
    onOpenWaiting: () -> Unit,
    onStopWaiting: () -> Unit,
    onClearWall: () -> Unit,
    modifier: Modifier = Modifier,
    /** When the rows' times were true, see [rememberQuantumCountdown]. */
    asOfElapsedMs: Long? = null,
    /** Every climb off at once, where all of them are this phone's. */
    onAllOff: (() -> Unit)? = null,
) {
    val unknown = stringResource(R.string.quantum_wall_unknown_route)
    var sure by remember { mutableStateOf(false) }
    Column(
        modifier = modifier.fillMaxWidth().testTag("quantum_wall_overview"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            stringResource(R.string.quantum_wall_title_short),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        if (dots.isEmpty() && waiting == null) {
            Text(
                stringResource(R.string.quantum_wall_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        dots.forEach { dot ->
            val name = dot.name ?: unknown
            val slot = dot.slot
            val focused = dot.own && slot != null && slot == focusSlot
            val climb = dot.climbUuid
            val away = climb != null && !dot.onPage
            val remaining = rememberQuantumCountdown(dot.remainingSeconds, asOfElapsedMs)
            val rowClick: (() -> Unit)? = when {
                dot.own && slot != null -> ({ onFocus(slot) })
                away -> ({ onOpenClimb(requireNotNull(climb)) })
                else -> null
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (focused) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .then(if (rowClick != null) Modifier.clickable(onClick = rowClick) else Modifier)
                            .padding(start = 10.dp)
                            .testTag(if (dot.own) "quantum_wall_row_own_${(slot ?: 0) + 1}" else "quantum_wall_row_other"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OverviewDisc(dot.color, person = !dot.own && !dot.unknown, unknown = dot.unknown)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            name,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (dot.unknown) FontWeight.Normal else FontWeight.SemiBold,
                            color = if (dot.unknown) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (remaining != null) {
                            Text(
                                quantumWallTime(remaining),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                        dot.detail?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                        if (away) {
                            IconButton(
                                onClick = { onOpenClimb(requireNotNull(climb)) },
                                modifier = Modifier.testTag("quantum_wall_row_open"),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = stringResource(R.string.cd_quantum_wall_open_climb, name),
                                )
                            }
                        } else {
                            Spacer(Modifier.width(8.dp))
                        }
                    }
                    if (focused && slot != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 42.dp, end = 4.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Another colour means sending the route again: only with its holds.
                                val choices = if (dot.resendable) freeColors.filterNot { it == dot.color } else emptyList()
                                (listOf(dot.color) + choices).forEach { colour ->
                                    val current = colour == dot.color
                                    val colourName = stringResource(boardLayerColorName(colour))
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(CircleShape)
                                            .then(
                                                if (!current && enabled) Modifier.clickable { onColor(slot, colour) }
                                                else Modifier,
                                            )
                                            .semantics {
                                                contentDescription = colourName
                                                selected = current
                                                role = Role.RadioButton
                                            }
                                            .testTag("quantum_wall_colour_${BoardLayerColourIndex.of(colour)}"),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (current) {
                                            Box(
                                                Modifier.size(34.dp)
                                                    .background(MaterialTheme.colorScheme.onSurface, CircleShape),
                                            )
                                            Box(
                                                Modifier.size(29.dp)
                                                    .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                                            )
                                        }
                                        QuantumColourPip(colour, 24.dp)
                                    }
                                }
                            }
                            if (dot.resendable && onExtend != null) {
                                IconButton(
                                    onClick = { onExtend(slot) },
                                    enabled = enabled,
                                    modifier = Modifier.testTag("quantum_wall_row_extend"),
                                ) {
                                    Icon(Icons.Default.Refresh, stringResource(R.string.cd_quantum_wall_extend))
                                }
                            }
                            IconButton(
                                onClick = { onOff(slot) },
                                enabled = enabled,
                                modifier = Modifier.testTag("quantum_wall_route_off_${slot + 1}"),
                            ) {
                                Icon(
                                    Icons.Default.PowerSettingsNew,
                                    stringResource(R.string.cd_quantum_wall_route_off, name),
                                )
                            }
                        }
                    }
                }
            }
        }
        waiting?.let { wait ->
            val eta = rememberQuantumCountdown(wait.etaSeconds, asOfElapsedMs)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .then(if (!wait.onPage) Modifier.clickable(onClick = onOpenWaiting) else Modifier)
                    .padding(start = 10.dp)
                    .testTag("quantum_wall_row_waiting"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(22.dp)) { WallGhostDot(QuantumWallGhost(wait.color, waiting = true), 22.dp) }
                Spacer(Modifier.width(12.dp))
                Text(
                    wait.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.quantum_wall_row_waiting) + (eta?.let { " " + quantumWallTime(it) } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
                IconButton(onClick = onStopWaiting, modifier = Modifier.testTag("quantum_wall_stop_waiting")) {
                    Icon(Icons.Default.Close, stringResource(R.string.cd_quantum_wall_stop_waiting))
                }
            }
        }
        if (onAllOff != null && dots.size > 1) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                OutlinedButton(
                    onClick = onAllOff,
                    enabled = enabled,
                    modifier = Modifier.testTag("wall_climbs_all_off"),
                ) { Text(stringResource(R.string.wall_climbs_all_off)) }
            }
        }
        if (dots.any { !it.own }) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                if (sure) {
                    Button(
                        onClick = { sure = false; onClearWall() },
                        enabled = enabled,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("quantum_wall_clear_confirm"),
                    ) { Text(stringResource(R.string.quantum_wall_clear_sure)) }
                } else {
                    OutlinedButton(
                        onClick = { sure = true },
                        enabled = enabled,
                        modifier = Modifier.testTag("quantum_wall_clear"),
                    ) { Text(stringResource(R.string.quantum_wall_clear)) }
                }
            }
        }
    }
}

@Composable
private fun OverviewDisc(@ColorInt color: Int, person: Boolean, unknown: Boolean) {
    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        QuantumColourPip(color, 22.dp)
        when {
            unknown -> Text("?", color = OnWallColour, fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 13.sp)
            person -> Icon(Icons.Default.Person, contentDescription = null, tint = OnWallColour, modifier = Modifier.size(15.dp))
        }
    }
}

/** 1–4 for the four wall colours, for test tags. */
internal object BoardLayerColourIndex {
    fun of(@ColorInt color: Int): Int = com.cruxcoach.android.ble.BoardLayerManager.LAYER_COLORS.indexOf(color) + 1
}
