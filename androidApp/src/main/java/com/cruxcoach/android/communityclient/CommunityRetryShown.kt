package com.cruxcoach.android.communityclient

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * "Retry" on the connection line ([ConnectionLine]): the line says "Connecting…" for at least
 * [minMs] after the tap. Without a network the attempt fails within milliseconds, and the
 * session's "Connecting" never reached a frame: the tap seemed to do nothing. The session's own
 * reconnecting is not changed; connected meanwhile, the line goes at once.
 */
internal class RetryShown(private val scope: CoroutineScope, private val minMs: Long = RETRY_SHOWN_MS) {
    private val _retrying = MutableStateFlow(false)

    /** A tap's minimum lasts. */
    val retrying: StateFlow<Boolean> = _retrying.asStateFlow()
    private var ends: Job? = null

    fun tapped() {
        ends?.cancel()
        _retrying.value = true
        ends = scope.launch {
            delay(minMs)
            _retrying.value = false
        }
    }

    /** [problems] as the line shows them ([shownProblem]). */
    fun over(problems: Flow<ConnectionProblem?>): Flow<ConnectionProblem?> =
        combine(problems, retrying, ::shownProblem).distinctUntilChanged()
}

/** What the connection line shows for [problem]: "Connecting…" instead of "Offline" while a tap on "Retry" is [retrying]. */
internal fun shownProblem(problem: ConnectionProblem?, retrying: Boolean): ConnectionProblem? =
    if (retrying && problem == ConnectionProblem.OFFLINE) ConnectionProblem.CONNECTING else problem

/** How long "Connecting…" shows at least after a tap on "Retry". */
internal const val RETRY_SHOWN_MS = 600L
