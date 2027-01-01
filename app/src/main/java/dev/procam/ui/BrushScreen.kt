package dev.procam.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import dev.procam.CameraViewModel
import dev.procam.camera.BrushRender
import dev.procam.camera.ExposureAlign
import dev.procam.camera.ExposureBrush
import dev.procam.camera.PhotoCard
import dev.procam.media.PhotoWriter
import dev.procam.media.RealCamMedia
import dev.procam.tx
import dev.procam.txf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The frames of one exposure bracket: the normal one, a brighter and / or a darker one. */
class BrushSet(val base: RealCamMedia.Item, val bright: RealCamMedia.Item?, val dark: RealCamMedia.Item?)

/** Finds the bracket [item] belongs to (null = not one frame of an exposure bracket). Reads the EXIF: not on the main thread. */
fun brushSet(ctx: android.content.Context, list: List<RealCamMedia.Item>, item: RealCamMedia.Item): BrushSet? {
    val key = ExposureBrush.setOf(item.name) ?: return null
    val set = list.filter { !it.video && ExposureBrush.setOf(it.name) == key }.sortedBy { ExposureBrush.numberOf(it.name) }
    val light = set.map { CardWords.load(ctx, it, false).let { i -> ExposureBrush.stops(i.iso, i.seconds) } }
    val (b, hi, lo) = ExposureBrush.roles(light) ?: return null
    return BrushSet(set[b], hi?.let { set[it] }, lo?.let { set[it] })
}

private class BrushWork(val base: Bitmap, val bright: Bitmap?, val dark: Bitmap?, val sb: ExposureAlign.Shift?, val sd: ExposureAlign.Shift?) {
    val out: Bitmap = base.copy(Bitmap.Config.ARGB_8888, true)
    val moved: Boolean get() = listOfNotNull(sb, sd).any { it.miss > 0.16f }
    private val row = IntArray(base.width * 32)

    @Synchronized fun redraw(mask: ExposureBrush.Mask, from: Float, to: Float) {
        val h = out.height; val w = out.width
        val y0 = (from * h).toInt().coerceIn(0, h); val y1 = (to * h + 1).toInt().coerceIn(y0, h)
        var y = y0
        while (y < y1) { val n = minOf(32, y1 - y); base.getPixels(row, 0, w, 0, y, w, n); out.setPixels(row, 0, w, 0, y, w, n); y += n }
        if (bright != null) BrushRender.paint(out, bright, sb!!, mask, 1, y0, y1)
        if (dark != null) BrushRender.paint(out, dark, sd!!, mask, -1, y0, y1)
    }
}

