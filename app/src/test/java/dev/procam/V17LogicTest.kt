package dev.procam

import dev.procam.camera.*
import dev.procam.media.MemoStore
import dev.procam.media.MomentRing
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** 1.7.0: logic that needs no Android. */
class V17LogicTest {
    // ---- made-up scene: smooth light and dark patches, the same place whatever the exposure
    private fun scene(x: Int, y: Int): Double {
        val soft = (Math.sin(x / 17.0) * Math.cos(y / 23.0) + Math.sin((x + 2 * y) / 41.0) + 2.2) / 4.4
        val block = ((Math.floorDiv(x, 37) * 7919 + Math.floorDiv(y, 29) * 104729) and 7) / 7.0   // things with edges
        return 0.5 * soft + 0.5 * block
    }
    private fun plane(w: Int, h: Int, ev: Double, dx: Int, dy: Int, seed: Int = 1): ByteArray {
        val r = Random(seed)
        return ByteArray(w * h) { i ->
            val s = scene(i % w + dx, i / w + dy) * 0.25 * Math.pow(2.0, ev)
            ((Math.pow(s.coerceIn(0.0, 1.0), 1 / 2.2) * 255) + r.nextInt(-2, 3)).roundToInt().coerceIn(0, 255).toByte()
        }
    }

    @Test fun alignFindsTheShiftAcrossExposures() {
        for ((ev, dx, dy) in listOf(Triple(2.0, 9, -6), Triple(-2.0, -14, 11), Triple(1.0, 0, 0), Triple(-1.0, 31, 25))) {
            // b is the same scene seen from a place (dx, dy) further on: a(x, y) = b(x - dx, y - dy)
            val s = ExposureAlign.shift(plane(640, 480, 0.0, 0, 0), plane(640, 480, ev, dx, dy, 2), 640, 480)
            assertTrue("ev $ev wanted ${-dx},${-dy} got ${s.dx},${s.dy}", abs(s.dx + dx) <= 1 && abs(s.dy + dy) <= 1)
            assertTrue("miss ${s.miss}", s.miss < 0.1f)
        }
    }

    @Test fun alignAdmitsAnotherScene() {
        val a = plane(320, 240, 0.0, 0, 0)
        val b = ByteArray(320 * 240) { i -> (if ((i % 320) * 3 + i / 320 and 64 == 0) 220 else 30).toByte() }
        assertTrue(ExposureAlign.shift(a, b, 320, 240).miss > 0.25f)
    }

    @Test fun bracketNamesAndRoles() {
        assertEquals("PC_20270101_120000_001", ExposureBrush.setOf("PC_20270101_120000_001_BR2.jpg"))
        assertNull(ExposureBrush.setOf("PC_20270101_120000_001.jpg")); assertNull(ExposureBrush.setOf("PC_1_BR1.dng"))
        val l = listOf(0.0, -1.0, 1.0, -2.0, 2.0)
        assertEquals(Triple(0, 4, 3), ExposureBrush.roles(l))
        assertEquals(Triple(0, null, 1), ExposureBrush.roles(listOf(0.0, -2.0, 0.1)))   // the brighter one hit the limit
        assertNull("focus bracket", ExposureBrush.roles(listOf(1.0, 1.05, 0.98)))
        assertNull("no EXIF", ExposureBrush.roles(listOf(1.0, null, 2.0)))
        assertEquals(1.0, ExposureBrush.stops(200, 0.01)!! - ExposureBrush.stops(100, 0.01)!!, 1e-9)
    }

    @Test fun brushChangesOnlyWhatIsPainted() {
        val m = ExposureBrush.Mask(64, 48)
        assertTrue(m.empty)
        repeat(8) { m.stroke(10f, 24f, 20f, 24f, 6f, 1f) }
        val w = 640; val h = 480
        val mid = IntArray(w) { 0xFF404040.toInt() }; val hi = IntArray(w) { 0xFFC0C0C0.toInt() }
        val painted = mid.copyOf(); ExposureBrush.blendRow(painted, hi, m, 240, h, 1)
        assertTrue("middle of the stroke takes the brighter frame", (painted[150] and 0xFF) > 0xA0)
        assertEquals("far away untouched", 0xFF404040.toInt(), painted[500])
        val other = mid.copyOf(); ExposureBrush.blendRow(other, hi, m, 240, h, -1)
        assertArrayEquals("nothing is painted darker", mid, other)
        val away = mid.copyOf(); ExposureBrush.blendRow(away, hi, m, 20, h, 1); assertArrayEquals(mid, away)
        // no steps: the edge is soft
        for (x in 1 until w) assertTrue(abs((painted[x] and 0xFF) - (painted[x - 1] and 0xFF)) < 12)
        repeat(40) { m.stroke(5f, 24f, 25f, 24f, 9f, 0f) }
        val rub = mid.copyOf(); ExposureBrush.blendRow(rub, hi, m, 240, h, 1); assertEquals(0x40, rub[150] and 0xFF)
    }

    private fun frame(w: Int, h: Int, y: (Int, Int) -> Int, u: Int = 128) =
        YuvFrame(w, h, ByteArray(w * h) { y(it % w, it / w).coerceIn(0, 255).toByte() }, ByteArray((w + 1) / 2 * ((h + 1) / 2)) { u.toByte() }, ByteArray((w + 1) / 2 * ((h + 1) / 2)) { 128.toByte() })

    @Test fun trailsKeepEveryLight() {
        val w = 160; val h = 121
        fun f(k: Int) = frame(w, h, { x, y -> if (y == 60 && x == 20 + k * 10) 250 else 20 })
        val s = LightStack(f(0), LightMode.TRAILS, align = false)
        for (k in 1..9) s.add(f(k))
        val r = s.result()
        assertEquals(10, r.frames)
        for (k in 0..9) assertEquals(250 * 16, r.y[60 * w + 20 + k * 10].toInt())
        assertEquals(20 * 16, r.y[10 * w + 5].toInt())
    }

