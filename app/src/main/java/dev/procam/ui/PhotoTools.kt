package dev.procam.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import dev.procam.CameraViewModel
import dev.procam.camera.JpegXmp
import dev.procam.camera.LensCaps
import dev.procam.camera.PhotoCard
import dev.procam.media.MemoStore
import dev.procam.media.MomentRing
import dev.procam.media.RealCamMedia
import dev.procam.tx
import dev.procam.txf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

// ------------------------------------------------------------------ 사진 성분표: words

/** What is known about one file: its card, else only what the EXIF says. */
class CardInfo(val card: PhotoCard?, val memo: String, val iso: Int, val seconds: Double, val fNumber: Double, val focal35: Int, val raw: Boolean,
               /** The picture data is still the one that was saved (null = not checked / no record). */
               val same: Boolean?)

object CardWords {
    fun headline(c: PhotoCard): String = when (c.kind) {
        PhotoCard.Kind.MOMENT -> tx("미리보기에서 꺼낸 순간")
        PhotoCard.Kind.BRUSH -> tx("노출 붓으로 합친 사진")
        PhotoCard.Kind.TRAILS, PhotoCard.Kind.FLOW -> txf("빛 쌓기 · {0}장", c.frames)
        PhotoCard.Kind.PHOTO -> (when { c.makerAi -> tx("제조사 AI 처리"); c.virtualF > 0f -> tx("배경 흐림 넣음"); else -> tx("AI 보정 없음") }) + " · " +
            (if (c.makerAi) tx("장수 모름") else if (c.frames > 1) txf("{0}장 평균", c.frames) else tx("한 장 그대로")) +
            if (c.filter.isNotEmpty()) " · " + tx("필터") else ""
    }

    private fun noise(m: Int?) = when (m) { 0 -> tx("없음"); 1 -> tx("보통"); 2 -> tx("강하게"); 3 -> tx("최소"); null -> tx("카메라가 알려 주지 않음"); else -> tx("기기에 맡김") }
    private fun sharp(m: Int?) = when (m) { 0 -> tx("없음"); 1 -> tx("보통"); 2 -> tx("강하게"); null -> tx("카메라가 알려 주지 않음"); else -> tx("기기에 맡김") }

    /** (what, how) from the light to the last touch. What was NOT done is said too where people would wonder. */
    fun lines(c: PhotoCard): List<Pair<String, String>> = buildList {
        val fromFile = c.kind == PhotoCard.Kind.BRUSH || c.kind == PhotoCard.Kind.MOMENT
        if (!fromFile && c.exposureNs > 0) add(tx("빛") to LensCaps.fmtShutter(c.exposureNs) + (if (c.frames > 1) txf(" × {0}장", c.frames) else "") + " · ISO ${c.iso}" +
            (if (c.manual) tx(" · 직접 맞춤") else tx(" · 자동 노출")))
        add(tx("합치기") to when (c.kind) {
            PhotoCard.Kind.MOMENT -> tx("없음. 셔터 앞뒤의 화면 한 장입니다") + (if (c.span == 0) "" else " (" + offset(c.span) + ")")
            PhotoCard.Kind.BRUSH -> tx("같은 자리에서 노출만 바꿔 찍은 사진을 칠한 곳에만 섞음")
            PhotoCard.Kind.TRAILS -> txf("{0}장에서 가장 밝았던 빛만 모음", c.frames)
            PhotoCard.Kind.FLOW -> txf("{0}장을 똑같이 섞음", c.frames)
            PhotoCard.Kind.PHOTO -> if (c.makerAi) tx("제조사 방식 (내용을 알 수 없음)") else if (c.frames > 1) txf("{0}장을 겹쳐 평균", c.frames) else tx("없음. 한 장입니다")
        })
        if (c.liftEv > 0.01f && !fromFile) add(tx("어두운 곳") to txf("최대 {0}단계 밝힘 (밝은 곳을 지키려고 어둡게 찍은 만큼)", "%.1f".format(Locale.US, c.liftEv)))
        if (!fromFile && !c.makerAi) { add(tx("노이즈 처리") to noise(c.nr)); add(tx("선명하게") to sharp(c.edge)) }
        add(tx("필터") to if (c.filter.isEmpty()) tx("없음") else "${dev.procam.L.ko(c.filter).let { tx(it) }} ${c.filterPct}%")
        add(tx("배경 흐림") to if (c.virtualF > 0f) txf("f/{0} · 기기 안 학습 모델로 사람 · 물체를 나눔", "%.1f".format(Locale.US, c.virtualF)) else tx("없음"))
        if (c.cropped) add(tx("자르기") to tx("고른 비율로 가운데만 남김"))
        if (c.marked) add(tx("꾸미기") to tx("워터마크 · 스트랩 · 프레임을 그려 넣음"))
        if (c.mirrored) add(tx("좌우") to tx("거울처럼 뒤집어 저장"))
    }

