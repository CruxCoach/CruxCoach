package com.cruxcoach.android.data

import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The key of a community cache file (#73): HKDF-SHA256 of the database master key with its own
 * label and the community key as salt. Two community keys never share a cache key, nor the cache
 * one with the secure database of the same key. (The master key itself lives in the Android
 * Keystore and is not part of a JVM test.)
 */
class DbKeyDerivationTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val master = ByteArray(32) { (it * 11 + 3).toByte() }
    private val keyA = "a1".repeat(32)
    private val keyB = "b0".repeat(32)

    @Test
    fun hkdf_matchesRfc5869_testCase1() {
        val okm = DbKeyDerivation.hkdfSha256(
            ikm = ByteArray(22) { 0x0b },
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42,
        )
        assertContentEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"), okm)
    }

    @Test
    fun twoCommunityKeys_getTwoCacheKeys_theSameKeyAlwaysTheSame() {
        val a = DbKeyDerivation.communityKey(master, keyA)
        assertEquals(32, a.size)
        assertContentEquals(a, DbKeyDerivation.communityKey(master.copyOf(), keyA), "the same key reopens its file")
        assertFalse(a.contentEquals(DbKeyDerivation.communityKey(master, keyB)))
        // Another phone (another master key) derives another key for the same community key.
        assertFalse(a.contentEquals(DbKeyDerivation.communityKey(ByteArray(32) { 1 }, keyA)))
    }

    @Test
    fun theCacheKey_isNotTheSecureDatabaseKey_ofTheSameCommunityKey() {
        val secure = DbKeyDerivation.hkdfSha256(master, keyA.toByteArray(), "cruxcoach-secure-db".toByteArray(), 32)
        val athlete = DbKeyDerivation.hkdfSha256(master, keyA.toByteArray(), "cruxcoach-athlete-db".toByteArray(), 32)
        val cache = DbKeyDerivation.communityKey(master, keyA)
        assertFalse(cache.contentEquals(secure))
        assertFalse(cache.contentEquals(athlete))
    }
}
