package com.cruxcoach.android.communityclient

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.MediaRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sign

/**
 * Test pictures without people, drawn here (a wall with holds, volumes, a board, a hold close
 * up), as PNG bytes with their blurhash. Needs Robolectric's native graphics.
 */
internal object MediaFixtures {
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun png(width: Int, height: Int, draw: Canvas.(Int, Int) -> Unit): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).draw(width, height)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun paint(color: Long) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color.toInt() }

    private fun Canvas.gradient(w: Int, h: Int, top: Long, bottom: Long) {
        drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w * 0.3f, h.toFloat(), top.toInt(), bottom.toInt(), Shader.TileMode.CLAMP) })
    }

    private fun Canvas.hold(x: Float, y: Float, r: Float, color: Long) {
        drawOval(x - r * 1.2f, y - r * 0.6f, x + r * 1.3f, y + r * 1.0f, paint(0x44000000))
        drawOval(x - r * 1.1f, y - r * 0.9f, x + r * 1.0f, y + r * 0.7f, paint(color))
        drawCircle(x - r * 0.3f, y - r * 0.3f, r * 0.25f, paint(0x55FFFFFF))
    }

    /** A grey-blue wall with coloured holds on a line, as a new boulder. */
    val wall: ByteArray by lazy {
        png(600, 450) { w, h ->
            gradient(w, h, 0xFF5B6B7C, 0xFF2E3A46)
            val colors = listOf(0xFFF57C00, 0xFF43A047, 0xFFFDD835, 0xFF8E24AA, 0xFFF57C00, 0xFF1E88E5, 0xFFF57C00)
            colors.forEachIndexed { n, c -> hold(70f + n * 75f, 380f - n * 50f + (n % 2) * 30f, 22f + (n % 3) * 6f, c) }
        }
    }

    /** Pastel volumes on a light wall. */
    val volumes: ByteArray by lazy {
        png(480, 480) { w, h ->
            gradient(w, h, 0xFFECEFF1, 0xFFB0BEC5)
            fun tri(a: Pair<Float, Float>, b: Pair<Float, Float>, c: Pair<Float, Float>, color: Long) =
                drawPath(Path().apply { moveTo(a.first, a.second); lineTo(b.first, b.second); lineTo(c.first, c.second); close() }, paint(color))
            tri(40f to 420f, 240f to 120f, 300f to 440f, 0xFF4DB6AC)
            tri(220f to 460f, 380f to 200f, 460f to 470f, 0xFFFF8A65)
            tri(260f to 60f, 440f to 40f, 380f to 190f, 0xFF9575CD)
            hold(150f, 300f, 18f, 0xFFFDD835)
        }
    }

    /** A dark training board: a grid of small holds, some lit. */
    val board: ByteArray by lazy {
        png(360, 480) { w, h ->
            gradient(w, h, 0xFF263238, 0xFF101418)
            for (row in 0 until 11) for (col in 0 until 8) {
                val x = 30f + col * 43f
                val y = 30f + row * 43f
                val lit = (row * 3 + col * 5) % 7 == 0
                if (lit) drawCircle(x, y, 15f, paint(listOf(0xFF00E676, 0xFF2979FF, 0xFFFF1744)[(row + col) % 3]))
                drawCircle(x, y, 9f, paint(0xFF90A4AE))
            }
        }
    }

    /** One big hold close up with chalk. */
    val chalk: ByteArray by lazy {
        png(500, 375) { w, h ->
            drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = RadialGradient(w / 2f, h / 2f, w * 0.7f, 0xFFF5F5F5.toInt(), 0xFF9E9E9E.toInt(), Shader.TileMode.CLAMP) })
            hold(250f, 190f, 110f, 0xFFE53935)
            for (n in 0 until 30) drawCircle(170f + (n * 37) % 160, 140f + (n * 53) % 90, 6f, paint(0x99FFFFFF))
        }
    }

    /** A video's poster: an overhang in warm light. */
    val poster: ByteArray by lazy {
        png(640, 360) { w, h ->
            gradient(w, h, 0xFFFF7043, 0xFF4527A0)
            drawPath(Path().apply { moveTo(0f, 300f); lineTo(640f, 80f); lineTo(640f, 360f); lineTo(0f, 360f); close() }, paint(0xCC1A1A2E))
            listOf(0xFFFDD835, 0xFF00E5FF, 0xFFFDD835, 0xFF76FF03).forEachIndexed { n, c -> hold(120f + n * 130f, 250f - n * 45f, 16f, c) }
        }
    }

    // ── BlurHash encoder (reference algorithm), so a loading image shows its own colours ──

    private const val CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#\$%*+,-.:;=?@[]^_{|}~"

    private fun encode83(value: Int, length: Int): String = buildString {
        for (i in 1..length) append(CHARS[(value / 83.0.pow(length - i).toInt()) % 83])
    }

    private fun toLinear(v: Int): Double = (v / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
    private fun toSrgb(v: Double): Int = v.coerceIn(0.0, 1.0).let { if (it <= 0.0031308) (it * 12.92 * 255 + 0.5).toInt() else ((1.055 * it.pow(1 / 2.4) - 0.055) * 255 + 0.5).toInt() }
    private fun signPow(v: Double, e: Double) = sign(v) * abs(v).pow(e)

    fun blurhashOf(png: ByteArray, nx: Int = 4, ny: Int = 3): String {
        val full = BitmapFactory.decodeByteArray(png, 0, png.size)
        val bitmap = Bitmap.createScaledBitmap(full, 32, maxOf(1, 32 * full.height / full.width), true)
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        val factors = ArrayList<DoubleArray>()
        for (j in 0 until ny) for (i in 0 until nx) {
            val norm = if (i == 0 && j == 0) 1.0 else 2.0
            val f = DoubleArray(3)
            for (y in 0 until h) for (x in 0 until w) {
                val basis = norm * cos(PI * i * x / w) * cos(PI * j * y / h)
                val p = pixels[y * w + x]
                f[0] += basis * toLinear((p shr 16) and 255)
                f[1] += basis * toLinear((p shr 8) and 255)
                f[2] += basis * toLinear(p and 255)
            }
            factors += DoubleArray(3) { f[it] / (w * h) }
        }
        val ac = factors.drop(1)
        val sb = StringBuilder(encode83((nx - 1) + (ny - 1) * 9, 1))
        val maxValue: Double
        if (ac.isNotEmpty()) {
            val actual = ac.maxOf { c -> c.maxOf { abs(it) } }
            val quantised = floor((actual * 166 - 0.5).coerceIn(0.0, 82.0)).toInt()
            maxValue = (quantised + 1) / 166.0
            sb.append(encode83(quantised, 1))
        } else {
            maxValue = 1.0
            sb.append(encode83(0, 1))
        }
        val dc = factors[0]
        sb.append(encode83((toSrgb(dc[0]) shl 16) + (toSrgb(dc[1]) shl 8) + toSrgb(dc[2]), 4))
        for (c in ac) {
            val q = c.map { floor((signPow(it / maxValue, 0.5) * 9 + 9.5).coerceIn(0.0, 18.0)).toInt() }
            sb.append(encode83(q[0] * 19 * 19 + q[1] * 19 + q[2], 2))
        }
        return sb.toString()
    }
}

