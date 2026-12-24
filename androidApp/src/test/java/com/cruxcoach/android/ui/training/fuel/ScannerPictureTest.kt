package com.cruxcoach.android.ui.training.fuel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the barcode scanner says that the camera shows nothing. */
class ScannerPictureTest {
    @Test fun `the frames of a camera that is switched off are black`() {
        assertTrue(isBlack(ByteArray(1280 * 720)))
        // Video range: black is 16.
        assertTrue(isBlack(ByteArray(1280 * 720) { 16 }))
    }

    @Test fun `a dim picture is a picture`() {
        // A dark kitchen with one lit corner; bytes above 127 are negative in Kotlin.
        val frame = ByteArray(1280 * 720) { i -> if (i % 1280 > 1200 && i / 1280 < 80) 180.toByte() else 18 }
        assertFalse(isBlack(frame))
    }
}
