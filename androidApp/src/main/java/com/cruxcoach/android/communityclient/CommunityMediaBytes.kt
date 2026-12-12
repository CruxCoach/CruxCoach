package com.cruxcoach.android.communityclient

import java.io.ByteArrayOutputStream

/** What a picked file's first bytes say it is. */
internal enum class Sniffed { JPEG, PNG, GIF, WEBP, HEIF, BMP, OTHER_IMAGE, AUDIO, VIDEO, PROGRAM, ZIP, UNKNOWN }

/**
 * Byte-level work on pictures and files before they go to the media server, without Android:
 * telling types apart by their magic bytes (what the relay's own sniffing would find), reading an
 * EXIF orientation, and making sure a re-encoded picture carries nothing but pixels. The relay
 * refuses metadata itself (buzz-media `validation.rs`): a JPEG may hold only a plain JFIF header
 * (and Adobe's 12-byte APP14), a PNG only the chunks needed to draw it, a GIF no comment, text or
 * application block but the loop count; nothing may follow the end.
 */
internal object MediaBytes {
    /** How many bytes [sniff] looks at. */
    const val SNIFF_BYTES = 64

    // ── Types ──────────────────────────────────────────────────────────────

    private val HEIF_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1", "avif", "avis")
    private val AUDIO_BRANDS = setOf("M4A ", "M4B ", "M4P ", "F4A ", "F4B ")

