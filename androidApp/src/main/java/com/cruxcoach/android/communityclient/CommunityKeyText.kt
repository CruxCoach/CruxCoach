package com.cruxcoach.android.communityclient

import com.cruxcoach.android.ui.settings.ImportFormat
import com.cruxcoach.android.ui.settings.detectKeyImportFormat
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip19Bech32.Nip19Parser
import com.vitorpamplona.quartz.nip19Bech32.entities.NSec
import com.vitorpamplona.quartz.nip19Bech32.toNsec
import com.vitorpamplona.quartz.nip49PrivKeyEnc.Nip49

// Kept apart from CommunityAccount.kt: these need Quartz, which the JVM unit tests cannot load.

/** What a pasted key turned out to be. */
internal sealed interface PastedKey {
    data class Secret(val secret: ByteArray) : PastedKey
    data object NeedsPassword : PastedKey
    data object WrongPassword : PastedKey
    data object Invalid : PastedKey
}

/** Reads a key brought from the Buzz app: nsec, ncryptsec (with [password]) or 64 hex digits. */
internal fun parsePastedKey(raw: String, password: String?): PastedKey {
    val input = raw.trim()
    val lower = input.lowercase()
    val hex: String? = when (detectKeyImportFormat(lower)) {
        ImportFormat.NSEC -> runCatching { Nip19Parser.parseAll(lower).filterIsInstance<NSec>().firstOrNull()?.hex }.getOrNull()
        ImportFormat.NCRYPTSEC -> {
            if (password.isNullOrEmpty()) return PastedKey.NeedsPassword
            runCatching { Nip49().decrypt(lower, password) }.getOrNull() ?: return PastedKey.WrongPassword
        }
        ImportFormat.HEX -> lower
        else -> null
    }
    val secret = hex?.hexToByteArray()?.takeIf(CommunityKeyDerivation::isValidSecret) ?: return PastedKey.Invalid
    return PastedKey.Secret(secret)
}

/** The own key as ncryptsec (NIP-49, scrypt), the default way it leaves the app. */
internal fun exportCommunityKey(secret: ByteArray, password: String): String = Nip49().encrypt(secret.toHexKey(), password)

/** The own key as a plain nsec, the only form the Buzz app reads. Shown only after an extra tap. */
internal fun nsecOf(secret: ByteArray): String = secret.toNsec()
