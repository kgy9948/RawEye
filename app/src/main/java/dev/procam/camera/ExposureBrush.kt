package dev.procam.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 노출 붓: bracketed photos of one press (`…_BR1`, `…_BR2`, …) painted together by hand. Where the user paints "brighter",
 * the pixels come from the longer exposure, where "darker" from the shorter one: real light from the sensor, no gain.
 */
object ExposureBrush {
    private val NAME = Regex("^(.*)_BR(\\d+)\\.(jpg|jpeg)$", RegexOption.IGNORE_CASE)

    /** Shared first part of the file name when [name] is one frame of a bracket, else null. */
    fun setOf(name: String): String? = NAME.find(name)?.groupValues?.get(1)
    fun numberOf(name: String): Int = NAME.find(name)?.groupValues?.get(2)?.toIntOrNull() ?: 0

    /** Light in one frame, in stops (ISO × time): only differences matter. */
    fun stops(iso: Int, seconds: Double): Double? = if (iso <= 0 || seconds <= 0) null else Math.log(iso * seconds) / Math.log(2.0)

    /** Index of the base (the first frame, else the middle), the brightest and the darkest of a set; null = no exposure
     *  bracket (a focus bracket has the same light everywhere). */
    fun roles(light: List<Double?>): Triple<Int, Int?, Int?>? {
        if (light.size < 2 || light.any { it == null }) return null
        val l = light.map { it!! }
        val base = 0
        val hi = l.indices.maxBy { l[it] }.takeIf { l[it] - l[base] >= 0.5 }
        val lo = l.indices.minBy { l[it] }.takeIf { l[base] - l[it] >= 0.5 }
        return if (hi == null && lo == null) null else Triple(base, hi, lo)
    }

    /** What is painted: -1 (darker) … +1 (brighter) on a small grid over the upright picture. */
    class Mask(val w: Int, val h: Int) {
        val v = FloatArray(w * h)
        val empty: Boolean get() = v.all { it == 0f }

        /** One dab at ([x], [y]) in grid units, soft to the edge at [r]. [to] = +1 / -1 / 0 (rub out). */
        fun dab(x: Float, y: Float, r: Float, to: Float, flow: Float = 0.35f) {
            val rr = max(r, 1f)
            for (j in max(0, (y - rr).toInt())..min(h - 1, (y + rr).toInt() + 1)) for (i in max(0, (x - rr).toInt())..min(w - 1, (x + rr).toInt() + 1)) {
                val d = kotlin.math.hypot(i - x, j - y) / rr
                if (d >= 1f) continue
                val soft = (1f - d * d).let { it * it }
                val k = j * w + i
                v[k] += (to - v[k]) * soft * flow
            }
        }

        /** A line of dabs close enough together to look like one stroke. */
        fun stroke(x0: Float, y0: Float, x1: Float, y1: Float, r: Float, to: Float) {
            val d = kotlin.math.hypot(x1 - x0, y1 - y0)
            val n = max(1, (d / max(1f, r * 0.25f)).roundToInt())
            for (k in 1..n) dab(x0 + (x1 - x0) * k / n, y0 + (y1 - y0) * k / n, r, to)
        }

        /** Value at ([u], [t]) in 0..1 over the picture, smoothed between grid points. */
        fun at(u: Float, t: Float): Float {
            val fx = (u * w - 0.5f).coerceIn(0f, w - 1f); val fy = (t * h - 0.5f).coerceIn(0f, h - 1f)
            val x = fx.toInt().coerceAtMost(w - 1); val y = fy.toInt().coerceAtMost(h - 1)
            val x1 = min(x + 1, w - 1); val y1 = min(y + 1, h - 1)
            val ax = fx - x; val ay = fy - y
            val a = v[y * w + x] * (1 - ax) + v[y * w + x1] * ax
            val b = v[y1 * w + x] * (1 - ax) + v[y1 * w + x1] * ax
            return a * (1 - ay) + b * ay
        }
        fun copy() = Mask(w, h).also { v.copyInto(it.v) }
    }

