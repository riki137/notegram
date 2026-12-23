package io.github.riki137.notessimo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/** Tiny blurred previews. A port of github.com/evanw/thumbhash (MIT), byte-compatible with the web app's. */
object ThumbHash {
    class Image(val width: Int, val height: Int, val argb: IntArray)

    private class Channel(val dc: Double, val ac: List<Double>, val scale: Double)

    fun encode(w: Int, h: Int, argb: IntArray): ByteArray {
        require(w <= 100 && h <= 100)
        val n = w * h
        var ar = 0.0
        var ag = 0.0
        var ab = 0.0
        var aa = 0.0
        for (c in argb) {
            val alpha = (c ushr 24) / 255.0
            ar += alpha / 255 * (c shr 16 and 255)
            ag += alpha / 255 * (c shr 8 and 255)
            ab += alpha / 255 * (c and 255)
            aa += alpha
        }
        if (aa > 0) {
            ar /= aa
            ag /= aa
            ab /= aa
        }
        val hasAlpha = aa < n
        val limit = if (hasAlpha) 5 else 7
        val lx = max(1, (limit * w / max(w, h).toDouble()).roundToInt())
        val ly = max(1, (limit * h / max(w, h).toDouble()).roundToInt())
        val l = DoubleArray(n)
        val p = DoubleArray(n)
        val q = DoubleArray(n)
        val a = DoubleArray(n)
        for (i in 0 until n) {
            val c = argb[i]
            val alpha = (c ushr 24) / 255.0
            val r = ar * (1 - alpha) + alpha / 255 * (c shr 16 and 255)
            val g = ag * (1 - alpha) + alpha / 255 * (c shr 8 and 255)
            val b = ab * (1 - alpha) + alpha / 255 * (c and 255)
            l[i] = (r + g + b) / 3
            p[i] = (r + g) / 2 - b
            q[i] = r - g
            a[i] = alpha
        }

        fun channel(v: DoubleArray, nx: Int, ny: Int): Channel {
            var dc = 0.0
            var scale = 0.0
            val ac = ArrayList<Double>()
            val fx = DoubleArray(w)
            for (cy in 0 until ny) {
                var cx = 0
                while (cx * ny < nx * (ny - cy)) {
                    var f = 0.0
                    for (x in 0 until w) fx[x] = cos(PI / w * cx * (x + 0.5))
                    for (y in 0 until h) {
                        val fy = cos(PI / h * cy * (y + 0.5))
                        for (x in 0 until w) f += v[x + y * w] * fx[x] * fy
                    }
                    f /= n
                    if (cx > 0 || cy > 0) {
                        ac += f
                        scale = max(scale, abs(f))
                    } else {
                        dc = f
                    }
                    cx++
                }
            }
            return Channel(dc, if (scale > 0) ac.map { 0.5 + 0.5 / scale * it } else ac, scale)
        }

        val cl = channel(l, max(3, lx), max(3, ly))
        val cp = channel(p, 3, 3)
        val cq = channel(q, 3, 3)
        val ca = if (hasAlpha) channel(a, 5, 5) else null
        val landscape = w > h
        val head = (63 * cl.dc).roundToInt() or ((31.5 + 31.5 * cp.dc).roundToInt() shl 6) or
            ((31.5 + 31.5 * cq.dc).roundToInt() shl 12) or ((31 * cl.scale).roundToInt() shl 18) or ((if (hasAlpha) 1 else 0) shl 23)
        val tail = (if (landscape) ly else lx) or ((63 * cp.scale).roundToInt() shl 3) or
            ((63 * cq.scale).roundToInt() shl 9) or ((if (landscape) 1 else 0) shl 15)
        val start = if (hasAlpha) 6 else 5
        val channels = listOfNotNull(cl, cp, cq, ca)
        val hash = IntArray(start + (channels.sumOf { it.ac.size } + 1) / 2)
        hash[0] = head and 255
        hash[1] = head shr 8 and 255
        hash[2] = head shr 16
        hash[3] = tail and 255
        hash[4] = tail shr 8
        if (ca != null) hash[5] = (15 * ca.dc).roundToInt() or ((15 * ca.scale).roundToInt() shl 4)
        var i = 0
        for (c in channels) for (f in c.ac) {
            hash[start + (i shr 1)] = hash[start + (i shr 1)] or ((15 * f).roundToInt() shl ((i and 1) shl 2))
            i++
        }
        return ByteArray(hash.size) { hash[it].toByte() }
    }

