package dev.procam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.procam.camera.*
import dev.procam.media.MemoStore
import dev.procam.media.RealCamMedia
import dev.procam.ui.CardWords
import dev.procam.ui.brushSet
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** 1.7.0: real JPEG files, written and read back. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class V17FileTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun jpeg(w: Int = 320, h: Int = 240, light: Float = 1f, q: Int = 95): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint()
        fun g(v: Float) = (Math.pow((v * light).coerceIn(0f, 1f).toDouble(), 1 / 2.2) * 255).toInt().let { Color.rgb(it, it, it) }
        c.drawColor(g(0.2f)); p.color = g(0.05f); c.drawRect(0f, h * 0.55f, w * 0.5f, h.toFloat(), p); p.color = g(0.5f); c.drawCircle(w * 0.7f, h * 0.3f, h * 0.2f, p)
        p.color = g(0.1f); c.drawRect(w * 0.6f, h * 0.6f, w * 0.9f, h * 0.8f, p)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
    }
    private fun count(j: ByteArray): Int { val s = String(j, Charsets.ISO_8859_1); return s.split("http://ns.adobe.com/xap/1.0/\u0000").size - 1 }
    private fun save(name: String, j: ByteArray, iso: Int = 0, sec: Double = 0.0): File = File(ctx.cacheDir, name).also { f ->
        f.writeBytes(j)
        if (iso > 0) ExifInterface(f).apply { setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, "$iso"); setAttribute(ExifInterface.TAG_EXPOSURE_TIME, "$sec"); setAttribute(ExifInterface.TAG_ARTIST, "x"); saveAttributes() }
    }
    private fun item(f: File) = RealCamMedia.Item(Uri.fromFile(f), false, f.name, 1L, 320, 240)

    @Test fun cardTravelsInTheFile() {
        val j = jpeg(); val c = PhotoCard(app = "1.7.0", frames = 8, iso = 100, exposureNs = 10_000_000, nr = 3, edge = 0, memo = "주방 창가 1")
        val out = JpegXmp.write(j, c)
        assertTrue(out.size > j.size)
        val b0 = android.graphics.BitmapFactory.decodeByteArray(j, 0, j.size); val b1 = android.graphics.BitmapFactory.decodeByteArray(out, 0, out.size)
        assertTrue("same pixels", b0.sameAs(b1))
        val f = save("a.jpg", out, 100, 0.01)   // EXIF written afterwards, as the camera does
        val i = CardWords.load(ctx, item(f), true)
        assertEquals("still one packet", 1, count(f.readBytes()))
        assertEquals("주방 창가 1", i.memo); assertEquals(8, i.card!!.frames); assertEquals(true, i.same)
        // turning / captioning is not a change of the picture …
        ExifInterface(f).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "6"); setLatLong(1.0, 2.0); saveAttributes() }
        assertEquals(true, CardWords.load(ctx, item(f), true).same)
        // … a re-compressed or damaged one is
        val re = JpegXmp.write(jpeg(q = 80), c).let { a -> val x = String(a, Charsets.ISO_8859_1); val h = JpegXmp.pictureHash(a)!!; x.replace(h, JpegXmp.pictureHash(j)!!).toByteArray(Charsets.ISO_8859_1) }
        assertEquals(false, CardWords.load(ctx, item(save("b.jpg", re)), true).same)
        val bad = f.readBytes(); bad[bad.size - 400] = (bad[bad.size - 400] + 1).toByte(); f.writeBytes(bad)
        assertEquals(false, CardWords.load(ctx, item(f), true).same)
    }

    @Test fun strangeFilesAreLeftAlone() {
        val c = PhotoCard(memo = "x")
        for (bad in listOf(ByteArray(0), ByteArray(10), "not a jpeg".toByteArray(), jpeg().copyOf(30))) assertSame(bad, JpegXmp.write(bad, c))
        val j = jpeg(); val big = c.copy(memo = "가".repeat(40_000)); assertSame("too long for one segment", j, JpegXmp.write(j, big))
        // a camera that writes XMP itself: one packet, both contents
        val own = JpegXmp.write(j, c).let { String(it, Charsets.ISO_8859_1).replace(" re:", " zz:").replace("xmlns:re", "xmlns:zz").replace(PhotoCard.NS, PhotoCard.NS.replace("card", "cord")).toByteArray(Charsets.ISO_8859_1) }
        val both = JpegXmp.write(own, c.copy(frames = 5))
        assertEquals(1, count(both)); val x = JpegXmp.read(both.inputStream())!!
        assertEquals(5, PhotoCard.parse(x)!!.frames); assertTrue(x.contains("zz:Kind"))
        javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }.newDocumentBuilder().parse(x.byteInputStream())
    }

    @Test fun memoIsSearchableAndCanBeRemoved() {
        MemoStore.clear(ctx)
        MemoStore.put(ctx, "a.jpg", " 마당 "); MemoStore.put(ctx, "b.jpg", "마당"); MemoStore.put(ctx, "b.jpg", "")
        assertEquals(mapOf("a.jpg" to "마당"), MemoStore.all(ctx)); assertEquals("", MemoStore.get(ctx, "b.jpg")); assertNull(MemoStore.get(ctx, "c.jpg"))
    }

    @Test fun brushTakesRealLightFromTheOtherFrame() {
        val a = save("PC_1_BR1.jpg", jpeg(), 100, 0.01); val d = save("PC_1_BR2.jpg", jpeg(light = 0.25f), 100, 0.0025); val b = save("PC_1_BR3.jpg", jpeg(light = 4f), 100, 0.04)
        val before = listOf(a, d, b).map { it.readBytes() }
        val list = listOf(a, d, b).map(::item)
        val set = brushSet(ctx, list, list[1])!!
        assertEquals(a.name, set.base.name); assertEquals(b.name, set.bright!!.name); assertEquals(d.name, set.dark!!.name)
        assertNull(brushSet(ctx, list, item(save("PC_2.jpg", jpeg()))))
        val m = ExposureBrush.Mask(64, 48)
        repeat(12) { m.dab(12f, 40f, 10f, 1f); m.dab(45f, 14f, 8f, -1f) }
        val j = BrushRender.render(ctx, set.base.uri, set.bright!!.uri, set.dark!!.uri, m, 95)!!
        val r = android.graphics.BitmapFactory.decodeByteArray(j, 0, j.size)
        val o = android.graphics.BitmapFactory.decodeFile(a.path); val hi = android.graphics.BitmapFactory.decodeFile(b.path); val lo = android.graphics.BitmapFactory.decodeFile(d.path)
        fun g(x: Bitmap, px: Int, py: Int) = Color.green(x.getPixel(px, py))
        assertEquals("shadow = the longer exposure", g(hi, 60, 200).toFloat(), g(r, 60, 200).toFloat(), 8f)
        assertEquals("light = the shorter exposure", g(lo, 225, 70).toFloat(), g(r, 225, 70).toFloat(), 8f)
        assertEquals("not painted = untouched", g(o, 300, 230).toFloat(), g(r, 300, 230).toFloat(), 3f)
        listOf(a, d, b).forEachIndexed { k, f -> assertArrayEquals("originals stay", before[k], f.readBytes()) }
    }

    @Test fun defaultsAndOldSettings() {
        val sp = ctx.getSharedPreferences("procam", 0); sp.edit().clear().putString("p.format", "RAW_JPEG").putInt("p.quality", 91).putString("own.artist", "x").commit()
        val p = Prefs(ctx).loadPhoto()
        assertEquals(91, p.jpegQuality); assertEquals("x", p.artist); assertTrue(p.card); assertFalse(p.moments)
        assertFalse(Prefs(ctx).loadLab().lightStack); assertEquals("", Prefs(ctx).memo); assertEquals(LightMode.OFF, Prefs(ctx).lightMode)
    }

    @Test fun timeForOneCard() {
        // the only work every photo gets on top: hash + packet, on the writer thread
        val b = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888); val r = java.util.Random(1); val row = IntArray(4000)
        for (y in 0 until 3000) { for (x in row.indices) row[x] = -0x1000000 or (0x404040 + r.nextInt(40) * 0x010101); b.setPixels(row, 0, 4000, 0, y, 4000, 1) }
        val j = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 97, it) }.toByteArray()
        repeat(3) { JpegXmp.plan(j, PhotoCard()) }
        val t = System.nanoTime(); repeat(5) { JpegXmp.plan(j, PhotoCard()) }
        println("CARD_MS ${(System.nanoTime() - t) / 5e6} for ${j.size / 1_000_000.0} MB")
    }
}