    fun offset(ms: Int): String = if (ms == 0) tx("셔터") else (if (ms < 0) "−" else "+") + txf("{0}초", "%.1f".format(Locale.US, kotlin.math.abs(ms) / 1000f))

    fun load(ctx: Context, item: RealCamMedia.Item, verify: Boolean): CardInfo {
        val cr = ctx.contentResolver
        val raw = item.name.endsWith(".dng", true)
        val xmp = if (raw) null else try { cr.openInputStream(item.uri)?.use { JpegXmp.read(it) } } catch (_: Throwable) { null }
        val card = xmp?.let { PhotoCard.parse(it) }
        val e = try { cr.openInputStream(item.uri)?.use { ExifInterface(it) } } catch (_: Throwable) { null }
        val same = if (!verify || card == null || card.picture.isEmpty()) null
        else try { cr.openInputStream(item.uri)?.use { JpegXmp.pictureHash(it) } == card.picture } catch (_: Throwable) { null }
        return CardInfo(card, MemoStore.get(ctx, item.name) ?: xmp?.let { PhotoCard.memoOf(it) } ?: "",
            e?.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0) ?: 0, e?.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0) ?: 0.0,
            e?.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0) ?: 0.0, e?.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0) ?: 0, raw, same)
    }
}

// ------------------------------------------------------------------ shared parts

/** Key with a word on it, at least 44 dp high. */
@Composable
internal fun ToolKey(text: String, ink: Color, tag: String = "", strong: Boolean = false, enabled: Boolean = true, desc: String? = null, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(50)).background(if (strong) Accent else ink.copy(alpha = 0.12f))
            .clickable(enabled = enabled, onClick = onClick).testTag(tag).then(if (desc != null) Modifier.semantics { contentDescription = desc } else Modifier)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }.padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (strong) OnAccent else ink, fontSize = 14.sp, fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1) }
}

/** Small explanation inside a sheet. */
@Composable
private fun Note(text: String, modifier: Modifier = Modifier) = Text(keepAll(text), color = TextDim, fontSize = 12.sp, lineHeight = 17.sp, modifier = modifier)

/** Dark backdrop with a card at the bottom (or the top, clear of the keyboard); a tap outside closes it. */
@Composable
internal fun ToolSheet(tag: String, top: Boolean = false, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onClose)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).pointerInput(Unit) { detectTapGestures { onClose() } },
        contentAlignment = if (top) Alignment.TopCenter else Alignment.BottomCenter) {
        Column(
            Modifier.padding(12.dp).widthIn(max = 520.dp).fillMaxWidth().heightIn(max = maxHeight * 0.86f).clip(RoundedCornerShape(CardRadius)).background(SheetBg)
                .border(1.dp, Hairline, RoundedCornerShape(CardRadius)).pointerInput(Unit) { detectTapGestures { } }.testTag(tag).padding(vertical = 16.dp),
            content = content,
        )
    }
}

