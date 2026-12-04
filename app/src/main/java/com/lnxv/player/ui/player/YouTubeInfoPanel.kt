package com.lnxv.player.ui.player

import android.content.Context
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.lnxv.player.core.design.NeonCyan
import com.lnxv.player.core.model.VideoItem
import com.lnxv.player.core.youtube.YouTubeCache
import com.lnxv.player.core.youtube.YouTubeClient
import kotlinx.coroutines.launch

private const val YT_PREFS = "lnxv_youtube"
private const val YT_KEY = "api_key"
private val Muted = Color(0xFFB7BEC8)

/**
 * "Channel & comments" for the playing YouTube video. It lives in a panel next to / under the video, which keeps
 * playing and stays visible, so opening it never covers or pauses the picture.
 */
@Composable
fun YouTubeInfoPanel(
    video: VideoItem,
    webChannel: Pair<String, String>? = null,
    onPlay: (YouTubeClient.SearchItem, List<YouTubeClient.SearchItem>) -> Unit
) {
    var tab by remember(video.youtubeId) { mutableStateOf(0) }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TabChip("Channel", tab == 0) { tab = 0 }
            TabChip("Comments", tab == 1) { tab = 1 }
        }
        Spacer(modifier = Modifier.height(12.dp))
        if (tab == 0) ChannelTab(video, webChannel, onPlay) else CommentsTab(video)
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun TabChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) NeonCyan.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.10f))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(label, color = if (selected) NeonCyan else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun InfoText(text: String) {
    Text(text, color = Muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp))
}

@Composable
private fun ChannelTab(
    video: VideoItem,
    webChannel: Pair<String, String>?,
    onPlay: (YouTubeClient.SearchItem, List<YouTubeClient.SearchItem>) -> Unit
) {
    // Videos opened from a pasted link (or a search result without a channel link) carry no channel: ask YouTube.
    var channelId by remember(video.youtubeId) { mutableStateOf(video.youtubeChannelId) }
    var channelName by remember(video.youtubeId) { mutableStateOf(video.youtubeChannelName) }
    var lookupFailed by remember(video.youtubeId) { mutableStateOf(false) }
    LaunchedEffect(video.youtubeId) {
        val vid = video.youtubeId
        if (channelId == null && vid != null) {
            YouTubeClient.videoOwner(vid)
                .onSuccess { channelId = it.first; channelName = it.second.ifBlank { null } }
                .onFailure { lookupFailed = true }
        }
    }
    // The watch page itself also reports its channel; use it when nothing else knew.
    LaunchedEffect(webChannel) {
        if (channelId == null && webChannel != null) {
            channelId = webChannel.first
            channelName = webChannel.second.ifBlank { null }
            lookupFailed = false
        }
    }
    val id = channelId
    if (id == null) {
        if (lookupFailed) InfoText("Could not find the channel of this video.") else Loading()
        return
    }
    ChannelBrowser(channelId = id, fallbackName = channelName ?: "Channel", onPlay = onPlay)
}

