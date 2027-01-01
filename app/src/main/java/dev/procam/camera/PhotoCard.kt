package dev.procam.camera

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * 사진 성분표: what was done to one photo, written down by the code that did it and kept inside the JPEG (XMP, next to
 * the standard `dc:description` that holds the 장면 메모). Nothing here is guessed from the picture.
 *
 * [nr] / [edge] are the modes the camera reported back for the frame (CaptureResult), null when it did not say.
 */
data class PhotoCard(
    val app: String = "",
    val frames: Int = 1,
    /** ISO and exposure of ONE frame. */
    val iso: Int = 0,
    val exposureNs: Long = 0L,
    val manual: Boolean = false,
    /** Stops the shadows were lifted after the merge (the burst was exposed darker by about as much). */
    val liftEv: Float = 0f,
    val night: Boolean = false,
    val nr: Int? = null,
    val edge: Int? = null,
    /** The maker's own (learned) processing made the picture. */
    val makerAi: Boolean = false,
    val filter: String = "",
    val filterPct: Int = 0,
    val cropped: Boolean = false,
    /** 가상 조리개: a model on the phone cut out the subject, the background was blurred. 0 = not used. */
    val virtualF: Float = 0f,
    val marked: Boolean = false,
    val mirrored: Boolean = false,
    /** Where the picture comes from. */
    val kind: Kind = Kind.PHOTO,
    /** LIGHT: seconds of light added up; MOMENT: milliseconds before (-) or after the shutter. */
    val span: Int = 0,
    val memo: String = "",
    /** SHA-256 of the picture data ([JpegXmp.pictureHash]) at the moment of saving. */
    val picture: String = "",
    /** Only the memo goes into the file (사진 성분표 is switched off). */
    val memoOnly: Boolean = false,
) {
    enum class Kind { PHOTO, MOMENT, BRUSH, TRAILS, FLOW }

    /** No learned processing of any kind (as far as RawEye used or asked for any). */
    val noAi: Boolean get() = !makerAi && virtualF <= 0f

    fun toXmp(): String = buildString {
        append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">")
        append(description())
        append("</rdf:RDF></x:xmpmeta>")
    }

    /** One rdf:Description block (also put into an XMP packet the camera wrote itself). */
    fun description(): String = buildString {
        append("<rdf:Description rdf:about=\"\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"")
        if (!memoOnly) append(" xmlns:re=\"$NS\"")
        fun a(k: String, v: Any?) { if (v != null && !memoOnly) append(" re:$k=\"${esc(v.toString())}\"") }
        a("Card", 1); a("App", app); a("Kind", kind.name); a("Frames", frames)
        if (iso > 0) a("Iso", iso)
        if (exposureNs > 0) a("Exposure", exposureNs)
        if (manual) a("Manual", 1)
        if (liftEv > 0.01f) a("Lift", "%.2f".format(java.util.Locale.US, liftEv))
        if (night) a("Night", 1)
        a("Nr", nr); a("Edge", edge)
        if (makerAi) a("MakerAi", 1)
        if (filter.isNotEmpty()) { a("Filter", filter); a("FilterPct", filterPct) }
        if (cropped) a("Cropped", 1)
        if (virtualF > 0f) a("VirtualF", "%.1f".format(java.util.Locale.US, virtualF))
        if (marked) a("Marked", 1)
        if (mirrored) a("Mirrored", 1)
        if (span != 0) a("Span", span)
        if (picture.isNotEmpty()) a("Picture", picture)
        append(">")
        if (memo.isNotEmpty()) append("<dc:description><rdf:Alt><rdf:li xml:lang=\"x-default\">${esc(memo)}</rdf:li></rdf:Alt></dc:description>")
        append("</rdf:Description>")
    }

    companion object {
        const val NS = "https://kgy9948.github.io/RawEye/ns/card/1/"

        fun parse(xmp: String): PhotoCard? {
            if (!xmp.contains(NS)) return null
            fun s(k: String) = Regex("re:$k=\"([^\"]*)\"").find(xmp)?.groupValues?.get(1)?.let(::unesc)
            fun on(k: String) = s(k) == "1"
            if (s("Card") == null) return null
            return PhotoCard(
                app = s("App") ?: "", frames = s("Frames")?.toIntOrNull() ?: 1, iso = s("Iso")?.toIntOrNull() ?: 0,
                exposureNs = s("Exposure")?.toLongOrNull() ?: 0L, manual = on("Manual"), liftEv = s("Lift")?.toFloatOrNull() ?: 0f,
                night = on("Night"), nr = s("Nr")?.toIntOrNull(), edge = s("Edge")?.toIntOrNull(), makerAi = on("MakerAi"),
                filter = s("Filter") ?: "", filterPct = s("FilterPct")?.toIntOrNull() ?: 0, cropped = on("Cropped"),
                virtualF = s("VirtualF")?.toFloatOrNull() ?: 0f, marked = on("Marked"), mirrored = on("Mirrored"),
                kind = Kind.entries.firstOrNull { it.name == s("Kind") } ?: Kind.PHOTO, span = s("Span")?.toIntOrNull() ?: 0,
                memo = memoOf(xmp), picture = s("Picture") ?: "",
            )
        }

        /** The caption (dc:description) of any XMP packet. */
        fun memoOf(xmp: String): String =
            Regex("<dc:description>.*?<rdf:li[^>]*>(.*?)</rdf:li>", RegexOption.DOT_MATCHES_ALL).find(xmp)?.groupValues?.get(1)?.let(::unesc) ?: ""

        private fun esc(v: String): String = buildString {
            for (c in v) when {
                c == '&' -> append("&amp;"); c == '<' -> append("&lt;"); c == '>' -> append("&gt;"); c == '"' -> append("&quot;")
                c < ' ' -> append(' ')   // control characters are not allowed in XML
                else -> append(c)
            }
        }
        private fun unesc(v: String) = v.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
    }
}

