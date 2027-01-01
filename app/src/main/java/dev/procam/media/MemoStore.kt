package dev.procam.media

import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/**
 * 장면 메모, kept in RawEye's own storage by file name: the list to search by, and notes added to photos that were
 * already taken (their files are never touched).
 */
object MemoStore {
    private const val FILE = "memos"
    private const val MAX = 3000
    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun put(ctx: Context, uri: Uri, memo: String) {
        val name = try {
            ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Throwable) { null } ?: return
        put(ctx, name, memo)
    }

    /** Blank removes the note. Oldest notes go first when there are very many. */
    fun put(ctx: Context, name: String, memo: String, now: Long = System.currentTimeMillis()) {
        val p = sp(ctx)
        val e = p.edit()
        if (memo.isBlank()) e.putString(name, "$now|") else e.putString(name, "$now|${memo.trim()}")
        val all = p.all
        if (all.size > MAX) all.entries.sortedBy { (it.value as? String)?.substringBefore('|')?.toLongOrNull() ?: 0L }.take(all.size - MAX + 100).forEach { e.remove(it.key) }
        e.apply()
    }

    /** null = nothing known here (the file itself may carry one), "" = removed by the user. */
    fun get(ctx: Context, name: String): String? = sp(ctx).getString(name, null)?.substringAfter('|')

    fun all(ctx: Context): Map<String, String> = sp(ctx).all.mapNotNull { (k, v) -> (v as? String)?.substringAfter('|')?.takeIf { it.isNotEmpty() }?.let { k to it } }.toMap()
    fun clear(ctx: Context) { sp(ctx).edit().clear().apply() }

    /** "이름 3" → "이름 4", "컷" → "컷 2": the next take of the same scene. */
    fun next(memo: String): String {
        val m = Regex("^(.*?)(\\d+)$").find(memo.trim()) ?: return if (memo.isBlank()) "" else memo.trim() + " 2"
        val n = m.groupValues[2]
        return m.groupValues[1] + ((n.toLongOrNull() ?: return memo) + 1).toString().padStart(n.length, '0')
    }
}