/** The channel page as YouTube shows it: header, tabs (Videos, Shorts, Live, Playlists, ...), playlists, About. */
@Composable
private fun ChannelBrowser(channelId: String, fallbackName: String, onPlay: (YouTubeClient.SearchItem, List<YouTubeClient.SearchItem>) -> Unit) {
    var overview by remember(channelId) { mutableStateOf(YouTubeCache.overviews[channelId]) }
    var overviewError by remember(channelId) { mutableStateOf<String?>(null) }
    var selected by remember(channelId) { mutableStateOf(YouTubeCache.selectedTab[channelId].orEmpty()) }
    var openPlaylist by remember(channelId) { mutableStateOf<YouTubeClient.PlaylistItem?>(null) }

    LaunchedEffect(selected) { if (selected.isNotEmpty()) YouTubeCache.selectedTab[channelId] = selected }
    LaunchedEffect(channelId) {
        if (overview != null) {
            if (selected.isEmpty()) {
                val ov0 = overview
                selected = (ov0?.tabs?.firstOrNull { it.title.equals("Videos", true) } ?: ov0?.tabs?.firstOrNull())?.title ?: "About"
            }
            return@LaunchedEffect
        }
        YouTubeClient.channelOverview(channelId)
            .onSuccess { ov ->
                with(YouTubeCache) { overviews.putCapped(channelId, ov) }
                overview = ov
                selected = (ov.tabs.firstOrNull { it.title.equals("Videos", true) } ?: ov.tabs.firstOrNull())?.title ?: "About"
            }
            .onFailure { overviewError = it.message }
    }

    val ov = overview
    if (ov == null) {
        if (overviewError != null) {
            // Overview failed (layout changed / blocked): still show the plain list of uploads.
            InfoText(overviewError ?: "")
            LegacyUploads(channelId, fallbackName, onPlay)
        } else {
            Loading()
        }
        return
    }

    val h = ov.header
    val name = h.name.ifBlank { fallbackName }
    h.bannerUrl?.let {
        AsyncImage(
            model = it, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x22FFFFFF))
        )
        Spacer(modifier = Modifier.height(10.dp))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(
            model = h.avatarUrl, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(56.dp).clip(CircleShape).background(Color(0x33FFFFFF))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val line = listOf(h.handle, h.subscribers, h.videoCount).filter { it.isNotBlank() }.joinToString("  ·  ")
            if (line.isNotEmpty()) Text(line, color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Spacer(modifier = Modifier.height(12.dp))

    // Tab strip: the channel's own tabs plus a local About tab.
    val tabTitles = ov.tabs.map { it.title }.filter { !it.equals("Search", true) } + "About"
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        tabTitles.forEach { t ->
            TabChip(t, selected == t && openPlaylist == null) {
                selected = t
                openPlaylist = null
            }
        }
    }
    Spacer(modifier = Modifier.height(10.dp))

    val pl = openPlaylist
    when {
        pl != null -> PlaylistView(pl, channelId, name, onBack = { openPlaylist = null }, onPlay = onPlay)
        selected == "About" -> AboutView(h)
        else -> {
            val tab = ov.tabs.firstOrNull { it.title == selected }
            if (tab != null) {
                TabContentView(channelId, name, tab, onPlay, onOpenPlaylist = { openPlaylist = it })
            }
        }
    }
}

@Composable
private fun AboutView(h: YouTubeClient.ChannelHeader) {
    if (h.description.isBlank()) InfoText("This channel has no description.")
    else Text(h.description, color = Color.White, fontSize = 14.sp)
    Spacer(modifier = Modifier.height(10.dp))
    listOf(h.handle, h.subscribers, h.videoCount).filter { it.isNotBlank() }.forEach {
        Text(it, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 2.dp))
    }
}

