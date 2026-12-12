package com.cruxcoach.communityclient

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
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

    // Changed under publishLock only: markRead and the reconnect watcher both schedule.
    private val publishLock = Mutex()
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
                update(stored.copy(contexts = stored.contexts + merged.associateWith { at }, own = stored.own + ownMoved.associateWith { at }, unpublished = true))
                true
            }
            if (changed) schedulePublish()
        }
    }

    /**
     * Takes in the blobs of the user's other devices, then follows them live. Own marks that never
     * reached the relay (a failed publish, the relay away for longer than the retries, or the app
     * ended within the debounce) are published again, now and each time the session is ready
     * again. Suspends until cancelled; call it once the session is ready.
     */
    suspend fun follow() {
        if (cipher == null) return
        coroutineScope {
            launch {
                session.state.collect { state ->
                    if (state == SessionState.Ready && lock.withLock { stored.unpublished }) schedulePublish()
                }
            }
            session.subscribe(listOf(CommunityFilters.readStates(me))).collect { item ->
                if (item is SubscriptionItem.Event) absorb(item.event)
            }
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

    private suspend fun schedulePublish() = publishLock.withLock {
        if (cipher == null) return@withLock
        publishJob?.cancel()
        publishJob = scope.launch {
            delay(debounceMs)
            repeat(PUBLISH_TRIES) { attempt ->
                val accepted = try {
                    publish()?.accepted == true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                if (accepted) return@launch
                delay(PUBLISH_RETRY_MS * (attempt + 1))
            }
            // Still not taken: the marks stay unpublished; the next change, reconnect or start tries again.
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
        val (slotNow, ownSent, clientId) = lock.withLock { Triple(stored.slotId, stored.own, stored.clientId) }
        val blob = ReadStateBlob(clientId, ReadStateBlob.forPublishing(ownSent))
        // A conflict found just now moved us to a fresh slot, which has nothing to be newer than.
        val createdAt = if (slotNow == slot) maxOf(clock.nowSeconds(), newestAt + 1) else clock.nowSeconds()
        val result = session.publish(CommunityEventTemplates.readState(slotNow, c.encryptToSelf(blob.toJson()), createdAt))
        if (result.accepted) {
            lock.withLock { if (stored.unpublished && stored.own == ownSent) update(stored.copy(unpublished = false)) }
        }
        return result
    }

    private suspend fun decrypt(event: CommunityEvent): ReadStateBlob? {
        if (event.pubkey != me || ReadStateBlob.slotOf(event) == null) return null
        // NIP-RS: the `t` tag is checked on everything received, not left to the relay's filter.
        if (event.tags.none { it.size >= 2 && it[0] == "t" && it[1] == ReadStateBlob.T_TAG }) return null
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

/** Publish attempts after a change, and the wait before the first retry (it grows). */
private const val PUBLISH_TRIES = 3
private const val PUBLISH_RETRY_MS = 60_000L
