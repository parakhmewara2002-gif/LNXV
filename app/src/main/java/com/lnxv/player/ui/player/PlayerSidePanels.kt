package com.lnxv.player.ui.player


import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.foundation.border
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import com.lnxv.player.core.design.icons.AspectRatio
import com.lnxv.player.core.design.icons.Forum
import com.lnxv.player.core.design.icons.Audiotrack
import com.lnxv.player.core.design.icons.HighQuality
import com.lnxv.player.core.design.icons.FastForward
import com.lnxv.player.core.design.icons.SkipNext
import com.lnxv.player.core.design.icons.SkipPrevious
import com.lnxv.player.core.design.icons.FastRewind
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import com.lnxv.player.core.design.icons.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import com.lnxv.player.core.design.icons.Pause
import com.lnxv.player.core.design.icons.PictureInPicture
import androidx.compose.material.icons.filled.PlayArrow
import com.lnxv.player.core.design.icons.Speed
import com.lnxv.player.core.design.icons.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material.icons.filled.Edit
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.animation.togetherWith
import coil.request.videoFrameMillis
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import com.lnxv.player.core.design.videoSharedBounds
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.lnxv.player.core.util.SeekMath
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.view.WindowManager
import android.os.Build
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.launch
import android.widget.Toast
import android.content.Intent
import android.content.Context
import android.content.ClipboardManager
import android.content.ClipData
import androidx.media3.ui.CaptionStyleCompat
import android.util.TypedValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import com.lnxv.player.core.design.icons.ScreenLockPortrait
import com.lnxv.player.core.design.icons.ScreenLockLandscape
import com.lnxv.player.core.design.icons.ScreenRotation
import kotlin.math.abs
import com.lnxv.player.playback.gestures.GestureType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.lnxv.player.LNXVApplication
import com.lnxv.player.core.design.GlassBadge
import com.lnxv.player.core.design.GlassButton
import com.lnxv.player.core.design.GlassIconButton
import com.lnxv.player.core.design.GlassPanel
import com.lnxv.player.core.design.NeonCyan
import com.lnxv.player.core.design.Typography
import com.lnxv.player.core.design.liquidGlassSurface
import com.lnxv.player.core.model.AspectRatioMode
import com.lnxv.player.core.model.VideoItem
import com.lnxv.player.playback.gestures.GestureOverlayState
import com.lnxv.player.playback.gestures.PlayerGestureDetector
import com.lnxv.player.playback.pip.PipManager
import kotlinx.coroutines.delay

