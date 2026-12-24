package com.cruxcoach.android.community

import com.cruxcoach.android.communityclient.shortNpubOf

/**
 * What the catalogue stores for a setter without a profile name: this and the first 16 hex characters of the key. The
 * catalogue is built with the same text, so it stays in the database; on screen it says nothing anyone could look up.
 */
private const val STORED_STUB = "npub:"

/** The setter as shown: the stored name, else the short form of [pubkey] ("npub1abc…xyz"), else what is stored. */
internal fun setterName(stored: String?, pubkey: String?): String? =
    stored?.takeIf { it.isNotBlank() && !it.startsWith(STORED_STUB) }
        ?: pubkey?.takeIf { it.isNotBlank() }?.let(::shortNpubOf)
        ?: stored?.takeIf { it.isNotBlank() }

/** The letter in a setter's round picture; "?" while there is only a key. */
internal fun setterInitial(name: String?): Char =
    name?.takeIf { it.isNotBlank() && !it.startsWith("npub1") && !it.startsWith(STORED_STUB) }?.first()?.uppercaseChar() ?: '?'
