package com.cruxcoach.android.communityclient

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.cruxcoach.communityclient.Blurhash
import com.cruxcoach.communityclient.BlurhashEncoder
import com.cruxcoach.communityclient.MediaKind
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pictures prepared for sending, with real decoding and encoding (Robolectric's native
 * graphics): upright, at most 2048 px, JPEG unless transparent, and nothing but pixels in the
 * bytes. Drawn test pictures, no people. HEIC is not tested: Robolectric's graphics cannot
 * decode it (on a phone ImageDecoder does, and the same path writes a JPEG).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityMediaPrepareTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val files by lazy { OutgoingFiles(File(temp.root, "outgoing")) }
    private val preparer by lazy { MediaPreparer(files) }

    /** Four coloured quarters: red top left, green top right, blue bottom left, yellow bottom right. */
    private fun quarters(w: Int, h: Int, transparentCorner: Boolean = false): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun fill(l: Int, t: Int, color: Int) = canvas.drawRect(l.toFloat(), t.toFloat(), (l + w / 2).toFloat(), (t + h / 2).toFloat(), Paint().apply { this.color = color })
        fill(0, 0, Color.RED)
        fill(w / 2, 0, Color.GREEN)
        fill(0, h / 2, Color.BLUE)
        fill(w / 2, h / 2, Color.YELLOW)
        if (transparentCorner) canvas.drawRect(0f, 0f, w / 4f, h / 4f, Paint().apply { color = Color.TRANSPARENT; xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR) })
        return bitmap
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int = 95): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray()

    private fun segment(marker: Int, payload: ByteArray) =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((payload.size + 2) shr 8).toByte(), ((payload.size + 2) and 0xFF).toByte()) + payload

    /** EXIF (little-endian TIFF) with Orientation [orientation], a camera name and a GPS position. */
    private fun exif(orientation: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v and 0xFF); out.write(v shr 8 and 0xFF) }
        fun u32(v: Int) { u16(v and 0xFFFF); u16(v ushr 16) }
        out.write("Exif\u0000\u0000II".toByteArray(Charsets.ISO_8859_1))
        u16(42); u32(8)
        u16(3)
        u16(0x010F); u16(2); u32(4); out.write("Cam\u0000".toByteArray())
        u16(0x0112); u16(3); u32(1); u16(orientation); u16(0)
        u16(0x8825); u16(4); u32(1); u32(50)
        u32(0)
        u16(2)
        u16(0x0001); u16(2); u32(2); out.write("N\u0000\u0000\u0000".toByteArray())
        u16(0x0002); u16(5); u32(3); u32(80)
        u32(0)
        repeat(6) { u32(if (it % 2 == 0) 48 else 1) }
        return out.toByteArray()
    }

    /** A camera JPEG: the picture's bytes with EXIF (orientation, GPS), XMP and a comment put in after SOI. */
    private fun cameraJpeg(bitmap: Bitmap, orientation: Int): ByteArray {
        val plain = encode(bitmap, Bitmap.CompressFormat.JPEG)
        return plain.copyOf(2) +
            segment(0xE1, exif(orientation)) +
            segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta><exif:GPSLatitude>48,8.5N</exif:GPSLatitude></x:xmpmeta>".toByteArray()) +
            segment(0xFE, "Kai Weber".toByteArray()) +
            plain.copyOfRange(2, plain.size)
    }

    private fun ready(result: Prepared) = (result as? Prepared.Ready)?.attachment ?: error("not prepared: $result")
    private fun bytesOf(localName: String) = files.fileOf(localName)!!.readBytes()

    private fun near(pixel: Int, color: Int) =
        abs(Color.red(pixel) - Color.red(color)) < 60 && abs(Color.green(pixel) - Color.green(color)) < 60 && abs(Color.blue(pixel) - Color.blue(color)) < 60

    @Test
    fun aCameraJpeg_comesOutUpright_withoutExifGpsXmpOrComment() {
        // 300 × 200 as stored; orientation 6 says: turn 90° clockwise to show it.
        val input = cameraJpeg(quarters(300, 200), orientation = 6)
        assertEquals(6, MediaBytes.orientation(input))
        val a = ready(preparer.prepareImage { ByteArrayInputStream(input) })
        assertEquals(MediaKind.IMAGE, a.kind)
        assertEquals("image/jpeg", a.mime)
        assertEquals(200 to 300, a.width to a.height)
        val out = bytesOf(a.localName)
        assertEquals(a.size, out.size.toLong())
        assertEquals(MediaFixtures.sha256(out), a.sha256)
        assertTrue(MediaBytes.jpegMetadataFree(out), "only the plain JFIF header")
        assertFalse(hasMarker(out, 0xE1), "no APP1 (EXIF, XMP)")
        assertFalse(hasMarker(out, 0xE2), "no ICC profile")
        assertFalse(hasMarker(out, 0xFE), "no comment")
        val text = out.toString(Charsets.ISO_8859_1)
        for (gone in listOf("Exif", "Cam", "GPS", "xmpmeta", "Kai")) assertFalse(text.contains(gone), gone)
        // Turned clockwise: blue (bottom left) is now top left, red (top left) top right.
        val shown = BitmapFactory.decodeByteArray(out, 0, out.size)
        assertEquals(200, shown.width)
        assertEquals(300, shown.height)
        assertTrue(near(shown.getPixel(50, 75), Color.BLUE), "top left")
        assertTrue(near(shown.getPixel(150, 75), Color.RED), "top right")
        assertTrue(near(shown.getPixel(50, 225), Color.YELLOW), "bottom left")
        assertTrue(near(shown.getPixel(150, 225), Color.GREEN), "bottom right")
        assertTrue(Blurhash.isValid(a.blurhash!!))
        assertEquals(listOf(a.localName), files.dir.list()!!.toList(), "the copy of the original is gone")
    }

    /** True if [jpeg] has a segment with [marker] before its scan. */
    private fun hasMarker(jpeg: ByteArray, marker: Int): Boolean {
        var i = 2
        while (i + 4 <= jpeg.size) {
            val m = jpeg[i + 1].toInt() and 0xFF
            if (m == marker) return true
            if (m == 0xDA) return false
            i += 2 + ((jpeg[i + 2].toInt() and 0xFF) shl 8 or (jpeg[i + 3].toInt() and 0xFF))
        }
        return false
    }

    @Test
    fun aMirroredOrientation_isFlipped() {
        val a = ready(preparer.prepareImage { ByteArrayInputStream(cameraJpeg(quarters(200, 200), orientation = 2)) })
        val shown = BitmapFactory.decodeFile(files.fileOf(a.localName)!!.path)
        assertTrue(near(shown.getPixel(50, 50), Color.GREEN))
        assertTrue(near(shown.getPixel(150, 50), Color.RED))
    }

    @Test
    fun aBigPicture_isScaledTo2048OnTheLongSide() {
        val a = ready(preparer.prepareImage { ByteArrayInputStream(encode(quarters(3000, 1200), Bitmap.CompressFormat.PNG)) })
        assertEquals("image/jpeg", a.mime, "an opaque PNG becomes a JPEG")
        assertTrue(max(a.width!!, a.height!!) in 2040..2048, "${a.width}x${a.height}")
        assertTrue(abs(a.width!!.toFloat() / a.height!! - 2.5f) < 0.02f)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(files.fileOf(a.localName)!!.path, bounds)
        assertEquals(a.width to a.height, bounds.outWidth to bounds.outHeight)
    }

    @Test
    fun aTransparentPng_staysPng_withItsTransparency_andNoMetadata() {
        val a = ready(preparer.prepareImage { ByteArrayInputStream(encode(quarters(240, 160, transparentCorner = true), Bitmap.CompressFormat.PNG)) })
        assertEquals("image/png", a.mime)
        assertTrue(a.localName.endsWith(".png"))
        val out = bytesOf(a.localName)
        assertTrue(MediaBytes.pngMetadataFree(out))
        val shown = BitmapFactory.decodeByteArray(out, 0, out.size)
        assertEquals(0, Color.alpha(shown.getPixel(5, 5)))
        assertEquals(255, Color.alpha(shown.getPixel(200, 120)))
    }

    @Test
    fun aGif_goesAsItIs_withoutItsComment() {
        val frame = byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x00, 0x00, 0x00, 0x00, 0x00) +
            byteArrayOf(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 0x02, 0x02, 0x44, 0x01, 0x00)
        val comment = byteArrayOf(0x21, 0xFE.toByte(), 0x03) + "xmp".toByteArray() + byteArrayOf(0)
        val head = "GIF89a".toByteArray() + byteArrayOf(1, 0, 1, 0, 0x80.toByte(), 0, 0, 0xF5.toByte(), 0x7C, 0x00, 0, 0, 0)
        val gif = head + comment + frame + byteArrayOf(0x3B)
        val a = ready(preparer.prepareImage { ByteArrayInputStream(gif) })
        assertEquals("image/gif", a.mime)
        assertEquals(1 to 1, a.width to a.height)
        val out = bytesOf(a.localName)
        assertTrue(java.util.Arrays.equals(head + frame + byteArrayOf(0x3B), out))
    }

    @Test
    fun tooBig_andNotAPicture_areRefused_andLeaveNothing() {
        val small = MediaPreparer(files, imageInputMax = 1_000)
        assertEquals(Prepared.Refused(PickProblem.TOO_BIG), small.prepareImage { ByteArrayInputStream(ByteArray(1_001)) })
        assertEquals(Prepared.Refused(PickProblem.UNSUPPORTED), preparer.prepareImage { ByteArrayInputStream("not a picture at all".toByteArray()) })
        assertEquals(Prepared.Refused(PickProblem.UNREADABLE), preparer.prepareImage { null })
        assertTrue(files.dir.list().isNullOrEmpty())
    }

    @Test
    fun aPictureFromTheFilePicker_isPreparedLikeAPhoto() {
        val a = ready(preparer.prepareFile({ ByteArrayInputStream(cameraJpeg(quarters(120, 80), orientation = 8)) }, "IMG_2041.jpg", "image/jpeg"))
        assertEquals(MediaKind.IMAGE, a.kind)
        assertEquals(80 to 120, a.width to a.height)
        assertEquals(null, a.filename, "a picture carries no file name")
        assertTrue(MediaBytes.jpegMetadataFree(bytesOf(a.localName)))
    }

    @Test
    fun theBlurhashEncoder_matchesTheReferenceTheFixturesUse() {
        for (png in listOf(MediaFixtures.wall, MediaFixtures.board, MediaFixtures.chalk)) {
            val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size)
            assertEquals(MediaFixtures.blurhashOf(png), MediaPreparer.blurhashOf(bitmap))
        }
        val hash = MediaFixtures.blurhashOf(MediaFixtures.wall)
        val small = Bitmap.createScaledBitmap(BitmapFactory.decodeByteArray(MediaFixtures.wall, 0, MediaFixtures.wall.size), 32, 24, true)
        val pixels = IntArray(32 * 24).also { small.getPixels(it, 0, 32, 0, 0, 32, 24) }
        assertEquals(hash, BlurhashEncoder.encode(pixels, 32, 24))
        assertNotNull(Blurhash.decode(hash, 32, 24))
    }
}
