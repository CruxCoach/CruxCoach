package com.cruxcoach.android.communityclient

import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.navigation.NavController
import com.cruxcoach.android.ui.navigation.Routes
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.RoomNotice

/**
 * Timing marks of the community for measuring on a phone, silent unless switched on there:
 * `adb shell setprop log.tag.CommunityPerf DEBUG` (off again with an empty value). The switch is
 * read at each mark, so no restart is needed. The lines go out with `Log.i`, which the release
 * build keeps (it strips only `Log.d` and `Log.v`). They carry kinds of screens and numbers only:
 * never a text, a name, a room or an id.
 */
internal object CommunityPerf {
    const val TAG = "CommunityPerf"

    private fun switchedOn() = Log.isLoggable(TAG, Log.DEBUG)

    /** Navigations from a tap to the first frame that shows the target fully with its content, and to the end of its transition. */
    val nav = CommunityNavMarks(
        switchedOn = { switchedOn() },
        log = { Log.i(TAG, it) },
        now = SystemClock::uptimeMillis,
        // The next frame's callback: by then the main thread finished the frame drawn now (or the one a change asks for).
        afterFrame = { block -> Choreographer.getInstance().postFrameCallback { block() } },
    )

    /** One line per notification shown: how old its newest message is, and what found it. */
    fun noticesPosted(notices: List<RoomNotice>, nowSeconds: Long, source: NotifySource) {
        if (notices.isEmpty() || !switchedOn()) return
        notices.forEach { Log.i(TAG, noticeLine(it, nowSeconds, source)) }
    }
}

/** What found a notification: the notification worker's background check, or the open app's session as the message came ([CommunityLiveNotices]). */
internal enum class NotifySource(val label: String) { POLL("poll"), LIVE("live") }

/** The log line of [notice]: age of its newest message in seconds, the source, why it notifies and how many it counts. */
internal fun noticeLine(notice: RoomNotice, nowSeconds: Long, source: NotifySource): String =
    "event=community_notify_age age_s=${nowSeconds - notice.latest.createdAt} source=${source.label} " +
        "reason=${notice.latest.reason.name.lowercase()} count=${notice.count}"

/** A screen as the marks name it: its kind, never which room. [surface]: the composable that reports it. */
internal enum class CommunityView(val label: String, val surface: Surface?) {
    LIST("list", Surface.LIST),
    ACCOUNT("account", Surface.ACCOUNT),
    ROOM("room", Surface.ROOM),
    FORUM("forum", Surface.ROOM),
    DM("dm", Surface.ROOM),
    THREAD("thread", Surface.THREAD),
    TOPIC("topic", Surface.THREAD),

    /** The search opens empty and waits for words, so only the end of its transition is timed. */
    SEARCH("search", null),

    /** Any screen outside the community; it reports no content. */
    OUTSIDE("app", null),
    ;

    enum class Surface { LIST, ACCOUNT, ROOM, THREAD }

    companion object {
        /** The view of a destination's route pattern (never the filled route, which holds ids) and its `type` argument. */
        fun of(route: String?, type: String?): CommunityView = when (route) {
            Routes.COMMUNITY -> LIST
            Routes.COMMUNITY_SEARCH -> SEARCH
            Routes.COMMUNITY_ROOM -> when (type) {
                ChannelType.FORUM.wire -> FORUM
                ChannelType.DM.wire -> DM
                else -> ROOM
            }
            Routes.COMMUNITY_THREAD -> if (type == ChannelType.FORUM.wire) TOPIC else THREAD
            else -> OUTSIDE
        }
    }
}

/**
 * Times navigations into, out of and within the community, while switched on, from the moment the
 * destination changes (the tap or Back):
 * - `shown_ms`: to the first frame that shows the target fully with its content at its place: its
 *   transition ended (only the target is left) and a frame drew its content (list rows, a room's
 *   rows where its list opens and their Markdown, or a forum's topics, thread or topic, account). A
 *   target without content to wait for (the search, a screen outside the community) gets no such
 *   line.
 * - `settled`: to the end of the transition, when only the target is left, but never before the
 *   first frame with its content (with no transition to run, the end comes before the rows).
 *
 * Moves made in one go, before the first one's screen showed (a notification opens the list, its
 * room and the thread at once), show only the last screen: they count as one move, from where the
 * first one started and at its moment.
 *
 * A frame counts once it is drawn: on the frame callback after it ([afterFrame]), not when it was
 * composed. Main thread only. While switched off nothing is kept or timed and no frame callback is
 * asked for.
 */
