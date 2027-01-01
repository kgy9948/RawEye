package dev.procam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream

/** Opens the frames of a bracket and paints them together at full size ([ExposureBrush]). */
object BrushRender {
    /** Upright, in normal memory (pixels can be read). [sample] 2 = half the size. */
    fun open(ctx: Context, uri: Uri, maxSide: Int = 0, sample: Int = 1): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.isMutableRequired = true
            if (maxSide > 0) {
                val k = minOf(1f, maxSide / maxOf(info.size.width, info.size.height).toFloat())
                if (k < 1f) d.setTargetSize(maxOf(1, (info.size.width * k).toInt()), maxOf(1, (info.size.height * k).toInt()))
            } else if (sample > 1) d.setTargetSampleSize(sample)
        }

    /** Grey picture at 1/[div] for [ExposureAlign]. */
    fun grey(b: Bitmap, div: Int): Triple<ByteArray, Int, Int> {
        val w = b.width / div; val h = b.height / div
        val out = ByteArray(w * h); val row = IntArray(b.width)
        for (y in 0 until h) {
            b.getPixels(row, 0, b.width, 0, y * div, b.width, 1)
            for (x in 0 until w) { val p = row[x * div]; out[y * w + x] = (((p shr 16 and 0xFF) * 77 + (p shr 8 and 0xFF) * 150 + (p and 0xFF) * 29) shr 8).toByte() }
        }
        return Triple(out, w, h)
    }

    /** Small grey copy of the base every other frame is laid on. */
    class Ref(base: Bitmap) {
        val div = if (maxOf(base.width, base.height) > 1600) 2 else 1
        private val g = grey(base, div)
        /** Where [other] lies against the base, in full pixels of these bitmaps. */
        fun align(other: Bitmap): ExposureAlign.Shift {
            val s = ExposureAlign.shift(g.first, grey(other, div).first, g.second, g.third)
            return ExposureAlign.Shift(s.dx * div, s.dy * div, s.miss)
        }
    }

    /** Paints [other] into [out] (a copy of the base) for rows [y0] until [y1]; edges repeat. */
    fun paint(out: Bitmap, other: Bitmap, s: ExposureAlign.Shift, mask: ExposureBrush.Mask, sign: Int, y0: Int = 0, y1: Int = out.height) {
        val w = out.width; val h = out.height
        java.util.stream.IntStream.range(0, (y1 - y0 + 15) / 16).parallel().forEach { k ->
            val a = IntArray(w); val b = IntArray(w); val t = IntArray(w)
            for (y in y0 + k * 16 until minOf(y0 + k * 16 + 16, y1)) {
                out.getPixels(a, 0, w, 0, y, w, 1)
                other.getPixels(t, 0, w, 0, (y + s.dy).coerceIn(0, h - 1), w, 1)
                for (x in 0 until w) b[x] = t[(x + s.dx).coerceIn(0, w - 1)]
                ExposureBrush.blendRow(a, b, mask, y, h, sign)
                out.setPixels(a, 0, w, 0, y, w, 1)
            }
        }
    }

    /** The finished JPEG, or null when there is not enough memory even for half the size. One other frame at a time is open. */
    fun render(ctx: Context, base: Uri, bright: Uri?, dark: Uri?, mask: ExposureBrush.Mask, quality: Int): ByteArray? {
        for (sample in 1..2) try {
            val out = open(ctx, base, sample = sample)
            try {
                val ref = Ref(out)   // taken before anything is painted
                for ((uri, sign) in listOf(bright to 1, dark to -1)) {
                    if (uri == null || mask.v.none { it * sign > 0f }) continue
                    val other = open(ctx, uri, sample = sample)
                    if (other.width == out.width && other.height == out.height) paint(out, other, ref.align(other), mask, sign)
                    other.recycle()
                }
                val bos = ByteArrayOutputStream(out.byteCount / 8)
                out.compress(Bitmap.CompressFormat.JPEG, quality, bos)
                return bos.toByteArray()
            } finally { out.recycle() }
        } catch (_: OutOfMemoryError) {} catch (_: java.io.IOException) { return null }
        return null
    }
}
