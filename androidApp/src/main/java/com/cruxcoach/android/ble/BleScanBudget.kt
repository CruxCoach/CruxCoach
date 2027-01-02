package com.cruxcoach.android.ble

import android.os.SystemClock

/**
 * Android lets an app start a scan unless five of its scans ended whose first began less than
 * [WINDOW_MS] ago, all scanners of the app counted together. A start beyond that is left out without
 * a word: the app believes it is scanning and never finds anything. This counts the same way, so that
 * such a start can wait instead.
 */
class BleScanBudget(private val now: () -> Long = SystemClock::elapsedRealtime) {

    /** When the last [MOST] scans that ended had begun. */
    private val ended = ArrayDeque<Long>()

    /** A scan begins now; hand the result to [end] when it is over. */
    fun begin(): Long = now()

    @Synchronized
    fun end(beganAt: Long) {
        ended.addLast(beganAt)
        while (ended.size > MOST) ended.removeFirst()
    }

    /** How long a start has to wait so that Android takes it and [keepFree] more after it; 0 for not at all. */
    @Synchronized
    fun waitMs(keepFree: Int = 0): Long {
        val inTheWay = ended.getOrNull(ended.size - (MOST - keepFree)) ?: return 0L
        return (inTheWay + WINDOW_MS + MARGIN_MS - now()).coerceAtLeast(0L)
    }

    companion object {
        const val WINDOW_MS = 30_000L
        private const val MARGIN_MS = 250L
        private const val MOST = 5
        /** [android.bluetooth.le.ScanCallback] names it from API 31 on; few phones ever report it. */
        internal const val SCANNING_TOO_FREQUENTLY = 6
    }
}
