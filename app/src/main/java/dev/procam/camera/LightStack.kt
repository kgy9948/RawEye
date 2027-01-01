package dev.procam.camera

import java.util.stream.IntStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Frames of one press on their way to one picture. */
interface FrameStack {
    fun add(alt: YuvFrame)
    fun result(): MergedImage
}

/** A single frame, as it is. */
class PlainFrame(private val f: YuvFrame) : FrameStack {
    override fun add(alt: YuvFrame) {}
    override fun result(): MergedImage {
        fun up(p: ByteArray) = ShortArray(p.size) { ((p[it].toInt() and 0xFF) * 16).toShort() }
        return MergedImage(f.w, f.h, up(f.y), up(f.u), up(f.v), 1)
    }
}

/** 🧪 빛 쌓기: how the frames of a long press of light are put together. */
enum class LightMode { OFF, TRAILS, FLOW }

/**
 * 🧪 빛 쌓기: a long exposure made of many short ones. TRAILS keeps the brightest value each point ever had (car lights,
 * sparklers), FLOW is the plain average (water, clouds, passers-by fade away). With [align] every frame is first laid on
 * the first one (one shift for the whole picture), so the phone may be held in the hand; a frame that does not fit is left out.
 */
class LightStack(private val ref: YuvFrame, private val mode: LightMode, private val align: Boolean) : FrameStack {
    private val w = ref.w; private val h = ref.h
    private val cw = ref.cw; private val ch = ref.ch
    private val sumY = if (mode == LightMode.FLOW) IntArray(w * h) { ref.y[it].toInt() and 0xFF } else IntArray(0)
    private val sumU = if (mode == LightMode.FLOW) IntArray(cw * ch) { ref.u[it].toInt() and 0xFF } else IntArray(0)
    private val sumV = if (mode == LightMode.FLOW) IntArray(cw * ch) { ref.v[it].toInt() and 0xFF } else IntArray(0)
    // the lightest so far starts as the first frame (its own planes: they are not needed for anything else)
    private val maxY = if (mode == LightMode.TRAILS) ref.y.copyOf() else ref.y
    private val maxU = if (mode == LightMode.TRAILS) ref.u.copyOf() else ref.u
    private val maxV = if (mode == LightMode.TRAILS) ref.v.copyOf() else ref.v
    private val small = if (align) shrink(ref) else ByteArray(0)

    var frames = 1; private set
    var dropped = 0; private set
    var lastShift = 0 to 0; private set

    override fun add(alt: YuvFrame) {
        require(alt.w == w && alt.h == h) { "frame size changed" }
        var dx = 0; var dy = 0
        if (align) {
            val s = ExposureAlign.shift(small, shrink(alt), w / SMALL, h / SMALL, levels = 5)
            // clearly moved on (turned, walked): this frame would only smear the picture
            if (s.miss > MAX_MISS) { dropped++; return }
            dx = s.dx * SMALL; dy = s.dy * SMALL
        }
        lastShift = dx to dy
        IntStream.range(0, ch).parallel().forEach { c -> row(alt, c, dx, dy) }
        frames++
    }

    /** One chroma row and the two luma rows above it. */
    private fun row(alt: YuvFrame, c: Int, dx: Int, dy: Int) {
        for (y in c * 2 until min(c * 2 + 2, h)) {
            val ay = y + dy
            if (ay !in 0 until h) { if (mode == LightMode.FLOW) for (x in 0 until w) sumY[y * w + x] += mean(sumY[y * w + x]); continue }
            for (x in 0 until w) {
                val i = y * w + x
                val ax = x + dx
                if (ax !in 0 until w) { if (mode == LightMode.FLOW) sumY[i] += mean(sumY[i]); continue }
                val v = alt.y[ay * w + ax].toInt() and 0xFF
                if (mode == LightMode.FLOW) sumY[i] += v
                else if (v > (maxY[i].toInt() and 0xFF)) {
                    maxY[i] = v.toByte()
                    if (y and 1 == 0 && x and 1 == 0) {   // the colour goes with its light
                        val ci = c * cw + (x shr 1); val ai = (ay shr 1) * cw + (ax shr 1)
                        maxU[ci] = alt.u[ai]; maxV[ci] = alt.v[ai]
                    }
                }
            }
        }
        if (mode == LightMode.FLOW) {
            val ac = c + Math.floorDiv(dy, 2)
            for (x in 0 until cw) {
                val i = c * cw + x; val ax = x + Math.floorDiv(dx, 2)
                if (ac in 0 until ch && ax in 0 until cw) { sumU[i] += alt.u[ac * cw + ax].toInt() and 0xFF; sumV[i] += alt.v[ac * cw + ax].toInt() and 0xFF }
                else { sumU[i] += mean(sumU[i]); sumV[i] += mean(sumV[i]) }
            }
        }
    }

    /** Edge the shifted frame does not reach: the average so far counts once more. */
    private fun mean(sum: Int) = (sum + frames / 2) / frames

    override fun result(): MergedImage {
        fun out(n: Int, f: (Int) -> Int) = ShortArray(n) { f(it).toShort() }
        return if (mode == LightMode.FLOW) MergedImage(w, h, out(w * h) { (sumY[it] * 16 + frames / 2) / frames },
            out(cw * ch) { (sumU[it] * 16 + frames / 2) / frames }, out(cw * ch) { (sumV[it] * 16 + frames / 2) / frames }, frames)
        else MergedImage(w, h, out(w * h) { (maxY[it].toInt() and 0xFF) * 16 }, out(cw * ch) { (maxU[it].toInt() and 0xFF) * 16 },
            out(cw * ch) { (maxV[it].toInt() and 0xFF) * 16 }, frames)
    }

    companion object {
        const val SMALL = 2
        const val MAX_MISS = 0.22f

        private fun shrink(f: YuvFrame): ByteArray {
            val w = f.w / SMALL; val h = f.h / SMALL
            val o = ByteArray(w * h)
            IntStream.range(0, h).parallel().forEach { y -> for (x in 0 until w) {
                val i = y * 2 * f.w + x * 2
                o[y * w + x] = (((f.y[i].toInt() and 0xFF) + (f.y[i + 1].toInt() and 0xFF) + (f.y[i + f.w].toInt() and 0xFF) + (f.y[i + f.w + 1].toInt() and 0xFF)) shr 2).toByte()
            } }
            return o
        }

        /** Exposure of one frame: the light the preview metered ([iso] × [expNs]), with as little gain and as long a frame as it
         *  allows, so the gaps between the frames stay small. */
        fun exposure(iso: Int, expNs: Long, isoMin: Int, isoMax: Int, expMin: Long, expMax: Long, align: Boolean): Pair<Int, Long> {
            val light = max(1, iso).toDouble() * max(1L, expNs)
            val top = min(if (align) HAND_NS else STILL_NS, expMax)
            val t = (light / isoMin).toLong().coerceIn(expMin, max(expMin, top))
            return (light / t).roundToInt().coerceIn(isoMin, isoMax) to t
        }
        private const val HAND_NS = 66_000_000L    // 1/15 s: a hand-held frame has to be sharp by itself
        private const val STILL_NS = 500_000_000L
    }
}
