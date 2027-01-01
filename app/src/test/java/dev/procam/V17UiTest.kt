package dev.procam

import android.app.Application
import android.graphics.*
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import dev.procam.camera.*
import dev.procam.media.*
import dev.procam.ui.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.io.File

/** 1.7.0 pages with made-up pictures. `-Plang=en` runs them in English. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w384dp-h832dp-xxhdpi")
class V17UiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()
    private val en = System.getProperty("realcam.lang") == "en"
    private val pre = if (en) "v17x_en_" else "v17x_"
    private fun snap(n: String) { rule.waitForIdle(); File("build/ui-snapshots").mkdirs(); rule.onRoot().captureRoboImage("build/ui-snapshots/$pre$n.png") }
    private fun waitTag(t: String) = rule.waitUntil(15_000) { rule.onAllNodesWithTag(t).fetchSemanticsNodes().isNotEmpty() }
    private fun settle(ms: Long = 1200) { val e = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < e) { Thread.sleep(40); rule.waitForIdle() } }

    private fun vm(): CameraViewModel {
        val cm = ctx.getSystemService(android.hardware.camera2.CameraManager::class.java)
        val c = ShadowCameraCharacteristics.newCameraCharacteristics()
        shadowOf(c).apply {
            set(android.hardware.camera2.CameraCharacteristics.LENS_FACING, 1); set(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION, 90)
            set(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS, floatArrayOf(6.3f)); set(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES, floatArrayOf(1.7f))
            set(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE, android.util.SizeF(9.8f, 7.4f)); set(android.hardware.camera2.CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE, android.util.Range(1f, 10f))
        }
        shadowOf(cm).addCamera("0", c)
        MemoStore.clear(ctx)
        return CameraViewModel(ctx).also { it.reloadLenses() }
    }

    companion object {
        /** A dark room with a bright window: [light] = how long it was exposed, [ball] = where the ball is. */
        fun room(w: Int, h: Int, light: Float, ball: Float = 0.5f): Bitmap {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
            fun v(x: Float): Int = (Math.pow((x * light).coerceIn(0f, 1f).toDouble(), 1 / 2.2) * 255).toInt()
            fun k(r: Float, g: Float, bl: Float): Int = Color.rgb(v(r), v(g), v(bl))
            c.drawColor(k(0.035f, 0.028f, 0.022f))
            p.color = k(0.022f, 0.014f, 0.009f); c.drawRect(0f, h * 0.72f, w * 1f, h * 1f, p)
            p.color = k(0.5f, 0.75f, 1.1f); c.drawRect(w * 0.52f, h * 0.12f, w * 0.9f, h * 0.5f, p)          // sky
            p.color = k(1.2f, 1.2f, 1.2f); c.drawOval(w * 0.58f, h * 0.17f, w * 0.72f, h * 0.24f, p)
            p.color = k(0.14f, 0.3f, 0.1f); c.drawRect(w * 0.52f, h * 0.38f, w * 0.9f, h * 0.5f, p)
            p.color = k(0.05f, 0.04f, 0.035f); c.drawRect(w * 0.70f, h * 0.12f, w * 0.72f, h * 0.5f, p)
            p.color = k(0.07f, 0.02f, 0.015f); c.drawRect(w * 0.06f, h * 0.5f, w * 0.44f, h * 0.76f, p)          // sofa
            p.color = k(0.1f, 0.03f, 0.02f); c.drawRect(w * 0.09f, h * 0.58f, w * 0.41f, h * 0.7f, p)
            p.color = k(0.06f, 0.05f, 0.01f); c.drawRect(w * 0.1f, h * 0.18f, w * 0.3f, h * 0.36f, p)            // picture on the wall
            p.color = k(0.16f, 0.1f, 0.01f); c.drawCircle(w * ball, h * 0.84f, w * 0.055f, p)
            return b
        }
        fun jpeg(b: Bitmap, q: Int = 92) = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
    }

    private fun file(name: String, b: Bitmap, iso: Int, sec: Double, card: PhotoCard): RealCamMedia.Item {
        val f = File(ctx.cacheDir, name); f.writeBytes(JpegXmp.write(jpeg(b), card))
        ExifInterface(f).apply { setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, "$iso"); setAttribute(ExifInterface.TAG_EXPOSURE_TIME, "$sec"); saveAttributes() }
        return RealCamMedia.Item(Uri.fromFile(f), false, name, 1_798_770_000_000L, b.width, b.height)
    }
    private fun album(): List<RealCamMedia.Item> {
        val m = if (en) "Living room 1" else "거실 창가 1"
        val c = PhotoCard(app = "1.7.0", iso = 50, exposureNs = 4_000_000, nr = 3, edge = 0, memo = m)
        val n = "PC_20270101_093000_000"
        return listOf(
            file("${n}_BR1.jpg", room(1200, 1600, 1f), 50, 0.004, c), file("${n}_BR2.jpg", room(1200, 1600, 0.25f), 50, 0.001, c), file("${n}_BR3.jpg", room(1200, 1600, 6f), 50, 0.024, c),
            file("PC_20270101_092000_000.jpg", room(1200, 1600, 2f, 0.3f), 200, 0.0166, c.copy(frames = 8, liftEv = 1f, iso = 200, exposureNs = 16_600_000, filter = "", memo = "")),
        ).onEach { if (it.name.contains("_BR")) MemoStore.put(ctx, it.name, m) }
    }
    private fun show(vm: CameraViewModel, list: List<RealCamMedia.Item>? = null, turn: androidx.compose.runtime.MutableState<Int> = mutableStateOf(0)) = rule.setContent {
        MaterialTheme { androidx.compose.foundation.layout.Box { CameraScreen(vm, turn.value); if (list != null && vm.viewerOpen) SkinText(false) { PhotoViewer(vm, list) } } }
    }

    @Test fun viewerCardMemoCompare() {
        val vm = vm(); val list = album(); rule.runOnUiThread { vm.viewerOpen = true }
        show(vm, list); waitTag("toolBrush"); settle(); snap("viewer")
        // a double tap zooms in, another one goes back
        rule.onAllNodesWithTag("photoViewer").onLast().performTouchInput { doubleClick(Offset(width * 0.7f, height * 0.35f)) }; settle(); snap("viewer_zoom")
        rule.onAllNodesWithTag("photoViewer").onLast().performTouchInput { doubleClick(center) }; settle(400)
        rule.onNodeWithTag("toolCard").performClick(); waitTag("cardSame"); settle(300); snap("card")
        rule.onNodeWithTag("cardMemoEdit").performClick(); waitTag("memoSheet"); snap("memo_one")
        rule.onNodeWithTag("memoText").performTextReplacement("B"); rule.onNodeWithTag("memoOk").performClick(); waitTag("cardSheet"); settle(300)
        rule.onNodeWithTag("cardMemo").assertTextContains("B"); Assert.assertEquals("B", MemoStore.get(ctx, list[0].name))
        for (shade in listOf(Shade.LIGHT, Shade.DARK)) { rule.runOnUiThread { vm.setShade(shade) }; snap("card_${shade.name.lowercase()}") }
        rule.onNodeWithTag("cardClose").performClick()
        rule.onNodeWithTag("toolCompare").performScrollTo().performClick(); waitTag("compare"); settle(); snap("two")
        rule.onNodeWithTag("compareZoom").performClick(); settle(); snap("two_zoom"); rule.onNodeWithTag("compareClose").performClick()
        rule.onNodeWithTag("toolFind").performScrollTo().performClick(); waitTag("memoList"); snap("memo_list")
        rule.onAllNodesWithText(if (en) "Living room 1" else "거실 창가 1")[0].performClick(); rule.waitForIdle(); settle(300)
        rule.onNodeWithTag("toolFind").performScrollTo(); snap("viewer_filtered")
        for (skin in listOf(Skin.GALAXY, Skin.MIRAGE, Skin.FIND, Skin.TILE)) { rule.runOnUiThread { vm.setSkin(skin); vm.setShade(if (skin == Skin.FIND || skin == Skin.TILE) Shade.LIGHT else Shade.DARK) }; settle(300); snap("viewer_${skin.name.lowercase()}") }
        rule.onNodeWithTag("toolCard").performScrollTo().performClick(); waitTag("cardSame"); snap("card_tile")
    }

    @Test fun brushPaintsSavesNothingByItself() {
        val vm = vm(); val list = album(); val before = list.map { File(it.uri.path!!).readBytes() }; rule.runOnUiThread { vm.viewerOpen = true }
        show(vm, list); waitTag("toolBrush"); rule.onNodeWithTag("toolBrush").performClick(); waitTag("brushArea"); settle(); snap("brush_0")
        fun rub(y: Float, x0: Float, x1: Float) = repeat(3) { rule.onNodeWithTag("brushArea").performTouchInput { down(Offset(width * x0, height * y)); repeat(12) { k -> moveTo(Offset(width * (x0 + (x1 - x0) * (k + 1) / 12), height * y)) }; up() } }
        rub(0.62f, 0.05f, 0.45f); rub(0.27f, 0.1f, 0.3f); rub(0.88f, 0.05f, 0.95f); settle(800); snap("brush_up")
        rule.onNodeWithTag("brushDown").performClick(); rub(0.25f, 0.55f, 0.88f); rub(0.4f, 0.55f, 0.88f); settle(800); snap("brush_down")
        // the whole room from the brighter frame, the window left alone (also the picture on the web page)
        repeat(6) { rule.onNodeWithTag("brushUndo").performScrollTo().performClick() }
        rule.onNodeWithTag("brushUp").performScrollTo().performClick(); rule.onNodeWithTag("brushSize").performScrollTo().performClick()
        for (y in listOf(0.02f, 0.16f, 0.3f, 0.44f)) rub(y, 0f, 0.32f); for (y in listOf(0.68f, 0.82f, 0.97f)) rub(y, 0f, 1f); settle(800); snap("brush_room")
        rule.onNodeWithTag("brushBefore").performScrollTo().performClick(); settle(200); snap("brush_before"); rule.onNodeWithTag("brushBefore").performClick()
        rule.onNodeWithTag("brushClose").performScrollTo().performClick(); rule.onNodeWithTag("brushScreen").assertExists(); snap("brush_ask"); rule.onNodeWithTag("brushClose").performClick()
        rule.onNodeWithTag("brushScreen").assertDoesNotExist()
        list.forEachIndexed { k, it -> Assert.assertArrayEquals(before[k], File(it.uri.path!!).readBytes()) }
    }

    private fun moment(deg: Int = 0) = MomentRing.Moment((0..16).map { MomentRing.Frame(1000L + it * 125, jpeg(room(1200, 1600, 3f, 0.1f + it * 0.05f), 85), 1200, 1600) }, 2500, 0, deg, false)

    @Test fun momentsMemoAndLightOnTheCamera() {
        val vm = vm(); val turn = mutableStateOf(0)
        show(vm, turn = turn); rule.runOnUiThread { vm.changeMode(CaptureMode.PHOTO) }; rule.waitForIdle()
        rule.onNodeWithTag("memoChip").assertDoesNotExist(); rule.onNodeWithTag("momentChip").assertDoesNotExist()
        rule.runOnUiThread { vm.updateMemo(if (en) "Kitchen window 3" else "주방 창가 3"); vm.moment = moment() }; snap("camera_chips")
        for (s in listOf(Skin.SIMPLE, Skin.MIRAGE, Skin.FIND)) { rule.runOnUiThread { vm.setSkin(s) }; snap("camera_chips_${s.name.lowercase()}") }
        rule.runOnUiThread { vm.setSkin(Skin.STANDARD) }
        turn.value = 90; settle(900); snap("camera_chips_side"); turn.value = 0; settle(900)
        rule.onNodeWithTag("memoChip").performClick(); waitTag("memoSheet"); snap("memo_next")
        rule.onAllNodesWithTag("memoPick")[0].performClick(); Assert.assertEquals(if (en) "Kitchen window 4" else "주방 창가 4", vm.memo)
        rule.onNodeWithTag("momentChip").performClick(); waitTag("momentScreen"); settle(); snap("moment")
        rule.onNodeWithTag("momentClose").performClick()
        rule.runOnUiThread { vm.updateMemo(""); vm.moment = null; vm.updateLab(vm.lab.copy(lightStack = true)); vm.setLight(LightMode.TRAILS, 10) }; snap("camera_light")
        rule.runOnUiThread { vm.light = CameraViewModel.LightProgress(0.4f, 23) }; snap("camera_light_run")
        rule.runOnUiThread { vm.light = null; vm.updateLab(vm.lab.copy(lightStack = false)) }; rule.onNodeWithTag("lightChip").assertDoesNotExist()
        Assert.assertEquals(LightMode.OFF, vm.lightNow)
    }

    @Test fun bigLettersAndSettings() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        val vm = vm(); val list = album(); rule.runOnUiThread { vm.viewerOpen = true }
        show(vm, list); waitTag("toolBrush"); settle(); snap("big_viewer")
        rule.onNodeWithTag("toolCard").performScrollTo().performClick(); waitTag("cardSame"); snap("big_card"); rule.onNodeWithTag("cardClose").performClick()
        rule.onNodeWithTag("toolBrush").performScrollTo().performClick(); waitTag("brushArea"); settle(); snap("big_brush"); rule.onNodeWithTag("brushClose").performClick()
        rule.runOnUiThread { vm.viewerOpen = false; vm.moment = moment(90); vm.momentOpen = true }; waitTag("momentScreen"); settle(); snap("big_moment_turned")
        rule.runOnUiThread { vm.momentOpen = false; vm.settingsAsked = true }; rule.waitForIdle()
        rule.onAllNodesWithText(tx("사진")).onLast().performScrollTo().performClick(); rule.waitForIdle()
        rule.onNodeWithTag("memoRow").performScrollTo(); snap("big_settings"); rule.onNodeWithTag("memoRow").performClick(); waitTag("memoSheet"); snap("big_memo")
    }
}