// ------------------------------------------------------------------ 사진 성분표

@Composable
fun CardSheet(item: RealCamMedia.Item, editable: Boolean, onMemo: (String) -> Unit, memoTick: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val info by produceState<CardInfo?>(null, item.uri, memoTick) { value = withContext(Dispatchers.IO) { CardWords.load(ctx, item, verify = true) } }
    ToolSheet("cardSheet", onClose = onClose) {
        val i = info
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(tx("사진 성분표"), color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            val c = i?.card
            Text(keepAll(when { i == null -> tx("읽는 중…"); c != null -> CardWords.headline(c); i.raw -> tx("RAW · 센서 값 그대로"); item.video -> tx("동영상"); else -> tx("기록이 없는 사진") }),
                color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() }.testTag("cardHead"))
            if (i == null) return@Column
            Spacer(Modifier.height(10.dp))
            if (c != null) CardWords.lines(c).forEach { (k, v) -> CardLine(k, v) }
            else {
                if (i.seconds > 0 || i.iso > 0) CardLine(tx("빛"), listOfNotNull(LensCaps.fmtShutter((i.seconds * 1e9).toLong()).takeIf { i.seconds > 0 }, "ISO ${i.iso}".takeIf { i.iso > 0 },
                    "f/${"%.1f".format(Locale.US, i.fNumber)}".takeIf { i.fNumber > 0 }, "${i.focal35}mm".takeIf { i.focal35 > 0 }).joinToString(" · "))
                Note(when {
                    i.raw -> tx("센서가 준 값을 그대로 담은 파일입니다. 색과 밝기는 여는 앱이 정합니다.")
                    item.video -> tx("동영상에는 성분표를 적지 않습니다.")
                    else -> tx("성분표가 생기기 전에 찍었거나, 다른 앱이 저장하면서 기록을 지운 사진입니다.")
                }, Modifier.padding(vertical = 6.dp))
            }
            if (i.same != null) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(10.dp)).background((if (i.same) Color(0xFF2E9E5B) else Color(0xFFE08A00)).copy(alpha = 0.16f)).padding(12.dp)) {
                    Text(if (i.same) "✓" else "!", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 10.dp))
                    Text(keepAll(if (i.same) tx("저장한 뒤로 그림이 바뀌지 않았습니다") else tx("저장한 뒤에 그림이 바뀌었습니다. 다른 앱에서 고쳤거나 다시 압축한 사진입니다")),
                        color = Ink, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.testTag("cardSame"))
                }
            }
            if (c != null) Note(tx("RawEye가 찍으면서 적은 기록입니다. 휴대폰 카메라 칩이 하는 기본 색 · 톤 변환은 앱이 볼 수 없어 적지 못합니다. 전자 서명이 아니므로 증거로 쓸 수는 없습니다."),
                Modifier.padding(top = 8.dp))
            if (i.memo.isNotEmpty() || editable) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tx("장면 메모"), color = TextDim, fontSize = 12.sp)
                        Text(i.memo.ifEmpty { tx("없음") }, color = Ink, fontSize = 15.sp, modifier = Modifier.testTag("cardMemo"))
                    }
                    if (editable) ToolKey(if (i.memo.isEmpty()) tx("적기") else tx("고치기"), Ink, "cardMemoEdit") { onMemo(i.memo) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp), horizontalArrangement = Arrangement.End) { ToolKey(tx("닫기"), Ink, "cardClose", onClick = onClose) }
    }
}

@Composable
private fun CardLine(k: String, v: String) {
    val name = @Composable { m: Modifier -> Text(keepAll(k), color = TextDim, fontSize = 13.sp, lineHeight = 19.sp, modifier = m) }
    val value = @Composable { m: Modifier -> Text(keepAll(v), color = Ink, fontSize = 14.sp, lineHeight = 19.sp, modifier = m) }
    val line = Modifier.fillMaxWidth().padding(vertical = 5.dp).semantics(mergeDescendants = true) { }
    // large letters: one under the other, so no word is cut in two
    if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.25f) Column(line) { name(Modifier); value(Modifier) }
    else Row(line) { name(Modifier.width(112.dp).padding(end = 8.dp)); value(Modifier.weight(1f)) }
}