internal class CommunityNavMarks(
    private val switchedOn: () -> Boolean,
    private val log: (String) -> Unit,
    private val now: () -> Long,
    private val afterFrame: (() -> Unit) -> Unit,
) {
    private class Pending(val n: Int, val from: CommunityView, val to: CommunityView, val entry: String?, val at: Long) {
        /** The target's entry came on screen (alone or in its transition); in place it is at once. Before, a next move takes this one over. */
        var seen = entry == null

        /** The target was composed with its content; the frame that draws it is awaited. */
        var composed = false

        /** A frame drew the target's content; a target without content has none to wait for. */
        var drawn = to.surface == null

        /** Only the target is left on screen; in place there is no transition. */
        var alone = entry == null
        var shown = false
        var settled = false
    }

    private var last = CommunityView.OUTSIDE
    private var count = 0
    private var pending: Pending? = null

    /** The destination changed to [to]; [entry]: the back stack entry it shows, to know when its transition ended. */
    fun destination(to: CommunityView, entry: String?) {
        // A move whose screen has not shown yet goes on to [to] in the same go: from where it started.
        val first = pending?.takeIf { !it.seen }
        val from = first?.from ?: last
        last = to
        if (from == CommunityView.OUTSIDE && to == CommunityView.OUTSIDE) {
            // Into the community and out again before any of it showed: nothing to time.
            if (first != null) pending = null
            return
        }
        start(from, to, entry, first)
    }

    /** A screen that replaces another in place, without a transition: the account and back to the list. */
    fun inPlace(from: CommunityView, to: CommunityView) {
        last = to
        start(from, to, null)
    }

    private fun start(from: CommunityView, to: CommunityView, entry: String?, first: Pending? = null) {
        pending = if (switchedOn()) Pending(first?.n ?: ++count, from, to, entry, first?.at ?: now()) else null
    }

    /** Whether a navigation waits for [surface]'s first frame with content; cheap, for reading in composition. */
    fun awaits(surface: CommunityView.Surface): Boolean = pending?.let { !it.composed && it.to.surface == surface } == true

    /**
     * [surface] was composed with its content at its place: it counts once the frame that draws it is
     * done. [markdown]: rows whose Markdown shows only in the next frame, empty till then
     * ([CommunityMarkdown]); they count once that frame is done too.
     */
    fun composedWithContent(surface: CommunityView.Surface, markdown: Boolean = false) {
        val p = pending?.takeIf { !it.composed && it.to.surface == surface } ?: return
        p.composed = true
        val drawn = {
            p.drawn = true
            // Alone already: this frame showed it fully, and the transition's end waited for it.
            if (p.alone) {
                show(p)
                settle(p)
            }
        }
        afterFrame { if (markdown) afterFrame(drawn) else drawn() }
    }

    /** The back stack entries on screen: the transition has ended when only the target is left. */
    fun visible(entries: List<String>) {
        val p = pending ?: return
        if (entries.any { it == p.entry }) p.seen = true
        if (p.alone || entries.singleOrNull() != p.entry) return
        p.alone = true
        // Before the first frame with content, both lines wait for that frame.
        if (!p.drawn) return
        settle(p)
        // Its content was drawn before: the next frame shows it alone.
        if (p.to.surface != null) afterFrame { show(p) }
    }

    private fun show(p: Pending) {
        if (p.shown) return
        p.shown = true
        val ms = now() - p.at
        if (ms <= MAX_MS) log("event=community_nav n=${p.n} from=${p.from.label} to=${p.to.label} shown_ms=$ms")
    }

    private fun settle(p: Pending) {
        if (p.settled) return
        p.settled = true
        val ms = now() - p.at
        if (ms <= MAX_MS) log("event=community_nav_settled n=${p.n} from=${p.from.label} to=${p.to.label} ms=$ms")
    }

    companion object {
        /** Content that comes later than this (a slow network) is no navigation time any more. */
        const val MAX_MS = 10_000L
    }
}

/** Feeds [CommunityPerf.nav] from [navController]: each change of destination, and the entries on screen. */
@Composable
internal fun CommunityNavMarksEffect(navController: NavController) {
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { controller, destination, arguments ->
            CommunityPerf.nav.destination(
                CommunityView.of(destination.route, arguments?.getString("type")),
                controller.currentBackStackEntry?.id,
            )
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    LaunchedEffect(navController) {
        navController.visibleEntries.collect { entries -> CommunityPerf.nav.visible(entries.map { it.id }) }
    }
}

/**
 * Reports [surface]'s first frame with its content at its place ([ready]) while a measured
 * navigation waits for it; with [markdown] (a timeline's rows) the frame after it, which shows their
 * Markdown. Called after whatever places that content in the same composition (its SideEffect runs
 * after theirs); while switched off it adds no SideEffect.
 */
@Composable
internal fun CommunityShownMark(surface: CommunityView.Surface, ready: Boolean, markdown: Boolean = false) {
    if (ready && CommunityPerf.nav.awaits(surface)) SideEffect { CommunityPerf.nav.composedWithContent(surface, markdown) }
}
