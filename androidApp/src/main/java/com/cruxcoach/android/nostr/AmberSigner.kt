package com.cruxcoach.android.nostr

import android.content.ContentResolver
import android.content.Intent
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import com.vitorpamplona.quartz.nip01Core.signers.NostrSigner
import com.vitorpamplona.quartz.nip01Core.signers.SignerExceptions
import com.vitorpamplona.quartz.nip55AndroidSigner.api.IResult
import com.vitorpamplona.quartz.nip55AndroidSigner.api.SignerResult
import com.vitorpamplona.quartz.nip55AndroidSigner.client.NostrSignerExternal
import com.vitorpamplona.quartz.nip55AndroidSigner.client.handlers.ForegroundRequestHandler
import com.vitorpamplona.quartz.nip57Zaps.LnZapPrivateEvent
import com.vitorpamplona.quartz.nip57Zaps.LnZapRequestEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Amber (NIP-55), as Quartz's [NostrSignerExternal] asks it: silently where the user allowed that,
 * else in Amber's window. That one gives the user 30 seconds there, fixed; here it is
 * [ANSWER_TIMEOUT_MS], and leaving Amber without an answer ends the wait at once
 * ([AmberRequests]). Both end as [SignerExceptions.TimedOutException], unlike a refusal.
 */
internal class AmberSigner(
    pubKey: HexKey,
    packageName: String,
    contentResolver: ContentResolver,
) : NostrSigner(pubKey) {
    private val quartz = NostrSignerExternal(pubKey, packageName, contentResolver)
    private val silent = quartz.backgroundQuery
    private val window = ForegroundRequestHandler(pubKey, packageName, ANSWER_TIMEOUT_MS)
    private val requests = AmberRequests(CoroutineScope(SupervisorJob() + Dispatchers.Default))

    fun registerForegroundLauncher(launcher: (Intent) -> Unit) = window.launcher.registerForegroundLauncher(launcher)
    fun unregisterForegroundLauncher(launcher: (Intent) -> Unit) = window.launcher.unregisterForegroundLauncher(launcher)
    fun hasForegroundActivity(): Boolean = window.launcher.hasForegroundActivity()

    /** What Amber's window brought back; [back]: the app is on screen again, with no such window above it. */
    fun newResponse(data: Intent, back: () -> Boolean) {
        // An answer names its request, or brings several at once. Only Amber 6 says no without naming it.
        if (data.hasExtra("id") || data.hasExtra("results")) window.launcher.newResponse(data)
        else requests.leftWithoutAnswer(refused = data.hasExtra("rejected"), back)
    }

    override fun isWriteable(): Boolean = true
    override fun hasForegroundSupport(): Boolean = hasForegroundActivity()

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T : Event> sign(createdAt: Long, kind: Int, tags: Array<Array<String>>, content: String): T {
        val unsigned = Event(EventHasher.hashId(pubKey, createdAt, kind, tags, content), pubKey, createdAt, kind, tags, content, "")
        return ask("Could not sign", { silent.sign(unsigned) }, { window.sign(unsigned) }).event as T
    }

    override suspend fun nip04Encrypt(plaintext: String, toPublicKey: HexKey): String {
        if (plaintext.isBlank()) return ""
        return ask("Could not encrypt", { silent.nip04Encrypt(plaintext, toPublicKey) }, { window.nip04Encrypt(plaintext, toPublicKey) }).ciphertext
    }

    override suspend fun nip04Decrypt(ciphertext: String, fromPublicKey: HexKey): String {
        if (ciphertext.isBlank()) throw SignerExceptions.NothingToDecrypt()
        return ask("Could not decrypt", { silent.nip04Decrypt(ciphertext, fromPublicKey) }, { window.nip04Decrypt(ciphertext, fromPublicKey) }).plaintext
    }

    override suspend fun nip44Encrypt(plaintext: String, toPublicKey: HexKey): String {
        if (plaintext.isBlank()) return ""
        return ask("Could not encrypt", { silent.nip44Encrypt(plaintext, toPublicKey) }, { window.nip44Encrypt(plaintext, toPublicKey) }).ciphertext
    }

    override suspend fun nip44Decrypt(ciphertext: String, fromPublicKey: HexKey): String {
        if (ciphertext.isBlank()) throw SignerExceptions.NothingToDecrypt()
        return ask("Could not decrypt", { silent.nip44Decrypt(ciphertext, fromPublicKey) }, { window.nip44Decrypt(ciphertext, fromPublicKey) }).plaintext
    }

    override suspend fun deriveKey(nonce: HexKey): HexKey =
        ask("Could not derive key", { silent.deriveKey(nonce) }, { window.deriveKey(nonce) }).newPrivKey

    override suspend fun decryptZapEvent(event: LnZapRequestEvent): LnZapPrivateEvent {
        if (!event.isPrivateZap()) throw SignerExceptions.NothingToDecrypt()
        return ask("Could not decrypt private zap", { silent.decryptZapEvent(event) }, { window.decryptZapEvent(event) }).privateEvent
    }

    private suspend fun <T : IResult> ask(
        title: String,
        silently: suspend () -> SignerResult.RequestAddressed<T>?,
        inWindow: suspend () -> SignerResult.RequestAddressed<T>,
    ): T {
        val result = silently()
            ?: requests.untilLeft({ SignerResult.RequestAddressed.ManuallyRejected() }, inWindow)
            ?: SignerResult.RequestAddressed.TimedOut()
        if (result is SignerResult.RequestAddressed.Successful<T>) return result.result
        throw quartz.convertExceptions(title, result)
    }

    companion object {
        /** Unlocking the phone's key, reading what is asked and choosing takes some people longer than 30 s. */
        const val ANSWER_TIMEOUT_MS = 120_000L
    }
}
