package com.lnxv.player.core.youtube

import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.regex.Pattern

/**
 * Native YouTube extractor and search client with Hybrid Browser Session Bridge.
 * Automatically injects legitimate browser cookies and origin tokens to prevent
 * "Sign in to confirm you're not a robot" bot detection while retaining 100% full
 * LNXV native player capabilities (hardware codecs, gestures, EQ, volume boost, PiP).
 */
object YouTubeClient {

    data class VideoStream(
        val videoUrl: String,
        val audioUrl: String?,
        val title: String,
        val author: String,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val thumbnailUrl: String?,
        /** Every adaptive video format YouTube offered, best first. Empty when only a muxed/HLS stream exists. */
        val qualities: List<QualityOption> = emptyList()
    )

    /** One selectable YouTube video format. [height] is the identity: switching re-resolves at that height. */
    data class QualityOption(
        val itag: Int,
        val width: Int,
        val height: Int,
        val bitrate: Int,
        val fps: Float,
        val label: String
    )

    data class SearchItem(
        val videoId: String,
        val title: String,
        val channel: String,
        val duration: String,
        val thumbnailUrl: String?,
        val channelId: String? = null
    )

    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private val YOUTUBE_PATTERN = Pattern.compile(
        "^https?://(?:www\\.|m\\.)?(?:youtube\\.com/(?:watch\\?v=|embed/|shorts/|v/)|youtu\\.be/)([a-zA-Z0-9_-]{11})"
    )

    /** Last successful resolve per video id, so the player can reuse the quality list without a second request. */
    private val streamCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, VideoStream>>()

    /** A resolve from the last 10 minutes, or null when nothing is cached. */
    fun cachedStream(videoId: String): VideoStream? {
        val entry = streamCache[videoId] ?: return null
        return if (System.currentTimeMillis() - entry.first < 10 * 60_000L) entry.second else null
    }

    fun isYouTubeUrl(url: String): Boolean {
        val trimmed = url.trim()
        return YOUTUBE_PATTERN.matcher(trimmed).find()
    }

    fun extractVideoId(url: String): String? {
        val matcher = YOUTUBE_PATTERN.matcher(url.trim())
        return if (matcher.find()) matcher.group(1) else null
    }

    /** Retrieves system CookieManager cookies for youtube.com to bypass bot detection. */
    private fun getBrowserCookies(): String? {
        return try {
            val cm = CookieManager.getInstance()
            cm.getCookie("https://www.youtube.com") ?: cm.getCookie("https://m.youtube.com")
        } catch (_: Exception) {
            null
        }
    }

    private data class InnertubeClient(
        val name: String,
        val version: String,
        val headerId: String,
        val deviceModel: String? = null,
        val androidSdk: Int? = null,
        val deviceMake: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val userAgent: String? = null
    )

    /**
     * The client in the JSON body and the X-YouTube-Client-* headers must be the same client. The previous code sent
     * an ANDROID_VR body with WEB_EMBEDDED_PLAYER headers; YouTube increasingly answered UNPLAYABLE for that mix, the
     * old fallback loaded the embed page in a WebView, and embed-disabled videos failed there with "error 152-4".
     * Several clients are tried in order; ANDROID_VR is first because it still returns direct googlevideo URLs.
     */
    private val CLIENTS = listOf(
        InnertubeClient("ANDROID_VR", "1.62.27", "28", "Quest 3", 32),
        InnertubeClient("IOS", "20.10.4", "5"),
        InnertubeClient("ANDROID", "19.44.38", "3", "Pixel 7", 34)
    )