@Composable
private fun LoadMoreButton(loading: Boolean, onClick: () -> Unit) {
    Spacer(modifier = Modifier.height(6.dp))
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.10f))
            .clickable(enabled = !loading, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) { Text(if (loading) "Loading\u2026" else "Load more", color = NeonCyan, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun TabContentView(
    channelId: String,
    channelName: String,
    tab: YouTubeClient.ChannelTabInfo,
    onPlay: (YouTubeClient.SearchItem, List<YouTubeClient.SearchItem>) -> Unit,
    onOpenPlaylist: (YouTubeClient.PlaylistItem) -> Unit
) {
    val scope = rememberCoroutineScope()
    val cacheKey = "$channelId|${tab.params}"
    val cached = YouTubeCache.tabs[cacheKey]
    var loading by remember(cacheKey) { mutableStateOf(cached == null) }
    var loadingMore by remember(cacheKey) { mutableStateOf(false) }
    var error by remember(cacheKey) { mutableStateOf<String?>(null) }
    var videos by remember(cacheKey) { mutableStateOf(cached?.videos ?: emptyList()) }
    var playlists by remember(cacheKey) { mutableStateOf(cached?.playlists ?: emptyList()) }
    var next by remember(cacheKey) { mutableStateOf(cached?.next) }
    LaunchedEffect(cacheKey) {
        if (cached != null) return@LaunchedEffect
        loading = true
        YouTubeClient.channelTab(channelId, channelName, tab.params)
            .onSuccess {
                videos = it.videos; playlists = it.playlists; next = it.next; error = null
                with(YouTubeCache) { tabs.putCapped(cacheKey, it) }
            }
            .onFailure { error = it.message }
        loading = false
    }
    when {
        loading -> Loading()
        error != null -> InfoText(error ?: "")
        videos.isEmpty() && playlists.isEmpty() -> InfoText("Nothing to show in this tab.")
        else -> {
            playlists.forEach { p -> PlaylistRow(p) { onOpenPlaylist(p) } }
            if (playlists.isNotEmpty() && videos.isNotEmpty()) Spacer(modifier = Modifier.height(8.dp))
            videos.forEach { v -> VideoRow(v) { onPlay(v, videos) } }
            val token = next
            if (token != null) {
                LoadMoreButton(loadingMore) {
                    scope.launch {
                        loadingMore = true
                        YouTubeClient.channelTab(channelId, channelName, tab.params, token)
                            .onSuccess { page ->
                                videos = (videos + page.videos).distinctBy { it.videoId }
                                playlists = (playlists + page.playlists).distinctBy { it.playlistId }
                                next = page.next.takeIf { it != token }
                            }
                            .onFailure { next = null }
                        loadingMore = false
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistView(
    playlist: YouTubeClient.PlaylistItem,
    channelId: String,
    channelName: String,
    onBack: () -> Unit,
    onPlay: (YouTubeClient.SearchItem, List<YouTubeClient.SearchItem>) -> Unit
) {
    val scope = rememberCoroutineScope()
    var loading by remember(playlist.playlistId) { mutableStateOf(true) }
    var loadingMore by remember(playlist.playlistId) { mutableStateOf(false) }
    var error by remember(playlist.playlistId) { mutableStateOf<String?>(null) }
    var items by remember(playlist.playlistId) { mutableStateOf<List<YouTubeClient.SearchItem>>(emptyList()) }
    var next by remember(playlist.playlistId) { mutableStateOf<String?>(null) }
    LaunchedEffect(playlist.playlistId) {
        loading = true
        YouTubeClient.playlistVideos(playlist.playlistId, channelId, channelName)
            .onSuccess { items = it.videos; next = it.next; error = null }
            .onFailure { error = it.message }
        loading = false
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TabChip("\u2190 Back", false, onBack)
        Spacer(modifier = Modifier.width(10.dp))
        Text(playlist.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Spacer(modifier = Modifier.height(8.dp))
    when {
        loading -> Loading()
        error != null -> InfoText(error ?: "")
        items.isEmpty() -> InfoText("This playlist is empty.")
        else -> {
            items.forEach { v -> VideoRow(v) { onPlay(v, items) } }
            val token = next
            if (token != null) {
                LoadMoreButton(loadingMore) {
                    scope.launch {
                        loadingMore = true
                        YouTubeClient.playlistVideos(playlist.playlistId, channelId, channelName, token)
                            .onSuccess { page ->
                                items = (items + page.videos).distinctBy { it.videoId }
                                next = page.next.takeIf { it != token }
                            }
                            .onFailure { next = null }
                        loadingMore = false
                    }
                }
            }
        }
    }
}

@Composable
private fun LegacyUploads(channelId: String, channelName: String, onPlay: (YouTubeClient.SearchItem, List<YouTubeClient.SearchItem>) -> Unit) {
    var loading by remember(channelId) { mutableStateOf(true) }
    var items by remember(channelId) { mutableStateOf<List<YouTubeClient.SearchItem>>(emptyList()) }
    LaunchedEffect(channelId) {
        YouTubeClient.channelVideos(channelId).onSuccess { items = it }
        loading = false
    }
    Text(channelName, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    Spacer(modifier = Modifier.height(8.dp))
    if (loading) Loading() else items.take(60).forEach { v -> VideoRow(v) { onPlay(v, items) } }
}

@Composable
private fun VideoRow(item: YouTubeClient.SearchItem, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = item.thumbnailUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.width(120.dp).height(68.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x33FFFFFF))
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.title, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.height(2.dp))
            Text(item.duration, color = Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun PlaylistRow(p: YouTubeClient.PlaylistItem, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = p.thumbnailUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.width(120.dp).height(68.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x33FFFFFF))
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(p.title, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.height(2.dp))
            Text("Playlist" + if (p.info.isNotBlank()) "  ·  ${p.info}" else "", color = Muted, fontSize = 12.sp)
        }
    }
}

/** Placeholder rows that gently pulse while a list loads (instead of a lone spinner). */
/** Placeholder rows that gently pulse while a list loads (the pulse runs on the GPU layer, not in recomposition). */
@Composable
private fun Loading() {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "skeleton")
    val pulse = transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(800, easing = androidx.compose.animation.core.LinearEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "skeleton_alpha"
    )
    val tone = Color.White.copy(alpha = 0.2f)
    Column(modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = pulse.value }) {
        repeat(5) {
            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.width(120.dp).height(68.dp).clip(RoundedCornerShape(10.dp)).background(tone))
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Box(modifier = Modifier.fillMaxWidth(0.9f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(tone))
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(modifier = Modifier.fillMaxWidth(0.5f).height(10.dp).clip(RoundedCornerShape(6.dp)).background(tone))
                }
            }
        }
    }
}

@Composable
private fun CommentsTab(video: VideoItem) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(YT_PREFS, Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(prefs.getString(YT_KEY, "").orEmpty()) }
    val id = video.youtubeId
    if (id == null) {
        InfoText("Comments are only available for YouTube videos.")
        return
    }
    var askKey by remember { mutableStateOf(false) }
    if (askKey) {
        KeySetup { key ->
            prefs.edit().putString(YT_KEY, key.trim()).apply()
            apiKey = key.trim()
            askKey = false
        }
        return
    }

    val scope = rememberCoroutineScope()
    val cachedComments = YouTubeCache.comments["$id|$apiKey"]
    var loading by remember(id, apiKey) { mutableStateOf(cachedComments == null) }
    var error by remember(id, apiKey) { mutableStateOf<String?>(null) }
    var items by remember(id, apiKey) { mutableStateOf(cachedComments?.items ?: emptyList()) }
    var next by remember(id, apiKey) { mutableStateOf(cachedComments?.nextPageToken) }

    LaunchedEffect(id, apiKey) {
        if (cachedComments != null) return@LaunchedEffect
        loading = true
        YouTubeClient.comments(id, apiKey)
            .onSuccess {
                items = it.items; next = it.nextPageToken; error = null
                with(YouTubeCache) { comments.putCapped("$id|$apiKey", it) }
            }
            .onFailure { error = it.message ?: "Could not load comments" }
        loading = false
    }

    when {
        error != null -> {
            InfoText(error ?: "")
            Text(
                "Try with my own API key",
                color = NeonCyan, fontSize = 13.sp,
                modifier = Modifier.clickable { askKey = true }.padding(vertical = 6.dp)
            )
        }
        loading && items.isEmpty() -> Loading()
        items.isEmpty() -> InfoText("No comments yet.")
        else -> items.forEach { CommentRow(it) }
    }
    if (next != null && !loading) {
        Spacer(modifier = Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.10f))
                .clickable {
                    val token = next
                    scope.launch {
                        loading = true
                        YouTubeClient.comments(id, apiKey, token)
                            .onSuccess { items = items + it.items; next = it.nextPageToken }
                            .onFailure { error = it.message }
                        loading = false
                    }
                }
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) { Text("Load more", color = NeonCyan, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
    } else if (loading && items.isNotEmpty()) {
        Loading()
    }
    Spacer(modifier = Modifier.height(10.dp))
    if (apiKey.isNotBlank()) {
        Text(
            "Stop using my API key",
            color = Muted,
            fontSize = 12.sp,
            modifier = Modifier.clickable {
                prefs.edit().remove(YT_KEY).apply()
                apiKey = ""
            }.padding(vertical = 6.dp)
        )
    }
    Text(
        "Posting a comment needs a Google sign-in and is not available yet.",
        color = Muted, fontSize = 12.sp
    )
}

@Composable
private fun CommentRow(c: YouTubeClient.Comment) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        AsyncImage(
            model = c.avatarUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(34.dp).clip(CircleShape).background(Color(0x33FFFFFF))
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                c.author + if (c.published.isNotBlank()) "  ·  ${c.published}" else "",
                color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(c.text, color = Color.White, fontSize = 14.sp)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "\uD83D\uDC4D ${c.likes}" + if (c.replies > 0) "   ·   ${c.replies} replies" else "",
                color = Muted, fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun KeySetup(onSave: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    Text("Use your own YouTube API key (optional)", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    Spacer(modifier = Modifier.height(6.dp))
    Text(
        "Comments normally load without a key. If YouTube refuses them on this network, a free key can be used instead:\n" +
            "1. Open console.cloud.google.com and create a project.\n" +
            "2. Enable \"YouTube Data API v3\".\n" +
            "3. Credentials \u2192 Create credentials \u2192 API key, copy it and paste it below.\n" +
            "No Google account is needed inside LNXV; the key is only stored on this phone.",
        color = Muted, fontSize = 13.sp
    )
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it },
        singleLine = true,
        placeholder = { Text("API key", color = Muted) },
        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(10.dp))
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(NeonCyan.copy(alpha = if (draft.isBlank()) 0.12f else 0.28f))
            .clickable(enabled = draft.isNotBlank()) { onSave(draft) }
            .padding(horizontal = 20.dp, vertical = 9.dp)
    ) { Text("Save key", color = NeonCyan, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
}