    @Test fun flowIsTheAverageAndKeepsColour() {
        val w = 64; val h = 48
        val s = LightStack(frame(w, h, { _, _ -> 40 }, 100), LightMode.FLOW, align = false)
        s.add(frame(w, h, { _, _ -> 80 }, 140)); s.add(frame(w, h, { _, _ -> 120 }, 120))
        val r = s.result()
        assertTrue(r.y.all { it.toInt() == 80 * 16 }); assertTrue(r.u.all { it.toInt() == 120 * 16 })
    }

    @Test fun handHeldFramesAreLaidOnTheFirst() {
        val w = 640; val h = 480
        fun f(dx: Int, dy: Int, seed: Int): YuvFrame { val p = plane(w, h, 0.5, dx, dy, seed); return frame(w, h, { x, y -> p[y * w + x].toInt() and 0xFF }) }
        val first = f(0, 0, 1)
        fun error(align: Boolean): Double {
            val s = LightStack(first, LightMode.FLOW, align)
            for ((k, d) in listOf(6 to 4, -8 to 10, 12 to -6, -14 to -12).withIndex()) s.add(f(d.first, d.second, k + 2))
            val r = s.result(); var e = 0.0; var n = 0
            for (y in 20 until h - 20) for (x in 20 until w - 20) { e += abs(r.y[y * w + x] / 16.0 - (first.y[y * w + x].toInt() and 0xFF)); n++ }
            return e / n
        }
        val on = error(true); val off = error(false)
        assertTrue("aligned $on, not aligned $off", on < 2.5 && off > on * 2)
    }

    @Test fun aFrameOfSomethingElseIsLeftOut() {
        val w = 320; val h = 240
        val p = plane(w, h, 0.5, 0, 0)
        val s = LightStack(frame(w, h, { x, y -> p[y * w + x].toInt() and 0xFF }), LightMode.TRAILS, true)
        s.add(frame(w, h, { x, y -> if ((x * 3 + y) and 64 == 0) 220 else 30 }))
        assertEquals(1, s.dropped); assertEquals(1, s.frames)
    }

    @Test fun lightExposureKeepsTheBrightness() {
        for ((iso, exp) in listOf(800 to 33_000_000L, 50 to 1_000_000L, 3200 to 66_000_000L)) for (hand in listOf(true, false)) {
            val (i, t) = LightStack.exposure(iso, exp, 50, 3200, 100_000, 30_000_000_000, hand)
            assertEquals(1.0, i.toDouble() * t / (iso.toDouble() * exp), 0.05)
            assertTrue(t <= if (hand) 66_000_000L else 500_000_000L)
        }
    }

    @Test fun momentsAroundTheShutter() {
        val r = MomentRing()
        fun f(t: Long, n: Int = 1000) = MomentRing.Frame(t, ByteArray(n), 4, 3)
        for (t in 0..10_000L step 125) r.add(f(t))
        assertTrue("old frames fall out", r.size in 15..19)
        r.hold(10_000)
        for (t in 10_125..11_000L step 125) r.add(f(t))
        val got = r.take(10_000)
        assertEquals(8_500L, got.first().t); assertEquals(10_500L, got.last().t)
        val m = MomentRing.Moment(got, 10_000, 0, 0, false)
        assertEquals(0, m.offsetMs(m.main)); assertEquals(-1500, m.offsetMs(0))
        for (t in 20_000..22_000L step 125) r.add(f(t, 5_000_000))
        assertTrue("memory has a lid", r.held <= MomentRing.MAX_BYTES)
        r.clear(); assertEquals(0, r.size)
        for (t in listOf(1000L, 1125L, 2100L, 2225L)) r.add(f(t))   // nothing came for a second
        assertEquals(listOf(1000L, 1125L, 2100L), r.take(1200).map { it.t })
    }

    @Test fun nextMemo() {
        assertEquals("주방 2", MemoStore.next("주방 1")); assertEquals("컷 2", MemoStore.next("컷")); assertEquals("A-010", MemoStore.next("A-009")); assertEquals("", MemoStore.next(" "))
    }

    @Test fun cardTextComesBack() {
        val c = PhotoCard(app = "1.7.0", frames = 8, iso = 200, exposureNs = 16_666_667, liftEv = 1f, nr = 3, edge = 0, filter = "A \"B\" & <C>", filterPct = 70, cropped = true,
            virtualF = 2.8f, marked = true, mirrored = true, night = true, manual = true, kind = PhotoCard.Kind.TRAILS, span = -250, memo = "주방 <1> & \"창\"", picture = "ab")
        assertEquals(c, PhotoCard.parse(c.toXmp()))
        assertNull(PhotoCard.parse("<x:xmpmeta/>"))
        val only = c.copy(memoOnly = true).toXmp()
        assertNull(PhotoCard.parse(only)); assertEquals(c.memo, PhotoCard.memoOf(only)); assertFalse(only.contains("re:"))
        assertTrue(PhotoCard().noAi); assertFalse(c.noAi)
    }

    @Test fun parallelResultIsTheSameAsBefore() {
        // the merge result is now made on all cores: rows must not mix
        val w = 131; val h = 97
        val p = plane(w, h, 0.0, 0, 0)
        val r = BurstMerger(frame(w, h, { x, y -> p[y * w + x].toInt() and 0xFF })).result()
        for (i in 0 until w * h) assertEquals((p[i].toInt() and 0xFF) * 16, r.y[i].toInt())
        assertEquals(1, PlainFrame(frame(w, h, { _, _ -> 9 })).result().frames)
    }
}
