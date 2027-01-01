package dev.procam.media

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import dev.procam.camera.ExifMath
import dev.procam.camera.JpegXmp
import dev.procam.camera.PhotoCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves pictures made after the shutter (순간 앞뒤, 노출 붓) as new files next to the others. Existing files are only read. */
object PhotoWriter {
    /**
     * @param orientation EXIF orientation of [jpeg]
     * @param taken when the moment was, for a picture that has no EXIF to copy
     * @param copyFrom photo whose camera data (time, lens, place) the new one keeps
     */
    fun save(ctx: Context, jpeg: ByteArray, name: String, card: PhotoCard, withCard: Boolean, orientation: Int, taken: Long?, copyFrom: Uri? = null): Uri? {
        val uri = MediaStoreSaver.newImage(ctx, "$name.jpg", "image/jpeg") ?: return null
        try {
            val app = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Throwable) { "" }
            val plan = if (withCard || card.memo.isNotEmpty()) JpegXmp.plan(jpeg, card.copy(app = app, memoOnly = !withCard)) else null
            val out = ctx.contentResolver.openOutputStream(uri) ?: throw java.io.IOException("no stream")
            out.use { if (plan != null) plan.writeTo(it) else it.write(jpeg) }
            val src = copyFrom?.let { u -> try { ctx.contentResolver.openInputStream(u)?.use { ExifInterface(it) } } catch (_: Throwable) { null } }
            try {
                ctx.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                    val e = ExifInterface(pfd.fileDescriptor)
                    if (src != null) for (t in COPY) src.getAttribute(t)?.let { e.setAttribute(t, it) }
                    else {
                        e.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER); e.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                        taken?.let {
                            val d = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(it))
                            e.setAttribute(ExifInterface.TAG_DATETIME, d); e.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, d)
                        }
                    }
                    e.setAttribute(ExifInterface.TAG_SOFTWARE, "RawEye")
                    e.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                    e.saveAttributes()
                }
            } catch (_: Throwable) {}   // the picture itself is complete already
            if (card.memo.isNotEmpty()) MemoStore.put(ctx, uri, card.memo)
            MediaStoreSaver.publish(ctx, uri)
            return uri
        } catch (_: Throwable) { MediaStoreSaver.discard(ctx, uri); return null }
    }

    fun orientationOf(deg: Int, mirror: Boolean): Int {
        val o = when (((deg % 360) + 360) % 360) {
            90 -> ExifInterface.ORIENTATION_ROTATE_90; 180 -> ExifInterface.ORIENTATION_ROTATE_180
            270 -> ExifInterface.ORIENTATION_ROTATE_270; else -> ExifInterface.ORIENTATION_NORMAL
        }
        return if (mirror) ExifMath.mirrored(o) else o
    }

    private val COPY = listOf(
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
    )
}
