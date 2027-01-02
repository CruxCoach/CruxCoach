package com.cruxcoach.android.data

import java.io.File

/**
 * Up to 0.2.5 the app kept preview pictures of beta videos on the phone, up to
 * 64 MB. The list shows links only now and nothing reads them any more.
 * Returns whether there was something to delete.
 */
internal fun deleteOldBetaPreviews(cacheDir: File): Boolean {
    val previews = File(cacheDir, "verified_beta_thumbnails_v1")
    return previews.exists() && previews.deleteRecursively()
}
