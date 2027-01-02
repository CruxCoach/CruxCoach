package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunitySigner
import com.cruxcoach.communityclient.EventVerifier
import com.cruxcoach.communityclient.SchnorrVerifier
import com.cruxcoach.communityclient.SelfCipher
import com.cruxcoach.communityclient.SignerNoAnswerException
import com.cruxcoach.communityclient.SignerRefusedException
import com.cruxcoach.communityclient.UnsignedEvent
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.crypto.verifyId
import com.vitorpamplona.quartz.nip01Core.crypto.verifySignature
import com.vitorpamplona.quartz.nip01Core.signers.NostrSigner as QuartzSigner
import com.vitorpamplona.quartz.nip01Core.signers.SignerExceptions
import com.vitorpamplona.quartz.utils.Secp256k1Instance

/**
 * Signs community events with the app's identity: the local key or Amber,
 * whichever the user chose in the key settings. With Amber, each signature may
 * need the user's approval unless they allowed it permanently in Amber.
 */
internal class QuartzCommunitySigner(
    private val signer: () -> QuartzSigner,
    private val publicKey: () -> String = { signer().pubKey },
) : CommunitySigner {
    override val pubkey: String get() = publicKey()

    override suspend fun sign(event: UnsignedEvent): CommunityEvent {
        val signed: Event = answered {
            signer().sign(
                event.createdAt,
                event.kind,
                event.tags.map { it.toTypedArray() }.toTypedArray(),
                event.content,
            )
        }
        return signed.toCommunityEvent()
    }
}

/** Amber's refusal and its silence in the community's own words; every other failure stays as it is. */
private suspend fun <T> answered(ask: suspend () -> T): T = try {
    ask()
} catch (e: SignerExceptions.TimedOutException) {
    throw SignerNoAnswerException()
} catch (e: SignerExceptions.ManuallyUnauthorizedException) {
    throw SignerRefusedException()
} catch (e: SignerExceptions.AutomaticallyUnauthorizedException) {
    throw SignerRefusedException()
}

/** NIP-44 to the user's own key, through the local key or Amber, as the backup does it. */
internal class QuartzSelfCipher(
    private val signer: () -> QuartzSigner,
    private val publicKey: () -> String,
) : SelfCipher {
    override suspend fun encryptToSelf(plaintext: String): String = signer().nip44Encrypt(plaintext, publicKey())
    override suspend fun decryptFromSelf(ciphertext: String): String = signer().nip44Decrypt(ciphertext, publicKey())
}

/** Checks id and Schnorr signature with Quartz, like the app's other relay reads. */
internal object QuartzEventVerifier : EventVerifier {
    override fun verify(event: CommunityEvent): Boolean {
        val quartz = Event(event.id, event.pubkey, event.createdAt, event.kind, event.tags.map { it.toTypedArray() }.toTypedArray(), event.content, event.sig)
        return runCatching { quartz.verifyId() && quartz.verifySignature() }.getOrDefault(false)
    }
}

/** BIP-340 checks for NIP-OA owner attestations, with the secp256k1 Quartz verifies events with. */
internal object QuartzSchnorrVerifier : SchnorrVerifier {
    override fun verify(pubkeyHex: String, digest: ByteArray, sigHex: String): Boolean =
        runCatching { Secp256k1Instance.verifySchnorr(sigHex.hexToByteArray(), digest, pubkeyHex.hexToByteArray()) }.getOrDefault(false)
}

internal fun Event.toCommunityEvent(): CommunityEvent =
    CommunityEvent(id, pubKey, createdAt, kind, tags.map { it.toList() }, content, sig)