// ------------------------------------------------------------------ 장면 메모

/**
 * One line of text with the last ones to tap. [forNext] = for the photos to come (with a "next number" key), else for one
 * photo that exists already.
 */
@Composable
fun MemoSheet(start: String, recent: List<String>, forNext: Boolean, onDone: (String) -> Unit, onClose: () -> Unit) {
    var text by remember { mutableStateOf(start) }
    ToolSheet("memoSheet", top = true, onClose = onClose) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(tx("장면 메모"), color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            Note(if (forNext) tx("이제부터 찍는 사진마다 이 글을 함께 저장합니다. 사진을 공유하면 글도 따라갑니다. 지우거나 바꿀 때까지 이어집니다.")
                else tx("사진 파일은 고치지 않고 RawEye 안에만 적어 둡니다."), Modifier.padding(top = 4.dp, bottom = 8.dp))
            OutlinedTextField(
                value = text, onValueChange = { text = it.replace('\n', ' ').take(CameraViewModel.MEMO_MAX) }, singleLine = true,
                placeholder = { Text(tx("예: 주방 창가 1"), color = TextDim) },
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Ink, unfocusedTextColor = Ink, focusedBorderColor = Accent, unfocusedBorderColor = Hairline, cursorColor = Accent),
                modifier = Modifier.fillMaxWidth().testTag("memoText").semantics { contentDescription = tx("장면 메모") },
            )
            val next = if (forNext && start.isNotBlank()) MemoStore.next(start) else ""
            val picks = (listOf(next) + recent).filter { it.isNotBlank() && it != start }.distinct().take(8)
            if (picks.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                picks.forEach { m -> ToolKey(m, Ink, "memoPick") { onDone(m) } }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            if (start.isNotEmpty()) { ToolKey(tx("메모 지우기"), Ink, "memoClear") { onDone("") }; Spacer(Modifier.weight(1f)) }
            ToolKey(tx("취소"), Ink, onClick = onClose)
            ToolKey(tx("적용"), Ink, "memoOk", strong = true) { onDone(text.trim()) }
        }
    }
}

