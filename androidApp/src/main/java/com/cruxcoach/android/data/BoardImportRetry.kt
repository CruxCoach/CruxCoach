package com.cruxcoach.android.data

import android.database.sqlite.SQLiteDatabaseLockedException
import android.util.Log
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Retry only an idempotent local catalogue import, while its verified files still exist. */
internal suspend fun <T> retryBoardImport(import: suspend () -> T): T =
    retryWhileLocked(longArrayOf(500, 1_000, 2_000), import)

/**
 * Pauses before a user's own write to the board database is tried again. ANALYZE holds the writer lock after a
 * sync is reported done, 43 s with five catalogues on a slow phone; every try waits out the 5 s busy timeout itself.
 */
internal val USER_WRITE_RETRY_DELAYS = LongArray(20) { 500 }

/** Runs [write] again while another connection holds the writer lock. Only for writes that may run twice. */
internal suspend fun <T> retryWhileLocked(retryDelays: LongArray, write: suspend () -> T): T {
    var retries = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            return write()
        } catch (busy: SQLiteDatabaseLockedException) {
            if (retries == retryDelays.size) throw busy
            Log.w("BoardImportRetry", "Board database busy; retrying the write (${retries + 1}/${retryDelays.size})")
            delay(retryDelays[retries++])
        }
    }
}
