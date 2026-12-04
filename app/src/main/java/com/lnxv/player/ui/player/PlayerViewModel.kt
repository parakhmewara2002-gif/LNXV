package com.lnxv.player.ui.player

import androidx.compose.runtime.Immutable
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lnxv.player.LNXVApplication
import com.lnxv.player.core.datastore.UserPreferences
import com.lnxv.player.core.model.AspectRatioMode
import com.lnxv.player.core.model.AudioTrackInfo
import com.lnxv.player.core.model.DecoderMode
import com.lnxv.player.core.model.PlaybackState
import com.lnxv.player.core.model.SubtitleStyleConfig
import com.lnxv.player.core.model.SubtitleTrackInfo
import com.lnxv.player.core.model.VideoItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.lnxv.player.core.model.QueueLogic
import com.lnxv.player.core.model.RepeatMode
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@Immutable
data class QueueUi(
    val size: Int = 0,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF
)

@Immutable
data class PlayerUiState(
    val currentVideo: VideoItem? = null,
    val isControlsVisible: Boolean = true,
    val showSpeedDialog: Boolean = false,
    val showAspectRatioDialog: Boolean = false,
    val showQualityDialog: Boolean = false,
    val showAudioDialog: Boolean = false,
    val showSubtitleDialog: Boolean = false,
    val showYouTubePanel: Boolean = false,
    val showOnlineSubtitleDialog: Boolean = false,
    val showPictureDialog: Boolean = false,
    val showBookmarksDialog: Boolean = false,
    val showChaptersDialog: Boolean = false,
    val showAudioFxDialog: Boolean = false,
    val showPropertiesDialog: Boolean = false,
    val subtitleStyle: SubtitleStyleConfig = SubtitleStyleConfig(),
    val resumePromptPositionMs: Long? = null,
    /** Non-null when YouTube refused the direct stream: the player route hosts the web player for this id. */
    val youtubeWebVideoId: String? = null,
    /** Vault video requested while the vault session is locked: the route pops back instead of playing. */
    val accessDenied: Boolean = false
)

