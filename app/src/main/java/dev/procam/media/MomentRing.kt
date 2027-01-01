package dev.procam.media

/**
 * 순간 앞뒤: the last second and a half of the viewfinder as small JPEGs. When the shutter is pressed the photo is taken as
 * always; the frames around that moment are kept aside, so a better one can still be picked. Memory only, nothing is saved by itself.
 */
class MomentRing(private val beforeMs: Long = BEFORE_MS, private val maxBytes: Long = MAX_BYTES) {
    class Frame(val t: Long, val jpeg: ByteArray, val w: Int, val h: Int)
    /** [frames] in order; [main] = the one closest to the press; [deg] = how the phone was held. */
    class Moment(val frames: List<Frame>, val tap: Long, val tapWall: Long, val deg: Int, val mirror: Boolean, val filter: String = "", val filterPct: Int = 0) {
        val main: Int get() = frames.indices.minBy { kotlin.math.abs(frames[it].t - tap) }
        fun offsetMs(i: Int): Int = (frames[i].t - tap).toInt()
    }

    private val q = ArrayDeque<Frame>()
    private var bytes = 0L
    /** Until when frames belong to a press that is waiting for its "after" part: nothing before it may fall out. */
    private var keepFrom = Long.MAX_VALUE

    @Synchronized fun add(f: Frame) {
        q.addLast(f); bytes += f.jpeg.size
        while (q.size > 1 && (bytes > maxBytes || q.first().t < minOf(f.t - beforeMs - AFTER_MS, keepFrom))) bytes -= q.removeFirst().jpeg.size
    }
    @Synchronized fun hold(tap: Long) { keepFrom = tap - beforeMs }
    @Synchronized fun take(tap: Long): List<Frame> {
        keepFrom = Long.MAX_VALUE
        // the viewfinder may stand still while the photo is taken: then the first frame that came after it still counts
        val end = maxOf(tap + AFTER_MS, q.firstOrNull { it.t > tap }?.t ?: 0L)
        return q.filter { it.t in tap - beforeMs..end }
    }
    @Synchronized fun clear() { q.clear(); bytes = 0; keepFrom = Long.MAX_VALUE }
    /** Time of the newest frame (0 = none). */
    @get:Synchronized val last: Long get() = q.lastOrNull()?.t ?: 0L
    @get:Synchronized val size: Int get() = q.size
    @get:Synchronized val held: Long get() = bytes

    companion object {
        const val BEFORE_MS = 1500L
        const val AFTER_MS = 600L
        const val STEP_MS = 125L
        const val LONG_SIDE = 1600
        const val MAX_BYTES = 20_000_000L
    }
}
