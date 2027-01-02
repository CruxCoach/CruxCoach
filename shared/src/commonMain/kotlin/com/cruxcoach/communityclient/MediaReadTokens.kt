package com.cruxcoach.communityclient

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.io.encoding.Base64

/** Blossom authorization events (BUD-01/BUD-11). */
internal const val BLOSSOM_AUTH_KIND = 24242

/**
 * A Blossom read token for every blob on [serverHost] (kind:24242, `t=get`, the `server` tag, no
 * `x`): on a relay without NIP-FI enforcement (ours) such a token covers the whole host while
 * `created_at` is under an hour old and `expiration` is ahead (buzz-media `auth.rs`). The content
 * must not be empty.
 */
fun CommunityEventTemplates.mediaReadToken(serverHost: String, createdAt: Long): UnsignedEvent = UnsignedEvent(
    createdAt = createdAt,
    kind = BLOSSOM_AUTH_KIND,
    tags = listOf(
        listOf("t", "get"),
        listOf("server", serverHost),
        listOf("expiration", (createdAt + MediaReadTokens.LIFETIME_SECONDS).toString()),
    ),
    content = "Read community media",
)

/** What reading media needs from the user right now. */
enum class ReadTokenState {
    /** A token is there, or the key on this phone signs one without asking. */
    READY,

    /** Amber: images wait for a tap on "Load images", which asks for one signature. */
    NEEDS_APPROVAL,

    /** Amber is asking. */
    SIGNING,

    /** The signature was refused or failed: "Retry". */
    REFUSED,
}

/**
 * The community's media read token, kept in memory only and signed through the signer port. One
 * signature serves an hour of images: `created_at` lies [BACKDATE_SECONDS] back (a phone clock up
 * to a minute ahead of the relay's stays inside its 5 s future limit), and the token is signed
 * again once it is [RESIGN_AFTER_SECONDS] old, ahead of the relay's 3600 s age limit with five
 * minutes for a phone clock behind the relay's. With the key on this phone ([needsUser] false) it
 * signs when a load needs it; with Amber only [approve] signs, after a tap.
 *
 * The token never reaches a log, a file, an exception message or [toString].
 */
class MediaReadTokens(
    private val serverHost: String,
    private val signer: CommunitySigner,
    private val clock: UnixClock,
    private val needsUser: () -> Boolean,
) {
    private class Token(val header: String, val createdAt: Long) {
        override fun toString(): String = "Token(createdAt=$createdAt)"
    }

    private val token = MutableStateFlow<Token?>(null)
    private val signing = Mutex()
    private val _state = MutableStateFlow(ReadTokenState.READY)
    private val _approvals = MutableStateFlow(0)

    val state: StateFlow<ReadTokenState> = _state.asStateFlow()

    /** Goes up each time a tap brought a token, so images that waited for one load again. */
    val approvals: StateFlow<Int> = _approvals.asStateFlow()

    /** `Nostr <base64 event>` of a token young enough, without signing; null if there is none. */
    fun currentHeader(): String? = token.value?.takeIf { fresh(it) }?.header

    /** A token for a load: the current one, else a new one signed without asking; null when only the user can sign (Amber). */
    suspend fun header(): String? {
        currentHeader()?.let { return it }
        if (needsUser()) {
            _state.update { if (it == ReadTokenState.READY) ReadTokenState.NEEDS_APPROVAL else it }
            return null
        }
        return signing.withLock {
            currentHeader() ?: try {
                sign()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    /** The user tapped "Load images": one signature (Amber asks), which serves the next hour. True once a token is there. */
    suspend fun approve(): Boolean {
        if (currentHeader() != null) return true
        return signing.withLock {
            if (currentHeader() != null) return@withLock true
            _state.value = ReadTokenState.SIGNING
            val signed = try {
                sign()
                true
            } catch (e: CancellationException) {
                _state.value = ReadTokenState.NEEDS_APPROVAL
                throw e
            } catch (e: Exception) {
                false
            }
            _state.value = if (signed) ReadTokenState.READY else ReadTokenState.REFUSED
            if (signed) _approvals.update { it + 1 }
            signed
        }
    }

    /** The relay refused [header] (401): it is dropped, so the next load signs a new one. */
    fun invalidate(header: String) {
        token.update { if (it?.header == header) null else it }
    }

    /** Forgets the token (the community's media are wiped from the phone). */
    fun clear() {
        token.value = null
    }

    private suspend fun sign(): String {
        val createdAt = clock.nowSeconds() - BACKDATE_SECONDS
        val event = signer.sign(CommunityEventTemplates.mediaReadToken(serverHost, createdAt))
        val header = "Nostr " + Base64.encode(event.toJson().encodeToByteArray())
        token.value = Token(header, createdAt)
        return header
    }

    private fun fresh(t: Token): Boolean = (clock.nowSeconds() - t.createdAt) in 0 until RESIGN_AFTER_SECONDS

    override fun toString(): String = "MediaReadTokens(server=$serverHost, token=${if (token.value != null) "held" else "none"})"

    companion object {
        /** `expiration` is `created_at` plus this. */
        const val LIFETIME_SECONDS = 3_600L

        /** How far `created_at` lies back. */
        const val BACKDATE_SECONDS = 60L

        /** Age (from `created_at`) at which the next load signs a new token. */
        const val RESIGN_AFTER_SECONDS = 3_300L
    }
}
