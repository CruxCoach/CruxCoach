package com.cruxcoach.android.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OldBetaPreviewsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `the pictures of an earlier version go and nothing else does`() {
        val cache = folder.newFolder("cache")
        val previews = File(cache, "verified_beta_thumbnails_v1").apply { mkdirs() }
        repeat(3) { File(previews, "picture$it").writeBytes(ByteArray(1024)) }
        File(previews, "unfinished").mkdirs()
        val other = File(cache, "recap").apply { mkdirs() }.let { File(it, "card.png") }.apply { writeText("keep") }

        assertTrue(deleteOldBetaPreviews(cache))

        assertFalse(previews.exists())
        assertEquals("keep", other.readText())
        assertFalse("nothing left to do at the next start", deleteOldBetaPreviews(cache))
    }

    @Test fun `a new installation has nothing to delete`() {
        assertFalse(deleteOldBetaPreviews(folder.newFolder("cache")))
    }
}