    fun sniff(head: ByteArray): Sniffed {
        fun at(offset: Int, vararg expected: Int) = head.size >= offset + expected.size &&
            expected.indices.all { (head[offset + it].toInt() and 0xFF) == expected[it] }
        fun text(offset: Int, value: String) = at(offset, *value.map { it.code }.toIntArray())
        val b0 = head.getOrNull(0)?.toInt()?.and(0xFF) ?: return Sniffed.UNKNOWN
        val b1 = head.getOrNull(1)?.toInt()?.and(0xFF) ?: -1
        return when {
            at(0, 0xFF, 0xD8, 0xFF) -> Sniffed.JPEG
            at(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> Sniffed.PNG
            text(0, "GIF87a") || text(0, "GIF89a") -> Sniffed.GIF
            text(0, "RIFF") && text(8, "WEBP") -> Sniffed.WEBP
            text(0, "RIFF") && text(8, "WAVE") -> Sniffed.AUDIO
            text(0, "RIFF") && text(8, "AVI ") -> Sniffed.VIDEO
            text(4, "ftyp") -> {
                val brand = if (head.size >= 12) head.copyOfRange(8, 12).decodeToString() else ""
                when (brand) {
                    in HEIF_BRANDS -> Sniffed.HEIF
                    in AUDIO_BRANDS -> Sniffed.AUDIO
                    else -> Sniffed.VIDEO
                }
            }
            text(0, "BM") && head.size >= 18 && head[14].toInt() and 0xFF in setOf(12, 40, 52, 56, 108, 124) && head[15].toInt() == 0 -> Sniffed.BMP
            text(0, "II*\u0000") || text(0, "MM\u0000*") || at(0, 0x00, 0x00, 0x01, 0x00) || text(0, "8BPS") ||
                at(0, 0xFF, 0x0A) || at(0, 0x00, 0x00, 0x00, 0x0C, 0x4A, 0x58, 0x4C, 0x20) -> Sniffed.OTHER_IMAGE
            text(0, "ID3") || text(0, "fLaC") || text(0, "OggS") || text(0, "#!AMR") || text(0, "MThd") ||
                (text(0, "FORM") && (text(8, "AIFF") || text(8, "AIFC"))) || text(0, "wvpk") || text(0, "MAC ") || text(0, "DSD ") -> Sniffed.AUDIO
            // MPEG audio frames (layer bits set) and ADTS AAC (layer bits 00).
            b0 == 0xFF && b1 >= 0 && (b1 and 0xE0) == 0xE0 && ((b1 and 0x06) != 0 || (b1 and 0xF6) == 0xF0) -> Sniffed.AUDIO
            at(0, 0x1A, 0x45, 0xDF, 0xA3) || text(0, "FLV") || at(0, 0x00, 0x00, 0x01, 0xBA) || at(0, 0x00, 0x00, 0x01, 0xB3) ||
                at(0, 0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11) -> Sniffed.VIDEO
            at(0, 0x7F, 0x45, 0x4C, 0x46) || text(0, "MZ") ||
                at(0, 0xFE, 0xED, 0xFA, 0xCE) || at(0, 0xFE, 0xED, 0xFA, 0xCF) || at(0, 0xCE, 0xFA, 0xED, 0xFE) || at(0, 0xCF, 0xFA, 0xED, 0xFE) ||
                at(0, 0xCA, 0xFE, 0xBA, 0xBE) -> Sniffed.PROGRAM
            at(0, 0x50, 0x4B, 0x03, 0x04) || at(0, 0x50, 0x4B, 0x05, 0x06) -> Sniffed.ZIP
            else -> Sniffed.UNKNOWN
        }
    }

    // ── EXIF orientation ─────────────────────────────────────────────────────

    /**
     * The EXIF orientation (1–8) of a JPEG (APP1 `Exif`), a WebP (`EXIF` chunk) or a PNG (`eXIf`
     * chunk) in [bytes] (the file's start is enough); 1 when there is none.
     */
    fun orientation(bytes: ByteArray): Int = runCatching {
        when (sniff(bytes)) {
            Sniffed.JPEG -> jpegExif(bytes)
            Sniffed.WEBP -> riffChunk(bytes, "EXIF")?.let { if (it.startsWith("Exif\u0000\u0000")) it.drop(6) else it }
            Sniffed.PNG -> pngChunk(bytes, "eXIf")
            else -> null
        }?.let(::tiffOrientation)
    }.getOrNull()?.takeIf { it in 1..8 } ?: 1

    private class Slice(val bytes: ByteArray, val start: Int, val end: Int) {
        val size get() = end - start
        operator fun get(i: Int): Int = bytes[start + i].toInt() and 0xFF
        fun startsWith(text: String) = size >= text.length && text.indices.all { get(it) == text[it].code }
        fun drop(n: Int) = Slice(bytes, start + n, end)
    }

    private fun jpegExif(b: ByteArray): Slice? {
        var i = 2
        while (i + 4 <= b.size) {
            if (b.u8(i) != 0xFF) return null
            val marker = b.u8(i + 1)
            if (marker == 0xFF) { i++; continue }
            if (marker == 0xDA || marker == 0xD9) return null
            if (marker in 0xD0..0xD7 || marker == 0x01) { i += 2; continue }
            val length = b.u16be(i + 2)
            if (length < 2 || i + 2 + length > b.size) return null
            if (marker == 0xE1) {
                val payload = Slice(b, i + 4, i + 2 + length)
                if (payload.startsWith("Exif\u0000\u0000")) return payload.drop(6)
            }
            i += 2 + length
        }
        return null
    }

    private fun riffChunk(b: ByteArray, id: String): Slice? {
        var i = 12
        while (i + 8 <= b.size) {
            val size = b.u32le(i + 4)
            if (size < 0 || i + 8 + size > b.size) return null
            if (String(CharArray(4) { b[i + it].toInt().toChar() }) == id) return Slice(b, i + 8, i + 8 + size.toInt())
            i += 8 + size.toInt() + (size.toInt() and 1)
        }
        return null
    }

    private fun pngChunk(b: ByteArray, type: String): Slice? {
        var i = 8
        while (i + 12 <= b.size) {
            val length = b.u32be(i)
            if (length < 0 || i + 12 + length > b.size) return null
            val name = String(CharArray(4) { b[i + 4 + it].toInt().toChar() })
            if (name == type) return Slice(b, i + 8, i + 8 + length.toInt())
            if (name == "IDAT" || name == "IEND") return null
            i += 12 + length.toInt()
        }
        return null
    }

    /** Tag 0x0112 of the first IFD of a TIFF block. */
    private fun tiffOrientation(t: Slice): Int? {
        if (t.size < 8) return null
        val little = when {
            t[0] == 0x49 && t[1] == 0x49 -> true
            t[0] == 0x4D && t[1] == 0x4D -> false
            else -> return null
        }
        fun u16(o: Int) = if (little) t[o] or (t[o + 1] shl 8) else (t[o] shl 8) or t[o + 1]
        fun u32(o: Int) = if (little) u16(o).toLong() or (u16(o + 2).toLong() shl 16) else (u16(o).toLong() shl 16) or u16(o + 2).toLong()
        if (u16(2) != 42) return null
        val ifd = u32(4)
        if (ifd < 8 || ifd + 2 > t.size) return null
        val count = u16(ifd.toInt())
        for (n in 0 until count) {
            val entry = ifd.toInt() + 2 + n * 12
            if (entry + 12 > t.size) return null
            if (u16(entry) == 0x0112 && u16(entry + 2) == 3) return u16(entry + 8)
        }
        return null
    }

    // ── JPEG ───────────────────────────────────────────────────────────────

    /** The one APP0 the relay takes: JFIF 1.1, no units, 1:1, no thumbnail. */
    private val JFIF = byteArrayOf(
        0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
    )

    /** One segment of a JPEG: its marker and where its bytes (marker included) lie; for SOS the scan data follows up to [end]. */
    private class Segment(val marker: Int, val start: Int, val payloadStart: Int, val end: Int)

    /** The JPEG's segments up to EOI, or null if it is not one this can walk; [trailing]: bytes after EOI. */
    private fun jpegSegments(b: ByteArray): Pair<List<Segment>, Int>? {
        if (b.size < 4 || b.u8(0) != 0xFF || b.u8(1) != 0xD8) return null
        val out = ArrayList<Segment>()
        var i = 2
        while (true) {
            if (i >= b.size || b.u8(i) != 0xFF) return null
            while (i < b.size && b.u8(i) == 0xFF) i++
            if (i >= b.size) return null
            val marker = b.u8(i)
            val start = i - 1
            i++
            when {
                marker == 0xD9 -> return out to (b.size - i)
                marker in 0xD0..0xD7 || marker == 0x01 -> out += Segment(marker, start, i, i)
                else -> {
                    if (i + 2 > b.size) return null
                    val length = b.u16be(i)
                    if (length < 2 || i + length > b.size) return null
                    var end = i + length
                    if (marker == 0xDA) {
                        // The scan's entropy-coded data: up to the next marker that is not a stuffed 0xFF or a restart.
                        while (true) {
                            if (end + 1 >= b.size) return null
                            if (b.u8(end) == 0xFF) {
                                val next = b.u8(end + 1)
                                if (next == 0x00 || next in 0xD0..0xD7) { end += 2; continue }
                                if (next != 0xFF) break
                            }
                            end++
                        }
                    }
                    out += Segment(marker, start, i + 2, end)
                    i = end
                }
            }
        }
    }

    /**
     * [jpeg] with every APPn and comment segment taken out and the plain JFIF header in their
     * place, cut after EOI: what Android's encoder adds (an ICC profile for sRGB) goes. Null if
     * it is not a JPEG this can walk.
     */
    fun scrubJpeg(jpeg: ByteArray): ByteArray? {
        val (segments, _) = jpegSegments(jpeg) ?: return null
        val out = ByteArrayOutputStream(jpeg.size)
        out.write(jpeg, 0, 2)
        out.write(JFIF)
        for (s in segments) if (s.marker !in 0xE0..0xEF && s.marker != 0xFE) out.write(jpeg, s.start, s.end - s.start)
        out.write(0xFF)
        out.write(0xD9)
        return out.toByteArray()
    }

    /** As the relay checks a JPEG: APP0 only a canonical JFIF, APP14 only Adobe's 12 bytes, no other APPn, no comment, nothing after EOI. */
    fun jpegMetadataFree(jpeg: ByteArray): Boolean {
        val (segments, trailing) = jpegSegments(jpeg) ?: return false
        if (trailing != 0) return false
        return segments.all { s ->
            val payload = s.end - s.payloadStart
            when (s.marker) {
                0xE0 -> payload >= 14 && (0 until 5).all { jpeg[s.payloadStart + it] == "JFIF\u0000"[it].code.toByte() } &&
                    payload == 14 + 3 * jpeg.u8(s.payloadStart + 12) * jpeg.u8(s.payloadStart + 13)
                0xEE -> payload == 12
                in 0xE1..0xEF, 0xFE -> false
                else -> true
            }
        }
    }

    // ── PNG ────────────────────────────────────────────────────────────────

    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_CRITICAL = setOf("IHDR", "PLTE", "IDAT", "IEND")
    private val PNG_DRAWING = setOf("cHRM", "gAMA", "sBIT", "sRGB", "bKGD", "hIST", "tRNS", "sPLT")
    private val PNG_ANIMATION = setOf("acTL", "fcTL", "fdAT")

    private fun pngChunks(b: ByteArray, each: (type: String, start: Int, end: Int) -> Boolean): Int? {
        if (b.size < 8 || !(0 until 8).all { b[it] == PNG_SIGNATURE[it] }) return null
        var i = 8
        while (i + 12 <= b.size) {
            val length = b.u32be(i)
            if (length < 0 || i + 12 + length > b.size) return null
            val type = String(CharArray(4) { b[i + 4 + it].toInt().toChar() })
            if (!each(type, i, i + 12 + length.toInt())) return null
            i += 12 + length.toInt()
            if (type == "IEND") return b.size - i
        }
        return null
    }

    /** [png] with only the chunks needed to draw it (no text, EXIF, ICC profile or physical size), cut after IEND; null if not a PNG it can walk. */
    fun scrubPng(png: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(png.size)
        out.write(PNG_SIGNATURE)
        pngChunks(png) { type, start, end ->
            when {
                type in PNG_CRITICAL || type in PNG_DRAWING -> { out.write(png, start, end - start); true }
                // An unknown chunk a decoder must understand cannot be left out.
                type[0].isUpperCase() -> false
                else -> true
            }
        } ?: return null
        return out.toByteArray()
    }

    /** As the relay checks a PNG: only drawing and animation chunks, nothing after IEND. */
    fun pngMetadataFree(png: ByteArray): Boolean =
        pngChunks(png) { type, _, _ -> type in PNG_CRITICAL || type in PNG_DRAWING || type in PNG_ANIMATION } == 0

    // ── GIF ────────────────────────────────────────────────────────────────

    private val LOOP_APPS = setOf("NETSCAPE2.0", "ANIMEXTS1.0")

    /**
     * [gif] as it is, animation and all, without comment, plain-text and application blocks (XMP
     * travels in one) except the loop count, and cut after the trailer. Null if it is not a GIF
     * this can walk (then it goes as a still picture).
     */
    fun cleanGif(gif: ByteArray): ByteArray? = walkGif(gif, clean = true)

    /** As the relay checks a GIF: no comment, text or application block but a plain loop count, the trailer last. */
    fun gifMetadataFree(gif: ByteArray): Boolean = walkGif(gif, clean = false) != null

    /** The width and height a GIF's screen descriptor gives. */
    fun gifSize(gif: ByteArray): Pair<Int, Int>? = if (sniff(gif) == Sniffed.GIF && gif.size >= 10) gif.u16le(6) to gif.u16le(8) else null

    private fun walkGif(b: ByteArray, clean: Boolean): ByteArray? {
        if (sniff(b) != Sniffed.GIF || b.size < 13) return null
        val out = ByteArrayOutputStream(b.size)
        var i = 13
        val screen = b.u8(10)
        if (screen and 0x80 != 0) i += 3 * (1 shl ((screen and 7) + 1))
        if (i > b.size) return null
        out.write(b, 0, i)
        /** The end of the sub-blocks starting at [from], or -1. */
        fun subBlocksEnd(from: Int): Int {
            var p = from
            while (true) {
                if (p >= b.size) return -1
                val n = b.u8(p)
                p += 1
                if (n == 0) return p
                p += n
            }
        }
        while (true) {
            if (i >= b.size) return null
            when (b.u8(i)) {
                0x3B -> {
                    if (!clean && i != b.size - 1) return null
                    out.write(0x3B)
                    return out.toByteArray()
                }
                0x2C -> {
                    if (i + 10 > b.size) return null
                    val packed = b.u8(i + 9)
                    var p = i + 10
                    if (packed and 0x80 != 0) p += 3 * (1 shl ((packed and 7) + 1))
                    p += 1 // LZW minimum code size
                    val end = subBlocksEnd(p).takeIf { it > 0 } ?: return null
                    out.write(b, i, end - i)
                    i = end
                }
                0x21 -> {
                    if (i + 2 > b.size) return null
                    val label = b.u8(i + 1)
                    val end = subBlocksEnd(i + 2).takeIf { it > 0 } ?: return null
                    val keep = when (label) {
                        // Graphic control: exactly 4 bytes and the terminator, as the relay wants it.
                        0xF9 -> if (end - i == 8 && b.u8(i + 2) == 4) true else return null
                        0xFF -> end - i == 19 && b.u8(i + 2) == 11 &&
                            String(CharArray(11) { b[i + 3 + it].toInt().toChar() }) in LOOP_APPS &&
                            b.u8(i + 14) == 3 && b.u8(i + 15) == 1
                        else -> false
                    }
                    if (keep) out.write(b, i, end - i) else if (!clean) return null
                    i = end
                }
                else -> return null
            }
        }
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    private fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF
    private fun ByteArray.u16be(i: Int): Int = (u8(i) shl 8) or u8(i + 1)
    private fun ByteArray.u16le(i: Int): Int = u8(i) or (u8(i + 1) shl 8)
    private fun ByteArray.u32be(i: Int): Long = (u16be(i).toLong() shl 16) or u16be(i + 2).toLong()
    private fun ByteArray.u32le(i: Int): Long = u16le(i).toLong() or (u16le(i + 2).toLong() shl 16)
}
