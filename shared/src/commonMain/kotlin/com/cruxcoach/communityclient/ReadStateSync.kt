package com.cruxcoach.communityclient

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * How far the user has read in each room and thread, on this device and, with a [cipher],
 * across the user's devices (NIP-RS, see [ReadStateBlob]). Times only move forward. Contexts
 * from other devices that this client does not read are not kept, and marks below the retention
 * floor are dropped, so the local store stays small. It publishes this installation's own reads
 * only; what other devices read reaches the merged view but is never republished.
 */
class ReadStateSync(
    private val session: CommunitySession,
    private val me: String,
    private val cipher: SelfCipher?,
    private val store: ReadStateStore,
    private val clock: UnixClock,
    private val scope: CoroutineScope,
    private val debounceMs: Long = 8_000,
) {
    private val lock = Mutex()
    private var stored = store.load()
    private val _readAt = MutableStateFlow(stored.contexts)

    /** Room id → read up to (unix seconds). */
    val readAt: StateFlow<Map<String, Long>> = _readAt.asStateFlow()

    private var publishJob: Job? = null

    /**
     * Marks the contexts [keys] read up to [at], a message's `created_at`. Never moves back. This
     * installation's own mark moves even where another device read further: it publishes what it read.
     */
    fun markRead(keys: Collection<String>, at: Long) {
        scope.launch {
            val changed = lock.withLock {
                val ownMoved = keys.filter { (stored.own[it] ?: -1) < at }
                if (ownMoved.isEmpty()) return@withLock false
                val merged = keys.filter { (stored.contexts[it] ?: -1) < at }
                update(stored.copy(contexts = stored.contexts + merged.associateWith { at }, own = stored.own + ownMoved.associateWith { at }))
                true
            }
            if (changed) schedulePublish()
        }
    }

    /**
     * Takes in the blobs of the user's other devices from within the retention floor, then follows
     * them live. Suspends until cancelled; call it once the session is ready.
     */
    suspend fun follow() {
        if (cipher == null) return
        session.subscribe(listOf(CommunityFilters.readStates(me, clock.nowSeconds()))).collect { item ->
            if (item is SubscriptionItem.Event) absorb(item.event)
        }
    }

    private suspend fun absorb(event: CommunityEvent) {
        val blob = decrypt(event) ?: return
        val slot = ReadStateBlob.slotOf(event) ?: return
        lock.withLock {
            // Another installation at our coordinate: never write there again (NIP-RS conflict rule).
            val conflicted = slot == stored.slotId && blob.clientId != stored.clientId
            val used = blob.contexts.filterKeys { ReadStateBlob.isUsedContext(it) }
            val merged = mergeReadState(stored.contexts, used)
            // Our own blob holds our own reads (e.g. from before a restart); anyone else's only feed the merged view.
            val ownBlob = slot == stored.slotId && blob.clientId == stored.clientId
            val own = if (ownBlob) mergeReadState(stored.own, used) else stored.own
            if (conflicted || merged != stored.contexts || own != stored.own) {
                update(stored.copy(slotId = if (conflicted) ReadStateBlob.newSlotId() else stored.slotId, contexts = merged, own = own))
            }
        }
    }

    private fun schedulePublish() {
        if (cipher == null) return
        publishJob?.cancel()
        publishJob = scope.launch {
            delay(debounceMs)
            try {
                publish()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Best effort: the next change publishes again, and the merge loses nothing.
            }
        }
    }

    /** Read-before-write at this installation's slot, then the merged blob there. */
    suspend fun publish(): PublishResult? {
        val c = cipher ?: return null
        val slot = lock.withLock { stored.slotId }
        val own = try {
            session.query(listOf(CommunityFilters.ownReadState(me, slot)))
        } catch (e: CommunityException) {
            return null
        }
        var newestAt = 0L
        for (event in own) {
            if (ReadStateBlob.slotOf(event) != slot) continue
            newestAt = maxOf(newestAt, event.createdAt)
            absorb(event)
        }
        val (slotNow, blob) = lock.withLock {
            stored.slotId to ReadStateBlob(stored.clientId, ReadStateBlob.forPublishing(stored.own))
        }
        // A conflict found just now moved us to a fresh slot, which has nothing to be newer than.
        val createdAt = if (slotNow == slot) maxOf(clock.nowSeconds(), newestAt + 1) else clock.nowSeconds()
        return session.publish(CommunityEventTemplates.readState(slotNow, c.encryptToSelf(blob.toJson()), createdAt))
    }

    private suspend fun decrypt(event: CommunityEvent): ReadStateBlob? {
        if (event.pubkey != me || ReadStateBlob.slotOf(event) == null) return null
        val c = cipher ?: return null
        val plaintext = try {
            c.decryptFromSelf(event.content)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return ReadStateBlob.parse(plaintext)
    }

    private fun update(next: StoredReadState) {
        val now = clock.nowSeconds()
        val kept = next.copy(contexts = ReadStateBlob.prune(next.contexts, now), own = ReadStateBlob.prune(next.own, now))
        stored = kept
        store.save(kept)
        _readAt.value = kept.contexts
    }
}