/** 노출 붓: paint with a finger where the picture should take the brighter or the darker of the real exposures. */
@Composable
fun BrushScreen(vm: CameraViewModel, set: BrushSet, onSaved: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var work by remember { mutableStateOf<BrushWork?>(null) }
    var failed by remember { mutableStateOf(false) }
    var mask by remember { mutableStateOf<ExposureBrush.Mask?>(null) }
    val undo = remember { mutableStateListOf<ExposureBrush.Mask>() }
    var sign by remember { mutableIntStateOf(if (set.bright != null) 1 else -1) }   // 0 = rub out
    var size by remember { mutableFloatStateOf(0.10f) }
    var tick by remember { mutableIntStateOf(0) }
    var before by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    val dirty = remember { java.util.concurrent.atomic.AtomicReference<Pair<Float, Float>?>(null) }
    val wake = remember { kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    fun changed(a: Float, b: Float) { dirty.updateAndGet { o -> if (o == null) a to b else minOf(o.first, a) to maxOf(o.second, b) }; wake.trySend(Unit) }
    val leave = { if (!saving) { if (mask?.empty == false && !ask) ask = true else onClose() } }

    LaunchedEffect(set) {
        try {
            val w = withContext(Dispatchers.Default) {
                fun open(u: Uri) = BrushRender.open(ctx, u, maxSide = 1400)
                val b = open(set.base.uri); val ref = BrushRender.Ref(b)
                fun other(i: RealCamMedia.Item?) = i?.let { open(it.uri) }?.takeIf { it.width == b.width && it.height == b.height }
                val hi = other(set.bright); val lo = other(set.dark)
                BrushWork(b, hi, lo, hi?.let { ref.align(it) }, lo?.let { ref.align(it) })
            }
            val k = 384f / maxOf(w.base.width, w.base.height)
            mask = ExposureBrush.Mask((w.base.width * k).toInt().coerceAtLeast(1), (w.base.height * k).toInt().coerceAtLeast(1))
            work = w
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Throwable) { failed = true }
        for (u in wake) {
            val m = mask ?: continue; val w = work ?: continue
            val d = dirty.getAndSet(null) ?: continue
            withContext(Dispatchers.Default) { w.redraw(m, d.first, d.second) }
            tick++
        }
    }
    BackHandler { if (ask) ask = false else leave() }

    fun save() {
        val m = mask ?: return
        saving = true
        scope.launch {
            val uri = withContext(Dispatchers.Default) {
                val jpeg = BrushRender.render(ctx, set.base.uri, set.bright?.uri, set.dark?.uri, m, vm.photo.jpegQuality) ?: return@withContext null
                val from = CardWords.load(ctx, set.base, false)
                PhotoWriter.save(ctx, jpeg, ExposureBrush.setOf(set.base.name) + "_BRUSH", PhotoCard(kind = PhotoCard.Kind.BRUSH, filter = from.card?.filter ?: "", filterPct = from.card?.filterPct ?: 0,
                    virtualF = from.card?.virtualF ?: 0f, marked = from.card?.marked ?: false, mirrored = from.card?.mirrored ?: false, memo = from.memo),
                    vm.photo.card, ExifInterface.ORIENTATION_NORMAL, null, copyFrom = set.base.uri)
            }
            saving = false
            if (uri == null) vm.toast(tx("저장하지 못했습니다. 메모리나 저장 공간이 모자랄 수 있습니다"), 4000) else { vm.toast(tx("새 사진으로 저장했습니다. 원래 사진들은 그대로 있습니다")); onSaved() }
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }.testTag("brushScreen")) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val w = work; val m = mask
            if (w == null || m == null) Text(if (failed) tx("사진을 열지 못했습니다") else tx("사진을 맞추는 중…"), color = Color.White, fontSize = 15.sp)
            else {
                var finger by remember { mutableStateOf<Offset?>(null) }
                val fit = if (maxWidth / maxHeight > w.out.width / w.out.height.toFloat()) Modifier.fillMaxHeight().aspectRatio(w.out.width / w.out.height.toFloat(), true)
                    else Modifier.fillMaxWidth().aspectRatio(w.out.width / w.out.height.toFloat())
                Canvas(fit.testTag("brushArea").semantics { contentDescription = tx("손가락으로 칠하는 사진") }.pointerInput(w) {
                    awaitEachGesture {
                        val d = awaitFirstDown(); d.consume()
                        if (saving) return@awaitEachGesture
                        undo += m.copy(); if (undo.size > 15) undo.removeAt(0)
                        var last = d.position
                        fun at(to: Offset) {
                            val r = size * maxOf(m.w, m.h); val sx = m.w / this.size.width.toFloat(); val sy = m.h / this.size.height.toFloat()
                            m.stroke(last.x * sx, last.y * sy, to.x * sx, to.y * sy, r, sign.toFloat())
                            val p = r / m.h
                            changed(minOf(last.y, to.y) / this.size.height - p, maxOf(last.y, to.y) / this.size.height + p)
                            last = to; finger = to
                        }
                        at(d.position)
                        while (true) {
                            val c = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break
                            if (!c.pressed) break
                            if (c.position != last) at(c.position)
                            c.consume()
                        }
                        finger = null
                    }
                }) {
                    tick   // redrawn when the picture behind it changed
                    val b = if (before) w.base else w.out
                    drawImage(b.asImageBitmap(), IntOffset.Zero, IntSize(b.width, b.height), IntOffset.Zero, IntSize(this.size.width.toInt(), this.size.height.toInt()), filterQuality = FilterQuality.Medium)
                    finger?.let { drawCircle(Color.White, size * maxOf(this.size.width, this.size.height), it, style = Stroke(1.5.dp.toPx())) }
                }
            }
        }
        if (work?.moved == true) Text(keepAll(tx("찍는 동안 많이 움직여 칠한 경계가 겹쳐 보일 수 있습니다")), color = Color(0xFFFFC46B), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (set.bright != null) ToolKey(tx("밝게"), Color.White, "brushUp", strong = sign == 1) { sign = 1 }
            if (set.dark != null) ToolKey(tx("어둡게"), Color.White, "brushDown", strong = sign == -1) { sign = -1 }
            ToolKey(tx("지우개"), Color.White, "brushRub", strong = sign == 0) { sign = 0 }
            ToolKey(when { size < 0.07f -> tx("작은 붓"); size < 0.15f -> tx("중간 붓"); else -> tx("큰 붓") }, Color.White, "brushSize", desc = tx("붓 크기 바꾸기")) { size = if (size < 0.07f) 0.10f else if (size < 0.15f) 0.20f else 0.05f }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolKey(if (ask) tx("버리고 닫기") else tx("닫기"), if (ask) Color(0xFFFF8A80) else Color.White, "brushClose") { leave() }
            ToolKey(tx("되돌리기"), Color.White, "brushUndo", enabled = undo.isNotEmpty() && !saving) { mask?.let { m -> undo.removeAt(undo.size - 1).v.copyInto(m.v); changed(0f, 1f) } }
            ToolKey(if (before) tx("칠한 모습") else tx("원래 모습"), Color.White, "brushBefore") { before = !before }
          }
            ToolKey(if (saving) tx("저장 중…") else tx("저장"), Color.White, "brushSave", strong = true, desc = tx("새 사진으로 저장"), enabled = work != null && undo.isNotEmpty() && !saving) { ask = false; save() }
        }
    }
}
