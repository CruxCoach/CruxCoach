package com.cruxcoach.android.data

import android.util.Log
import com.cruxcoach.data.repository.PersonalBoardRepository
import com.cruxcoach.domain.board.IntensityZoneEngine
import com.cruxcoach.domain.board.IntensityZones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate

class IntensityZoneManager(
    private val personalBoardRepo: PersonalBoardRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    private val _zones = MutableStateFlow(IntensityZoneEngine.computeFallbackZones(null))
    val zones: StateFlow<IntensityZones> = _zones.asStateFlow()

    /** The last call wins, not the slowest read. */
    private val computing = Mutex()

    init {
        // The zones live in memory only. The browser computed them when its list first loaded, so a
        // process that Android restored on a climb page kept the fallback colours until the next log.
        scope.launch {
            try {
                recompute()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Personal zones not read, fallback stays: ${e.javaClass.simpleName}")
            }
        }
    }

    suspend fun recompute() = computing.withLock {
        withContext(Dispatchers.IO) {
            val cutoff = LocalDate.now().minusDays(90).toString()
            val sendDiffs = personalBoardRepo.getUserSendDifficulties(cutoff)
            val bidDiffs = personalBoardRepo.getUserBidDifficulties(cutoff)
            val allDiffs = sendDiffs + bidDiffs
            _zones.value = IntensityZoneEngine.computeZones(allDiffs)
        }
    }

    private companion object {
        const val TAG = "IntensityZones"
    }
}
