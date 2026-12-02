package com.lnxv.player.core.youtube

import android.net.Uri
import com.lnxv.player.LNXVApplication
import com.lnxv.player.core.model.VideoItem

/** Builds the transient [VideoItem] the player route opens for a YouTube video (search, pasted link, VIEW intent). */
object YouTubeItems {
    /**
     * A resolved direct stream. Carries the separate audio track and the video id: without them the adaptive stream
     * plays silent, the quality menu has a single entry and a refused stream cannot fall back to the page player.
     */
    fun fromStream(
        stream: YouTubeClient.VideoStream,
        videoId: String?,
        channelId: String? = null,
        channelName: String? = null
    ): VideoItem = VideoItem(
        id = LNXVApplication.TRANSIENT_VIDEO_ID,
        title = stream.title,
        uri = Uri.parse(stream.videoUrl),
        path = stream.videoUrl,
        durationMs = stream.durationMs,
        sizeBytes = 0L,
        width = stream.width,
        height = stream.height,
        mimeType = "video/mp4",
        dateAddedSec = System.currentTimeMillis() / 1000,
        folderPath = "YouTube",
        folderName = "YouTube",
        audioUrl = stream.audioUrl,
        youtubeId = videoId,
        youtubeChannelId = channelId ?: null,
        youtubeChannelName = channelName
    )

    /** The watch page itself, driven by LNXV's own controls (used when direct streams are refused or unavailable). */
    fun web(
        videoId: String,
        title: String = "YouTube video",
        channelId: String? = null,
        channelName: String? = null
    ): VideoItem {
        val watch = "https://www.youtube.com/watch?v=$videoId"
        return VideoItem(
            id = LNXVApplication.TRANSIENT_VIDEO_ID,
            title = title,
            uri = Uri.parse(watch),
            path = watch,
            durationMs = 0L,
            sizeBytes = 0L,
            width = 0,
            height = 0,
            mimeType = "video/youtube",
            dateAddedSec = System.currentTimeMillis() / 1000,
            folderPath = "YouTube",
            folderName = "YouTube",
            youtubeId = videoId,
            youtubeChannelId = channelId,
            youtubeChannelName = channelName
        )
    }
}