class PlayerViewModel(
    application: Application,
    private val playerManager: com.lnxv.player.playback.engine.PlayerController,
    private val videoRepository: com.lnxv.player.data.repository.VideoRepository,
    private val dataStore: com.lnxv.player.core.datastore.UserPreferencesDataStore,
    private val vaultRepository: com.lnxv.player.data.repository.VaultRepository,
    private val session: com.lnxv.player.core.session.SessionState,
    private val videoPrefs: com.lnxv.player.data.repository.VideoPrefsRepository
) : AndroidViewModel(application) {
    private var pendingSpeed = 1.0f
    private var pendingDecoder = DecoderMode.AUTO
    private var pendingTracks: com.lnxv.player.core.model.RememberedTracks? = null
    /** Video id of the YouTube stream currently playing natively; null for non-YouTube sources. */
    private var youTubeVideoId: String? = null
    /** Timestamps of recent fresh-URL retries after a blocked YouTube stream (see youtubeStreamBlocked collector). */
    private val youTubeRetryTimes = mutableListOf<Long>()
    /** Height last chosen from the quality menu (0 = best); reused when a blocked stream is re-resolved. */
    private var youTubePreferredHeight = 0
    private var closed = false

    val userPrefs: StateFlow<UserPreferences> = dataStore.userPreferencesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = UserPreferences()
    )

    /** Drives YouTube's web page from LNXV's own controls when direct streams are refused (see YouTubeWebBridge). */
    val webBridge = YouTubeWebBridge()

    val playbackState: StateFlow<PlaybackState> =
        combine(playerManager.playbackState, webBridge.state, webBridge.active) { pm, web, active ->
            if (!active) {
                pm
            } else {
                pm.copy(
                    isPlaying = web.isPlaying,
                    currentPositionMs = web.positionMs,
                    durationMs = web.durationMs,
                    bufferedPositionMs = web.bufferedMs,
                    playbackSpeed = web.speed,
                    isBuffering = web.isBuffering,
                    isEnded = web.isEnded,
                    isSeekable = true
                )
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, playerManager.playbackState.value)
    val positionMs: StateFlow<Long> =
        combine(playerManager.positionMs, webBridge.state, webBridge.active) { pos, web, active ->
            if (active) web.positionMs else pos
        }.stateIn(viewModelScope, SharingStarted.Eagerly, playerManager.positionMs.value)

    init {
        // Autoplay: a video picked from a channel/playlist list is followed by the next one in that list.
        // (Dispatchers.Main, not .immediate: these bodies read fields declared further down in this class, so they must
        // not start before the constructor has finished.)
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
            webBridge.state.map { it.isEnded }.distinctUntilChanged().collect { ended ->
                if (!ended || !webBridge.active.value) return@collect
                val next = youTubeQueue.getOrNull(youTubeQueueIndex + 1) ?: return@collect
                playYouTubeItem(next, youTubeQueue)
            }
        }
        // SponsorBlock (optional switch in Settings): skip the community-marked sponsor / intro / outro parts.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
            var segments: List<com.lnxv.player.core.youtube.SponsorBlock.Segment> = emptyList()
            var loadedFor: String? = null
            var lastJumpTo = -1L
            webBridge.state.map { it.positionMs }.collect { pos ->
                val app = getApplication<Application>()
                val id = _uiState.value.currentVideo?.youtubeId
                if (!webBridge.active.value || id == null || !com.lnxv.player.core.youtube.YouTubePrefs.sponsorBlock(app)) return@collect
                if (loadedFor != id) {
                    loadedFor = id
                    lastJumpTo = -1L
                    segments = com.lnxv.player.core.youtube.SponsorBlock.segments(id)
                }
                val hit = segments.firstOrNull { pos >= it.startMs && pos < it.endMs - 400L }
                if (hit != null && hit.endMs != lastJumpTo) {
                    lastJumpTo = hit.endMs
                    webBridge.seekTo(hit.endMs)
                }
            }
        }
        // YouTube playing through the page with "background playback" on: keep the process alive in the background.
        viewModelScope.launch {
            combine(
                webBridge.active,
                webBridge.state.map { it.isPlaying }.distinctUntilChanged(),
                userPrefs.map { it.isBackgroundPlayEnabled }.distinctUntilChanged()
            ) { active, playing, bg -> active && playing && bg }
                .distinctUntilChanged()
                .collectLatest { on ->
                    // Starting is immediate; stopping waits 3 s, so quick pause/seek/buffering flips do not start and
                    // stop the foreground service back and forth.
                    if (!on) kotlinx.coroutines.delay(3000L)
                    val app = getApplication<Application>()
                    if (on) {
                        com.lnxv.player.playback.service.YouTubeBackgroundService.start(app)
                    } else {
                        com.lnxv.player.playback.service.YouTubeBackgroundService.stop(app)
                    }
                }
        }
        // The page's own quality levels feed the normal quality menu while the web player is bridged.
        viewModelScope.launch {
            combine(webBridge.qualities, webBridge.active, webBridge.locked) { q, a, l -> Triple(q, a, l) }
                .collect { (q, active, locked) ->
                    if (!active) return@collect
                    val levels = q.first
                    val auto = com.lnxv.player.core.model.VideoQualityInfo(
                        id = "ytweb_auto", width = 0, height = 0, bitrate = 0, frameRate = 0f,
                        label = "Auto", isSelected = locked == null, isAuto = true
                    )
                    playerManager.setVideoQualityOverrides(
                        listOf(auto) + levels.mapNotNull { name ->
                            YouTubeWebBridge.heightOf(name)?.let { h ->
                                com.lnxv.player.core.model.VideoQualityInfo(
                                    id = "ytweb_$name",
                                    width = h * 16 / 9,
                                    height = h,
                                    bitrate = 0,
                                    frameRate = 0f,
                                    label = "${h}p",
                                    isSelected = name == locked,
                                    isAuto = false
                                )
                            }
                        }
                    )
                }
        }
    }
    val audioTracks: StateFlow<List<AudioTrackInfo>> = playerManager.audioTracks
    val videoQualities: StateFlow<List<com.lnxv.player.core.model.VideoQualityInfo>> = playerManager.videoQualities
    val subtitleTracks: StateFlow<List<SubtitleTrackInfo>> = playerManager.subtitleTracks
    val subtitleDelayMs: StateFlow<Long> = playerManager.subtitleDelayMs
    val hasExternalSubtitle: StateFlow<Boolean> = playerManager.hasExternalSubtitle
    val subtitleEncoding: StateFlow<String> = playerManager.subtitleEncoding
    fun setSubtitleEncoding(name: String) { viewModelScope.launch { playerManager.setSubtitleEncoding(name) } }

    // Online subtitles (OpenSubtitles): user-initiated only; see OnlineSubtitlesController.
    private val onlineSettings = com.lnxv.player.core.subtitle.online.OnlineSubtitleSettings(application)
    val onlineSubtitles = com.lnxv.player.core.subtitle.online.OnlineSubtitlesController(
        viewModelScope,
        application,
        onlineSettings,
        com.lnxv.player.core.subtitle.online.OpenSubtitlesClient(
            onlineSettings,
            "LNXV v" + (runCatching { application.packageManager.getPackageInfo(application.packageName, 0).versionName }.getOrNull() ?: "1.0")
        ),
        com.lnxv.player.core.subtitle.online.OnlineSubtitleStore(application)
    )

    fun showOnlineSubtitleDialog(show: Boolean) {
        if (!show) onlineSubtitles.cancel()
        _uiState.value = _uiState.value.copy(showOnlineSubtitleDialog = show)
    }

    fun downloadOnlineSubtitle(sub: com.lnxv.player.core.subtitle.OsSubtitle) {
        onlineSubtitles.download(_uiState.value.currentVideo, sub) { file ->
            viewModelScope.launch {
                val ok = playerManager.loadExternalSubtitle(Uri.fromFile(file))
                val app = getApplication<Application>()
                android.widget.Toast.makeText(
                    app,
                    if (ok) app.getString(com.lnxv.player.R.string.online_subs_loaded) else app.getString(com.lnxv.player.R.string.os_err_bad_response),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                if (ok) showOnlineSubtitleDialog(false)
            }
        }
    }
    val audioDelayMs: StateFlow<Long> = playerManager.audioDelayMs

    fun adjustAudioDelay(deltaMs: Long) = playerManager.setAudioDelayMs(playerManager.audioDelayMs.value + deltaMs)
    val eqPreset: StateFlow<com.lnxv.player.core.model.EqPreset> = playerManager.eqPreset
    val audioOnly: StateFlow<Boolean> = playerManager.audioOnly
    fun toggleAudioOnly() = playerManager.setAudioOnly(!playerManager.audioOnly.value)
    val videoColor: StateFlow<com.lnxv.player.core.model.VideoColor> = playerManager.videoColor
    fun setVideoColor(c: com.lnxv.player.core.model.VideoColor) = playerManager.setVideoColor(c)
    val boostMb: StateFlow<Int> = playerManager.boostMb
    /** Boost in percent (100 = off) for the menu label. */
    fun boostPercent(mb: Int): Int = com.lnxv.player.core.model.AudioBoost.mbToPercent(mb)
    fun cycleBoost() {
        val next = com.lnxv.player.core.model.AudioBoost.next(boostPercent(playerManager.boostMb.value))
        playerManager.setBoostMb(com.lnxv.player.core.model.AudioBoost.percentToMb(next))
        if (com.lnxv.player.core.model.AudioBoost.needsWarning(next)) {
            android.widget.Toast.makeText(
                getApplication<Application>(),
                getApplication<Application>().getString(com.lnxv.player.R.string.audio_boost_warning),
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }
    fun cycleEqPreset() = setFxPreset(playerManager.eqPreset.value.next())

    // Audio effects (flag EQUALIZER): preset, Bass Boost and Virtualizer, remembered per output route.
    val bassStrength: StateFlow<Int> = playerManager.bassStrength
    val virtualizerStrength: StateFlow<Int> = playerManager.virtualizerStrength
    private val audioFxStore = com.lnxv.player.core.model.AudioFxStore(application)
    private val audioManager = application.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
    private val _route = MutableStateFlow(com.lnxv.player.core.model.OutputRoute.SPEAKER)
    val route: StateFlow<com.lnxv.player.core.model.OutputRoute> = _route

    private fun fxEnabled() = userPrefs.value.isEnabled(com.lnxv.player.core.flags.FeatureFlag.EQUALIZER)

    private fun currentFx() = com.lnxv.player.core.model.AudioFxSettings(
        playerManager.eqPreset.value, playerManager.bassStrength.value, playerManager.virtualizerStrength.value
    )

    private fun saveFx() {
        val r = _route.value
        val s = currentFx()
        viewModelScope.launch { audioFxStore.save(r, s) }
    }

    fun setFxPreset(p: com.lnxv.player.core.model.EqPreset) { playerManager.setEqPreset(p); saveFx() }
    fun setBass(s: Int) { playerManager.setBassStrength(s); saveFx() }
    fun setVirtualizer(s: Int) { playerManager.setVirtualizerStrength(s); saveFx() }

    /** Re-reads the active output (speaker, wired, Bluetooth, HDMI) and applies the settings saved for it. */
    fun refreshOutputRoute() {
        if (!fxEnabled()) return
        val types = audioManager?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)?.map { it.type } ?: emptyList()
        val route = com.lnxv.player.core.model.OutputRouteClassifier.classify(types)
        _route.value = route
        viewModelScope.launch {
            val s = audioFxStore.load(route)
            playerManager.setEqPreset(s.preset)
            playerManager.setBassStrength(s.bass)
            playerManager.setVirtualizerStrength(s.virtualizer)
        }
    }

    private val deviceCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>?) = refreshOutputRoute()
        override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>?) = refreshOutputRoute()
    }

    init {
        audioManager?.registerAudioDeviceCallback(deviceCallback, null)
    }

    fun resetAudioDelay() = playerManager.setAudioDelayMs(0L)

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private var queue: QueueLogic? = null
    private val _queueUi = MutableStateFlow(QueueUi())
    val queueUi: StateFlow<QueueUi> = _queueUi.asStateFlow()

    /** Vault, transient ("Open with") and network-stream videos are never remembered. */
    private fun rememberableId(video: VideoItem?): Long? =
        video?.takeIf { !it.isVault && it.id > 0L && it.folderPath != "Network Streams" }?.id

    init {
        playerManager.onDecoderFallback = {
            if (playerManager.owner === this) rememberableId(_uiState.value.currentVideo)?.let { id ->
                viewModelScope.launch { videoPrefs.setDecoder(id, DecoderMode.SOFTWARE) }
            }
        }
        playerManager.onAudioTrackChosen = { trackId ->
            if (playerManager.owner === this) rememberableId(_uiState.value.currentVideo)?.let { id ->
                viewModelScope.launch { videoPrefs.setAudioTrack(id, trackId) }
            }
        }
        playerManager.onSubtitleChosen = { trackId, off ->
            if (playerManager.owner === this) rememberableId(_uiState.value.currentVideo)?.let { id ->
                viewModelScope.launch { videoPrefs.setSubtitle(id, trackId, off) }
            }
        }
        // YouTube caps direct googlevideo URLs on some networks (HTTP 403 part-way through). Instead of
        // failing, switch the route to the in-app web player, which uses YouTube's own playback stack.
        viewModelScope.launch {
            playerManager.youtubeStreamBlocked.collect { blocked ->
                if (!blocked) return@collect
                val video = _uiState.value.currentVideo ?: return@collect
                val id = youTubeVideoId
                    ?: _uiState.value.youtubeWebVideoId
                    ?: com.lnxv.player.core.youtube.YouTubeClient
                        .extractVideoId(video.path.ifEmpty { video.uri.toString() })
                playerManager.clearYouTubeStreamBlocked()
                // Seek / quality change opens a fresh CDN request; a stale or position-bound URL answers 403 there.
                // Re-resolve a fresh URL and resume at the same position (max 2 tries per 30 s) before giving up
                // and showing YouTube's web page.
                val now = android.os.SystemClock.elapsedRealtime()
                youTubeRetryTimes.removeAll { now - it > 30_000L }
                if (id != null && _uiState.value.youtubeWebVideoId == null && youTubeRetryTimes.size < 2 &&
                    !com.lnxv.player.core.youtube.YouTubeClient.directRecentlyBlocked()
                ) {
                    youTubeRetryTimes.add(now)
                    val pos = playerManager.positionMs.value
                    val speed = playerManager.playbackState.value.playbackSpeed
                    val stream = runCatching {
                        com.lnxv.player.core.youtube.YouTubeClient
                            .resolve(
                                id,
                                getApplication(),
                                preferredHeight = youTubePreferredHeight,
                                clientOffset = youTubeRetryTimes.size,
                                preferHls = youTubeRetryTimes.size == 1
                            )
                    }.getOrNull()?.getOrNull()
                    if (stream != null) {
                        android.util.Log.i("LNXVYT", "stream blocked: retrying with fresh URL (id=$id pos=$pos)")
                        playerManager.prepareAndPlay(
                            uri = Uri.parse(stream.videoUrl),
                            startPositionMs = pos,
                            externalSubtitleUri = null,
                            title = stream.title,
                            audioUri = stream.audioUrl?.let(Uri::parse)
                        )
                        publishYouTubeQualities(stream)
                        playerManager.setPlaybackSpeed(speed)
                        return@collect
                    }
                }
                playerManager.pause()
                android.util.Log.i("LNXVYT", "stream blocked: switching to embedded web player (id=$id)")
                com.lnxv.player.core.youtube.YouTubeClient.markDirectBlocked()
                android.util.Log.i(
                    "LNXVYT",
                    "direct stream refused: ${com.lnxv.player.playback.engine.LastHttpFailure.text} | " +
                        "hls: ${com.lnxv.player.core.youtube.YouTubeClient.hlsDiag}"
                )
                if (id != null) {
                    webBridge.reset(playerManager.positionMs.value)
                    _uiState.value = _uiState.value.copy(youtubeWebVideoId = id)
                }
            }
        }
        // Auto-play next: when the current item ends, advance the queue (repeat-one is handled by ExoPlayer itself).
        viewModelScope.launch {
            playerManager.playbackState.map { it.isEnded }.distinctUntilChanged().collect { ended ->
                if (ended && !closed && playerManager.owner === this@PlayerViewModel) playNext()
            }
        }
    }

    private fun publishQueue() {
        val q = queue
        _queueUi.value = if (q == null) QueueUi() else QueueUi(q.size, q.hasNext, q.hasPrevious, q.shuffle, q.repeat)
    }

    private suspend fun buildQueue(video: VideoItem) {
        val override = session.queueOverride
        session.queueOverride = null
        val ids = when {
            override != null -> override
            video.isVault || video.id == LNXVApplication.TRANSIENT_VIDEO_ID -> emptyList()
            else -> videoRepository.getFolderVideoIds(video.folderPath)
        }
        val keep = queue
        queue = if (ids.size > 1) QueueLogic(
            ids, video.id,
            shuffle = keep?.shuffle ?: false,
            repeat = keep?.repeat ?: RepeatMode.OFF
        ) else null
        publishQueue()
    }

    fun playNext() {
        val id = queue?.next() ?: return
        publishQueue()
        switchTo(id)
    }

    fun playPrevious() {
        // Like most players: restart the current video when more than 3 s in, otherwise go to the previous one.
        if (positionMs.value > 3_000L) { playerManager.seekTo(0L); return }
        val id = queue?.previous() ?: return
        publishQueue()
        switchTo(id)
    }

    fun toggleShuffle() {
        queue?.let { it.setShuffle(!it.shuffle); publishQueue() }
    }

    fun cycleRepeat() {
        val q = queue ?: return
        val mode = q.cycleRepeat()
        playerManager.repeatMode =
            if (mode == RepeatMode.ONE) androidx.media3.common.Player.REPEAT_MODE_ONE else androidx.media3.common.Player.REPEAT_MODE_OFF
        publishQueue()
    }

    private fun switchTo(videoId: Long) {
        if (closed) return
        saveProgress()
        viewModelScope.launch {
            val video = videoRepository.getVideoById(videoId) ?: return@launch
            begin(video, rebuildQueue = false)
        }
    }

    fun loadVideo(videoId: Long) {
        if (_uiState.value.currentVideo?.id == videoId) return
        viewModelScope.launch {
            val video = (if (videoId == LNXVApplication.TRANSIENT_VIDEO_ID) session.transientVideo
                else videoRepository.getVideoById(videoId)) ?: return@launch
            begin(video, rebuildQueue = true)
        }
    }

    private suspend fun begin(video: VideoItem, rebuildQueue: Boolean) {
        run {
            if (video.isVault && !vaultRepository.isUnlocked) {
                _uiState.value = _uiState.value.copy(accessDenied = true)
                return
            }
            session.playingVaultItem = video.isVault
            session.progressSaver = { saveProgress() }
            playerManager.owner = this@PlayerViewModel
            val prefs = dataStore.userPreferencesFlow.first()
            val remembered = rememberableId(video)?.let { videoPrefs.get(it) }
            pendingDecoder = remembered?.decoderOverride ?: DecoderMode.fromName(prefs.decoderMode)
            pendingTracks = remembered?.tracks
            playerManager.setExactSeek(prefs.exactSeek)
            val last = video.lastPositionMs
            val canResume = last > 5_000L && (video.durationMs <= 0L || last < video.durationMs - 5_000L)
            val perVideo = if (prefs.isEnabled(com.lnxv.player.core.flags.FeatureFlag.PER_VIDEO_SPEED) && !video.isVault)
                com.lnxv.player.core.model.PerVideoSpeed.get(prefs.perVideoSpeeds, video.id) else null
            val speed = perVideo ?: if (prefs.rememberSpeed) prefs.lastSpeed else prefs.defaultSpeed
            _uiState.value = _uiState.value.copy(currentVideo = video, resumePromptPositionMs = null)

            when {
                !canResume || prefs.resumePlaybackMode == "NEVER" -> startPlayback(video, 0L, speed)
                prefs.resumePlaybackMode == "ASK" -> {
                    pendingSpeed = speed
                    playerManager.pause()
                    _uiState.value = _uiState.value.copy(resumePromptPositionMs = last)
                }
                else -> startPlayback(video, last, speed)
            }
            // The folder queue only feeds next/previous, so build it AFTER playback has been handed to ExoPlayer
            // instead of making the first frame wait for another database read.
            if (rebuildQueue) buildQueue(video)
        }
    }

    private suspend fun startPlayback(video: VideoItem, positionMs: Long, speed: Float) {
        _uiState.value = _uiState.value.copy(youtubeWebVideoId = null)
        webBridge.reset(0L)
        youTubeVideoId = video.youtubeId
        val isYouTubeWeb = video.mimeType == "video/youtube" ||
            com.lnxv.player.core.youtube.YouTubeClient.isYouTubeUrl(video.path) ||
            com.lnxv.player.core.youtube.YouTubeClient.isYouTubeUrl(video.uri.toString())
        if (isYouTubeWeb) {
            // Resolve the watch page to real googlevideo streams and play natively. Falling back to a WebView embed
            // produced "error 152-4 / video unavailable" for embed-disabled videos, so resolution is attempted here
            // for links opened from outside the built-in YouTube screen too.
            val id = com.lnxv.player.core.youtube.YouTubeClient
                .extractVideoId(video.path.ifEmpty { video.uri.toString() })
            youTubeVideoId = id
            val stream = id?.takeUnless { com.lnxv.player.core.youtube.YouTubeClient.directRecentlyBlocked() }?.let {
                runCatching { com.lnxv.player.core.youtube.YouTubeClient.resolve(it, getApplication()) }.getOrNull()?.getOrNull()
            }
            if (stream != null) {
                playerManager.presetDecoderMode(pendingDecoder)
                playerManager.prepareAndPlay(
                    uri = Uri.parse(stream.videoUrl),
                    startPositionMs = positionMs,
                    externalSubtitleUri = null,
                    title = stream.title,
                    audioUri = stream.audioUrl?.let(Uri::parse)
                )
                publishYouTubeQualities(stream)
                playerManager.applyRememberedTracks(pendingTracks)
                playerManager.setPlaybackSpeed(speed)
                playerManager.setSkipSilence(userPrefs.value.isEnabled(com.lnxv.player.core.flags.FeatureFlag.SKIP_SILENCE))
                refreshOutputRoute()
                return
            }
            // Last resort: PlayerScreen hosts the mobile watch page; controls stay native around it.
            playerManager.pause()
            if (id != null) {
                webBridge.reset(0L)
                _uiState.value = _uiState.value.copy(youtubeWebVideoId = id)
            }
            refreshOutputRoute()
            return
        }

        // Vault videos never expose their real title to notification / lock-screen / Bluetooth metadata.
        playerManager.presetDecoderMode(pendingDecoder)
        playerManager.prepareAndPlay(
            uri = video.uri,
            startPositionMs = positionMs,
            externalSubtitleUri = onlineSubtitles.rememberedFor(video)?.let { Uri.fromFile(it) },
            title = if (video.isVault) "Private video" else video.title,
            audioUri = video.audioUrl?.let(Uri::parse)
        )
        // Search results arrive pre-resolved: reuse that resolve's format list for the quality menu.
        video.youtubeId?.let { id ->
            com.lnxv.player.core.youtube.YouTubeClient.cachedStream(id)?.let { publishYouTubeQualities(it) }
        }
        playerManager.applyRememberedTracks(pendingTracks)
        playerManager.setPlaybackSpeed(speed)
        playerManager.setSkipSilence(userPrefs.value.isEnabled(com.lnxv.player.core.flags.FeatureFlag.SKIP_SILENCE))
        loadBookmarks(video)
        refreshOutputRoute()
        if (userPrefs.value.isEnabled(com.lnxv.player.core.flags.FeatureFlag.PICTURE_ENHANCER)) {
            viewModelScope.launch {
                val own = if (pictureRememberable(video)) pictureStore.forVideo(video.id) else null
                playerManager.setPicture(own ?: pictureStore.global())
            }
        }
    }

    // Bookmarks (flag BOOKMARKS): per library video, never for vault / transient / network videos.
    private val bookmarkStore = com.lnxv.player.core.bookmarks.BookmarkStore(application)
    private val _bookmarks = MutableStateFlow<List<com.lnxv.player.core.bookmarks.Bookmark>>(emptyList())
    val bookmarks: StateFlow<List<com.lnxv.player.core.bookmarks.Bookmark>> = _bookmarks

    private fun bookmarkable(v: VideoItem) = !v.isVault && v.id > 0L && v.folderPath != "Network Streams"

    private fun loadBookmarks(video: VideoItem) {
        _bookmarks.value = emptyList()
        if (!bookmarkable(video) || !userPrefs.value.isEnabled(com.lnxv.player.core.flags.FeatureFlag.BOOKMARKS)) return
        viewModelScope.launch {
            val loaded = bookmarkStore.load(video.id)
            if (_uiState.value.currentVideo?.id == video.id || _uiState.value.currentVideo == null) _bookmarks.value = loaded
        }
    }

    val canBookmark: Boolean get() = _uiState.value.currentVideo?.let { bookmarkable(it) } == true

    fun showAudioFxDialog(show: Boolean) {
        _uiState.value = _uiState.value.copy(showAudioFxDialog = show)
    }

    val chapters: StateFlow<List<com.lnxv.player.core.model.ChapterItem>> = playerManager.chapters
    fun showChaptersDialog(show: Boolean) { _uiState.value = _uiState.value.copy(showChaptersDialog = show) }
    fun jumpToChapter(startMs: Long) = playerManager.seekTo(startMs)

    fun showBookmarksDialog(show: Boolean) {
        _uiState.value = _uiState.value.copy(showBookmarksDialog = show)
    }

    private fun updateBookmarks(newList: List<com.lnxv.player.core.bookmarks.Bookmark>) {
        val v = _uiState.value.currentVideo ?: return
        if (!bookmarkable(v)) return
        _bookmarks.value = newList
        viewModelScope.launch { bookmarkStore.save(v.id, newList) }
    }

    fun addBookmarkHere() =
        updateBookmarks(com.lnxv.player.core.bookmarks.BookmarkList.add(_bookmarks.value, positionMs.value))

    fun removeBookmark(positionMs: Long) =
        updateBookmarks(com.lnxv.player.core.bookmarks.BookmarkList.remove(_bookmarks.value, positionMs))

    fun jumpToBookmark(positionMs: Long) = playerManager.seekTo(positionMs)

    fun jumpToNextBookmark() {
        com.lnxv.player.core.bookmarks.BookmarkList.next(_bookmarks.value, positionMs.value)?.let { playerManager.seekTo(it.positionMs) }
    }

    fun jumpToPreviousBookmark() {
        com.lnxv.player.core.bookmarks.BookmarkList.previous(_bookmarks.value, positionMs.value)?.let { playerManager.seekTo(it.positionMs) }
    }

    // Picture enhancer (flag PICTURE_ENHANCER): per-video and global default settings.
    private val pictureStore = com.lnxv.player.core.enhancer.PictureStore(application)
    val picture: StateFlow<com.lnxv.player.core.enhancer.PictureSettings> = playerManager.picture
    val pictureDisabledReason: StateFlow<com.lnxv.player.core.enhancer.PictureDisabledReason?> = playerManager.pictureDisabledReason

    /** "High tier" gates the 13 and 25 tap sharpen kernels: 64-bit, not a low-RAM device, at least 6 GB RAM. A guess, not measured. */
    val highTierDevice: Boolean by lazy {
        val am = application.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        am != null && !am.isLowRamDevice && android.os.Build.SUPPORTED_64_BIT_ABIS.isNotEmpty() && info.totalMem >= 6L * 1024 * 1024 * 1024
    }

    private fun pictureRememberable(video: VideoItem) = !video.isVault && video.id > 0L && video.folderPath != "Network Streams"

    fun showPictureDialog(show: Boolean) {
        if (!show) playerManager.setPictureBypass(false)
        _uiState.value = _uiState.value.copy(showPictureDialog = show)
    }

    fun setPicture(s: com.lnxv.player.core.enhancer.PictureSettings) = playerManager.setPicture(s)
    fun setPictureBypass(bypass: Boolean) = playerManager.setPictureBypass(bypass)

    fun savePictureAsDefault() { viewModelScope.launch { pictureStore.saveGlobal(picture.value) } }

    fun savePictureForThisVideo() {
        val v = _uiState.value.currentVideo ?: return
        if (pictureRememberable(v)) viewModelScope.launch { pictureStore.saveForVideo(v.id, picture.value) }
    }

    fun clearPictureForThisVideo() {
        val v = _uiState.value.currentVideo ?: return
        if (pictureRememberable(v)) viewModelScope.launch {
            pictureStore.clearVideo(v.id)
            playerManager.setPicture(pictureStore.global())
        }
    }

    fun resumeFromPrompt() {
        val video = _uiState.value.currentVideo ?: return
        val pos = _uiState.value.resumePromptPositionMs ?: 0L
        _uiState.value = _uiState.value.copy(resumePromptPositionMs = null)
        viewModelScope.launch { startPlayback(video, pos, pendingSpeed) }
    }

    fun startOverFromPrompt() {
        val video = _uiState.value.currentVideo ?: return
        _uiState.value = _uiState.value.copy(resumePromptPositionMs = null)
        viewModelScope.launch { startPlayback(video, 0L, pendingSpeed) }
    }

    fun playNetworkStream(url: String, title: String) {
        val uri = Uri.parse(url)
        val dummyVideo = VideoItem(
            id = System.currentTimeMillis(),
            title = title,
            uri = uri,
            path = url,
            durationMs = 0L,
            sizeBytes = 0L,
            width = 1920,
            height = 1080,
            mimeType = "video/*",
            dateAddedSec = System.currentTimeMillis() / 1000,
            folderPath = "Network Streams",
            folderName = "Network"
        )
        _uiState.value = _uiState.value.copy(currentVideo = dummyVideo)
        playerManager.setExactSeek(userPrefs.value.exactSeek)
        playerManager.presetDecoderMode(DecoderMode.fromName(userPrefs.value.decoderMode))
        playerManager.prepareAndPlay(uri, title = title)
    }

    fun togglePlayPause() = if (webBridge.active.value) webBridge.togglePlay() else playerManager.togglePlayPause()

    fun seekTo(positionMs: Long) = if (webBridge.active.value) webBridge.seekTo(positionMs) else playerManager.seekTo(positionMs)

    fun seekRelative(deltaMs: Long) =
        if (webBridge.active.value) webBridge.seekBy(deltaMs) else playerManager.seekRelative(deltaMs)

    fun setPlaybackSpeed(speed: Float) {
        if (webBridge.active.value) webBridge.setSpeed(speed) else playerManager.setPlaybackSpeed(speed)
        if (userPrefs.value.rememberSpeed) {
            viewModelScope.launch { dataStore.updateLastSpeed(speed) }
        }
        val cur = _uiState.value.currentVideo
        if (cur != null && !cur.isVault && userPrefs.value.isEnabled(com.lnxv.player.core.flags.FeatureFlag.PER_VIDEO_SPEED)) {
            viewModelScope.launch { dataStore.setVideoSpeed(cur.id, speed) }
        }
    }

    fun startSpeedPreview() = if (webBridge.active.value) webBridge.startSpeedPreview(2.0f) else playerManager.startSpeedPreview(2.0f)

    fun stopSpeedPreview() = if (webBridge.active.value) webBridge.stopSpeedPreview() else playerManager.stopSpeedPreview()

    fun setAspectRatio(mode: AspectRatioMode) = playerManager.setAspectRatio(mode)

    fun setDecoderMode(mode: DecoderMode) {
        playerManager.setDecoderMode(mode)
        rememberableId(_uiState.value.currentVideo)?.let { id -> viewModelScope.launch { videoPrefs.setDecoder(id, mode) } }
    }

    /** Auto -> Hardware only -> Software preferred -> Auto, for this video only. */
    fun cycleDecoderMode() {
        val next = when (playerManager.playbackState.value.decoderMode) {
            DecoderMode.AUTO -> DecoderMode.HARDWARE
            DecoderMode.HARDWARE -> DecoderMode.SOFTWARE
            DecoderMode.SOFTWARE -> DecoderMode.AUTO
        }
        setDecoderMode(next)
    }

    fun stats(): com.lnxv.player.core.model.PlayerStats = playerManager.statsSnapshot()

    fun beginScrub() = if (webBridge.active.value) Unit else playerManager.beginScrub()
    // Web player: dragging only moves the bar and the preview; the page is asked once, on release (seekTo).
    fun scrubTo(positionMs: Long) = if (webBridge.active.value) Unit else playerManager.scrubTo(positionMs)
    fun endScrub() = if (webBridge.active.value) Unit else playerManager.endScrub()

    fun toggleScreenLock() = playerManager.toggleScreenLock()

    fun setPointA() = playerManager.setPointA()
    fun setPointB() = playerManager.setPointB()
    fun clearABRepeat() = playerManager.clearABRepeat()

    fun startSleepTimer(minutes: Int) = playerManager.startSleepTimer(
        minutes,
        fadeOut = userPrefs.value.isEnabled(com.lnxv.player.core.flags.FeatureFlag.SLEEP_TIMER_EXTRAS)
    )
    fun cancelSleepTimer() = playerManager.cancelSleepTimer()

    fun selectVideoQuality(quality: com.lnxv.player.core.model.VideoQualityInfo) {
        if (quality.id.startsWith("ytweb_")) {
            webBridge.setQuality(quality.id.removePrefix("ytweb_"))
            return
        }
        // YouTube hands out one format per playback, so a "quality change" is a re-resolve at that height.
        val id = youTubeVideoId
        if (id == null || quality.isAuto) {
            playerManager.selectVideoQuality(quality)
            return
        }
        youTubePreferredHeight = quality.height
        viewModelScope.launch {
            val pos = playerManager.positionMs.value
            val speed = playerManager.playbackState.value.playbackSpeed
            val stream = runCatching {
                com.lnxv.player.core.youtube.YouTubeClient
                    .resolve(id, getApplication(), preferredHeight = quality.height)
            }.getOrNull()?.getOrNull() ?: return@launch
            playerManager.prepareAndPlay(
                uri = Uri.parse(stream.videoUrl),
                startPositionMs = pos,
                externalSubtitleUri = null,
                title = stream.title,
                audioUri = stream.audioUrl?.let(Uri::parse)
            )
            publishYouTubeQualities(stream)
            playerManager.setPlaybackSpeed(speed)
        }
    }

    /** Shows every YouTube format in the quality menu instead of the single track ExoPlayer sees. */
    private fun publishYouTubeQualities(stream: com.lnxv.player.core.youtube.YouTubeClient.VideoStream) {
        android.util.Log.i(
            "LNXVYT",
            "qualities=[${stream.qualities.joinToString { it.label }}] selected=${stream.height}p"
        )
        if (stream.qualities.isEmpty()) {
            playerManager.setVideoQualityOverrides(emptyList())
            return
        }
        playerManager.setVideoQualityOverrides(
            stream.qualities.map { q ->
                com.lnxv.player.core.model.VideoQualityInfo(
                    id = "yt_${q.itag}",
                    width = q.width,
                    height = q.height,
                    bitrate = q.bitrate,
                    frameRate = q.fps,
                    label = q.label,
                    isSelected = q.height == stream.height,
                    isAuto = false
                )
            }
        )
    }

    fun selectAudioTrack(track: AudioTrackInfo) = playerManager.selectAudioTrack(track)
    fun selectSubtitleTrack(track: SubtitleTrackInfo?) = playerManager.selectSubtitleTrack(track)

    fun toggleControlsVisibility() {
        _uiState.value = _uiState.value.copy(isControlsVisible = !_uiState.value.isControlsVisible)
    }

    fun setControlsVisibility(visible: Boolean) {
        _uiState.value = _uiState.value.copy(isControlsVisible = visible)
    }

    fun showSpeedDialog(show: Boolean) {
        _uiState.value = _uiState.value.copy(showSpeedDialog = show)
    }

    fun showAspectRatioDialog(show: Boolean) {
        _uiState.value = _uiState.value.copy(showAspectRatioDialog = show)
    }

    fun showQualityDialog(show: Boolean) {
        _uiState.value = _uiState.value.copy(showQualityDialog = show)
    }

    fun showAudioDialog(show: Boolean) {
        _uiState.value = _uiState.value.copy(showAudioDialog = show)
    }

    fun showYouTubePanel(show: Boolean) {
        _uiState.value = _uiState.value.copy(showYouTubePanel = show)
    }

    /** Plays another YouTube video picked inside the "Channel & comments" panel (same player, no new screen). */
    private var youTubeQueue: List<com.lnxv.player.core.youtube.YouTubeClient.SearchItem> = emptyList()
    private var youTubeQueueIndex = -1

    fun playYouTubeItem(
        item: com.lnxv.player.core.youtube.YouTubeClient.SearchItem,
        queue: List<com.lnxv.player.core.youtube.YouTubeClient.SearchItem> = emptyList()
    ) {
        youTubeQueue = queue
        youTubeQueueIndex = queue.indexOfFirst { it.videoId == item.videoId }
        val watch = "https://www.youtube.com/watch?v=${item.videoId}"
        val video = VideoItem(
            id = LNXVApplication.TRANSIENT_VIDEO_ID,
            title = item.title,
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
            youtubeId = item.videoId,
            youtubeChannelId = item.channelId,
            youtubeChannelName = item.channel
        )
        session.transientVideo = video
        _uiState.value = _uiState.value.copy(showYouTubePanel = false)
        viewModelScope.launch { begin(video, rebuildQueue = true) }
    }

    fun showSubtitleDialog(show: Boolean) {
        _uiState.value = _uiState.value.copy(showSubtitleDialog = show)
    }

    fun showPropertiesDialog(show: Boolean) {
        _uiState.value = _uiState.value.copy(showPropertiesDialog = show)
    }

    fun loadExternalSubtitle(uri: Uri) {
        viewModelScope.launch {
            val ok = playerManager.loadExternalSubtitle(uri)
            if (!ok) {
                android.widget.Toast.makeText(
                    getApplication<Application>(),
                    "Unsupported subtitle file. Use .srt, .vtt, .ass, .ssa or .ttml",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    fun adjustSubtitleDelay(deltaMs: Long) {
        viewModelScope.launch { playerManager.adjustSubtitleDelay(deltaMs) }
    }

    fun describeStream(): List<Pair<String, String>> = playerManager.describeStream()

    /** Full plain-text report (container index check + player state + tracks + event log). */
    suspend fun buildDiagnosticsReport(): String {
        val video = _uiState.value.currentVideo
        val container = if (video != null) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.lnxv.player.playback.diag.ContainerInspector.describe(getApplication<Application>(), video.uri)
            }
        } else {
            "No video loaded"
        }
        return playerManager.diagnosticsSnapshot(video, container)
    }

    fun setVideoScreenActive(active: Boolean) {
        playerManager.isVideoScreenActive = active
    }

    fun stepFrame(forward: Boolean) = playerManager.stepFrame(forward)

    /** Saves progress, then stops playback if this screen still owns the player. */
    fun closePlayer() {
        if (closed) return
        saveProgress()
        closed = true
        session.playingVaultItem = false
        session.progressSaver = null
        if (playerManager.owner === this) {
            playerManager.owner = null
            playerManager.isVideoScreenActive = false
            playerManager.repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF
            playerManager.stopPlayback()
        }
    }

    fun saveProgress() {
        if (closed) return
        if (playerManager.owner !== this) return
        val video = _uiState.value.currentVideo ?: return
        val currentPosition = positionMs.value
        viewModelScope.launch {
            videoRepository.updatePlaybackPosition(video.id, currentPosition)
        }
    }

    override fun onCleared() {
        super.onCleared()
        audioManager?.unregisterAudioDeviceCallback(deviceCallback)
        if (playerManager.owner === this) {
            playerManager.onDecoderFallback = null
            playerManager.onAudioTrackChosen = null
            playerManager.onSubtitleChosen = null
        }
        closePlayer()
    }
}
