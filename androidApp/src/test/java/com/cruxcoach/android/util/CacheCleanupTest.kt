package com.cruxcoach.android.util

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** What the app start clears from the cache after an import that was ended in the middle. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CacheCleanupTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val cache: File = context.cacheDir

    @Test
    fun `the downloads and databases of an interrupted import go, what a share continues from stays`() {
        val leftovers = listOf(
            "tension_tension-full.sqlite3", "tension_tension-full.sqlite3-journal", "blossom_tension-full.zst",
            "blossom_climbs-1.sqlite3", "blossom_backfill_locations.sqlite3", "moonboard_moonboard-full.sqlite3",
            "moonboard_beta_links.sqlite3", "quantum_quantum-full.sqlite3", "shinywall_shinywall-full.sqlite3",
            "beta_media_kilter.sqlite3", "bundled_geometry_decoy.sqlite3", "local_board_0123456789abcdef.sqlite3",
            "local_shinywall_0123456789abcdef.sqlite3-wal", "aurora_apk_db.sqlite3", "aurora_nested.apk",
        )
        val kept = listOf(
            "local_board_0123456789abcdef0123.gz", "local_shinywall_0123456789abcdef0123.gz",
            "local_share_update_0.2.6_0123456789abcdef.apk", "food_products_update.tsv", "recap/card.png",
        )
        cache.listFiles()?.forEach { it.deleteRecursively() }
        (leftovers + kept).forEach { File(cache, it).apply { parentFile?.mkdirs() }.writeText(it) }

        ApkShareHelper.cleanupCache(context)

        assertEquals(kept.sorted(), cache.walk().filter { it.isFile }.map { it.relativeTo(cache).path }.sorted().toList())
    }
}
