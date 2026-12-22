package com.cruxcoach.android.ble

import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.UserPreferences
import com.cruxcoach.android.data.isSameBoard
import com.cruxcoach.android.data.toRemembered
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Remembers a layout or size the climber changes while a board stays connected:
 * after a brand mismatch or during onboarding, or a size the size check
 * confirmed. Any other change releases the link, see [releaseLinkOnBoardSwitch].
 * What was active when the board connected is not a change and leaves an earlier
 * choice for that board alone; the connection sheet asks about it.
 *
 * App-wide like [BoardCapacityProbe], because the change can come from a screen
 * other than the one that connected.
 */
@Singleton
class BoardSetupRecorder internal constructor(
    private val bleConnection: BoardBleConnection,
    private val userPreferences: UserPreferences,
    private val scope: CoroutineScope,
) {
    @Inject constructor(bleConnection: BoardBleConnection, userPreferences: UserPreferences) :
        this(bleConnection, userPreferences, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    private var job: Job? = null

    /** Idempotent. */
    @OptIn(FlowPreview::class)
    @Synchronized
    fun install() {
        if (job != null) return
        job = scope.launch {
            combine(bleConnection.connectionState, bleConnection.connectedBoardDescriptor) { state, board ->
                board?.takeIf {
                    !it.isCruxRelay && (state == ConnectionState.CONNECTED || state == ConnectionState.SENDING)
                }?.toRemembered()
            }.distinctUntilChanged { old, new ->
                // The descriptor also changes when only the capacity became known.
                old == new || (old != null && new != null && old.isSameBoard(new))
            }.collectLatest { board ->
                if (board == null) return@collectLatest
                // Some pickers write layout, size and brand one after the other.
                userPreferences.activeBoardSetup.debounce(SETTLE_MS).distinctUntilChanged()
                    .drop(1)
                    .filterNotNull()
                    .collect { setup: BoardSetup ->
                        if (setup.brand == board.boardBrand) userPreferences.setRememberedBoardSetup(board, setup)
                    }
            }
        }
    }

    internal companion object {
        const val SETTLE_MS = 500L
    }
}