    /**
     * VISIONOS is yt-dlp's default JS-less client: its googlevideo URLs need neither a PO token nor the JS player
     * (every Android/iOS client now answers 403 / LOGIN_REQUIRED without one). Used for stream resolving only;
     * search and channel browsing keep [CLIENTS].first().
     */
    private val VISIONOS = InnertubeClient(
        name = "VISIONOS",
        version = "1.02",
        headerId = "101",
        deviceModel = "RealityDevice17,1",
        deviceMake = "Apple",
        osName = "visionOS",
        osVersion = "26.5.23O471",
        userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) " +
            "Version/26.0 Safari/605.1.15"
    )

    private val STREAM_CLIENTS = listOf(VISIONOS) + CLIENTS

    data class Comment(
        val author: String,
        val avatarUrl: String?,
        val text: String,
        val likes: String,
        val published: String,
        val replies: Int
    )

    data class CommentPage(val items: List<Comment>, val nextPageToken: String?)

    /**
     * Top-level comments through the official YouTube Data API v3 (`commentThreads.list`). Works without a Google
     * account but needs a free API key (Google Cloud -> YouTube Data API v3 -> API key).
     */
    suspend fun comments(videoId: String, apiKey: String?, pageToken: String? = null): Result<CommentPage> =
        if (apiKey.isNullOrBlank()) commentsWithoutKey(videoId, pageToken) else commentsWithKey(videoId, apiKey, pageToken)

    private suspend fun commentsWithKey(videoId: String, apiKey: String, pageToken: String?): Result<CommentPage> =
        withContext(Dispatchers.IO) {
            try {
                val url = "https://www.googleapis.com/youtube/v3/commentThreads?part=snippet&maxResults=30&order=relevance" +
                    "&textFormat=plainText&videoId=${java.net.URLEncoder.encode(videoId, "UTF-8")}" +
                    "&key=${java.net.URLEncoder.encode(apiKey.trim(), "UTF-8")}" +
                    (pageToken?.let { "&pageToken=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 15000
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val reason = runCatching {
                        JSONObject(body).getJSONObject("error").getJSONArray("errors").getJSONObject(0).optString("reason")
                    }.getOrNull().orEmpty()
                    val msg = when (reason) {
                        "commentsDisabled" -> "Comments are turned off for this video"
                        "keyInvalid", "badRequest" -> "The API key is not valid"
                        "quotaExceeded", "dailyLimitExceeded" -> "Today's free API quota is used up"
                        "forbidden", "accessNotConfigured" -> "YouTube Data API v3 is not enabled for this key"
                        else -> "Could not load comments (HTTP $code)"
                    }
                    return@withContext Result.failure(Exception(msg))
                }
                val json = JSONObject(body)
                val arr = json.optJSONArray("items") ?: org.json.JSONArray()
                val list = (0 until arr.length()).mapNotNull { i ->
                    val thread = arr.optJSONObject(i)?.optJSONObject("snippet") ?: return@mapNotNull null
                    val c = thread.optJSONObject("topLevelComment")?.optJSONObject("snippet") ?: return@mapNotNull null
                    Comment(
                        author = c.optString("authorDisplayName"),
                        avatarUrl = c.optString("authorProfileImageUrl").takeIf { it.isNotBlank() },
                        text = c.optString("textDisplay"),
                        likes = c.optLong("likeCount").toString(),
                        published = c.optString("publishedAt").take(10),
                        replies = thread.optInt("totalReplyCount")
                    )
                }
                Result.success(CommentPage(list, json.optString("nextPageToken").takeIf { it.isNotBlank() }))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    // ---- Comments without an API key: the same `next` endpoint YouTube's own web page uses ----------------------

    private const val WEB_CLIENT_VERSION = "2.20260708.00.00"

    private fun webContext(): JSONObject = JSONObject().put(
        "client",
        JSONObject().put("clientName", "WEB").put("clientVersion", WEB_CLIENT_VERSION).put("hl", "en").put("gl", "US")
    )

    private fun postNext(body: JSONObject): JSONObject {
        val conn = (URL("https://www.youtube.com/youtubei/v1/next?prettyPrint=false").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("X-YouTube-Client-Name", "1")
            setRequestProperty("X-YouTube-Client-Version", WEB_CLIENT_VERSION)
            setRequestProperty("Origin", "https://www.youtube.com")
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw Exception("YouTube answered HTTP $code")
        return JSONObject(text)
    }

    /** First `continuationCommand.token` found anywhere below [node]. */
    private fun firstContinuationToken(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }?.let { return it }
                val keys = node.keys()
                while (keys.hasNext()) firstContinuationToken(node.opt(keys.next()))?.let { return it }
            }
            is org.json.JSONArray -> for (i in 0 until node.length()) firstContinuationToken(node.opt(i))?.let { return it }
        }
        return null
    }

    /** Finds the object that marks the comment section (any of the layouts YouTube has used) and returns its token. */
    private fun findCommentsToken(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                if (node.optString("sectionIdentifier") == "comment-item-section" ||
                    node.optString("panelIdentifier") == "engagement-panel-comments-section"
                ) {
                    firstContinuationToken(node)?.let { return it }
                }
                val keys = node.keys()
                while (keys.hasNext()) findCommentsToken(node.opt(keys.next()))?.let { return it }
            }
            is org.json.JSONArray -> for (i in 0 until node.length()) findCommentsToken(node.opt(i))?.let { return it }
        }
        return null
    }

    private fun textOf(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("simpleText").takeIf { it.isNotEmpty() }?.let { return it }
        val runs = o.optJSONArray("runs") ?: return ""
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
    }

    private fun digitsToInt(s: String?): Int = s?.filter { it.isDigit() }?.toIntOrNull() ?: 0

    private fun parseCommentsResponse(root: JSONObject): CommentPage {
        val payloads = HashMap<String, JSONObject>()
        root.optJSONObject("frameworkUpdates")?.optJSONObject("entityBatchUpdate")?.optJSONArray("mutations")?.let { arr ->
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val p = m.optJSONObject("payload")?.optJSONObject("commentEntityPayload") ?: continue
                payloads[m.optString("entityKey")] = p
            }
        }
        val out = ArrayList<Comment>()
        var next: String? = null
        val endpoints = root.optJSONArray("onResponseReceivedEndpoints") ?: org.json.JSONArray()
        for (e in 0 until endpoints.length()) {
            val ep = endpoints.optJSONObject(e) ?: continue
            val items = (ep.optJSONObject("reloadContinuationItemsCommand") ?: ep.optJSONObject("appendContinuationItemsAction"))
                ?.optJSONArray("continuationItems") ?: continue
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                item.optJSONObject("continuationItemRenderer")?.let { r -> firstContinuationToken(r)?.let { next = it } }
                val thread = item.optJSONObject("commentThreadRenderer") ?: continue
                // Old layout: everything inside commentRenderer.
                val cr = thread.optJSONObject("comment")?.optJSONObject("commentRenderer")
                if (cr != null) {
                    val thumbs = cr.optJSONObject("authorThumbnail")?.optJSONArray("thumbnails")
                    out += Comment(
                        author = textOf(cr.optJSONObject("authorText")),
                        avatarUrl = thumbs?.optJSONObject(thumbs.length() - 1)?.optString("url"),
                        text = textOf(cr.optJSONObject("contentText")),
                        likes = textOf(cr.optJSONObject("voteCount")).ifEmpty { cr.optString("likeCount") },
                        published = textOf(cr.optJSONObject("publishedTimeText")),
                        replies = cr.optInt("replyCount")
                    )
                    continue
                }
                // New layout: a view model that points (commentKey) at a mutation with the real payload.
                val vm = thread.optJSONObject("commentViewModel")
                val key = vm?.optString("commentKey").takeUnless { it.isNullOrEmpty() }
                    ?: vm?.optJSONObject("commentViewModel")?.optString("commentKey").orEmpty()
                val p = payloads[key] ?: continue
                val props = p.optJSONObject("properties")
                val author = p.optJSONObject("author")
                val toolbar = p.optJSONObject("toolbar")
                out += Comment(
                    author = author?.optString("displayName").orEmpty(),
                    avatarUrl = author?.optString("avatarThumbnailUrl")?.takeIf { it.isNotBlank() }
                        ?: p.optJSONObject("avatar")?.optJSONObject("image")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url"),
                    text = props?.optJSONObject("content")?.optString("content").orEmpty(),
                    likes = toolbar?.optString("likeCountNotliked").orEmpty(),
                    published = props?.optString("publishedTime").orEmpty(),
                    replies = digitsToInt(toolbar?.optString("replyCount"))
                )
            }
        }
        return CommentPage(out, next)
    }

    private fun findObject(node: Any?, key: String): JSONObject? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject(key)?.let { return it }
                val keys = node.keys()
                while (keys.hasNext()) findObject(node.opt(keys.next()), key)?.let { return it }
            }
            is org.json.JSONArray -> for (i in 0 until node.length()) findObject(node.opt(i), key)?.let { return it }
        }
        return null
    }

    private fun firstChannelBrowseId(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("UC") }?.let { return it }
                val keys = node.keys()
                while (keys.hasNext()) firstChannelBrowseId(node.opt(keys.next()))?.let { return it }
            }
            is org.json.JSONArray -> for (i in 0 until node.length()) firstChannelBrowseId(node.opt(i))?.let { return it }
        }
        return null
    }

    /** (channelId, channelName) of the channel that published [videoId]; for videos opened from a pasted link. */
    suspend fun videoOwner(videoId: String): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        try {
            val root = postNext(JSONObject().put("context", webContext()).put("videoId", videoId))
            val owner = findObject(root, "videoOwnerRenderer")
            var id = owner?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
            val name = textOf(owner?.optJSONObject("title"))
            if (!id.startsWith("UC")) id = firstChannelBrowseId(root).orEmpty()
            if (!id.startsWith("UC")) return@withContext Result.failure(Exception("Channel not found"))
            Result.success(id to name)
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Could not look up the channel"))
        }
    }

    // ---- Full channel page: header, tabs (Videos / Shorts / Live / Playlists ...), playlists -------------------------

    /** Keeps the last few channel pages for a while, so closing and reopening the panel does not reload everything. */
    private class TimedCache<T>(private val max: Int, private val ttlMs: Long) {
        private val map = object : LinkedHashMap<String, Pair<Long, T>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, T>>?): Boolean = size > max
        }

        @Synchronized
        fun get(key: String): T? {
            val e = map[key] ?: return null
            if (android.os.SystemClock.elapsedRealtime() - e.first > ttlMs) {
                map.remove(key)
                return null
            }
            return e.second
        }

        @Synchronized
        fun put(key: String, value: T) {
            map[key] = android.os.SystemClock.elapsedRealtime() to value
        }
    }

    private val overviewCache = TimedCache<ChannelOverview>(12, 15 * 60_000L)
    private val tabCache = TimedCache<ChannelContent>(40, 10 * 60_000L)

    data class ChannelTabInfo(val title: String, val params: String)

    data class ChannelHeader(
        val name: String,
        val handle: String,
        val subscribers: String,
        val videoCount: String,
        val avatarUrl: String?,
        val bannerUrl: String?,
        val description: String
    )

    data class ChannelOverview(val header: ChannelHeader, val tabs: List<ChannelTabInfo>)

    data class PlaylistItem(val playlistId: String, val title: String, val thumbnailUrl: String?, val info: String)

    data class ChannelContent(val videos: List<SearchItem>, val playlists: List<PlaylistItem>, val next: String? = null)

    private fun postBrowse(body: JSONObject): JSONObject {
        val conn = (URL("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("X-YouTube-Client-Name", "1")
            setRequestProperty("X-YouTube-Client-Version", WEB_CLIENT_VERSION)
            setRequestProperty("Origin", "https://www.youtube.com")
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw Exception("YouTube answered HTTP $code")
        return JSONObject(text)
    }

    private fun lastUrl(arr: org.json.JSONArray?): String? =
        arr?.optJSONObject(arr.length() - 1)?.optString("url")?.takeIf { it.isNotBlank() }?.let {
            if (it.startsWith("//")) "https:$it" else it
        }

    /** Every plain text value stored under "content", "simpleText" or "text" below [node]. */
    private fun collectTexts(node: Any?, out: MutableList<String>) {
        when (node) {
            is JSONObject -> {
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = node.opt(k)
                    if (v is String && (k == "content" || k == "simpleText" || k == "text") && v.isNotBlank()) out += v
                    else collectTexts(v, out)
                }
            }
            is org.json.JSONArray -> for (i in 0 until node.length()) collectTexts(node.opt(i), out)
        }
    }

    suspend fun channelOverview(channelId: String): Result<ChannelOverview> = withContext(Dispatchers.IO) {
        overviewCache.get(channelId)?.let { return@withContext Result.success(it) }
        try {
            val root = postBrowse(JSONObject().put("context", webContext()).put("browseId", channelId))
            val meta = findObject(root, "channelMetadataRenderer")
            val headerNode = root.optJSONObject("header")
            val texts = ArrayList<String>()
            collectTexts(headerNode, texts)
            val subs = texts.firstOrNull { it.contains("subscriber", true) }.orEmpty()
            val vids = texts.firstOrNull { it.contains("video", true) && !it.contains("subscriber", true) && it.length < 30 }.orEmpty()
            val handle = texts.firstOrNull { it.startsWith("@") && !it.contains(' ') }.orEmpty()
            val banner = lastUrl(findObject(headerNode, "imageBannerViewModel")?.optJSONObject("image")?.optJSONArray("sources"))
                ?: lastUrl(findObject(headerNode, "banner")?.optJSONArray("thumbnails"))
            val avatar = lastUrl(meta?.optJSONObject("avatar")?.optJSONArray("thumbnails"))
                ?: lastUrl(findObject(headerNode, "avatarViewModel")?.optJSONObject("image")?.optJSONArray("sources"))
                ?: lastUrl(findObject(headerNode, "avatar")?.optJSONArray("thumbnails"))
            val tabs = ArrayList<ChannelTabInfo>()
            val tabArr = root.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")?.optJSONArray("tabs")
            if (tabArr != null) {
                for (i in 0 until tabArr.length()) {
                    val tr = tabArr.optJSONObject(i)?.optJSONObject("tabRenderer") ?: continue
                    val title = tr.optString("title")
                    val params = tr.optJSONObject("endpoint")?.optJSONObject("browseEndpoint")?.optString("params").orEmpty()
                    if (title.isNotBlank() && params.isNotBlank()) tabs += ChannelTabInfo(title, params)
                }
            }
            val header = ChannelHeader(
                name = meta?.optString("title").orEmpty(),
                handle = handle,
                subscribers = subs,
                videoCount = vids,
                avatarUrl = avatar,
                bannerUrl = banner,
                description = meta?.optString("description").orEmpty()
            )
            ChannelOverview(header, tabs).also { overviewCache.put(channelId, it) }.let { Result.success(it) }
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Could not load the channel"))
        }
    }

    /** Token of the last "load more" marker (continuationItemRenderer) in a browse response, if any. */
    private fun lastBrowseContinuation(node: Any?): String? {
        var found: String? = null
        fun walk(n: Any?) {
            when (n) {
                is JSONObject -> {
                    n.optJSONObject("continuationItemRenderer")?.let { r -> firstContinuationToken(r)?.let { found = it } }
                    val keys = n.keys()
                    while (keys.hasNext()) walk(n.opt(keys.next()))
                }
                is org.json.JSONArray -> for (i in 0 until n.length()) walk(n.opt(i))
            }
        }
        walk(node)
        return found
    }

    /** Videos, Shorts and playlists inside one channel tab (or a whole playlist when [browseId] is `VL<playlistId>`). */
    private fun parseBrowseContent(root: JSONObject, channelId: String?, channelName: String): ChannelContent {
        val videos = LinkedHashMap<String, SearchItem>()
        collectVideoRenderers(root).forEach { videos.putIfAbsent(it.videoId, it) }
        val playlists = LinkedHashMap<String, PlaylistItem>()
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    node.optJSONObject("lockupViewModel")?.let { lv ->
                        val id = lv.optString("contentId")
                        val type = lv.optString("contentType")
                        val title = lv.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                            ?.optJSONObject("title")?.optString("content").orEmpty()
                        val thumb = lastUrl(findObject(lv, "thumbnailViewModel")?.optJSONObject("image")?.optJSONArray("sources"))
                        val badge = findObject(lv, "thumbnailBadgeViewModel")?.optString("text").orEmpty()
                        if (id.isNotBlank() && title.isNotBlank()) {
                            if (type.contains("PLAYLIST") || type.contains("PODCAST")) {
                                playlists.putIfAbsent(id, PlaylistItem(id, title, thumb, badge))
                            } else if (type.contains("VIDEO")) {
                                videos.putIfAbsent(id, SearchItem(id, title, channelName, badge, thumb, channelId))
                            }
                        }
                    }
                    node.optJSONObject("shortsLockupViewModel")?.let { sl ->
                        val id = sl.optJSONObject("onTap")?.optJSONObject("innertubeCommand")
                            ?.optJSONObject("reelWatchEndpoint")?.optString("videoId").orEmpty()
                        val title = sl.optJSONObject("overlayMetadata")?.optJSONObject("primaryText")?.optString("content").orEmpty()
                        if (id.isNotBlank()) {
                            videos.putIfAbsent(id, SearchItem(id, title.ifBlank { "Short" }, channelName, "Short", lastUrl(sl.optJSONObject("thumbnail")?.optJSONArray("sources")), channelId))
                        }
                    }
                    val gp = node.optJSONObject("gridPlaylistRenderer") ?: node.optJSONObject("playlistRenderer")
                    if (gp != null) {
                        val id = gp.optString("playlistId")
                        val title = textOf(gp.optJSONObject("title"))
                        if (id.isNotBlank() && title.isNotBlank()) {
                            val thumb = lastUrl(gp.optJSONObject("thumbnail")?.optJSONArray("thumbnails"))
                                ?: lastUrl(findObject(gp, "thumbnailRenderer")?.optJSONObject("playlistVideoThumbnailRenderer")
                                    ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails"))
                            val info = textOf(gp.optJSONObject("videoCountText")).ifBlank { gp.optString("videoCount") }
                            playlists.putIfAbsent(id, PlaylistItem(id, title, thumb, info))
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) walk(node.opt(keys.next()))
                }
                is org.json.JSONArray -> for (i in 0 until node.length()) walk(node.opt(i))
            }
        }
        walk(root)
        return ChannelContent(videos.values.toList(), playlists.values.toList(), lastBrowseContinuation(root))
    }

    suspend fun channelTab(
        channelId: String,
        channelName: String,
        params: String,
        continuation: String? = null
    ): Result<ChannelContent> = withContext(Dispatchers.IO) {
        val cacheKey = "$channelId|$params"
        if (continuation == null) tabCache.get(cacheKey)?.let { return@withContext Result.success(it) }
        try {
            val body = JSONObject().put("context", webContext())
            if (continuation != null) body.put("continuation", continuation)
            else body.put("browseId", channelId).put("params", params)
            val page = parseBrowseContent(postBrowse(body), channelId, channelName)
            if (continuation == null) tabCache.put(cacheKey, page)
            Result.success(page)
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Could not load this tab"))
        }
    }

    suspend fun playlistVideos(
        playlistId: String,
        channelId: String?,
        channelName: String,
        continuation: String? = null
    ): Result<ChannelContent> = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject().put("context", webContext())
            if (continuation != null) {
                body.put("continuation", continuation)
            } else {
                body.put("browseId", if (playlistId.startsWith("VL")) playlistId else "VL$playlistId")
            }
            Result.success(parseBrowseContent(postBrowse(body), channelId, channelName))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Could not load the playlist"))
        }
    }

    private suspend fun commentsWithoutKey(videoId: String, continuation: String?): Result<CommentPage> =
        withContext(Dispatchers.IO) {
            try {
                var token = continuation
                if (token == null) {
                    val watch = postNext(JSONObject().put("context", webContext()).put("videoId", videoId))
                    if (watch.toString().contains("Comments are turned off")) {
                        return@withContext Result.failure(Exception("Comments are turned off for this video"))
                    }
                    token = findCommentsToken(watch)
                        ?: return@withContext Result.failure(Exception("YouTube did not return a comment section for this video"))
                }
                val page = parseCommentsResponse(postNext(JSONObject().put("context", webContext()).put("continuation", token)))
                Result.success(page)
            } catch (e: Exception) {
                Result.failure(Exception(e.message ?: "Could not load comments"))
            }
        }

    @Volatile
    private var directBlockedAtMs = 0L

    /** Direct googlevideo streams were refused recently: skip them and go straight to the page-driven player. */
    fun directRecentlyBlocked(): Boolean =
        directBlockedAtMs != 0L && android.os.SystemClock.elapsedRealtime() - directBlockedAtMs < 30 * 60_000L

    fun markDirectBlocked() {
        directBlockedAtMs = android.os.SystemClock.elapsedRealtime()
    }

    /** Per-client outcome of the last HLS lookup, shown in the error message ("ANDROID_VR:noHLS IOS:fail"). */
    @Volatile
    var hlsDiag: String = ""

    /** UA of the client that produced the most recently resolved stream; used for URLs that carry no `c=` parameter. */
    @Volatile
    var streamUserAgent: String? = null

    /** User-Agent matching the Innertube client that minted a googlevideo URL (its `c=` query parameter). */
    fun userAgentForClientParam(c: String?): String? {
        val client = STREAM_CLIENTS.firstOrNull { it.name.equals(c, ignoreCase = true) } ?: return null
        return userAgentFor(client)
    }

    private fun userAgentFor(c: InnertubeClient): String = c.userAgent ?: when (c.name) {
        "ANDROID_VR" ->
            "com.google.android.apps.youtube.vr.oculus/${c.version} (Linux; U; Android 12; en_US; Quest 3 Build/SQ3A.220605.009.A1) gzip"
        "IOS" -> "com.google.ios.youtube/${c.version} (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)"
        "ANDROID" -> "com.google.android.youtube/${c.version} (Linux; U; Android 14; en_US) gzip"
        else -> BROWSER_UA
    }

    private fun requestPlayer(videoId: String, client: InnertubeClient): JSONObject? {
        val conn = (URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 6000
            readTimeout = 8000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("User-Agent", userAgentFor(client))
            setRequestProperty("X-YouTube-Client-Name", client.headerId)
            setRequestProperty("X-YouTube-Client-Version", client.version)
            setRequestProperty("Origin", "https://www.youtube.com")
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            getBrowserCookies()?.let { setRequestProperty("Cookie", it) }
        }

        val payload = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("hl", "en")
                    put("gl", "US")
                    put("clientName", client.name)
                    put("clientVersion", client.version)
                    client.deviceModel?.let { put("deviceModel", it) }
                    client.deviceMake?.let { put("deviceMake", it) }
                    client.osName?.let { put("osName", it) }
                    client.osVersion?.let { put("osVersion", it) }
                    client.androidSdk?.let {
                        put("androidSdkVersion", it)
                        put("osName", "Android")
                        put("osVersion", "12")
                    }
                })
            })
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }

        OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(payload.toString()) }
        if (conn.responseCode != 200) return null
        val text = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8")).use { it.readText() }
        return if (text.isBlank()) null else JSONObject(text)
    }

    /** Only direct googlevideo URLs are usable: signatureCipher needs a JS decipherer, and anything else is HTML. */
    private fun directUrl(format: JSONObject): String? {
        val url = format.optString("url")
        if (url.isBlank()) return null
        val host = android.net.Uri.parse(url).host ?: return null
        if (!host.endsWith("googlevideo.com")) return null
        return url
    }

    private data class Muxed(val url: String, val width: Int, val height: Int)

    /** Best progressive (video+audio) format, if the response has one. */
    private fun bestMuxed(streaming: JSONObject): Muxed? {
        var best: Muxed? = null
        streaming.optJSONArray("formats")?.let { formats ->
            for (i in 0 until formats.length()) {
                val f = formats.optJSONObject(i) ?: continue
                if (!f.optString("mimeType").startsWith("video/")) continue
                val url = directUrl(f) ?: continue
                val h = f.optInt("height", 0)
                if (best == null || h > best.height) {
                    best = Muxed(url, f.optInt("width", 0), h)
                }
            }
        }
        return best
    }

    /**
     * YouTube answers playabilityStatus OK and still hands out URLs that the CDN later rejects with HTTP 403
     * (bot gating; common for licensed music). Checking the first bytes here lets the caller fall through to the
     * next client instead of handing a dead URL to ExoPlayer ("The server rejected the request").
     *
     * Only a definitive 4xx counts as dead: network hiccups must not block playback.
     */
    private fun usable(url: String): Boolean {
        val ua = userAgentForClientParam(runCatching { android.net.Uri.parse(url).getQueryParameter("c") }.getOrNull())
            ?: BROWSER_UA
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", ua)
                setRequestProperty("Range", "bytes=0-1")
            }
            val code = conn.responseCode
            if (code in 400..499) {
                runCatching { conn.errorStream?.close() }
                false
            } else {
                runCatching { conn.inputStream?.close() }
                true
            }
        } catch (_: Exception) {
            true
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun streamFrom(json: JSONObject, preferredHeight: Int = 0): VideoStream? {
        if (json.optJSONObject("playabilityStatus")?.optString("status") != "OK") return null
        val streaming = json.optJSONObject("streamingData") ?: return null
        val details = json.optJSONObject("videoDetails")
        val title = details?.optString("title")?.takeIf { it.isNotBlank() } ?: "YouTube Video"
        val author = details?.optString("author")?.takeIf { it.isNotBlank() } ?: "YouTube"
        val durationMs = (details?.optString("lengthSeconds")?.toLongOrNull() ?: 0L) * 1000L
        val thumbs = details?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumb = thumbs?.optJSONObject(thumbs.length() - 1)?.optString("url")

        // 1. Adaptive: best H.264 video + AAC audio, merged by the player. Every format is kept so the
        // quality menu can offer the same choices the YouTube app does.
        data class VideoFormat(val url: String, val itag: Int, val width: Int, val height: Int, val bitrate: Int, val fps: Float, val avc: Boolean)
        val videos = mutableListOf<VideoFormat>()
        var audioUrl: String? = null
        var audioScore = -1L
        streaming.optJSONArray("adaptiveFormats")?.let { formats ->
            for (i in 0 until formats.length()) {
                val f = formats.optJSONObject(i) ?: continue
                val mime = f.optString("mimeType")
                val url = directUrl(f) ?: continue
                val bitrate = f.optInt("bitrate", 0)
                if (mime.startsWith("video/")) {
                    val h = f.optInt("height", 0)
                    if (h <= 0 || h > 1080) continue
                    videos += VideoFormat(
                        url = url,
                        itag = f.optInt("itag", 0),
                        width = f.optInt("width", 0),
                        height = h,
                        bitrate = bitrate,
                        fps = f.optDouble("fps", 30.0).toFloat(),
                        avc = mime.contains("avc1")
                    )
                } else if (mime.startsWith("audio/")) {
                    // Prefer AAC (hardware decode everywhere) at similar bitrate.
                    val score = bitrate.toLong() + if (mime.contains("mp4a")) 1_000_000L else 0L
                    if (score > audioScore) {
                        audioScore = score
                        audioUrl = url
                    }
                }
            }
        }

        // One entry per resolution: H.264 wins (hardware decode on every device), then the highest bitrate.
        val perHeight = videos
            .groupBy { it.height }
            .map { (_, list) -> list.maxByOrNull { (if (it.avc) 1_000_000_000L else 0L) + it.bitrate }!! }
            .sortedByDescending { it.height }
        val qualities = perHeight.map {
            QualityOption(
                itag = it.itag,
                width = it.width,
                height = it.height,
                bitrate = it.bitrate,
                fps = it.fps,
                label = "${it.height}p" + (if (it.fps > 30.5f) it.fps.toInt().toString() else "")
            )
        }

        val chosen = when {
            videos.isEmpty() -> null
            // User asked for a specific height: exact match, else the closest lower one.
            preferredHeight > 0 -> perHeight.firstOrNull { it.height == preferredHeight }
                ?: perHeight.firstOrNull { it.height < preferredHeight }
                ?: perHeight.last()
            // Default: H.264 at <=720p (native on most phones, far less bandwidth) before anything bigger.
            else -> perHeight.firstOrNull { it.avc && it.height <= 720 }
                ?: perHeight.firstOrNull { it.height <= 720 }
                ?: perHeight.firstOrNull { it.avc }
                ?: perHeight.first()
        }

        if (chosen != null && audioUrl != null) {
            return VideoStream(
                chosen.url, audioUrl, title, author, durationMs, chosen.width, chosen.height, thumb, qualities
            )
        }

        // 2. Muxed stream (video + audio in one file): no merge, but YouTube only serves it at 360p.
        bestMuxed(streaming)?.let {
            return VideoStream(it.url, null, title, author, durationMs, it.width, it.height, thumb)
        }

        // 3. Live streams only expose an HLS manifest.
        val hls = streaming.optString("hlsManifestUrl")
        if (hls.isNotBlank()) {
            return VideoStream(hls, null, title, author, durationMs, 0, 0, thumb)
        }
        return null
    }

    suspend fun resolve(
        rawUrlOrId: String,
        context: android.content.Context? = null,
        preferredHeight: Int = 0,
        clientOffset: Int = 0,
        preferHls: Boolean = false
    ): Result<VideoStream> =
        withContext(Dispatchers.IO) {
            val videoId = if (rawUrlOrId.length == 11 && !rawUrlOrId.contains("/")) rawUrlOrId
            else extractVideoId(rawUrlOrId)
            if (videoId == null) {
                return@withContext Result.failure(IllegalArgumentException("Invalid YouTube URL or ID: $rawUrlOrId"))
            }

            var reason: String? = null
            // Direct https/DASH URLs now need a GVS PO token (403 mid-stream or on quality switch without one),
            // while the HLS manifest of the Android-family clients does not. Used as the retry path.
            if (preferHls) {
                hlsDiag = ""
                for (client in STREAM_CLIENTS) {
                    val json = runCatching { requestPlayer(videoId, client) }.getOrNull()
                    if (json == null) { hlsDiag += "${client.name}:noResp "; continue }
                    val status = json.optJSONObject("playabilityStatus")?.optString("status")
                    if (status != "OK") { hlsDiag += "${client.name}:$status "; continue }
                    val hls = json.optJSONObject("streamingData")?.optString("hlsManifestUrl").orEmpty()
                    if (hls.isBlank()) { hlsDiag += "${client.name}:noHLS "; continue }
                    val details = json.optJSONObject("videoDetails")
                    val title = details?.optString("title")?.takeIf { it.isNotBlank() } ?: "YouTube Video"
                    val author = details?.optString("author")?.takeIf { it.isNotBlank() } ?: "YouTube"
                    val durationMs = (details?.optString("lengthSeconds")?.toLongOrNull() ?: 0L) * 1000L
                    val thumbs = details?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    val thumb = thumbs?.optJSONObject(thumbs.length() - 1)?.optString("url")
                    android.util.Log.i("LNXVYT", "client=${client.name} using HLS manifest")
                    streamUserAgent = userAgentFor(client)
                    return@withContext Result.success(VideoStream(hls, null, title, author, durationMs, 0, 0, thumb))
                }
            }
            val off = clientOffset.mod(STREAM_CLIENTS.size)
            for (client in STREAM_CLIENTS.drop(off) + STREAM_CLIENTS.take(off)) {
                val json = runCatching { requestPlayer(videoId, client) }.getOrNull() ?: continue
                val playability = json.optJSONObject("playabilityStatus")
                val status = playability?.optString("status")
                if (status != "OK") {
                    reason = playability?.optString("reason")?.takeIf { it.isNotBlank() } ?: status
                    continue
                }
                val stream = streamFrom(json, preferredHeight)
                if (stream == null) {
                    reason = "No playable stream"
                    continue
                }
                val videoOk = usable(stream.videoUrl)
                val audioOk = stream.audioUrl?.let { usable(it) } ?: true
                android.util.Log.i(
                    "LNXVYT",
                    "client=${client.name} video=$videoOk audio=$audioOk muxed=${stream.audioUrl == null}"
                )
                if (videoOk && audioOk) {
                    streamUserAgent = userAgentFor(client)
                    streamCache[videoId] = System.currentTimeMillis() to stream
                    return@withContext Result.success(stream)
                }

                // Adaptive pair rejected: a muxed 360p file from the same response may still be signed correctly.
                val muxed = json.optJSONObject("streamingData")?.let { bestMuxed(it) }
                if (muxed != null && usable(muxed.url)) {
                    streamUserAgent = userAgentFor(client)
                    val details = json.optJSONObject("videoDetails")
                    val title = details?.optString("title")?.takeIf { it.isNotBlank() } ?: "YouTube Video"
                    val author = details?.optString("author")?.takeIf { it.isNotBlank() } ?: "YouTube"
                    val durationMs = (details?.optString("lengthSeconds")?.toLongOrNull() ?: 0L) * 1000L
                    val thumbs = details?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    val thumb = thumbs?.optJSONObject(thumbs.length() - 1)?.optString("url")
                    val muxedStream = VideoStream(muxed.url, null, title, author, durationMs, muxed.width, muxed.height, thumb)
                    streamCache[videoId] = System.currentTimeMillis() to muxedStream
                    return@withContext Result.success(muxedStream)
                }
                reason = "Stream URL was rejected (HTTP 4xx)"
            }
            Result.failure(Exception(reason ?: "Could not extract stream"))
        }

    suspend fun search(query: String): Result<List<SearchItem>> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext Result.success(emptyList())

        try {
            val client = CLIENTS.first()
            val url = URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 10000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("User-Agent", userAgentFor(client))
                setRequestProperty("X-YouTube-Client-Name", client.headerId)
                setRequestProperty("X-YouTube-Client-Version", client.version)
                setRequestProperty("Origin", "https://www.youtube.com")
                getBrowserCookies()?.let { setRequestProperty("Cookie", it) }
            }

            val reqPayload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("hl", "en")
                        put("gl", "US")
                        put("clientName", client.name)
                        put("clientVersion", client.version)
                        client.deviceModel?.let { put("deviceModel", it) }
                        client.androidSdk?.let {
                            put("androidSdkVersion", it)
                            put("osName", "Android")
                            put("osVersion", "12")
                        }
                    })
                })
                put("query", q)
            }

            OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(reqPayload.toString()) }

            if (conn.responseCode != 200) {
                return@withContext Result.failure(Exception("Search failed with HTTP ${conn.responseCode}"))
            }

            val responseStr = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8")).use { it.readText() }
            val json = JSONObject(responseStr)

            val sectionList = json.optJSONObject("contents")?.optJSONObject("sectionListRenderer")
            val firstSection = sectionList?.optJSONArray("contents")?.optJSONObject(0)
            val items = firstSection?.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")

            val results = mutableListOf<SearchItem>()
            if (items != null) {
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i)?.optJSONObject("compactVideoRenderer")
                        ?: items.optJSONObject(i)?.optJSONObject("videoRenderer")
                        ?: continue
                    val id = item.optString("videoId")
                    if (id.isEmpty()) continue

                    val titleObj = item.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)
                    val title = titleObj?.optString("text") ?: "YouTube Video"

                    val byline = item.optJSONObject("shortBylineText")?.optJSONArray("runs")?.optJSONObject(0)
                        ?: item.optJSONObject("longBylineText")?.optJSONArray("runs")?.optJSONObject(0)
                        ?: item.optJSONObject("ownerText")?.optJSONArray("runs")?.optJSONObject(0)
                    val channel = byline?.optString("text") ?: ""
                    // Some result layouts carry the channel link on a different byline run (or only on the avatar):
                    // take the first UC... browse id found anywhere inside this result.
                    val channelId = byline?.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("UC") }
                        ?: firstChannelBrowseId(item)

                    val lengthObj = item.optJSONObject("lengthText")
                    val duration = lengthObj?.optString("simpleText")
                        ?: lengthObj?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""

                    val thumbArray = item.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    val thumbUrl = thumbArray?.optJSONObject(thumbArray.length() - 1)?.optString("url")

                    results.add(
                        SearchItem(
                            videoId = id,
                            title = title,
                            channel = channel,
                            duration = duration,
                            thumbnailUrl = thumbUrl,
                            channelId = channelId
                        )
                    )
                }
            }

            Result.success(results)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Latest uploads of a channel, via the same InnerTube browse endpoint the YouTube app uses.
     * YouTube keeps moving these lists between renderers, so every `videoRenderer` in the tree is collected.
     */
    suspend fun channelVideos(channelId: String): Result<List<SearchItem>> = withContext(Dispatchers.IO) {
        try {
            val client = CLIENTS.first()
            val conn = (URL("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("User-Agent", userAgentFor(client))
                setRequestProperty("X-YouTube-Client-Name", client.headerId)
                setRequestProperty("X-YouTube-Client-Version", client.version)
                setRequestProperty("Origin", "https://www.youtube.com")
                getBrowserCookies()?.let { setRequestProperty("Cookie", it) }
            }
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("hl", "en")
                        put("gl", "US")
                        put("clientName", client.name)
                        put("clientVersion", client.version)
                        client.deviceModel?.let { put("deviceModel", it) }
                        client.androidSdk?.let {
                            put("androidSdkVersion", it)
                            put("osName", "Android")
                            put("osVersion", "12")
                        }
                    })
                })
                put("browseId", channelId)
                put("params", "EgZ2aWRlb3PyBgQKAjoA") // Videos tab
            }
            OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(payload.toString()) }
            if (conn.responseCode != 200) {
                return@withContext Result.failure(Exception("Channel failed with HTTP ${conn.responseCode}"))
            }
            val text = BufferedReader(InputStreamReader(conn.inputStream, "UTF-8")).use { it.readText() }
            Result.success(collectVideoRenderers(JSONObject(text)))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Walks the whole response tree and turns every videoRenderer into a list item (order preserved). */
    private fun collectVideoRenderers(root: JSONObject): List<SearchItem> {
        val out = LinkedHashMap<String, SearchItem>()
        fun parse(v: JSONObject): SearchItem? {
            val id = v.optString("videoId").takeIf { it.isNotBlank() } ?: return null
            val title = v.optJSONObject("title")?.let { t ->
                t.optString("simpleText").takeIf { it.isNotBlank() }
                    ?: t.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            } ?: "YouTube Video"
            val owner = v.optJSONObject("ownerText")?.optJSONArray("runs")?.optJSONObject(0)
                ?: v.optJSONObject("shortBylineText")?.optJSONArray("runs")?.optJSONObject(0)
                ?: v.optJSONObject("longBylineText")?.optJSONArray("runs")?.optJSONObject(0)
            val channel = owner?.optString("text") ?: ""
            val channelId = owner?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                ?.optString("browseId")?.takeIf { it.isNotBlank() }
            val duration = v.optJSONObject("lengthText")?.optString("simpleText")
                ?: v.optJSONObject("lengthText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
            val thumbs = v.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val thumb = thumbs?.optJSONObject(thumbs.length() - 1)?.optString("url")
            return SearchItem(id, title, channel, duration, thumb, channelId)
        }
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    node.optJSONObject("videoRenderer")?.let { parse(it)?.let { v -> out.putIfAbsent(v.videoId, v) } }
                    node.optJSONObject("compactVideoRenderer")?.let { parse(it)?.let { v -> out.putIfAbsent(v.videoId, v) } }
                    node.optJSONObject("playlistVideoRenderer")?.let { parse(it)?.let { v -> out.putIfAbsent(v.videoId, v) } }
                    for (key in node.keys()) walk(node.opt(key))
                }
                is org.json.JSONArray -> for (i in 0 until node.length()) walk(node.opt(i))
            }
        }
        walk(root)
        return out.values.take(30)
    }
}
