package com.cruxcoach.communityclient

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign

/**
 * A small BlurHash decoder (https://blurha.sh, the reference algorithm), for the colour field an
 * image shows until it is loaded. The relay writes a 4×3 hash for every image it takes
 * (buzz-media `thumbnail.rs`).
 */
object Blurhash {
    private const val CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#\$%*+,-.:;=?@[]^_{|}~"

    /** Largest decoded side; the field is scaled up when drawn. */
    const val MAX_SIDE = 64

    /** A well-formed hash: known characters, and as long as its component count says. */
    fun isValid(hash: String): Boolean {
        if (hash.length < 6 || hash.length > 4 + 2 * 81) return false
        if (hash.any { CHARS.indexOf(it) < 0 }) return false
        val size = decode83(hash, 0, 1)
        return hash.length == 4 + 2 * (size % 9 + 1) * (size / 9 + 1)
    }

    /** Opaque ARGB pixels, row by row, of a [width]×[height] field (each side 1–[MAX_SIDE]); null for a bad hash. */
    fun decode(hash: String, width: Int, height: Int, punch: Float = 1f): IntArray? {
        if (!isValid(hash) || width !in 1..MAX_SIDE || height !in 1..MAX_SIDE) return null
        val size = decode83(hash, 0, 1)
        val numX = size % 9 + 1
        val numY = size / 9 + 1
        val maximum = (decode83(hash, 1, 2) + 1) / 166f * punch
        val colors = Array(numX * numY) { i ->
            if (i == 0) dc(decode83(hash, 2, 6)) else ac(decode83(hash, 4 + i * 2, 6 + i * 2), maximum)
        }
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (j in 0 until numY) {
                    for (i in 0 until numX) {
                        val basis = (cos(PI * x * i / width) * cos(PI * y * j / height)).toFloat()
                        val color = colors[i + j * numX]
                        r += color[0] * basis
                        g += color[1] * basis
                        b += color[2] * basis
                    }
                }
                pixels[y * width + x] = (0xFF shl 24) or (linearToSrgb(r) shl 16) or (linearToSrgb(g) shl 8) or linearToSrgb(b)
            }
        }
        return pixels
    }

    private fun decode83(hash: String, from: Int, to: Int): Int {
        var value = 0
        for (i in from until to) value = value * 83 + CHARS.indexOf(hash[i])
        return value
    }

    private fun dc(value: Int) = floatArrayOf(srgbToLinear(value shr 16), srgbToLinear((value shr 8) and 255), srgbToLinear(value and 255))

    private fun ac(value: Int, maximum: Float) = floatArrayOf(
        signPow((value / (19 * 19) - 9) / 9f) * maximum,
        signPow((value / 19 % 19 - 9) / 9f) * maximum,
        signPow((value % 19 - 9) / 9f) * maximum,
    )

    private fun signPow(value: Float): Float = sign(value) * abs(value).pow(2f)

    private fun srgbToLinear(value: Int): Float {
        val v = value / 255f
        return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }

    private fun linearToSrgb(value: Float): Int {
        val v = value.coerceIn(0f, 1f)
        return if (v <= 0.0031308f) (v * 12.92f * 255 + 0.5f).toInt() else ((1.055f * v.pow(1 / 2.4f) - 0.055f) * 255 + 0.5f).toInt()
    }
}
