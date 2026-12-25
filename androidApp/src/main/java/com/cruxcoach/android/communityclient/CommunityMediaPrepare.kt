package com.cruxcoach.android.communityclient

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import com.cruxcoach.communityclient.BlurhashEncoder
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.OutgoingAttachment
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns a picked picture into one that carries nothing but pixels: decoded (HEIC/HEIF and every
 * other type the phone reads too), turned upright by its EXIF orientation, at most [MAX_SIDE] px on
 * the long side, and written anew as JPEG at quality [JPEG_QUALITY], or PNG where it has
 * transparency. Android's encoder adds an ICC profile to every JPEG and may add one to a PNG, which
 * the relay refuses: the result is scrubbed down to the plain format ([MediaBytes]) and checked.
 * A GIF goes as it is, its animation kept, with comment, text and application blocks (XMP) taken
 * out; one the walker cannot read, or over the server's 10 MB, goes as a still picture.
 * Width, height, SHA-256 and a blurhash come along. Runs off the main thread.
 */
internal class MediaPreparer(
    private val files: OutgoingFiles,
    private val imageInputMax: Long = OutgoingFiles.IMAGE_INPUT_MAX_BYTES,
) {
    /** A picture from the photo picker or the camera. */
    fun prepareImage(open: () -> InputStream?): Prepared {
        val (file, _) = try {
            files.copyIn(open() ?: return Prepared.Refused(PickProblem.UNREADABLE), imageInputMax, "tmp") ?: return Prepared.Refused(PickProblem.TOO_BIG)
        } catch (e: IOException) {
            return Prepared.Refused(PickProblem.UNREADABLE)
        } catch (e: SecurityException) {
            return Prepared.Refused(PickProblem.UNREADABLE)
        }
        try {
            val head = file.inputStream().use { it.readNBytesCompat(MediaBytes.SNIFF_BYTES) }
            return when (val type = MediaBytes.sniff(head)) {
                Sniffed.AUDIO, Sniffed.VIDEO, Sniffed.PROGRAM, Sniffed.ZIP -> Prepared.Refused(PickProblem.UNSUPPORTED)
                else -> fromFile(file, type)
            }
        } finally {
            file.delete()
        }
    }

    /** A file from the document picker: as picked, a picture the picture way. */
    fun prepareFile(open: () -> InputStream?, displayName: String?, declaredType: String?): Prepared =
        files.prepareFile(open, displayName, declaredType, ::fromFile)

    /** [file] (a copy in the outgoing folder, deleted by the caller) of [type] as an attachment. */
    fun fromFile(file: File, type: Sniffed): Prepared {
        if (file.length() > imageInputMax) return Prepared.Refused(PickProblem.TOO_BIG)
        if (type == Sniffed.GIF) gif(file)?.let { return it }
        return still(file, type)
    }

    private fun gif(file: File): Prepared? {
        if (file.length() > GIF_MAX_BYTES) return null
        val bytes = file.readBytes()
        val (w, h) = MediaBytes.gifSize(bytes) ?: return null
        if (w <= 0 || h <= 0 || w.toLong() * h > MAX_PIXELS) return null
        val clean = MediaBytes.cleanGif(bytes)?.takeIf(MediaBytes::gifMetadataFree) ?: return null
        var sample = 1
        while (max(w, h) / (sample * 2) >= PREVIEW_SIDE) sample *= 2
        val preview = decodeSampled(file, Sniffed.GIF, sample) ?: return null
        val blurhash = try { blurhashOf(preview) } finally { preview.recycle() }
        return write(clean, "gif", "image/gif", w, h, blurhash)
    }

    private fun still(file: File, type: Sniffed): Prepared {
        val bitmap = decodeUpright(file, type) ?: return Prepared.Refused(PickProblem.UNSUPPORTED)
        try {
            val alpha = type != Sniffed.JPEG && hasTransparency(bitmap)
            val raw = ByteArrayOutputStream()
            if (!bitmap.compress(if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, if (alpha) 100 else JPEG_QUALITY, raw)) {
                return Prepared.Refused(PickProblem.UNSUPPORTED)
            }
            val clean = if (alpha) MediaBytes.scrubPng(raw.toByteArray())?.takeIf(MediaBytes::pngMetadataFree)
            else MediaBytes.scrubJpeg(raw.toByteArray())?.takeIf(MediaBytes::jpegMetadataFree)
            clean ?: return Prepared.Refused(PickProblem.UNSUPPORTED)
            return write(clean, if (alpha) "png" else "jpg", if (alpha) "image/png" else "image/jpeg", bitmap.width, bitmap.height, blurhashOf(bitmap))
        } finally {
            bitmap.recycle()
        }
    }

    private fun write(bytes: ByteArray, ext: String, mime: String, width: Int, height: Int, blurhash: String?): Prepared {
        val target = files.newFile(ext)
        target.writeBytes(bytes)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return Prepared.Ready(OutgoingAttachment(target.name, MediaKind.IMAGE, mime, bytes.size.toLong(), hash, width, height, blurhash))
    }

    /**
     * The picture upright and at most [MAX_SIDE] px, as sRGB ARGB_8888. HEIF goes through
     * ImageDecoder, which turns it upright itself; the rest through BitmapFactory with the EXIF
     * orientation read here (so it works the same in tests), and ImageDecoder where that fails.
     */
    private fun decodeUpright(file: File, type: Sniffed): Bitmap? {
        if (type == Sniffed.HEIF) imageDecoder(file)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return if (type == Sniffed.HEIF) null else imageDecoder(file)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = decodeSampled(file, type, sample) ?: return null
        val orientation = if (type == Sniffed.JPEG || type == Sniffed.WEBP || type == Sniffed.PNG) {
            MediaBytes.orientation(file.inputStream().use { it.readNBytesCompat(EXIF_SCAN_BYTES) })
        } else {
            1
        }
        return uprightAndSized(decoded, orientation)
    }

    private fun decodeSampled(file: File, type: Sniffed, sample: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        return runCatching { BitmapFactory.decodeFile(file.path, options) }.getOrNull()?.let(::asSrgb)
            ?: if (type == Sniffed.GIF) null else imageDecoder(file)
    }

    private fun imageDecoder(file: File): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val long = max(info.size.width, info.size.height)
            if (long > MAX_SIDE) {
                val scale = MAX_SIDE.toFloat() / long
                decoder.setTargetSize(max(1, (info.size.width * scale).roundToInt()), max(1, (info.size.height * scale).roundToInt()))
            }
        }
    }.getOrNull()?.let(::asSrgb)?.let { uprightAndSized(it, 1) }

    /** [bitmap] as sRGB ARGB_8888 (a wide-gamut or 16-bit decode drawn into one). */
    private fun asSrgb(bitmap: Bitmap): Bitmap {
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        if (bitmap.config == Bitmap.Config.ARGB_8888 && (bitmap.colorSpace == null || bitmap.colorSpace == srgb)) return bitmap
        val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888, bitmap.hasAlpha(), srgb)
        Canvas(out).drawBitmap(bitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        bitmap.recycle()
        return out
    }

    /** Turns [src] by the EXIF [orientation] (as ExifInterface reads it) and scales it to at most [MAX_SIDE] px. */
    private fun uprightAndSized(src: Bitmap, orientation: Int): Bitmap {
        val scale = min(1f, MAX_SIDE.toFloat() / max(src.width, src.height))
        if (orientation == 1 && scale == 1f) return src
        val matrix = Matrix()
        when (orientation) {
            2 -> matrix.setScale(-1f, 1f)
            3 -> matrix.setRotate(180f)
            4 -> { matrix.setRotate(180f); matrix.postScale(-1f, 1f) }
            5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            6 -> matrix.setRotate(90f)
            7 -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            8 -> matrix.setRotate(-90f)
        }
        matrix.postScale(scale, scale)
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        if (out !== src) src.recycle()
        return out
    }

    /** Any pixel not fully opaque. */
    private fun hasTransparency(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            if (row.any { (it ushr 24) != 0xFF }) return true
        }
        return false
    }

    companion object {
        const val MAX_SIDE = 2048
        const val JPEG_QUALITY = 85

        /** The server's limit for a GIF; a bigger one goes as a still picture. */
        const val GIF_MAX_BYTES = 10L * 1024 * 1024

        /** The server's limit for any picture. */
        const val MAX_PIXELS = 25_000_000L

        /** A GIF's first frame is decoded about this big for its blurhash. */
        private const val PREVIEW_SIDE = 256

        /** EXIF lies near the start of a file; a JPEG's APP1 is at most 64 KB. */
        private const val EXIF_SCAN_BYTES = 256 * 1024

        /** The 4×3 blurhash of a 32 px wide copy, as the test fixtures make it. */
        fun blurhashOf(bitmap: Bitmap): String {
            val small = Bitmap.createScaledBitmap(bitmap, 32, max(1, 32 * bitmap.height / bitmap.width), true)
            val pixels = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
            val hash = BlurhashEncoder.encode(pixels, small.width, small.height)
            if (small !== bitmap) small.recycle()
            return hash
        }
    }
}
