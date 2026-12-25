package com.cruxcoach.communityclient

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sign

/**
 * A small BlurHash encoder (https://blurha.sh, the reference algorithm), the counterpart of
 * [Blurhash]'s decoder: the colour field an own picture shows in `imeta` where the server gave
 * none. Feed it a small copy of the picture (32 px across is plenty); the work grows with its pixels.
 */
object BlurhashEncoder {
    private const val CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#\$%*+,-.:;=?@[]^_{|}~"

    /** The hash of [width]×[height] ARGB [pixels] (row by row; alpha is ignored) with [componentsX]×[componentsY] components (1–9 each). */
    fun encode(pixels: IntArray, width: Int, height: Int, componentsX: Int = 4, componentsY: Int = 3): String {
        require(width > 0 && height > 0 && pixels.size >= width * height) { "bad picture size" }
        require(componentsX in 1..9 && componentsY in 1..9) { "components must be 1..9" }
        val linear = Array(3) { DoubleArray(width * height) }
        for (n in 0 until width * height) {
            val p = pixels[n]
            linear[0][n] = toLinear((p shr 16) and 0xff)
            linear[1][n] = toLinear((p shr 8) and 0xff)
            linear[2][n] = toLinear(p and 0xff)
        }
        val factors = ArrayList<DoubleArray>(componentsX * componentsY)
        val cosX = DoubleArray(width)
        val cosY = DoubleArray(height)
        for (j in 0 until componentsY) for (i in 0 until componentsX) {
            for (x in 0 until width) cosX[x] = cos(PI * i * x / width)
            for (y in 0 until height) cosY[y] = cos(PI * j * y / height)
            val norm = if (i == 0 && j == 0) 1.0 else 2.0
            var r = 0.0
            var g = 0.0
            var b = 0.0
            for (y in 0 until height) for (x in 0 until width) {
                val basis = norm * cosX[x] * cosY[y]
                val n = y * width + x
                r += basis * linear[0][n]
                g += basis * linear[1][n]
                b += basis * linear[2][n]
            }
            val count = width * height
            factors += doubleArrayOf(r / count, g / count, b / count)
        }
        val out = StringBuilder()
        out.append(encode83((componentsX - 1) + (componentsY - 1) * 9, 1))
        val ac = factors.drop(1)
        val maxValue = if (ac.isEmpty()) {
            out.append(encode83(0, 1))
            1.0
        } else {
            val actual = ac.maxOf { f -> maxOf(abs(f[0]), abs(f[1]), abs(f[2])) }
            val quantised = floor(actual * 166 - 0.5).coerceIn(0.0, 82.0).toInt()
            out.append(encode83(quantised, 1))
            (quantised + 1) / 166.0
        }
        val dc = factors[0]
        out.append(encode83((toSrgb(dc[0]) shl 16) + (toSrgb(dc[1]) shl 8) + toSrgb(dc[2]), 4))
        for (f in ac) {
            val q = IntArray(3) { floor(signPow(f[it] / maxValue, 0.5) * 9 + 9.5).coerceIn(0.0, 18.0).toInt() }
            out.append(encode83(q[0] * 19 * 19 + q[1] * 19 + q[2], 2))
        }
        return out.toString()
    }

    private fun encode83(value: Int, length: Int): String {
        val out = CharArray(length)
        var rest = value
        for (i in length - 1 downTo 0) {
            out[i] = CHARS[rest % 83]
            rest /= 83
        }
        return out.concatToString()
    }

    private fun toLinear(value: Int): Double {
        val v = value / 255.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun toSrgb(value: Double): Int {
        val v = value.coerceIn(0.0, 1.0)
        return if (v <= 0.0031308) (v * 12.92 * 255 + 0.5).toInt() else ((1.055 * v.pow(1 / 2.4) - 0.055) * 255 + 0.5).toInt().coerceIn(0, 255)
    }

    private fun signPow(value: Double, exp: Double): Double = sign(value) * abs(value).pow(exp)
}
