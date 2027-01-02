package com.cruxcoach.android.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** Grade and angle as every banner writes them; without a grade only the angle. */
internal fun gradeAndAngle(grade: String?, angle: Int): String = listOfNotNull(grade, "$angle°").joinToString(" ")

/** Small phone or large font: beside timers and buttons a climb's name has no room, so it gets a line of its own. */
@Composable
internal fun climbNeedsOwnLine(): Boolean =
    LocalConfiguration.current.screenWidthDp < 360 || LocalDensity.current.fontScale > 1.2f

/**
 * Names a climb in one line. [detail] (grade, angle) is never cut; the name is shortened for it.
 * [status] is shown whole or not at all: it goes when the name would be left with too little.
 */
@Composable
internal fun ClimbLine(
    name: String,
    detail: String,
    modifier: Modifier = Modifier,
    status: String? = null,
    nameLines: Int = 1,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    fontWeight: FontWeight? = null,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Layout(
        modifier = modifier,
        content = {
            Text(name, style = style, fontWeight = fontWeight, color = color, maxLines = nameLines, overflow = TextOverflow.Ellipsis)
            Text(detail, style = style, fontWeight = fontWeight, color = color, maxLines = 1)
            if (status != null) {
                Text("· $status", style = style, fontWeight = fontWeight, color = color, maxLines = 1)
            }
        },
    ) { measurables, constraints ->
        val gap = 4.dp.roundToPx()
        val loose = Constraints(maxWidth = constraints.maxWidth)
        val detailPart = measurables[1].measure(loose)
        val rest = (constraints.maxWidth - detailPart.width - gap).coerceAtLeast(0)
        val wantedName = measurables[0].maxIntrinsicWidth(Constraints.Infinity)
        val statusPart = measurables.getOrNull(2)
            ?.takeIf { it.maxIntrinsicWidth(Constraints.Infinity) + gap + minOf(wantedName, rest * 2 / 5) <= rest }
            ?.measure(loose)
        val namePart = measurables[0].measure(
            Constraints(maxWidth = (rest - (statusPart?.let { it.width + gap } ?: 0)).coerceAtLeast(0)),
        )
        val parts = listOfNotNull(namePart, detailPart, statusPart)
        val baseline = parts.maxOf { it[FirstBaseline] }
        val width = parts.sumOf { it.width } + gap * (parts.size - 1)
        val height = parts.maxOf { baseline - it[FirstBaseline] + it.height }
        layout(width.coerceIn(constraints.minWidth, constraints.maxWidth), height.coerceAtLeast(constraints.minHeight)) {
            var x = 0
            parts.forEach { part ->
                part.placeRelative(x, baseline - part[FirstBaseline])
                x += part.width + gap
            }
        }
    }
}
