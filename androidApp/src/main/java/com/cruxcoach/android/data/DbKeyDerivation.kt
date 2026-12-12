package com.cruxcoach.android.data

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The key derivation [SqlCipherKeyManager] applies to its master key: HKDF-SHA256 (RFC 5869) with
 * one label per database. Pure, so JVM tests check it without the Keystore or the SQLCipher library.
 */
internal object DbKeyDerivation {
    private val INFO_COMMUNITY_DB = "cruxcoach-community-db".toByteArray()

    /**
     * The key of the community cache file of [pubkeyHex] (#73): its own label, the community key as
     * salt, so two community keys never share a cache key, nor one with another database.
     */
    fun communityKey(masterKey: ByteArray, pubkeyHex: String): ByteArray =
        hkdfSha256(masterKey, pubkeyHex.toByteArray(), INFO_COMMUNITY_DB, 32)

    /** HKDF-SHA256 extract-then-expand (RFC 5869). */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        // Extract
        val prk = hmacSha256(salt, ikm)
        // Expand
        val n = (length + 31) / 32
        val okm = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        for (i in 1..n) {
            t = hmacSha256(prk, t + info + byteArrayOf(i.toByte()))
            val copyLen = minOf(32, length - offset)
            System.arraycopy(t, 0, okm, offset, copyLen)
            offset += copyLen
        }
        prk.fill(0)
        return okm
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
