package com.lnxv.player.ui.player

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
    onPlay: (YouTubeClient.SearchItem) -> Unit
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
    onPlay: (YouTubeClient.SearchItem) -> Unit
) {
    // Videos opened from a pasted link carry no channel: ask YouTube who published it.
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
    val channelId0 = channelId
    if (channelId0 == null) {
        if (lookupFailed) InfoText("Could not find the channel of this video.") else Loading()
        return
    }
    var loading by remember(channelId0) { mutableStateOf(true) }
    var error by remember(channelId0) { mutableStateOf<String?>(null) }
    var items by remember(channelId0) { mutableStateOf<List<YouTubeClient.SearchItem>>(emptyList()) }
    LaunchedEffect(channelId0) {
        loading = true
        YouTubeClient.channelVideos(channelId0)
            .onSuccess { items = it; error = null }
            .onFailure { error = it.message ?: "Could not load the channel" }
        loading = false
    }
    Text(
        channelName ?: "Channel",
        color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold
    )
    Spacer(modifier = Modifier.height(10.dp))
    when {
        loading -> Loading()
        error != null -> InfoText(error ?: "")
        items.isEmpty() -> InfoText("No videos found.")
        else -> items.forEach { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onPlay(item) }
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
    }
}

@Composable
private fun Loading() {
    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = NeonCyan, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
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
    var loading by remember(id, apiKey) { mutableStateOf(true) }
    var error by remember(id, apiKey) { mutableStateOf<String?>(null) }
    var items by remember(id, apiKey) { mutableStateOf<List<YouTubeClient.Comment>>(emptyList()) }
    var next by remember(id, apiKey) { mutableStateOf<String?>(null) }

    LaunchedEffect(id, apiKey) {
        loading = true
        YouTubeClient.comments(id, apiKey)
            .onSuccess { items = it.items; next = it.nextPageToken; error = null }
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