/** Every memo with how many photos have it; a tap shows only those. */
@Composable
fun MemoListSheet(memos: List<Pair<String, Int>>, current: String?, onPick: (String?) -> Unit, onClose: () -> Unit) {
    var q by remember { mutableStateOf("") }
    ToolSheet("memoList", top = true, onClose = onClose) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text(tx("메모로 찾기"), color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            OutlinedTextField(value = q, onValueChange = { q = it }, singleLine = true, placeholder = { Text(tx("찾을 말"), color = TextDim) },
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Ink, unfocusedTextColor = Ink, focusedBorderColor = Accent, unfocusedBorderColor = Hairline, cursorColor = Accent),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("memoFind"))
        }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f, fill = false)) {
            items(memos.filter { it.first.contains(q.trim(), true) }) { (m, n) ->
                Row(Modifier.fillMaxWidth().clickable { onPick(m) }.heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(m, color = if (m == current) Accent else Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text(txf("{0}장", n), color = TextDim, fontSize = 13.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            if (current != null) ToolKey(tx("모두 보기"), Ink, "memoAll") { onPick(null) }
            ToolKey(tx("닫기"), Ink, onClick = onClose)
        }
    }
}

// ------------------------------------------------------------------ zoom

/** Zoom and position of a picture, kept in parts of the picture so two of them can share one. */
@Stable
class ZoomState {
    var scale by mutableFloatStateOf(1f); private set
    /** Shift of the picture's middle, in box widths / heights. */
    var x by mutableFloatStateOf(0f); private set
    var y by mutableFloatStateOf(0f); private set
    val zoomed: Boolean get() = scale > 1.01f

    fun reset() { scale = 1f; x = 0f; y = 0f }
    fun set(s: Float) { change(s / scale, 0f, 0f, 0f, 0f) }

    /** [cx]/[cy]: where the fingers are, from the middle; all in box sizes. */
    fun change(k: Float, dx: Float, dy: Float, cx: Float, cy: Float) {
        val n = (scale * k).coerceIn(1f, MAX)
        val f = n / scale
        x = (x - cx) * f + cx + dx; y = (y - cy) * f + cy + dy
        scale = n
        val m = (n - 1f) / 2f
        x = x.coerceIn(-m, m); y = y.coerceIn(-m, m)
    }
    companion object { const val MAX = 8f }
}

/** Two fingers (or one, while zoomed in) move the picture; a single finger at 1× is left to whoever listens outside. */
fun Modifier.zoomable(z: ZoomState, key: Any? = Unit): Modifier = this.pointerInput(key) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val e = awaitPointerEvent()
            val down = e.changes.count { it.pressed }
            if (down >= 2 || down == 1 && z.zoomed) {
                val k = e.calculateZoom(); val p = e.calculatePan(); val c = e.calculateCentroid(useCurrent = true)
                if (c.isSpecified() && (k != 1f || p != Offset.Zero)) {
                    z.change(k, p.x / size.width, p.y / size.height, c.x / size.width - 0.5f, c.y / size.height - 0.5f)
                    if (k != 1f || p.getDistance() > 0.5f) e.changes.forEach { if (it.pressed) it.consume() }
                }
            }
        } while (e.changes.any { it.pressed })
    }
}
private fun Offset.isSpecified() = this != Offset.Unspecified

fun Modifier.zoomLayer(z: ZoomState): Modifier = this.graphicsLayer {
    scaleX = z.scale; scaleY = z.scale; translationX = z.x * size.width; translationY = z.y * size.height
}

// ------------------------------------------------------------------ 두 장 비교

/** Two photos with one zoom: whatever part is looked at in one is shown in the other. */
@Composable
fun CompareScreen(list: List<RealCamMedia.Item>, first: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val photos = remember(list) { list.filter { !it.video } }
    var a by remember { mutableIntStateOf(photos.indexOf(list.getOrNull(first)).coerceAtLeast(0)) }
    var b by remember { mutableIntStateOf(if (a + 1 < photos.size) a + 1 else (a - 1).coerceAtLeast(0)) }
    val z = remember { ZoomState() }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }.testTag("compare")) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val side = maxWidth > maxHeight
            @Composable fun pane(k: Int, letter: String, m: Modifier) {
                val item = photos[k]
                val info by produceState<CardInfo?>(null, item.uri) { value = withContext(Dispatchers.IO) { CardWords.load(ctx, item, false) } }
                Box(m.clipToBoundsBox().zoomable(z).pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (z.zoomed) z.reset() else z.set(4f) }) }.testTag("pane$letter")) {
                    Box(Modifier.fillMaxSize().zoomLayer(z), contentAlignment = Alignment.Center) { FilePicture(item, 4096) }
                    val i = info
                    Text(letter + (if (i != null && i.seconds > 0) "  " + LensCaps.fmtShutter((i.seconds * 1e9).toLong()) + "  ISO ${i.iso}" else "") +
                        (i?.card?.let { "\n" + CardWords.headline(it) } ?: ""),
                        color = Color.White, fontSize = 12.sp, lineHeight = 16.sp,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 9.dp, vertical = 5.dp))
                }
            }
            if (side) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(3.dp)) { pane(a, "A", Modifier.weight(1f).fillMaxHeight()); pane(b, "B", Modifier.weight(1f).fillMaxHeight()) }
            else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) { pane(a, "A", Modifier.weight(1f).fillMaxWidth()); pane(b, "B", Modifier.weight(1f).fillMaxWidth()) }
        }
        LazyRow(Modifier.fillMaxWidth().height(64.dp), contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(photos, key = { _, it -> it.uri.toString() }) { k, it ->
                Box(Modifier.fillMaxHeight().aspectRatio(1f).clip(RoundedCornerShape(4.dp)).border(if (k == b || k == a) 2.dp else 0.dp, if (k == b) Accent else if (k == a) Color.White else Color.Transparent, RoundedCornerShape(4.dp))
                    .clickable(enabled = k != a) { b = k }.semantics { selected = k == b; contentDescription = txf("B로 보기: {0}", it.name) }) { FilePicture(it, 200, crop = true) }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolKey(tx("닫기"), Color.White, "compareClose", onClick = onClose)
            ToolKey(tx("A ↔ B"), Color.White, desc = tx("두 사진 자리 바꾸기")) { val t = a; a = b; b = t }
            ToolKey(if (z.zoomed) tx("맞춤") else tx("확대"), Color.White, "compareZoom") { if (z.zoomed) z.reset() else z.set(4f) }
        }
    }
}