/** The media network for tests: blobs from a map, some that never come, some damaged; with [tokens] it asks for the read token first. */
internal class FakeMediaNetwork(private val tokens: MediaReadTokens? = null) : MediaNetwork {
    val blobs = mutableMapOf<String, ByteArray>()
    val hanging = mutableSetOf<String>()
    val corrupt = mutableSetOf<String>()
    /** Blobs whose download runs the phone out of memory. */
    val exhausting = mutableSetOf<String>()
    /** When set, every download waits for it before it answers (one still in flight). */
    var gate: CompletableDeferred<Unit>? = null
    var requests = 0

    fun add(bytes: ByteArray): String = MediaFixtures.sha256(bytes).also { blobs[it] = bytes }

    override suspend fun bytes(ref: MediaRef, mime: String?, maxBytes: Long): ByteArray {
        requests++
        gate?.await()
        if (ref.sha256 in hanging) awaitCancellation()
        if (tokens != null && tokens.header() == null) throw MediaLoadException.NeedsApproval()
        if (ref.sha256 in corrupt) throw MediaLoadException.Corrupt("hash")
        if (ref.sha256 in exhausting) throw OutOfMemoryError("test")
        val bytes = blobs[ref.sha256] ?: throw MediaLoadException.Refused(404)
        if (bytes.size > maxBytes) throw MediaLoadException.TooLarge()
        return bytes
    }

    override suspend fun toFile(ref: MediaRef, mime: String?, maxBytes: Long, target: File) {
        try {
            target.writeBytes(bytes(ref, mime, maxBytes))
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }
}
