package com.lnxv.player.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.lnxv.player.core.model.VideoItem
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Process-wide, in-memory hand-off state between screens (never persisted).
 * Owned by LNXVApplication and exposed through Koin so ViewModels receive it via their constructors
 * and tests can pass a fresh instance instead of touching the Application.
 */
class SessionState {
    val youtube = YouTubeUiState()

    /** Transient "Open with" video (never written to Room); played via route id TRANSIENT_VIDEO_ID. */
    @Volatile var transientVideo: VideoItem? = null

    /** Explicit play queue (e.g. a playlist) consumed once by the next player session; null = use the folder queue. */
    @Volatile var queueOverride: List<Long>? = null

    /** Set when a VIEW intent was accepted; consumed (set back to null) by the nav host. */
    val pendingOpenVideoId = MutableStateFlow<Long?>(null)

    /** True while a vault video is loaded in the shared player (drives FLAG_SECURE and lock handling). */
    @Volatile var playingVaultItem: Boolean = false

    /** Saves the current playback position; installed by PlayerViewModel and used when the app goes to background. */
    @Volatile var progressSaver: (() -> Unit)? = null
}

/**
 * What the YouTube search screen shows. It lives in the session (not in the screen's `remember`), so coming back
 * from the player does not throw the query, the results, the opened channel or the scroll position away.
 */
class YouTubeUiState {
    var query by androidx.compose.runtime.mutableStateOf("")
    var searchedQuery by androidx.compose.runtime.mutableStateOf("")
    var results by androidx.compose.runtime.mutableStateOf<List<com.lnxv.player.core.youtube.YouTubeClient.SearchItem>>(emptyList())
    var channelId by androidx.compose.runtime.mutableStateOf<String?>(null)
    var channelName by androidx.compose.runtime.mutableStateOf("")
    var channelResults by androidx.compose.runtime.mutableStateOf<List<com.lnxv.player.core.youtube.YouTubeClient.SearchItem>>(emptyList())
    val listState = androidx.compose.foundation.lazy.LazyListState()
    val channelListState = androidx.compose.foundation.lazy.LazyListState()
}