private fun Modifier.clipToBoundsBox() = this.clip(androidx.compose.ui.graphics.RectangleShape)

@Composable
private fun FilePicture(item: RealCamMedia.Item, px: Int, crop: Boolean = false) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, item.uri, px) { value = null; value = withContext(Dispatchers.IO) { decodeFull(ctx, item.uri, px) } }
    bmp?.let { Image(it.asImageBitmap(), item.name, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
}

// ------------------------------------------------------------------ 순간 앞뒤

@Composable
fun MomentScreen(m: MomentRing.Moment, onSave: (Int) -> Unit, onClose: () -> Unit) {
    var i by remember(m) { mutableIntStateOf(m.main) }
    val state = rememberLazyListState()
    LaunchedEffect(i) { state.animateScrollToItem((i - 2).coerceAtLeast(0)) }
    BackHandler(onBack = onClose)
    fun upright(k: Int, max: Int): Bitmap? = try {
        val f = m.frames[k]
        var s = 1
        while (maxOf(f.w, f.h) / (s * 2) >= max) s *= 2
        val b = android.graphics.BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = s })
        val mx = android.graphics.Matrix().apply { if (m.mirror) postScale(-1f, 1f); postRotate(m.deg.toFloat()) }
        if (mx.isIdentity) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, mx, true)
    } catch (_: Throwable) { null }
    Column(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }.testTag("momentScreen")) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val big by produceState<Bitmap?>(null, m, i) { value = withContext(Dispatchers.Default) { upright(i, 2000) } }
            big?.let { Image(it.asImageBitmap(), CardWords.offset(m.offsetMs(i)), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
            Text(if (i == m.main) tx("셔터를 누른 순간") else CardWords.offset(m.offsetMs(i)), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.TopCenter).padding(12.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 14.dp, vertical = 7.dp).testTag("momentAt"))
        }
        LazyRow(Modifier.fillMaxWidth().height(76.dp), state = state, contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(m.frames.size) { k ->
                val t by produceState<Bitmap?>(null, m) { value = withContext(Dispatchers.Default) { upright(k, 200) } }
                Box(Modifier.fillMaxHeight().aspectRatio(0.8f).clip(RoundedCornerShape(5.dp)).background(Color(0xFF2A2D33)).border(if (k == i) 2.dp else if (k == m.main) 1.dp else 0.dp,
                    if (k == i) Accent else if (k == m.main) Color.White else Color.Transparent, RoundedCornerShape(5.dp)).clickable { i = k }
                    .semantics { selected = k == i; contentDescription = if (k == m.main) tx("셔터를 누른 순간") else CardWords.offset(m.offsetMs(k)) }) {
                    t?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                }
            }
        }
        val f = m.frames[i]; val turn = m.deg % 180 != 0
        Text(keepAll(txf("화면에 보이던 그림이라 {0}×{1}로 저장됩니다. 셔터로 찍은 사진은 따로 그대로 있습니다.", if (turn) f.h else f.w, if (turn) f.w else f.h)),
            color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolKey(tx("닫기"), Color.White, "momentClose", onClick = onClose)
            Spacer(Modifier.weight(1f))
            ToolKey("◀", Color.White, enabled = i > 0, desc = tx("이전 순간")) { i-- }
            ToolKey("▶", Color.White, enabled = i < m.frames.size - 1, desc = tx("다음 순간")) { i++ }
            ToolKey(tx("저장"), Color.White, "momentSave", strong = true, desc = tx("이 순간 저장")) { onSave(i) }
        }
    }
}