/** Side panels (speed / aspect / audio / subtitles / properties). Extracted from PlayerScreen (Phase 4 split). */
@Composable
fun BoxScope.PlayerSidePanels(
    viewModel: PlayerViewModel,
    uiState: PlayerUiState,
    playbackState: com.lnxv.player.core.model.PlaybackState,
    audioTracks: List<com.lnxv.player.core.model.AudioTrackInfo>,
    subtitleTracks: List<com.lnxv.player.core.model.SubtitleTrackInfo>,
    subtitleDelayMs: Long,
    hasExternalSubtitle: Boolean,
    subtitleEncoding: String,
    glassBackdrop: ImageBitmap?,
    reportScope: kotlinx.coroutines.CoroutineScope,
    context: Context,
    onLoadSubtitleFile: () -> Unit
) {
    PlayerSidePanel(
        visible = uiState.showSpeedDialog,
        title = "Playback Speed",
        icon = Icons.Default.Speed,
        onDismiss = { viewModel.showSpeedDialog(false) },
        backdrop = glassBackdrop
    ) {
        SpeedBottomSheet(
            currentSpeed = playbackState.playbackSpeed,
            onSpeedSelected = { speed ->
                viewModel.setPlaybackSpeed(speed)
                viewModel.showSpeedDialog(false)
            }
        )
    }

    PlayerSidePanel(
        visible = uiState.showAspectRatioDialog,
        title = "Aspect Ratio",
        icon = Icons.Default.AspectRatio,
        onDismiss = { viewModel.showAspectRatioDialog(false) },
        backdrop = glassBackdrop
    ) {
        AspectRatioBottomSheet(
            currentMode = playbackState.aspectRatio,
            onModeSelected = { mode ->
                viewModel.setAspectRatio(mode)
                viewModel.showAspectRatioDialog(false)
            }
        )
    }

    val videoQualities by viewModel.videoQualities.collectAsState()
    PlayerSidePanel(
        visible = uiState.showQualityDialog,
        title = "Video Quality",
        icon = Icons.Default.HighQuality,
        onDismiss = { viewModel.showQualityDialog(false) },
        backdrop = glassBackdrop
    ) {
        VideoQualityBottomSheet(
            qualities = videoQualities,
            onQualitySelected = { q ->
                viewModel.selectVideoQuality(q)
                viewModel.showQualityDialog(false)
            }
        )
    }

    PlayerSidePanel(
        visible = uiState.showAudioDialog,
        title = "Audio Tracks (${audioTracks.size})",
        icon = Icons.Default.Audiotrack,
        onDismiss = { viewModel.showAudioDialog(false) },
        backdrop = glassBackdrop
    ) {
        AudioTrackBottomSheet(
            tracks = audioTracks,
            onTrackSelected = { track ->
                viewModel.selectAudioTrack(track)
                viewModel.showAudioDialog(false)
            }
        )
    }

    PlayerSidePanel(
        visible = uiState.showSubtitleDialog,
        title = "Subtitles",
        icon = Icons.Default.Subtitles,
        onDismiss = { viewModel.showSubtitleDialog(false) },
        backdrop = glassBackdrop
    ) {
        SubtitleBottomSheet(
            tracks = subtitleTracks,
            onTrackSelected = { track ->
                viewModel.selectSubtitleTrack(track)
                viewModel.showSubtitleDialog(false)
            },
            onLoadFile = { onLoadSubtitleFile() },
            delayMs = subtitleDelayMs,
            canDelay = hasExternalSubtitle || subtitleTracks.any { it.isSelected },
            onDelayChange = { viewModel.adjustSubtitleDelay(it) },
            encoding = subtitleEncoding,
            onEncodingChange = { viewModel.setSubtitleEncoding(it) },
            onSearchOnline = if (androidx.compose.ui.res.booleanResource(com.lnxv.player.R.bool.online_subtitles_enabled)) {
                { viewModel.showSubtitleDialog(false); viewModel.showOnlineSubtitleDialog(true) }
            } else null
        )
    }

    PlayerSidePanel(
        visible = uiState.showYouTubePanel,
        title = "Channel & comments",
        icon = Icons.Default.Forum,
        onDismiss = { viewModel.showYouTubePanel(false) },
        backdrop = glassBackdrop,
        dimBackground = false,
        fixedHeight = true,
        sizeFraction = if (androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE) 0.42f else 0.6f
    ) {
        uiState.currentVideo?.let { v ->
            val webChannel by viewModel.webBridge.channel.collectAsState()
            YouTubeInfoPanel(video = v, webChannel = webChannel, onPlay = { item, queue -> viewModel.playYouTubeItem(item, queue) })
        }
    }

    PlayerSidePanel(
        visible = uiState.showAudioFxDialog,
        title = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.audio_fx_title),
        icon = Icons.Default.Edit,
        onDismiss = { viewModel.showAudioFxDialog(false) },
        backdrop = glassBackdrop
    ) {
        val preset by viewModel.eqPreset.collectAsState()
        val bass by viewModel.bassStrength.collectAsState()
        val virt by viewModel.virtualizerStrength.collectAsState()
        val route by viewModel.route.collectAsState()
        AudioFxContent(
            preset = preset,
            bass = bass,
            virtualizer = virt,
            route = route,
            onPreset = { viewModel.setFxPreset(it) },
            onBass = { viewModel.setBass(it) },
            onVirtualizer = { viewModel.setVirtualizer(it) }
        )
    }

    PlayerSidePanel(
        visible = uiState.showChaptersDialog,
        title = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.chapters_title),
        icon = Icons.Default.Edit,
        onDismiss = { viewModel.showChaptersDialog(false) },
        backdrop = glassBackdrop
    ) {
        val list by viewModel.chapters.collectAsState()
        val pos by viewModel.positionMs.collectAsState()
        ChaptersContent(items = list, positionMs = pos, onJump = { viewModel.jumpToChapter(it) })
    }

    PlayerSidePanel(
        visible = uiState.showBookmarksDialog,
        title = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.bookmarks_title),
        icon = Icons.Default.Edit,
        onDismiss = { viewModel.showBookmarksDialog(false) },
        backdrop = glassBackdrop
    ) {
        val items by viewModel.bookmarks.collectAsState()
        BookmarksContent(
            items = items,
            onAdd = { viewModel.addBookmarkHere() },
            onJump = { viewModel.jumpToBookmark(it) },
            onRemove = { viewModel.removeBookmark(it) },
            onPrevious = { viewModel.jumpToPreviousBookmark() },
            onNext = { viewModel.jumpToNextBookmark() }
        )
    }

    PlayerSidePanel(
        visible = uiState.showPictureDialog,
        title = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.picture_title),
        icon = Icons.Default.Edit,
        onDismiss = { viewModel.showPictureDialog(false) },
        backdrop = glassBackdrop
    ) {
        val picture by viewModel.picture.collectAsState()
        val reason by viewModel.pictureDisabledReason.collectAsState()
        PictureContent(
            settings = picture,
            disabledReason = reason,
            highTier = viewModel.highTierDevice,
            canRememberForVideo = uiState.currentVideo?.let { !it.isVault && it.id > 0L } == true,
            onChange = { viewModel.setPicture(it) },
            onCompare = { viewModel.setPictureBypass(it) },
            onSaveDefault = { viewModel.savePictureAsDefault() },
            onSaveVideo = { viewModel.savePictureForThisVideo() },
            onClearVideo = { viewModel.clearPictureForThisVideo() }
        )
    }

    PlayerSidePanel(
        visible = uiState.showOnlineSubtitleDialog,
        title = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.online_subs_title),
        icon = Icons.Default.Subtitles,
        onDismiss = { viewModel.showOnlineSubtitleDialog(false) },
        backdrop = glassBackdrop
    ) {
        OnlineSubtitlesContent(
            controller = viewModel.onlineSubtitles,
            video = uiState.currentVideo,
            onPick = { viewModel.downloadOnlineSubtitle(it) }
        )
    }

    // Stats refresh once a second, but only while the panel is open.
    var liveStats by remember { mutableStateOf(viewModel.stats()) }
    androidx.compose.runtime.LaunchedEffect(uiState.showPropertiesDialog) {
        while (uiState.showPropertiesDialog) {
            liveStats = viewModel.stats()
            kotlinx.coroutines.delay(1000L)
        }
    }

    PlayerSidePanel(
        visible = uiState.showPropertiesDialog,
        title = "Video Properties",
        icon = Icons.Default.Info,
        onDismiss = { viewModel.showPropertiesDialog(false) },
        backdrop = glassBackdrop
    ) {
        uiState.currentVideo?.let { video ->
            PropertiesBottomSheet(
                video = video,
                streamInfo = viewModel.describeStream(),
                stats = liveStats,
                onCycleDecoder = { viewModel.cycleDecoderMode() },
                onCopyReport = {
                    reportScope.launch {
                        val report = viewModel.buildDiagnosticsReport()
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("LNXV diagnostic report", report))
                        Toast.makeText(context, "Report copied. Paste it in the chat.", Toast.LENGTH_LONG).show()
                    }
                },
                onShareReport = {
                    reportScope.launch {
                        val report = viewModel.buildDiagnosticsReport()
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "LNXV diagnostic report")
                            putExtra(Intent.EXTRA_TEXT, report)
                        }
                        context.startActivity(
                            Intent.createChooser(send, "Share report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            )
        }
    }
}
