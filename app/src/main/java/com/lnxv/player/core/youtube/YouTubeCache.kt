package com.lnxv.player.core.youtube

/** Small in-memory cache for the Channel & comments panel: reopening it shows what was loaded before at once. */
object YouTubeCache {
    private const val MAX = 40
    val overviews = LinkedHashMap<String, YouTubeClient.ChannelOverview>()
    val tabs = LinkedHashMap<String, YouTubeClient.ChannelContent>()
    val comments = LinkedHashMap<String, YouTubeClient.CommentPage>()
    val selectedTab = HashMap<String, String>()

    fun <V> LinkedHashMap<String, V>.putCapped(key: String, value: V) {
        put(key, value)
        while (size > MAX) remove(keys.first())
    }
}
