package com.cruxcoach.android.payment

import android.util.Log
import com.cruxcoach.android.nostr.NostrConfig
import com.cruxcoach.android.nostr.NostrEventPolicy
import com.cruxcoach.android.nostr.NostrPublicEventBuilder
import com.cruxcoach.android.nostr.NostrRelayPool
import com.cruxcoach.android.payment.model.NostrProfileData
import com.cruxcoach.db.secure.SecureDatabase
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.verifyId
import com.vitorpamplona.quartz.nip01Core.crypto.verifySignature
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** What the read relays hold as a user's published Kind-0. */
sealed interface PublishedProfileLookup {
    data class Found(val event: Event) : PublishedProfileLookup

    /** The relays answered without one. */
    data object None : PublishedProfileLookup

    /** No relay answered in time. */
    data object Unreachable : PublishedProfileLookup
}

@Singleton
class NostrProfileManager @Inject constructor(
    private val eventBuilder: NostrPublicEventBuilder,
    private val relayPool: NostrRelayPool,
    private val database: SecureDatabase
) {
    private val profileQueries get() = database.nostrProfilesQueries

    /**
     * Persist the user's profile in the encrypted local database without
     * signing or sending a Nostr event. The last published Kind-0 timestamp is
     * preserved so a later explicit publication can still replace it.
     */
    fun saveLocalProfile(
        pubkey: String,
        displayName: String?,
        lightningAddress: String?,
        picture: String?,
        about: String? = null,
        banner: String? = null,
        nip05: String? = null,
        website: String? = null,
    ): NostrProfileData {
        val lastPublishedAt = profileQueries.getLastEventCreatedAt(pubkey)
            .executeAsOneOrNull()
            ?.last_event_created_at
        profileQueries.upsert(
            pubkey = pubkey,
            display_name = displayName?.takeIf { it.isNotBlank() },
            lightning_address = lightningAddress?.takeIf { it.isNotBlank() },
            picture_url = picture?.takeIf { it.isNotBlank() },
            updated_at = System.currentTimeMillis() / 1000,
            banner_url = banner?.takeIf { it.isNotBlank() },
            nip05 = nip05?.takeIf { it.isNotBlank() },
            website = website?.takeIf { it.isNotBlank() },
            about = about?.takeIf { it.isNotBlank() },
            local_primary = 1,
            last_event_created_at = lastPublishedAt,
        )
        return NostrProfileData(
            pubkey = pubkey,
            displayName = displayName?.takeIf { it.isNotBlank() },
            lightningAddress = lightningAddress?.takeIf { it.isNotBlank() },
            pictureUrl = picture?.takeIf { it.isNotBlank() },
            bannerUrl = banner?.takeIf { it.isNotBlank() },
            nip05 = nip05?.takeIf { it.isNotBlank() },
            website = website?.takeIf { it.isNotBlank() },
            about = about?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * Publish a Kind 0 metadata event with the given fields and refresh
     * the local cache so subsequent [getProfile] calls see the new
     * values without a relay round-trip. `about` is now a parameter
     * (was hardcoded to "CruxCoach User"); pass null/empty to omit.
     *
     * Returns the [NostrProfileData] that was published (= what the
     * cache now holds). Returns null if signing or relay submission
     * threw — caller should treat that as "publish failed, retry".
     */
    suspend fun publishProfile(
        displayName: String?,
        lightningAddress: String?,
        picture: String?,
        about: String? = null,
        banner: String? = null,
        nip05: String? = null,
        website: String? = null,
    ): NostrProfileData? {
        return try {
            val content = JSONObject().apply {
                displayName?.takeIf { it.isNotBlank() }?.let { put("name", it) }
                lightningAddress?.takeIf { it.isNotBlank() }?.let { put("lud16", it) }
                picture?.takeIf { it.isNotBlank() }?.let { put("picture", it) }
                about?.takeIf { it.isNotBlank() }?.let { put("about", it) }
                banner?.takeIf { it.isNotBlank() }?.let { put("banner", it) }
                nip05?.takeIf { it.isNotBlank() }?.let { put("nip05", it) }
                website?.takeIf { it.isNotBlank() }?.let { put("website", it) }
            }.toString()

            val event = eventBuilder.buildSignedEvent(
                kind = KIND_METADATA,
                content = content,
                tags = emptyList()
            )
            // Use sendEventWithStats so we can fail-closed when zero
            // relays accepted: previously the local profileQueries cache
            // got upserted regardless of relay outcome, so a "0/N
            // accepted" result diverged silently from what other clients
            // actually saw. Now the caller sees null and surfaces the
            // localized publish-failed Snackbar.
            val (attempted, accepted) = relayPool.sendEventWithStats(event)
            if (accepted == 0 && attempted > 0) {
                Log.w(TAG, "publishProfile: zero relays accepted attempted=$attempted — abort cache write")
                return null
            }

            val ownPubkey = event.pubKey
            // Cache the freshly-published profile under the stale-event
            // guard. The signed event's own `createdAt` (NIP-01 Unix
            // seconds) is what gets compared on the next write — a
            // stale Kind-0 racing in from a mis-configured relay later
            // can't pin an older lud16 over this publish.
            cacheProfileIfNewer(
                pubkey = ownPubkey,
                eventCreatedAt = event.createdAt,
                displayName = displayName?.takeIf { it.isNotBlank() },
                lightningAddress = lightningAddress?.takeIf { it.isNotBlank() },
                pictureUrl = picture?.takeIf { it.isNotBlank() },
                bannerUrl = banner?.takeIf { it.isNotBlank() },
                nip05 = nip05?.takeIf { it.isNotBlank() },
                website = website?.takeIf { it.isNotBlank() },
                about = about?.takeIf { it.isNotBlank() },
                localPrimary = true,
            )
            NostrProfileData(
                pubkey = ownPubkey,
                displayName = displayName?.takeIf { it.isNotBlank() },
                lightningAddress = lightningAddress?.takeIf { it.isNotBlank() },
                pictureUrl = picture?.takeIf { it.isNotBlank() },
                bannerUrl = banner?.takeIf { it.isNotBlank() },
                nip05 = nip05?.takeIf { it.isNotBlank() },
                website = website?.takeIf { it.isNotBlank() },
                about = about?.takeIf { it.isNotBlank() },
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to publish profile", e)
            null
        }
    }

    suspend fun getProfile(pubkey: String): NostrProfileData? {
        // TTL-gated cache: a profile cached longer than
        // [PROFILE_CACHE_TTL_SECONDS] is treated as potentially stale
        // and re-fetched from relays on the next lookup. Without this
        // an Alice→Bob profile update silently never reached Bob —
        // his cache for Alice was set on first contact and was never
        // invalidated, so Alice could rename / change picture / fix
        // her LUD16 and Bob's app would forever render the old
        // version. The "no live-sub on kind 0" gap (FEAT-002 §11
        // captured the trade-off) was originally accepted because
        // profile-update propagation was not a 0.1.x release goal,
        // but Aurora-import + community climbs in 0.1.4 surfaced it
        // as a visible UX bug.
        //
        // Stale fetch keeps the cached row as fallback if the relay
        // fetch fails — so a momentary network outage doesn't blank
        // the displayed profile.
        val cached = getCachedProfile(pubkey)
        if (cached != null && isLocalPrimary(pubkey)) return cached
        // Single-column SELECT on a NOT NULL column — SQLDelight
        // generates `Query<Long>` so executeAsOneOrNull() returns
        // Long? directly (null when no row matches the pubkey).
        val cacheUpdatedAt: Long? = profileQueries.getCacheUpdatedAt(pubkey).executeAsOneOrNull()
        val cacheAgeSec = cacheUpdatedAt?.let { (System.currentTimeMillis() / 1000) - it }
        if (cached != null && cacheAgeSec != null && cacheAgeSec < PROFILE_CACHE_TTL_SECONDS) {
            return cached
        }
        val refreshed = fetchProfileFromRelays(pubkey)
        return refreshed ?: cached
    }

    /** Force-bypass the TTL cache and fetch the latest Kind-0 directly
     *  from relays. Used by the NostrProfile / SetterDetail screens'
     *  on-resume hook so opening the screen always shows the freshest
     *  profile state without waiting for the TTL to expire. Stale
     *  fetch keeps the cached row as fallback (same contract as
     *  [getProfile]'s stale-tolerance) if the relay fetch fails. */
    suspend fun refreshProfile(pubkey: String): NostrProfileData? {
        val cached = getCachedProfile(pubkey)
        if (cached != null && isLocalPrimary(pubkey)) return cached
        val refreshed = fetchProfileFromRelays(pubkey)
        return refreshed ?: cached
    }

    suspend fun getLightningAddress(pubkey: String): String? {
        val cached = profileQueries.getLightningAddress(pubkey).executeAsOneOrNull()
            ?.lightning_address
        if (cached != null) return cached

        val profile = fetchProfileFromRelays(pubkey)
        return profile?.lightningAddress
    }

    /**
     * Cache-only lookup — never touches relays, never times out.
     * For paths that can't afford the 10 s relay-fetch budget on a
     * cache miss (e.g. saveDraft, where the user expects an instant
     * "draft saved" snackbar). Returns null on miss; callers fall
     * back to whatever stub they use for unknown profiles.
     */
    fun getProfileFromCache(pubkey: String): NostrProfileData? = getCachedProfile(pubkey)

    private fun isLocalPrimary(pubkey: String): Boolean =
        profileQueries.isLocalPrimary(pubkey).executeAsOneOrNull() == 1L

    private fun getCachedProfile(pubkey: String): NostrProfileData? {
        val row = profileQueries.getByPubkey(pubkey).executeAsOneOrNull() ?: return null
        return NostrProfileData(
            pubkey = row.pubkey,
            displayName = row.display_name,
            lightningAddress = row.lightning_address,
            pictureUrl = row.picture_url,
            bannerUrl = row.banner_url,
            nip05 = row.nip05,
            website = row.website,
            about = row.about,
        )
    }

    private suspend fun fetchProfileFromRelays(pubkey: String): NostrProfileData? {
        return try {
            val filter = """{"kinds":[0],"authors":["$pubkey"],"limit":1}"""
            // Collect from every relay until EOSE (or the pool times
            // out), then pick the event with the highest `createdAt`.
            // Pre-fix this used `firstOrNull()`, which let whichever
            // relay answered first win — a hostile or NIP-16-broken
            // relay could deliver an older Kind-0 ahead of the freshest
            // one and pin a stale lud16 in the cache.
            //
            // skipDedup=true: this is a one-shot historical query, not
            // a live stream. NostrRelayPool's `seenEventIds` cache is
            // shared across every subscriber in the process; on the
            // second fetchProfile call for the same pubkey the kind:0
            // event ID would already be present from the first call
            // and toList() would silently return empty. Same pattern
            // as BackupRepository.queryAllValid and NotificationPollWorker.
            //
            // closeOnEose=true: terminate the flow after every relay
            // signals end-of-stored-events instead of waiting for the
            // full RELAY_TIMEOUT_MS — keeps profile blur-fetch latency
            // close to the slowest responsive relay.
            val collected: List<String> = withTimeoutOrNull(NostrConfig.RELAY_TIMEOUT_MS) {
                relayPool.subscribe(filter, skipDedup = true, closeOnEose = true).toList()
            } ?: emptyList()
            if (collected.isEmpty()) return null

            // Try newest-first, but authenticate each candidate before it can
            // win. A malicious relay must not suppress a genuine profile by
            // prepending an invalid far-future event.
            val candidates = collected.mapNotNull { json ->
                runCatching { Event.fromJson(json) to json }.getOrNull()
            }.sortedByDescending { it.first.createdAt }
            candidates.firstNotNullOfOrNull { (_, json) ->
                parseAndCacheProfile(pubkey, json)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch profile for $pubkey", e)
            null
        }
    }

    /**
     * The newest verified Kind-0 of [pubkey] on the read relays, as signed. Reads
     * only: the cache stays as it is, so locally saved fields never mix into it.
     * Tells "no relay has one" apart from "no relay answered", so a caller does
     * not mistake an offline moment for an empty profile.
     */
    suspend fun fetchPublishedProfile(pubkey: String): PublishedProfileLookup {
        // Without read relays nothing is published where this app could look.
        if (relayPool.readRelays().isEmpty()) return PublishedProfileLookup.None
        return try {
            val filter = """{"kinds":[0],"authors":["$pubkey"],"limit":1}"""
            // Same one-shot query as fetchProfileFromRelays; null when it timed out.
            val collected: List<String>? = withTimeoutOrNull(NostrConfig.RELAY_TIMEOUT_MS) {
                relayPool.subscribe(filter, skipDedup = true, closeOnEose = true).toList()
            }
            val newest = collected.orEmpty()
                .mapNotNull { runCatching { verifiedProfileEvent(pubkey, it) }.getOrNull() }
                .maxByOrNull { it.createdAt }
            when {
                newest != null -> PublishedProfileLookup.Found(newest)
                // A failed relay also counts as done, so "done" alone is not an answer:
                // at least one relay must be connected.
                collected != null && relayPool.connectedRelayCount.value > 0 -> PublishedProfileLookup.None
                else -> PublishedProfileLookup.Unreachable
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch the published profile for ${pubkey.take(8)}", e)
            PublishedProfileLookup.Unreachable
        }
    }

    private fun parseAndCacheProfile(pubkey: String, eventJson: String): NostrProfileData? {
        return try {
            val event = verifiedProfileEvent(pubkey, eventJson) ?: return null

            val content = JSONObject(event.content)
            val displayName = content.optString("name").takeIf { it.isNotBlank() }
            val lud16 = content.optString("lud16").takeIf { it.isNotBlank() }
            val picture = content.optString("picture").takeIf { it.isNotBlank() }
            val banner = content.optString("banner").takeIf { it.isNotBlank() }
            val nip05 = content.optString("nip05").takeIf { it.isNotBlank() }
            val website = content.optString("website").takeIf { it.isNotBlank() }
            val about = content.optString("about").takeIf { it.isNotBlank() }

            // Stale-event guard: an older Kind-0 arriving after a newer
            // one (mis-configured relay, slow delivery, hostile race)
            // is rejected before the upsert. The signed event's own
            // `createdAt` is the comparison key — wall-clock would let
            // out-of-order relay deliveries silently overwrite a fresh
            // lud16 with a stale one and re-route zaps.
            val written = cacheProfileIfNewer(
                pubkey = pubkey,
                eventCreatedAt = event.createdAt,
                displayName = displayName,
                lightningAddress = lud16,
                pictureUrl = picture,
                bannerUrl = banner,
                nip05 = nip05,
                website = website,
                about = about,
                localPrimary = false,
            )
            if (!written) {
                Log.i(TAG, "skip stale Kind-0 for $pubkey created_at=${event.createdAt}")
                // Return the cache view (callers expect non-null on
                // success; the freshest data is already there). Falling
                // through to a re-read keeps the contract intact for
                // the unusual "we got a stale event but the row was
                // already populated by something newer" path.
                return getCachedProfile(pubkey)
            }

            NostrProfileData(
                pubkey = pubkey,
                displayName = displayName,
                lightningAddress = lud16,
                pictureUrl = picture,
                bannerUrl = banner,
                nip05 = nip05,
                website = website,
                about = about,
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse profile event", e)
            null
        }
    }

    /**
     * Atomic stale-event-guarded upsert: writes the incoming Kind-0
     * fields only if [eventCreatedAt] is strictly newer than the
     * cached `last_event_created_at` (or the row is absent / the
     * cached value is NULL — pre-migration writers).
     *
     * Wrapped in a SQLDelight transaction so the read + write pair is
     * atomic against parallel writes for the same pubkey. Returns
     * `true` when the upsert ran, `false` when the incoming event was
     * stale and skipped — callers can then surface the latter as a
     * silent skip log.
     *
     * SQLite 3.18 (Android API 26 baseline) doesn't speak
     * `ON CONFLICT … DO UPDATE` (introduced in 3.24), so the guard
     * lives in Kotlin instead of as a single SQL statement. The
     * transaction keeps it safe under parallel writers.
     */
    private fun cacheProfileIfNewer(
        pubkey: String,
        eventCreatedAt: Long,
        displayName: String?,
        lightningAddress: String?,
        pictureUrl: String?,
        bannerUrl: String?,
        nip05: String?,
        website: String?,
        about: String?,
        localPrimary: Boolean,
    ): Boolean {
        var wrote = false
        database.nostrProfilesQueries.transaction {
            val existingIsLocalPrimary = profileQueries.isLocalPrimary(pubkey)
                .executeAsOneOrNull() == 1L
            if (existingIsLocalPrimary && !localPrimary) {
                return@transaction
            }
            val existing = profileQueries.getLastEventCreatedAt(pubkey)
                .executeAsOneOrNull()
                ?.last_event_created_at
            if (existing != null && eventCreatedAt <= existing) {
                return@transaction
            }
            profileQueries.upsert(
                pubkey = pubkey,
                display_name = displayName,
                lightning_address = lightningAddress,
                picture_url = pictureUrl,
                updated_at = System.currentTimeMillis() / 1000,
                banner_url = bannerUrl,
                nip05 = nip05,
                website = website,
                about = about,
                local_primary = if (localPrimary || existingIsLocalPrimary) 1 else 0,
                last_event_created_at = eventCreatedAt,
            )
            wrote = true
        }
        return wrote
    }

    companion object {
        private const val TAG = "NostrProfileManager"
        private const val KIND_METADATA = 0
        /** TTL for cached profiles (in seconds). Picked to balance
         *  bandwidth (a re-fetch costs one REQ per relay) against the
         *  worst-case "user updated their NIP-05 / lud16 / display
         *  name and other devices showed the old value for X" delay.
         *  30 minutes covers the gap without making profile views
         *  spam relays — the cached value still wins for the bulk
         *  of intra-session lookups. */
        const val PROFILE_CACHE_TTL_SECONDS = 30L * 60L
    }
}

/**
 * The event in [eventJson] if it is a valid Kind-0 of [pubkey]. Relay is
 * untrusted: verify pubkey, kind, and Schnorr signature before trusting the
 * profile content. Without this, any relay can return a forged kind:0 that
 * overwrites the cached lud16 and redirects zaps to an attacker wallet.
 *
 * Outside the class on purpose: a member that names Quartz's [Event] in its
 * signature makes mockk's inline mocking of [NostrProfileManager] load Event,
 * which the unit-test JVM cannot (Quartz is built for a newer Java), and every
 * test that mocks the class breaks.
 */
private fun verifiedProfileEvent(pubkey: String, eventJson: String): Event? {
    val event = runCatching { Event.fromJson(eventJson) }.getOrNull() ?: return null
    val signatureValid = event.verifySignature()
    val idValid = signatureValid && event.verifyId()
    if (!NostrEventPolicy.accepts(
            actualPubkey = event.pubKey,
            actualKind = event.kind,
            expectedPubkey = pubkey,
            expectedKind = PROFILE_KIND,
            signatureValid = signatureValid,
            idValid = idValid,
        )
    ) {
        Log.w(PROFILE_LOG_TAG, "Profile event author/kind/signature/id invalid for ${pubkey.take(8)}")
        return null
    }
    val nowSeconds = System.currentTimeMillis() / 1000
    if (!NostrEventPolicy.isCreatedAtAcceptable(event.createdAt, nowSeconds)) {
        Log.w(PROFILE_LOG_TAG, "Profile event timestamp too far in future for ${pubkey.take(8)}")
        return null
    }
    return event
}

private const val PROFILE_LOG_TAG = "NostrProfileManager"
private const val PROFILE_KIND = 0
