package com.cruxcoach.android.ui.board

import androidx.compose.runtime.Immutable
import com.cruxcoach.data.repository.AscentWithClimb
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.data.repository.brand
import com.cruxcoach.domain.board.BoardBrand
import kotlin.math.abs

/**
 * What the climber has logged on one climb, as its browse row shows it (#120). The angle on screen comes first, as
 * in the browser's status filter: a climb sent at 40° is [Sent] at 40° and [SentElsewhere] at 25°. A climb tried at
 * the angle on screen is [Attempted] there even when it was sent at another angle; its climb page names those.
 * Nothing logged here: a send at another angle ([SentElsewhere]) says more than a try there ([TriedElsewhere]).
 * Nothing logged at any angle: no status at all (null).
 */
@Immutable
sealed interface ClimbLogStatus {
    /** Sent at the angle on screen. */
    data object Sent : ClimbLogStatus

    /** Tried at the angle on screen and not sent there. */
    data object Attempted : ClimbLogStatus

    /**
     * Neither sent nor tried at the angle on screen, but logged at [angles] (ascending, never the angle on screen).
     * A row has room for [shown]: the [MAX_SHOWN_LOG_ANGLES] nearest the angle on screen, ascending.
     */
    sealed interface Elsewhere : ClimbLogStatus {
        val angles: List<Int>
        val shown: List<Int>

        /** How many of [angles] the row leaves out ("+n"). */
        val more: Int get() = angles.size - shown.size
    }

    /** Sent at [angles], whatever was only tried at others. */
    data class SentElsewhere(override val angles: List<Int>, override val shown: List<Int>) : Elsewhere

    /** Tried at [angles] and sent nowhere. */
    data class TriedElsewhere(override val angles: List<Int>, override val shown: List<Int>) : Elsewhere
}

/** At most this many other angles appear on a browse row; the rest become "+n". */
internal const val MAX_SHOWN_LOG_ANGLES = 2

/**
 * Whether a log of a climb at another angle says anything about it. Not on MoonBoard: there the angle is part of
 * the problem (one uuid per problem and angle, see [ClimbAngleFit]), so a log at another angle belongs to another
 * problem, or comes from a legacy alias that never had an angle of its own.
 */
internal fun showsLogsAtOtherAngles(brand: BoardBrand): Boolean = brand != BoardBrand.MOONBOARD

/**
 * The status of the climb [uuid] at [angle]. [sentAtAngle] and [attemptedAtAngle] are the browser's status sets of
 * that angle (disjoint: attempted excludes sent); [sentAngles] and [triedAngles] hold every angle each climb was sent
 * and tried at. All four use canonical climb uuids.
 */
internal fun resolveClimbLogStatus(
    uuid: String,
    angle: Int,
    sentAtAngle: Set<String>,
    attemptedAtAngle: Set<String>,
    sentAngles: Map<String, Set<Int>>,
    triedAngles: Map<String, Set<Int>>,
): ClimbLogStatus? {
    if (uuid in sentAtAngle) return ClimbLogStatus.Sent
    if (uuid in attemptedAtAngle) return ClimbLogStatus.Attempted
    val sent = sentAngles[uuid].otherThan(angle)
    if (sent.isNotEmpty()) return ClimbLogStatus.SentElsewhere(angles = sent, shown = nearest(sent, angle))
    val tried = triedAngles[uuid].otherThan(angle)
    if (tried.isNotEmpty()) return ClimbLogStatus.TriedElsewhere(angles = tried, shown = nearest(tried, angle))
    return null
}

private fun Set<Int>?.otherThan(angle: Int): List<Int> = orEmpty().filter { it != angle }.sorted()

private fun nearest(angles: List<Int>, angle: Int): List<Int> = angles
    .sortedWith(compareBy<Int>({ abs(it - angle) }, { it }))
    .take(MAX_SHOWN_LOG_ANGLES)
    .sorted()

/**
 * The angles each climb was sent (or tried) at under its canonical uuid. [angles] names the climbs as the logbook
 * stores them, so a MoonBoard legacy alias and its canonical uuid are two keys; [canonicalize] maps a set of logbook
 * uuids to their canonical uuids (as `BoardRepository.canonicalizeClimbUuids` does). Climbs whose keys canonicalise
 * to the same uuid are merged into one entry with the union of their angles.
 */