// ------------------------------------------------------------------ camera screen chips

/** Small keys over the viewfinder: the memo in use and, for a while after a shot, the moments around it. */
@Composable
fun ShotChips(vm: CameraViewModel) {
    val m = vm.moment
    var late by remember(m) { mutableStateOf(false) }
    LaunchedEffect(m) { if (m != null) { kotlinx.coroutines.delay(20_000); late = true } }
    val light = vm.light
    if (vm.memo.isEmpty() && (m == null || late) && light == null && vm.lightNow == dev.procam.camera.LightMode.OFF) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        @Composable fun pill(text: String, tag: String, desc: String, strong: Boolean = false, m: Modifier = Modifier, onClick: () -> Unit) = Text(text, color = if (strong) OnAccent else Color.White,
            fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = m.clip(RoundedCornerShape(50)).background(if (strong) Accent else Color.Black.copy(alpha = 0.55f)).clickable(onClick = onClick).testTag(tag)
                .semantics { contentDescription = desc }.padding(horizontal = 14.dp, vertical = 10.dp))
        if (light != null) pill(txf("빛 쌓는 중 {0}% · {1}장", (light.part * 100).toInt().coerceIn(0, 100), light.frames), "lightRun", tx("빛 쌓기 끝내기"), strong = true) { vm.onShutterPressed() }
        else if (vm.lightNow != dev.procam.camera.LightMode.OFF) pill(lightText(vm), "lightChip", tx("빛 쌓기 끄기")) { vm.setLight(mode = dev.procam.camera.LightMode.OFF) }
        if (vm.memo.isNotEmpty() && light == null) pill(vm.memo, "memoChip", txf("장면 메모: {0}", vm.memo), m = Modifier.weight(1f, fill = false)) { vm.memoOpen = true }
        if (m != null && !late && light == null) pill(txf("순간 {0}장", m.frames.size), "momentChip", tx("셔터 앞뒤의 순간 고르기"), strong = true) { vm.momentOpen = true }
    }
}

fun lightText(vm: CameraViewModel): String = when (vm.lightNow) {
    dev.procam.camera.LightMode.OFF -> tx("끔")
    dev.procam.camera.LightMode.TRAILS -> txf("빛 궤적 {0}초", vm.lightSec)
    dev.procam.camera.LightMode.FLOW -> txf("흐름 {0}초", vm.lightSec)
}

@Composable
fun LightControl(vm: CameraViewModel) {
    val off = dev.procam.camera.LightMode.OFF
    Chip(tx("끔"), vm.lightMode == off) { vm.setLight(mode = off) }
    Chip(tx("빛 궤적"), vm.lightMode == dev.procam.camera.LightMode.TRAILS) { vm.setLight(mode = dev.procam.camera.LightMode.TRAILS) }
    Chip(tx("흐름"), vm.lightMode == dev.procam.camera.LightMode.FLOW) { vm.setLight(mode = dev.procam.camera.LightMode.FLOW) }
    if (vm.lightMode != off) {
        listOf(2, 5, 10, 30).forEach { s -> Chip(txf("{0}초", s), vm.lightSec == s) { vm.setLight(sec = s) } }
        Chip(tx("손에 들고"), vm.lightAlign) { vm.setLight(align = !vm.lightAlign) }
    }
}