    /**
     * One row of the result: [out] starts as the base row, [other] is the row of the brighter ([sign] = 1) or darker
     * (-1) frame, already shifted onto the base. Only what is painted with that sign changes.
     */
    fun blendRow(out: IntArray, other: IntArray, mask: Mask, y: Int, h: Int, sign: Int) {
        val w = out.size
        val t = (y + 0.5f) / h
        for (x in 0 until w) {
            val a = (mask.at((x + 0.5f) / w, t) * sign).coerceIn(0f, 1f)
            if (a <= 0.002f) continue
            val k = (a * 256).roundToInt()
            val p = out[x]; val q = other[x]
            val r = ((p shr 16 and 0xFF) * (256 - k) + (q shr 16 and 0xFF) * k) shr 8
            val g = ((p shr 8 and 0xFF) * (256 - k) + (q shr 8 and 0xFF) * k) shr 8
            val b = ((p and 0xFF) * (256 - k) + (q and 0xFF) * k) shr 8
            out[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}

/**
 * Shift between two hand-held pictures of different brightness (median threshold bitmaps, Ward 2003): each picture is
 * turned into "brighter / darker than its own median", which an exposure step does not change, and the two patterns are
 * matched from coarse to fine.
 */
object ExposureAlign {
    class Shift(val dx: Int, val dy: Int, /** share of pixels that still disagree, 0..1 */ val miss: Float)

    /** Move of [b] that lays it on [a], in pixels: a(x, y) ≈ b(x + dx, y + dy). Planes of [w] × [h] grey bytes. */
    fun shift(a: ByteArray, b: ByteArray, w: Int, h: Int, levels: Int = 6): Shift {
        val pa = ArrayList<Plane>(); val pb = ArrayList<Plane>()
        pa += Plane(w, h, a); pb += Plane(w, h, b)
        while (pa.size < levels && pa.last().w >= 48 && pa.last().h >= 48) { pa += half(pa.last()); pb += half(pb.last()) }
        var dx = 0; var dy = 0; var miss = 1f
        for (l in pa.indices.reversed()) {
            dx *= 2; dy *= 2
            val A = pa[l]; val B = pb[l]
            val ma = median(A.p); val mb = median(B.p)
            var best = Float.MAX_VALUE; var bx = dx; var by = dy
            for (oy in -1..1) for (ox in -1..1) {
                val m = miss(A, B, ma, mb, dx + ox, dy + oy) + 1e-5f * (abs(ox) + abs(oy))
                if (m < best) { best = m; bx = dx + ox; by = dy + oy }
            }
            dx = bx; dy = by; miss = best
        }
        return Shift(dx, dy, miss.coerceIn(0f, 1f))
    }

    private class Plane(val w: Int, val h: Int, val p: ByteArray)

    private fun half(s: Plane): Plane {
        val w = s.w / 2; val h = s.h / 2
        val o = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * 2 * s.w + x * 2
            o[y * w + x] = (((s.p[i].toInt() and 0xFF) + (s.p[i + 1].toInt() and 0xFF) + (s.p[i + s.w].toInt() and 0xFF) + (s.p[i + s.w + 1].toInt() and 0xFF) + 2) shr 2).toByte()
        }
        return Plane(w, h, o)
    }

    private fun median(p: ByteArray): Int {
        val hist = IntArray(256)
        for (b in p) hist[b.toInt() and 0xFF]++
        var acc = 0
        for (i in 0..255) { acc += hist[i]; if (acc * 2 >= p.size) return i }
        return 128
    }

    /** Pixels near the median flip with noise and are left out on both sides. */
    private fun miss(a: Plane, b: Plane, ma: Int, mb: Int, dx: Int, dy: Int): Float {
        val x0 = max(0, -dx); val x1 = min(a.w, a.w - dx); val y0 = max(0, -dy); val y1 = min(a.h, a.h - dy)
        if (x1 <= x0 || y1 <= y0) return 1f
        val step = if (a.w > 700) 2 else 1
        var bad = 0; var n = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                val p = (a.p[y * a.w + x].toInt() and 0xFF) - ma
                val q = (b.p[(y + dy) * a.w + x + dx].toInt() and 0xFF) - mb
                if (abs(p) > 3 && abs(q) > 3) { n++; if ((p > 0) != (q > 0)) bad++ }
                x += step
            }
            y += step
        }
        return if (n < 32) 1f else bad.toFloat() / n
    }
}
