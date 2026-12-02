package com.lnxv.player.ui.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL

/** Something that can show a small picture of the video at a position while the seek bar is dragged. */
interface FramePreview {
    val frame: StateFlow<Bitmap?>
    fun request(positionMs: Long)
    fun release()
}

/**
 * Seek-bar previews for YouTube from its storyboards: sprite sheets of tiny frames that the watch page describes in
 * `ytInitialPlayerResponse.storyboards.playerStoryboardSpecRenderer.spec`:
 *   `baseUrl|w#h#count#cols#rows#intervalMs#name#sigh|...` (one entry per quality level).
 */
class StoryboardThumbnailer(spec: String, private val durationMs: Long) : FramePreview {
    private class Level(
        val index: Int, val w: Int, val h: Int, val count: Int, val cols: Int, val rows: Int,
        val intervalMs: Long, val name: String, val sigh: String
    )

    private val baseUrl: String
    private val level: Level?
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sheets = LruCache<Int, Bitmap>(6)
    private var job: Job? = null

    private val _frame = MutableStateFlow<Bitmap?>(null)
    override val frame: StateFlow<Bitmap?> = _frame

    init {
        val parts = spec.split("|")
        baseUrl = parts.firstOrNull().orEmpty()
        val levels = parts.drop(1).mapIndexedNotNull { i, p ->
            val f = p.split("#")
            if (f.size < 8) return@mapIndexedNotNull null
            runCatching {
                Level(i, f[0].toInt(), f[1].toInt(), f[2].toInt(), f[3].toInt(), f[4].toInt(), f[5].toLong(), f[6], f[7])
            }.getOrNull()
        }
        // Smallest level whose tiles are at least 160 px wide; otherwise the largest one there is.
        level = levels.firstOrNull { it.w >= 160 } ?: levels.lastOrNull()
    }

    override fun request(positionMs: Long) {
        val lv = level ?: return
        if (baseUrl.isEmpty() || lv.count <= 0 || lv.cols <= 0 || lv.rows <= 0) return
        val tile = (
            if (lv.intervalMs > 0) positionMs / lv.intervalMs
            else positionMs * lv.count / durationMs.coerceAtLeast(1L)
            ).toInt().coerceIn(0, lv.count - 1)
        val perSheet = lv.cols * lv.rows
        val sheetIndex = tile / perSheet
        val inSheet = tile % perSheet
        job?.cancel()
        job = scope.launch {
            val sheet = sheets.get(sheetIndex) ?: download(lv, sheetIndex)?.also { sheets.put(sheetIndex, it) } ?: return@launch
            val x = (inSheet % lv.cols) * lv.w
            val y = (inSheet / lv.cols) * lv.h
            if (x + 1 > sheet.width || y + 1 > sheet.height) return@launch
            val w = lv.w.coerceAtMost(sheet.width - x)
            val h = lv.h.coerceAtMost(sheet.height - y)
            val tileBmp = runCatching { Bitmap.createBitmap(sheet, x, y, w, h) }.getOrNull() ?: return@launch
            if (isActive) _frame.value = tileBmp
        }
    }

    private fun download(lv: Level, sheetIndex: Int): Bitmap? = try {
        val url = baseUrl.replace("\$L", lv.index.toString())
            .replace("\$N", lv.name.replace("\$M", sheetIndex.toString())) + "&sigh=" + Uri.encode(lv.sigh)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 12000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
        }
        try {
            if (conn.responseCode == 200) conn.inputStream.use { BitmapFactory.decodeStream(it) } else null
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        null
    }

    override fun release() {
        job?.cancel()
        scope.cancel()
    }
}