/** The JPEG container: put an XMP packet in, read it back, and hash only the picture (not the notes around it). */
object JpegXmp {
    private val XMP_ID = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
    private val EXIF_ID = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)

    /** [jpeg] with the card of [card] in it, its [PhotoCard.picture] filled in. The picture data is not touched; returns the
     *  same array when the file does not look like a JPEG or the packet would not fit. */
    fun write(jpeg: ByteArray, card: PhotoCard): ByteArray {
        val p = plan(jpeg, card) ?: return jpeg
        return ByteArrayOutputStream(jpeg.size + p.segment.size).also { p.writeTo(it) }.toByteArray()
    }

    /** The same file with [segment] in place of the bytes [from]..[to] (written piece by piece: a 200 MP file is not copied). */
    class Plan(private val jpeg: ByteArray, private val from: Int, private val to: Int, val segment: ByteArray) {
        fun writeTo(out: java.io.OutputStream) { out.write(jpeg, 0, from); out.write(segment); out.write(jpeg, to, jpeg.size - to) }
    }

    /** What [write] would change, or null when the file is better left as it is. */
    fun plan(jpeg: ByteArray, card: PhotoCard): Plan? = try { makePlan(jpeg, card) } catch (_: Exception) { null }

    private fun makePlan(jpeg: ByteArray, card: PhotoCard): Plan? {
        val seg = segments(jpeg) ?: return null
        val hash = if (card.memoOnly) "" else pictureHash(jpeg) ?: return null
        val c = card.copy(picture = hash)
        val old = seg.firstOrNull { it.marker == 0xE1 && starts(jpeg, it.data, XMP_ID) }
        val packet = if (old != null) {
            // the camera wrote a packet of its own: ours goes inside it, a file must not have two
            val x = String(jpeg, old.data + XMP_ID.size, old.end - old.data - XMP_ID.size, Charsets.UTF_8)
            val at = x.lastIndexOf("</rdf:RDF>")
            if (at < 0) return null
            x.substring(0, at) + c.description() + x.substring(at)
        } else c.toXmp()
        val body = packet.toByteArray(Charsets.UTF_8)
        val len = 2 + XMP_ID.size + body.size
        if (len > 0xFFFF) return null
        // after the JFIF / Exif segments that have to come first
        var at = 2
        for (s in seg) if (s.start == at && (s.marker == 0xE0 || s.marker == 0xE1 && starts(jpeg, s.data, EXIF_ID))) at = s.end else break
        val piece = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), len.toByte()) + XMP_ID + body
        return if (old != null) Plan(jpeg, old.start, old.end, piece) else Plan(jpeg, at, at, piece)
    }

    /** The XMP packet of a JPEG, or null. Reads only the headers. */
    fun read(input: InputStream): String? {
        var found: String? = null
        walk(input, { m, body -> if (m == 0xE1 && found == null && starts(body, 0, XMP_ID)) found = String(body, XMP_ID.size, body.size - XMP_ID.size, Charsets.UTF_8) }, null)
        return found
    }

    fun pictureHash(jpeg: ByteArray): String? = pictureHash(jpeg.inputStream())

    /** SHA-256 over everything that makes the picture (tables, frame header, scan), leaving out all APPn / comment
     *  segments: adding a position, a caption or an orientation does not change it, a new pixel does. */
    fun pictureHash(input: InputStream): String? {
        val md = MessageDigest.getInstance("SHA-256")
        val ok = walk(input, { m, body ->
            if (m !in 0xE0..0xEF && m != 0xFE) { md.update(m.toByte()); md.update(body) }
        }, { buf, n -> md.update(buf, 0, n) })
        return if (ok) md.digest().joinToString("") { "%02x".format(it) } else null
    }

    private class Seg(val marker: Int, val start: Int, val data: Int, val end: Int)

    private fun segments(j: ByteArray): List<Seg>? {
        if (j.size < 4 || j[0] != 0xFF.toByte() || j[1] != 0xD8.toByte()) return null
        val out = ArrayList<Seg>()
        var i = 2
        while (i + 4 <= j.size) {
            if (j[i] != 0xFF.toByte()) return null
            val m = j[i + 1].toInt() and 0xFF
            if (m == 0xFF) { i++; continue }
            if (m == 0xDA) return out
            val len = (j[i + 2].toInt() and 0xFF shl 8) or (j[i + 3].toInt() and 0xFF)
            if (len < 2 || i + 2 + len > j.size) return null
            out += Seg(m, i, i + 4, i + 2 + len)
            i += 2 + len
        }
        return null
    }

    /** Calls [segment] for every segment before the scan and [scan] for the rest of the file; false = not a whole JPEG. */
    private fun walk(raw: InputStream, segment: (Int, ByteArray) -> Unit, scan: ((ByteArray, Int) -> Unit)?): Boolean {
        val s = java.io.DataInputStream(java.io.BufferedInputStream(raw, 1 shl 16))
        try {
            if (s.readUnsignedShort() != 0xFFD8) return false
            while (true) {
                if (s.readUnsignedByte() != 0xFF) return false
                var m = s.readUnsignedByte()
                while (m == 0xFF) m = s.readUnsignedByte()
                val len = s.readUnsignedShort()
                if (len < 2) return false
                if (m == 0xDA && scan == null) return true
                val body = ByteArray(len - 2)
                s.readFully(body)
                segment(m, body)
                if (m == 0xDA) break
            }
            val buf = ByteArray(1 shl 16)
            while (true) { val n = s.read(buf); if (n < 0) break; scan!!(buf, n) }
            return true
        } catch (_: java.io.IOException) { return false }
    }

    private fun starts(a: ByteArray, at: Int, id: ByteArray): Boolean = at + id.size <= a.size && id.indices.all { a[at + it] == id[it] }
}
