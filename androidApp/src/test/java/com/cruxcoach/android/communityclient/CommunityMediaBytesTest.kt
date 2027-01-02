package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.MediaKind
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The byte work before an upload, without Android: types by magic bytes, the EXIF orientation,
 * pictures scrubbed down to what the relay takes, and the checks on a picked file.
 */
class CommunityMediaBytesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)
    private fun pad(head: ByteArray, size: Int = 64) = head + ByteArray(maxOf(0, size - head.size))

    // ── Types ──────────────────────────────────────────────────────────────

    @Test
    fun sniff_tellsPicturesAudioVideoAndProgramsApart() {
        val cases = mapOf(
            bytes(0xFF, 0xD8, 0xFF, 0xE0) to Sniffed.JPEG,
            bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) to Sniffed.PNG,
            ascii("GIF89a") to Sniffed.GIF,
            ascii("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ") to Sniffed.WEBP,
            ascii("\u0000\u0000\u0000\u0018ftypheic") to Sniffed.HEIF,
            ascii("\u0000\u0000\u0000\u0018ftypmif1") to Sniffed.HEIF,
            ascii("BM") + ByteArray(12) + bytes(40, 0, 0, 0) to Sniffed.BMP,
            ascii("II*\u0000") to Sniffed.OTHER_IMAGE,
            ascii("ID3\u0004") to Sniffed.AUDIO,
            bytes(0xFF, 0xFB, 0x90, 0x00) to Sniffed.AUDIO,
            bytes(0xFF, 0xF1, 0x50, 0x80) to Sniffed.AUDIO,
            ascii("OggS") to Sniffed.AUDIO,
            ascii("fLaC") to Sniffed.AUDIO,
            ascii("RIFF\u0000\u0000\u0000\u0000WAVEfmt ") to Sniffed.AUDIO,
            ascii("\u0000\u0000\u0000 ftypM4A ") to Sniffed.AUDIO,
            ascii("#!AMR\n") to Sniffed.AUDIO,
            ascii("\u0000\u0000\u0000 ftypisom") to Sniffed.VIDEO,
            ascii("\u0000\u0000\u0000\u0014ftypqt  ") to Sniffed.VIDEO,
            bytes(0x1A, 0x45, 0xDF, 0xA3) to Sniffed.VIDEO,
            bytes(0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01) to Sniffed.PROGRAM,
            ascii("MZ\u0090\u0000") to Sniffed.PROGRAM,
            bytes(0xCF, 0xFA, 0xED, 0xFE) to Sniffed.PROGRAM,
            ascii("PK\u0003\u0004") to Sniffed.ZIP,
            ascii("%PDF-1.7") to Sniffed.UNKNOWN,
            ascii("Hallo Welt") to Sniffed.UNKNOWN,
            ByteArray(0) to Sniffed.UNKNOWN,
        )
        for ((head, expected) in cases) assertEquals(expected, MediaBytes.sniff(pad(head, if (head.isEmpty()) 0 else 64)), head.decodeToString())
    }

    // ── EXIF orientation ─────────────────────────────────────────────────────

    /** A TIFF block with IFD0 holding Orientation and a GPS pointer, and a GPS IFD with a latitude. */
    private fun tiff(orientation: Int, little: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) = if (little) { out.write(v and 0xFF); out.write(v shr 8 and 0xFF) } else { out.write(v shr 8 and 0xFF); out.write(v and 0xFF) }
        fun u32(v: Int) = if (little) { u16(v and 0xFFFF); u16(v ushr 16) } else { u16(v ushr 16); u16(v and 0xFFFF) }
        out.write(ascii(if (little) "II" else "MM"))
        u16(42)
        u32(8)
        // IFD0: Make, Orientation, GPS pointer.
        u16(3)
        u16(0x010F); u16(2); u32(4); out.write(ascii("Cam\u0000"))
        u16(0x0112); u16(3); u32(1); u16(orientation); u16(0)
        u16(0x8825); u16(4); u32(1); u32(8 + 2 + 3 * 12 + 4)
        u32(0)
        // GPS IFD: latitude ref "N".
        u16(1)
        u16(0x0001); u16(2); u32(2); out.write(ascii("N\u0000\u0000\u0000"))
        u32(0)
        return out.toByteArray()
    }

    private fun segment(marker: Int, payload: ByteArray) = bytes(0xFF, marker, (payload.size + 2) shr 8, (payload.size + 2) and 0xFF) + payload

    /** A JPEG's structure with what cameras write (EXIF with GPS, XMP, ICC, a comment) around a tiny scan. */
    private fun cameraJpeg(orientation: Int = 6, little: Boolean = true): ByteArray =
        bytes(0xFF, 0xD8) +
            segment(0xE0, ascii("JFIF\u0000") + bytes(1, 2, 1, 0, 72, 0, 72, 0, 0)) +
            segment(0xE1, ascii("Exif\u0000\u0000") + tiff(orientation, little)) +
            segment(0xE1, ascii("http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta>GPS</x:xmpmeta>")) +
            segment(0xE2, ascii("ICC_PROFILE\u0000") + ByteArray(40) { 7 }) +
            segment(0xFE, ascii("Kai's phone")) +
            segment(0xDB, ByteArray(65) { 1 }) +
            segment(0xC0, bytes(8, 0, 2, 0, 2, 1, 1, 0x11, 0)) +
            segment(0xC4, ByteArray(20) { 2 }) +
            segment(0xDA, bytes(1, 1, 0, 0, 63, 0)) +
            bytes(0x12, 0xFF, 0x00, 0x34, 0xFF, 0xD0, 0x56) +
            bytes(0xFF, 0xD9) + ascii("trailing data")

    @Test
    fun orientation_isReadFromJpegExif_inBothByteOrders_andIsOneWithout() {
        assertEquals(6, MediaBytes.orientation(cameraJpeg(6, little = true)))
        assertEquals(8, MediaBytes.orientation(cameraJpeg(8, little = false)))
        assertEquals(1, MediaBytes.orientation(MediaBytes.scrubJpeg(cameraJpeg())!!))
        assertEquals(1, MediaBytes.orientation(ascii("not a picture")))
        // A PNG's eXIf chunk.
        val exif = tiff(3, little = false)
        val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + chunk("IHDR", ByteArray(13)) + chunk("eXIf", exif) + chunk("IDAT", ByteArray(4)) + chunk("IEND", ByteArray(0))
        assertEquals(3, MediaBytes.orientation(png))
    }

    // ── JPEG ───────────────────────────────────────────────────────────────

    private fun markers(jpeg: ByteArray): List<Int> {
        val out = ArrayList<Int>()
        var i = 2
        while (i + 4 <= jpeg.size) {
            val m = jpeg[i + 1].toInt() and 0xFF
            out += m
            if (m == 0xDA || m == 0xD9) break
            i += 2 + ((jpeg[i + 2].toInt() and 0xFF) shl 8 or (jpeg[i + 3].toInt() and 0xFF))
        }
        return out
    }

    @Test
    fun scrubJpeg_leavesOnlyAPlainJfifHeader_andNothingAfterTheEnd() {
        val camera = cameraJpeg()
        assertFalse(MediaBytes.jpegMetadataFree(camera))
        val clean = assertNotNull(MediaBytes.scrubJpeg(camera))
        assertTrue(MediaBytes.jpegMetadataFree(clean))
        assertEquals(listOf(0xE0, 0xDB, 0xC0, 0xC4, 0xDA), markers(clean))
        assertContentEquals(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10) + ascii("JFIF\u0000"), clean.copyOf(11))
        assertContentEquals(bytes(0xFF, 0xD9), clean.copyOfRange(clean.size - 2, clean.size))
        val text = clean.toString(Charsets.ISO_8859_1)
        for (gone in listOf("Exif", "GPS", "xmpmeta", "ICC_PROFILE", "Kai", "trailing")) assertFalse(text.contains(gone), gone)
        // The tables and the scan stay byte for byte, stuffed bytes and restarts included.
        val scan = bytes(0x12, 0xFF, 0x00, 0x34, 0xFF, 0xD0, 0x56)
        assertTrue(text.contains(scan.toString(Charsets.ISO_8859_1)))
        // Scrubbing again changes nothing.
        assertContentEquals(clean, MediaBytes.scrubJpeg(clean))
        assertNull(MediaBytes.scrubJpeg(ascii("not a jpeg")))
        assertNull(MediaBytes.scrubJpeg(camera.copyOf(60)), "cut short")
    }

    @Test
    fun jpegCheck_takesAdobesApp14_butNoOtherAppSegment() {
        val base = MediaBytes.scrubJpeg(cameraJpeg())!!
        fun withSegment(marker: Int, payload: ByteArray) = base.copyOf(2 + 18) + segment(marker, payload) + base.copyOfRange(20, base.size)
        assertTrue(MediaBytes.jpegMetadataFree(withSegment(0xEE, ascii("Adobe") + ByteArray(7))))
        assertFalse(MediaBytes.jpegMetadataFree(withSegment(0xEE, ascii("Adobe") + ByteArray(9))))
        assertFalse(MediaBytes.jpegMetadataFree(withSegment(0xED, ascii("Photoshop 3.0\u0000"))))
        assertFalse(MediaBytes.jpegMetadataFree(base + bytes(0x00)))
    }

    // ── PNG ────────────────────────────────────────────────────────────────

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val n = data.size
        return bytes(n ushr 24, n shr 16 and 0xFF, n shr 8 and 0xFF, n and 0xFF) + ascii(type) + data + ByteArray(4)
    }

    @Test
    fun scrubPng_keepsWhatDrawsThePicture_only() {
        val signature = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val ihdr = chunk("IHDR", ByteArray(13) { 1 })
        val srgb = chunk("sRGB", bytes(0))
        val trns = chunk("tRNS", bytes(0, 0))
        val idat = chunk("IDAT", ByteArray(30) { 3 })
        val iend = chunk("IEND", ByteArray(0))
        val tagged = signature + ihdr + chunk("iCCP", ascii("Display P3\u0000\u0000") + ByteArray(20)) + chunk("pHYs", ByteArray(9)) + srgb +
            chunk("tEXt", ascii("Author\u0000Kai")) + chunk("iTXt", ascii("XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000<x/>")) +
            chunk("eXIf", tiff(1, true)) + trns + idat + chunk("tIME", ByteArray(7)) + iend + ascii("trailing")
        assertFalse(MediaBytes.pngMetadataFree(tagged))
        val clean = assertNotNull(MediaBytes.scrubPng(tagged))
        assertContentEquals(signature + ihdr + srgb + trns + idat + iend, clean)
        assertTrue(MediaBytes.pngMetadataFree(clean))
        assertNull(MediaBytes.scrubPng(signature + ihdr + chunk("ABCD", ByteArray(2)) + idat + iend), "an unknown critical chunk cannot be dropped")
        assertNull(MediaBytes.scrubPng(ascii("not a png")))
    }

    // ── GIF ────────────────────────────────────────────────────────────────

    private val loop = bytes(0x21, 0xFF, 0x0B) + ascii("NETSCAPE2.0") + bytes(0x03, 0x01, 0x00, 0x00, 0x00)
    private val frame = bytes(0x21, 0xF9, 0x04, 0x01, 0x0A, 0x00, 0x00, 0x00) +
        bytes(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 0x02, 0x02, 0x44, 0x01, 0x00)

    private fun gif(vararg blocks: ByteArray) =
        ascii("GIF89a") + bytes(1, 0, 1, 0, 0x80, 0, 0) + bytes(0xFF, 0xFF, 0xFF, 0, 0, 0) + blocks.fold(ByteArray(0)) { a, b -> a + b } + bytes(0x3B)

    @Test
    fun cleanGif_dropsCommentTextAndXmp_keepsTheLoopAndEveryFrame() {
        val comment = bytes(0x21, 0xFE, 0x05) + ascii("Hallo") + bytes(0x00)
        val xmp = bytes(0x21, 0xFF, 0x0B) + ascii("XMP DataXMP") + bytes(0x06) + ascii("<x:gps") + bytes(0x02) + ascii("/>") + bytes(0x00)
        val text = bytes(0x21, 0x01, 0x0C) + ByteArray(12) + bytes(0x02) + ascii("hi") + bytes(0x00)
        val tagged = gif(loop, comment, frame, xmp, text, frame) + ascii("after the end")
        assertFalse(MediaBytes.gifMetadataFree(tagged))
        val clean = assertNotNull(MediaBytes.cleanGif(tagged))
        assertContentEquals(gif(loop, frame, frame), clean)
        assertTrue(MediaBytes.gifMetadataFree(clean))
        assertEquals(1 to 1, MediaBytes.gifSize(clean))
        // A loop block of another shape goes too.
        val oddLoop = bytes(0x21, 0xFF, 0x0B) + ascii("NETSCAPE2.0") + bytes(0x05, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00)
        assertContentEquals(gif(frame), MediaBytes.cleanGif(gif(oddLoop, frame)))
        assertNull(MediaBytes.cleanGif(gif(frame).copyOf(30)), "cut short: it goes as a still")
    }

    // ── Picked files ───────────────────────────────────────────────────────

    private fun files(max: Long = OutgoingFiles.FILE_MAX_BYTES) = OutgoingFiles(File(temp.root, "outgoing"), max)

    private fun pick(content: ByteArray, name: String = "datei", type: String? = null, max: Long = OutgoingFiles.FILE_MAX_BYTES, images: MutableList<Sniffed>? = null): Prepared =
        files(max).prepareFile({ ByteArrayInputStream(content) }, name, type) { _, sniffed -> images?.add(sniffed); Prepared.Refused(PickProblem.UNSUPPORTED) }

    @Test
    fun aFile_goesAsPicked_withItsCleanName() {
        val pdf = ascii("%PDF-1.7\n") + ByteArray(5_000) { (it % 97).toByte() }
        val ready = pick(pdf, "/storage/emulated/0/Download/Hallen‮plan.pdf", "application/pdf") as Prepared.Ready
        val a = ready.attachment
        assertEquals(MediaKind.FILE, a.kind)
        assertEquals("Hallenplan.pdf", a.filename)
        assertEquals("application/pdf", a.mime)
        assertEquals(pdf.size.toLong(), a.size)
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest(pdf).joinToString("") { "%02x".format(it) }, a.sha256)
        assertContentEquals(pdf, files().fileOf(a.localName)!!.readBytes(), "bytes unchanged")
        assertFalse(a.isExecutable)
        assertEquals(listOf(a.localName), files().dir.list()!!.toList(), "no copy left behind")
    }

    @Test
    fun audioAndPrograms_areRefused_anApkGoesWithItsWarning() {
        assertEquals(Prepared.Refused(PickProblem.AUDIO), pick(pad(ascii("ID3\u0004"), 500), "lied.mp3", "audio/mpeg"))
        assertEquals(Prepared.Refused(PickProblem.AUDIO), pick(pad(ascii("OggS"), 500), "notiz.txt", "text/plain"), "by its bytes, not its name")
        assertEquals(Prepared.Refused(PickProblem.PROGRAM), pick(pad(bytes(0x7F, 0x45, 0x4C, 0x46), 500), "tool"))
        assertEquals(Prepared.Refused(PickProblem.PROGRAM), pick(pad(ascii("MZ"), 500), "setup.pdf", "application/pdf"))
        assertEquals(Prepared.Refused(PickProblem.VIDEO), pick(pad(ascii("\u0000\u0000\u0000 ftypisom"), 500), "beta.mp4", "video/mp4"))
        assertEquals(Prepared.Refused(PickProblem.UNREADABLE), pick(ByteArray(0)))
        assertEquals(Prepared.Refused(PickProblem.UNREADABLE), files().prepareFile({ null }, "x", null) { _, _ -> error("no picture") })

        val apk = (pick(pad(ascii("PK\u0003\u0004"), 2_000), "BoardApp-2.4.apk", "application/octet-stream") as Prepared.Ready).attachment
        assertEquals(OutgoingFiles.APK_TYPE, apk.mime)
        assertTrue(apk.isExecutable)
        assertEquals(listOf(apk.localName), files().dir.list()!!.toList(), "nothing of the refused files stays")
    }

    @Test
    fun aPictureAmongFiles_goesThePictureWay() {
        val seen = mutableListOf<Sniffed>()
        pick(pad(bytes(0xFF, 0xD8, 0xFF, 0xE1), 300), "IMG_2041.jpg", "image/jpeg", images = seen)
        pick(pad(ascii("\u0000\u0000\u0000\u0018ftypheic"), 300), "IMG_2042.HEIC", images = seen)
        assertEquals(listOf(Sniffed.JPEG, Sniffed.HEIF), seen)
    }

    @Test
    fun theCap_is100Mb_andAFileOverItLeavesNothing() {
        assertEquals(100L * 1024 * 1024, OutgoingFiles.FILE_MAX_BYTES)
        assertEquals(40L * 1024 * 1024, OutgoingFiles.IMAGE_INPUT_MAX_BYTES)
        assertEquals(Prepared.Refused(PickProblem.TOO_BIG), pick(ByteArray(1_001) { 1 }, max = 1_000))
        assertTrue(pick(ByteArray(1_000) { 1 }, max = 1_000) is Prepared.Ready)
        assertEquals(1, files().dir.list()!!.size)
    }

    @Test
    fun theFolder_knowsOnlyItsOwnNames_andSweepsWhatAnEndedAppLeft() {
        val folder = files()
        assertNull(folder.fileOf("../../shared_prefs/x.xml"))
        assertNull(folder.fileOf("content://media/external/images/1"))
        val old = folder.newFile("jpg").apply { writeBytes(ByteArray(3)); setLastModified(System.currentTimeMillis() - OutgoingFiles.SWEEP_AFTER_MS - 60_000) }
        val young = folder.newFile("bin").apply { writeBytes(ByteArray(3)) }
        assertEquals(old, folder.fileOf(old.name))
        folder.sweep()
        assertFalse(old.exists())
        assertTrue(young.exists())
        folder.delete(listOf(young.name, "../evil"))
        assertFalse(young.exists())
    }
}
