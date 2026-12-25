package com.cruxcoach.android.community

import android.content.Context
import android.util.Log
import com.cruxcoach.android.ui.navigation.ClimbNavigationState
import com.cruxcoach.domain.community.ClimbEditorState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs the climb editor's saves and publishes to their end, also after the editor is closed. While a catalogue
 * loads a write waits for it, often for minutes; tied to the screen, leaving the editor cancelled the wait and the
 * draft the user had saved never reached the list.
 *
 * A cancelled caller only stops listening. The autosave stays until the climb is written, so a killed app loses nothing.
 */
@Singleton
class EditorSaves internal constructor(
    private val repository: ClimbCreatorRepository,
    private val autosave: EditorAutosave,
    private val navigation: ClimbNavigationState,
    private val scope: CoroutineScope,
    private val retryPublishing: () -> Unit,
) {
    @Inject constructor(
        repository: ClimbCreatorRepository,
        autosave: EditorAutosave,
        navigation: ClimbNavigationState,
        @ApplicationContext context: Context,
    ) : this(
        repository, autosave, navigation, CoroutineScope(SupervisorJob() + Dispatchers.IO),
        { CommunityPublishRetryWorker.runOnce(context) },
    )

    private class Waiting(val state: ClimbEditorState, val uuid: String)

    /** The write under way per autosave slot (one slot per exact board). */
    private val waiting = ConcurrentHashMap<String, Waiting>()
    private val slot = Mutex()
    private val lastWritten = HashMap<String, ClimbEditorState>()

    /** Writes the draft and returns its uuid; [draftUuid] is the draft it replaces, null for a new one.
     *  [layoutId] is the board the editor opened on, whichever is active by now. */
    suspend fun saveDraft(state: ClimbEditorState, layoutId: Long, draftUuid: String?, autosaveKey: String): String {
        val uuid = draftUuid ?: repository.newDraftUuid()
        return toTheEnd(Waiting(state, uuid), autosaveKey) { repository.saveDraft(state, layoutId, uuid) }
    }

    suspend fun publish(
        state: ClimbEditorState,
        layoutId: Long,
        productSizeId: Int?,
        sizeLabel: String,
        existingUuid: String?,
        autoNote: CommunityClimbPublisher.AutoNoteSpec?,
        autosaveKey: String,
    ): ClimbCreatorRepository.PublishOutcome {
        val uuid = existingUuid ?: repository.newDraftUuid()
        return toTheEnd(Waiting(state, uuid), autosaveKey) {
            try {
                repository.saveAndPublish(state, layoutId, productSizeId, sizeLabel, existingUuid, autoNote, newUuid = uuid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The publisher's `accepted == 0` path persisted the climb as `sync_status='failed'` AND threw, so
                // the climb is durable. Retry now instead of at the periodic 6 h tick.
                runCatching(retryPublishing)
                throw e
            }
        }
    }

    /** The uuid an unfinished write of exactly this climb will get, so an editor opened again meanwhile goes on
     *  with that climb instead of writing it a second time. */
    fun uuidOfWaiting(state: ClimbEditorState, autosaveKey: String): String? =
        waiting[autosaveKey]?.takeIf { it.state.sameClimbAs(state) }?.uuid

    /** The last edits before the editor closed, which its delayed autosave did not get to. */
    fun autosaveOnClose(state: ClimbEditorState, autosaveKey: String) {
        scope.launch {
            slot.withLock {
                if (lastWritten[autosaveKey]?.sameClimbAs(state) == true) return@withLock
                runCatching { autosave.save(autosaveKey, state) }
                    .onFailure { Log.w(TAG, "autosave on close failed", it) }
            }
        }
    }

    private suspend fun <T> toTheEnd(write: Waiting, autosaveKey: String, block: suspend () -> T): T {
        waiting[autosaveKey] = write
        return scope.async {
            try {
                val result = block()
                slot.withLock {
                    lastWritten[autosaveKey] = write.state
                    runCatching { autosave.clearIfHolding(autosaveKey, write.state) }
                        .onFailure { Log.w(TAG, "autosave not cleared", it) }
                }
                result
            } catch (e: Exception) {
                Log.w(TAG, "editor write failed", e)
                throw e
            } finally {
                waiting.remove(autosaveKey, write)
                // Also after a failed publish: its climb is in the database. The browser reads its list again.
                navigation.creatorDataChanged = true
            }
        }.await()
    }

    private companion object { const val TAG = "EditorSaves" }
}

/** Same climb, whatever brush is selected. */
internal fun ClimbEditorState.sameClimbAs(other: ClimbEditorState): Boolean =
    selectedHolds == other.selectedHolds && name == other.name && description == other.description &&
        setterGradeId == other.setterGradeId && angle == other.angle
