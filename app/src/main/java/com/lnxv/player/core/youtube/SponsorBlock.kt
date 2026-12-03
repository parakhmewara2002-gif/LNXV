package com.lnxv.player.core.youtube

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** Small switches for the YouTube features, kept on this phone only. */
object YouTubePrefs {
    private const val PREFS = "lnxv_youtube"

    fun sponsorBlock(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("sponsorblock", false)

    fun setSponsorBlock(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("sponsorblock", on).apply()
    }

    /** Quality picked last time in the page player (YouTube's spelling, e.g. "hd720"), applied to the next video. */
    fun savedQuality(ctx: Context): String? = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("quality", null)

    fun setSavedQuality(ctx: Context, name: String?) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (name == null) remove("quality") else putString("quality", name)
        }.apply()
    }
}

/**
 * Community-made skip segments (sponsor reads, intros, outros, "like and subscribe" parts) from sponsor.ajay.app.
 * Only the first 4 characters of the video id's SHA-256 are sent, so the service never learns which video is played.
 */
object SponsorBlock {
    data class Segment(val startMs: Long, val endMs: Long)

    suspend fun segments(videoId: String): List<Segment> = withContext(Dispatchers.IO) {
        try {
            val hash = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray())
                .joinToString("") { "%02x".format(it) }.take(4)
            val cats = URLEncoder.encode("[\"sponsor\",\"selfpromo\",\"interaction\",\"intro\",\"outro\"]", "UTF-8")
            val actions = URLEncoder.encode("[\"skip\"]", "UTF-8")
            val conn = (URL("https://sponsor.ajay.app/api/skipSegments/$hash?categories=$cats&actionTypes=$actions")
                .openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 10000
            }
            try {
                if (conn.responseCode != 200) return@withContext emptyList()
                val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
                val out = ArrayList<Segment>()
                for (i in 0 until arr.length()) {
                    val v = arr.optJSONObject(i) ?: continue
                    if (v.optString("videoID") != videoId) continue
                    val segs = v.optJSONArray("segments") ?: continue
                    for (j in 0 until segs.length()) {
                        val range = segs.optJSONObject(j)?.optJSONArray("segment") ?: continue
                        val s = (range.optDouble(0) * 1000).toLong()
                        val e = (range.optDouble(1) * 1000).toLong()
                        if (e > s) out += Segment(s, e)
                    }
                }
                out.sortedBy { it.startMs }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