    fun decode(bytes: ByteArray): Image {
        val hash = IntArray(bytes.size) { bytes[it].toInt() and 255 }
        val head = hash[0] or (hash[1] shl 8) or (hash[2] shl 16)
        val tail = hash[3] or (hash[4] shl 8)
        val ldc = (head and 63) / 63.0
        val pdc = (head shr 6 and 63) / 31.5 - 1
        val qdc = (head shr 12 and 63) / 31.5 - 1
        val hasAlpha = head shr 23 != 0
        val landscape = tail shr 15 != 0
        val short = tail and 7
        val long = if (hasAlpha) 5 else 7
        val lx = max(3, if (landscape) long else short)
        val ly = max(3, if (landscape) short else long)
        val adc = if (hasAlpha) (hash[5] and 15) / 15.0 else 1.0
        val start = if (hasAlpha) 6 else 5
        var index = 0

        fun channel(nx: Int, ny: Int, scale: Double): DoubleArray {
            val ac = ArrayList<Double>()
            for (cy in 0 until ny) {
                var cx = if (cy > 0) 0 else 1
                while (cx * ny < nx * (ny - cy)) {
                    ac += ((hash[start + (index shr 1)] shr ((index and 1) shl 2) and 15) / 7.5 - 1) * scale
                    index++
                    cx++
                }
            }
            return ac.toDoubleArray()
        }

        val lac = channel(lx, ly, (head shr 18 and 31) / 31.0)
        val pac = channel(3, 3, (tail shr 3 and 63) / 63.0 * 1.25)
        val qac = channel(3, 3, (tail shr 9 and 63) / 63.0 * 1.25)
        val aac = if (hasAlpha) channel(5, 5, (hash[5] shr 4) / 15.0) else null
        val ratio = (if (landscape) long else short).toDouble() / (if (landscape) short else long)
        val w = (if (ratio > 1) 32.0 else 32 * ratio).roundToInt()
        val h = (if (ratio > 1) 32 / ratio else 32.0).roundToInt()
        val fx = DoubleArray(max(lx, 5))
        val fy = DoubleArray(max(ly, 5))

        fun sum(ac: DoubleArray, nx: Int, ny: Int): Double {
            var v = 0.0
            var j = 0
            for (cy in 0 until ny) {
                var cx = if (cy > 0) 0 else 1
                while (cx * ny < nx * (ny - cy)) v += ac[j++] * fx[cx++] * fy[cy] * 2
            }
            return v
        }

        val argb = IntArray(w * h) { i ->
            for (c in fx.indices) fx[c] = cos(PI / w * (i % w + 0.5) * c)
            for (c in fy.indices) fy[c] = cos(PI / h * (i / w + 0.5) * c)
            val l = ldc + sum(lac, lx, ly)
            val p = pdc + sum(pac, 3, 3)
            val q = qdc + sum(qac, 3, 3)
            val a = adc + if (aac != null) sum(aac, 5, 5) else 0.0
            val b = l - 2.0 / 3 * p
            val r = (3 * l - b + q) / 2
            fun byte(v: Double) = (255 * v.coerceIn(0.0, 1.0)).toInt()
            (byte(a) shl 24) or (byte(r) shl 16) or (byte(r - q) shl 8) or byte(b)
        }
        return Image(w, h, argb)
    }
}