internal fun logAnglesByCanonicalClimb(
    angles: Map<String, Set<Int>>,
    canonicalize: (Collection<String>) -> Set<String>,
): Map<String, Set<Int>> {
    if (angles.isEmpty()) return emptyMap()
    // Most logbooks hold no alias: one question then, instead of one per angle.
    if (canonicalize(angles.keys) == angles.keys) return angles
    // canonicalize answers a set, not a mapping: ask once per angle, then every canonical uuid of that answer
    // was logged at that angle.
    val climbsByAngle = HashMap<Int, MutableSet<String>>()
    angles.forEach { (uuid, climbAngles) ->
        climbAngles.forEach { angle -> climbsByAngle.getOrPut(angle) { HashSet() }.add(uuid) }
    }
    val out = HashMap<String, MutableSet<Int>>()
    climbsByAngle.forEach { (angle, uuids) ->
        canonicalize(uuids).forEach { canonical -> out.getOrPut(canonical) { HashSet() }.add(angle) }
    }
    return out
}

/**
 * Everything a browse row needs to show its climb's [ClimbLogStatus], read once per angle and log by the browser
 * ViewModel and looked up per row without querying (#120). [angle] is the wall angle [sentAtAngle] and
 * [attemptedAtAngle] were read at.
 */
@Immutable
class ClimbLogLookup(
    val angle: Int,
    private val sentAtAngle: Set<String>,
    private val attemptedAtAngle: Set<String>,
    private val sentAngles: Map<String, Set<Int>>,
    private val triedAngles: Map<String, Set<Int>>,
) {
    fun statusOf(climb: ClimbWithStats): ClimbLogStatus? {
        val otherAngles = showsLogsAtOtherAngles(climb.brand)
        return resolveClimbLogStatus(
            uuid = climb.uuid,
            angle = angle,
            sentAtAngle = sentAtAngle,
            attemptedAtAngle = attemptedAtAngle,
            sentAngles = if (otherAngles) sentAngles else emptyMap(),
            triedAngles = if (otherAngles) triedAngles else emptyMap(),
        )
    }

    /** Whether [other] holds the same logs at the same angle, so no row's status differs between the two. */
    fun sameLogs(other: ClimbLogLookup): Boolean =
        angle == other.angle && sentAtAngle == other.sentAtAngle &&
            attemptedAtAngle == other.attemptedAtAngle && sentAngles == other.sentAngles &&
            triedAngles == other.triedAngles

    companion object {
        /** Nothing loaded yet: every row without a status. */
        val EMPTY = ClimbLogLookup(0, emptySet(), emptySet(), emptyMap(), emptyMap())
    }
}

/** The climber's own log of one climb at one angle: sent there, or only tried. */
enum class OwnAngleLog { SENT, TRIED }

/**
 * The climber's own log of one climb per angle, from its [history] (sends and attempts, merged over the climb's
 * aliases as the climb page loads it). A send at an angle beats tries there. Empty where logs at other angles say
 * nothing ([showsLogsAtOtherAngles]), so a MoonBoard problem's picker and page stay as they were.
 */
internal fun ownLogPerAngle(history: List<AscentWithClimb>, brand: BoardBrand): Map<Int, OwnAngleLog> {
    if (!showsLogsAtOtherAngles(brand) || history.isEmpty()) return emptyMap()
    val out = HashMap<Int, OwnAngleLog>()
    history.forEach { entry ->
        val angle = entry.angle.toInt()
        if (entry.isSend) out[angle] = OwnAngleLog.SENT
        else if (angle !in out) out[angle] = OwnAngleLog.TRIED
    }
    return out
}

/** The climb page's line about the other angles: where the climber [sent] it and where they only [tried] it,
 *  both ascending. */
data class OtherAngleLogSummary(val sent: List<Int>, val tried: List<Int>)

/**
 * The logs at angles other than [currentAngle], for the climb page's short line under its header. The angle on
 * screen is left out, because the Try and Top buttons already count it. Null when there is nothing else.
 */
internal fun otherAngleLogSummary(byAngle: Map<Int, OwnAngleLog>, currentAngle: Int): OtherAngleLogSummary? {
    val others = byAngle.filterKeys { it != currentAngle }
    if (others.isEmpty()) return null
    return OtherAngleLogSummary(
        sent = others.filterValues { it == OwnAngleLog.SENT }.keys.sorted(),
        tried = others.filterValues { it == OwnAngleLog.TRIED }.keys.sorted(),
    )
}

/** "40°, 45°": wall angles as the app writes them everywhere. */
internal fun formatLogAngles(angles: List<Int>): String = angles.joinToString(", ") { "$it°" }
