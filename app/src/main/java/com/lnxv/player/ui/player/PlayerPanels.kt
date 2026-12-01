package com.lnxv.player.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import com.lnxv.player.core.design.icons.AspectRatio
import com.lnxv.player.core.design.icons.Audiotrack
import com.lnxv.player.core.design.icons.HighQuality
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import com.lnxv.player.core.design.icons.ContentCopy
import com.lnxv.player.core.design.icons.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import com.lnxv.player.core.design.icons.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lnxv.player.core.design.NeonCyan
import com.lnxv.player.core.design.Typography
import com.lnxv.player.core.design.bouncyClickable
import com.lnxv.player.core.model.AspectRatioMode
import com.lnxv.player.core.model.AudioTrackInfo
import com.lnxv.player.core.model.SubtitleTrackInfo
import com.lnxv.player.core.model.VideoItem

private val PanelTop = Color(0xF2202A3E)
private val PanelBottom = Color(0xF20D121B)
private val RowIdle = Color(0x0DFFFFFF)
private val RowIdleBorder = Color(0x14FFFFFF)

/** Where a panel sits on screen, so the blurred video behind it lines up like real glass. */
private class BackdropGeometry(val screenW: Dp, val screenH: Dp, val originX: Dp, val originY: Dp)

/**
 * Frosted-glass layers: a heavily blurred snapshot of the video (tiny bitmap stretched with
 * bilinear filtering = soft blur on every Android version), a dark tint, and a specular highlight.
 */
@Composable
private fun BoxScope.GlassLayers(backdrop: ImageBitmap?, geometry: BackdropGeometry?) {
    // Premium frosted glass background without stretched low-res video frame artifacts
    Box(
        modifier = Modifier
            .matchParentSize()
            .background(Color(0xF0141822))
    )
    Box(
        modifier = Modifier
            .matchParentSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0x332A3B5C),
                        Color(0x00101726),
                        Color(0x4D0D111A)
                    )
                )
            )
    )
    // specular highlight from the top-left corner
    Box(
        modifier = Modifier
            .matchParentSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0x26FFFFFF), Color.Transparent, Color(0x08FFFFFF))
                )
            )
    )
}

private val GlassBorder = Brush.linearGradient(listOf(Color(0x66FFFFFF), Color(0x14FFFFFF), Color(0x33FFFFFF)))

/**
 * Side panel (landscape) / bottom panel (portrait) drawn INSIDE the player instead of in a separate
 * dialog window: it is scrollable (nothing gets cut off), and it never makes Android bring the
 * system bars back, so fullscreen stays intact.
 */
@Composable
fun BoxScope.PlayerSidePanel(
    visible: Boolean,
    title: String,
    icon: ImageVector,
    onDismiss: () -> Unit,
    backdrop: ImageBitmap? = null,
    /** False keeps the video undimmed behind the panel (tap outside still closes it). */
    dimBackground: Boolean = true,
    /** Portrait: max panel height as a fraction of the screen. Landscape: panel width as a fraction. */
    sizeFraction: Float? = null,
    /** Portrait only: use exactly [sizeFraction] of the screen height instead of wrapping the content. */
    fixedHeight: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    BackHandler(enabled = visible) { onDismiss() }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
        modifier = Modifier.matchParentSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (dimBackground) Color(0x66000000) else Color.Transparent)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )
    }

    BoxWithConstraints(modifier = Modifier.matchParentSize()) {
        val screenW = maxWidth
        val screenH = maxHeight
        val landscape = screenW > screenH
        if (landscape) {
            val panelWidth = if (sizeFraction != null) screenW * sizeFraction else 380.dp.coerceAtMost(screenW * 0.6f)
            val shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp)
            AnimatedVisibility(
                visible = visible,
                enter = slideInHorizontally(
                    animationSpec = com.lnxv.player.core.design.MotionTokens.SpringOffset
                ) { it } + fadeIn(tween(180)),
                exit = slideOutHorizontally(
                    animationSpec = tween(200, easing = com.lnxv.player.core.design.MotionTokens.IosStandardAccelerate)
                ) { it } + fadeOut(tween(160)),
                modifier = Modifier.align(Alignment.CenterEnd)
            ) {
                PanelSurface(
                    modifier = Modifier.fillMaxHeight().width(panelWidth),
                    shape = shape,
                    title = title,
                    icon = icon,
                    onDismiss = onDismiss,
                    backdrop = backdrop,
                    geometry = BackdropGeometry(screenW, screenH, screenW - panelWidth, 0.dp),
                    fillHeight = true,
                    content = content
                )
            }
        } else {
            val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(
                    animationSpec = com.lnxv.player.core.design.MotionTokens.SpringOffset
                ) { it } + fadeIn(tween(180)),
                exit = slideOutVertically(
                    animationSpec = tween(200, easing = com.lnxv.player.core.design.MotionTokens.IosStandardAccelerate)
                ) { it } + fadeOut(tween(160)),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                PanelSurface(
                    modifier = if (fixedHeight && sizeFraction != null) {
                        Modifier.fillMaxWidth().height(screenH * sizeFraction)
                    } else {
                        Modifier.fillMaxWidth().heightIn(max = screenH * (sizeFraction ?: 0.8f))
                    },
                    shape = shape,
                    title = title,
                    icon = icon,
                    onDismiss = onDismiss,
                    backdrop = backdrop,
                    geometry = null,
                    fillHeight = fixedHeight,
                    content = content
                )
            }
        }
    }
}

@Composable
private fun PanelSurface(
    modifier: Modifier,
    shape: Shape,
    title: String,
    icon: ImageVector,
    onDismiss: () -> Unit,
    backdrop: ImageBitmap?,
    geometry: BackdropGeometry?,
    fillHeight: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .border(width = 1.dp, brush = GlassBorder, shape = shape)
            // swallow taps so touching the panel does not dismiss it through the scrim
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
    ) {
        GlassLayers(backdrop = backdrop, geometry = geometry)
        Column(
            modifier = (if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(NeonCyan.copy(alpha = 0.18f))
                        .border(1.dp, NeonCyan.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(imageVector = icon, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(20.dp))
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = title,
                    color = Color.White,
                    style = Typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                com.lnxv.player.core.design.GlassIconButton(
                    icon = Icons.Default.Close,
                    contentDescription = "Close",
                    onClick = onDismiss,
                    tint = Color(0xCCFFFFFF),
                    size = 40.dp
                )
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Color(0x1FFFFFFF)))
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                content = content
            )
        }
    }
}

/** ⋮ menu drawn inside the player (a Popup window would make Android show the system bars again). */
@Composable
fun BoxScope.PlayerOverflowMenu(
    visible: Boolean,
    onDismiss: () -> Unit,
    backdrop: ImageBitmap? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    BackHandler(enabled = visible) { onDismiss() }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(120)),
        exit = fadeOut(tween(120)),
        modifier = Modifier.matchParentSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )
    }

    BoxWithConstraints(modifier = Modifier.matchParentSize()) {
        val screenW = maxWidth
        val screenH = maxHeight
        val menuWidth = 250.dp
        val menuEnd = 12.dp
        val menuTop = 56.dp
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.94f, transformOrigin = TransformOrigin(1f, 0f), animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(tween(90)) + scaleOut(targetScale = 0.94f, transformOrigin = TransformOrigin(1f, 0f), animationSpec = tween(90)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = menuTop, end = menuEnd)
        ) {
            val shape = RoundedCornerShape(22.dp)
            Box(
                modifier = Modifier
                    .width(menuWidth)
                    .heightIn(max = screenH - menuTop - 16.dp)
                    .clip(shape)
                    .background(Color(0xE61C2028))
                    .border(width = 1.dp, brush = GlassBorder, shape = shape)
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
fun PlayerMenuItem(text: @Composable () -> Unit, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .bouncyClickable(0.98f) { onClick() }
            .padding(horizontal = 18.dp, vertical = 13.dp)
    ) {
        CompositionLocalProvider(
            LocalContentColor provides Color.White,
            LocalTextStyle provides LocalTextStyle.current.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium)
        ) {
            text()
        }
    }
}

@Composable
fun PanelOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    subtitle: String? = null
) {
    val bg by animateColorAsState(
        targetValue = if (selected) NeonCyan.copy(alpha = 0.16f) else RowIdle,
        animationSpec = tween(180),
        label = "option_bg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) NeonCyan.copy(alpha = 0.6f) else RowIdleBorder,
        animationSpec = tween(180),
        label = "option_border"
    )
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .bouncyClickable(0.98f) { onClick() }
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) NeonCyan else Color(0xB3FFFFFF),
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = if (selected) NeonCyan else Color.White,
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(text = subtitle, color = Color(0x80FFFFFF), fontSize = 12.sp)
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = NeonCyan,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Panel contents (titles are drawn by PlayerSidePanel)
// ---------------------------------------------------------------------------------------------

@Composable
fun SpeedBottomSheet(
    currentSpeed: Float,
    onSpeedSelected: (Float) -> Unit
) {
    val presets = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 3.0f, 4.0f)
    Text(
        text = "%.2fx".format(currentSpeed),
        color = NeonCyan,
        fontSize = 34.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 10.dp)
    )
    presets.chunked(4).forEach { rowSpeeds ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            rowSpeeds.forEach { speed ->
                SpeedChip(
                    speed = speed,
                    isSelected = currentSpeed == speed,
                    onClick = { onSpeedSelected(speed) },
                    modifier = Modifier.weight(1f)
                )
            }
            repeat(4 - rowSpeeds.size) { Spacer(modifier = Modifier.weight(1f)) }
        }
    }
}

@Composable
fun SpeedChip(speed: Float, isSelected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bg by animateColorAsState(
        targetValue = if (isSelected) NeonCyan else RowIdle,
        animationSpec = tween(180),
        label = "speed_chip_bg"
    )
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .bouncyClickable(0.95f) { onClick() }
            .clip(shape)
            .background(bg)
            .border(1.dp, if (isSelected) Color.Transparent else RowIdleBorder, shape)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "${speed}x",
            color = if (isSelected) Color.Black else Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun AspectRatioBottomSheet(
    currentMode: AspectRatioMode,
    onModeSelected: (AspectRatioMode) -> Unit
) {
    AspectRatioMode.values().forEach { mode ->
        PanelOptionRow(
            label = mode.displayName,
            selected = mode == currentMode,
            icon = Icons.Default.AspectRatio,
            onClick = { onModeSelected(mode) }
        )
    }
}

@Composable
fun VideoQualityBottomSheet(
    qualities: List<com.lnxv.player.core.model.VideoQualityInfo>,
    onQualitySelected: (com.lnxv.player.core.model.VideoQualityInfo) -> Unit
) {
    if (qualities.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp, horizontal = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Default.HighQuality,
                    contentDescription = null,
                    tint = Color(0x66FFFFFF),
                    modifier = Modifier.size(40.dp)
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Standard Quality",
                    color = Color(0xB3FFFFFF),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Single progressive stream in use.",
                    color = Color(0x80FFFFFF),
                    fontSize = 12.sp
                )
            }
        }
    } else {
        qualities.forEach { q ->
            PanelOptionRow(
                label = q.label,
                selected = q.isSelected,
                icon = Icons.Default.HighQuality,
                onClick = { onQualitySelected(q) }
            )
        }
    }
}

@Composable
fun AudioTrackBottomSheet(
    tracks: List<AudioTrackInfo>,
    onTrackSelected: (AudioTrackInfo) -> Unit
) {
    if (tracks.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp, horizontal = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Default.Audiotrack,
                    contentDescription = null,
                    tint = Color(0x66FFFFFF),
                    modifier = Modifier.size(40.dp)
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "No alternate audio tracks available",
                    color = Color(0xB3FFFFFF),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "This video contains only the primary audio stream.",
                    color = Color(0x80FFFFFF),
                    fontSize = 12.sp
                )
            }
        }
    } else {
        val audioLabels = uniqueLabels(tracks.map { it.label })
        tracks.forEachIndexed { index, track ->
            PanelOptionRow(
                label = audioLabels[index],
                selected = track.isSelected,
                icon = Icons.Default.Audiotrack,
                onClick = { onTrackSelected(track) }
            )
        }
    }
}

/** Several embedded tracks often share one title ("(Movies4u.Foo)." twice); number repeats so they can be told apart. */
internal fun uniqueLabels(labels: List<String>): List<String> {
    val total = labels.groupingBy { it }.eachCount()
    val seen = HashMap<String, Int>()
    return labels.map { l ->
        if ((total[l] ?: 0) <= 1) l else {
            val n = (seen[l] ?: 0) + 1
            seen[l] = n
            "$l ($n)"
        }
    }
}

@Composable
fun SubtitleBottomSheet(
    tracks: List<SubtitleTrackInfo>,
    onTrackSelected: (SubtitleTrackInfo?) -> Unit,
    onLoadFile: () -> Unit,
    delayMs: Long,
    canDelay: Boolean,
    onDelayChange: (Long) -> Unit,
    encoding: String = "AUTO",
    onEncodingChange: (String) -> Unit = {},
    onSearchOnline: (() -> Unit)? = null
) {
    PanelOptionRow(
        label = "Off",
        selected = tracks.none { it.isSelected },
        icon = Icons.Default.Subtitles,
        onClick = { onTrackSelected(null) }
    )
    val subtitleLabels = uniqueLabels(tracks.map { it.label })
    tracks.forEachIndexed { index, track ->
        PanelOptionRow(
            label = subtitleLabels[index],
            selected = track.isSelected,
            icon = Icons.Default.Subtitles,
            onClick = { onTrackSelected(track) }
        )
    }
    PanelOptionRow(
        label = "Load subtitle file…",
        subtitle = ".srt .vtt .ass .ssa .ttml",
        selected = false,
        icon = Icons.Default.FolderOpen,
        onClick = onLoadFile
    )
    if (onSearchOnline != null) {
        PanelOptionRow(
            label = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.online_subs_open),
            subtitle = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.online_subs_open_summary),
            selected = false,
            icon = Icons.Default.Subtitles,
            onClick = onSearchOnline
        )
    }
    if (canDelay) {
        Spacer(modifier = Modifier.height(8.dp))
        val shape = RoundedCornerShape(16.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(RowIdle)
                .border(1.dp, RowIdleBorder, shape)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            // Label and value share one line; the four step buttons get their own full-width row of equal cells.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Subtitle delay", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(
                    text = (if (delayMs >= 0) "+" else "-") + "%.1f".format(kotlin.math.abs(delayMs) / 1000f) + " s",
                    color = NeonCyan,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DelayStepButton(label = "− 0.5s", modifier = Modifier.weight(1f), onClick = { onDelayChange(-500L) })
                DelayStepButton(label = "− 0.1s", modifier = Modifier.weight(1f), onClick = { onDelayChange(-100L) })
                DelayStepButton(label = "+ 0.1s", modifier = Modifier.weight(1f), onClick = { onDelayChange(100L) })
                DelayStepButton(label = "+ 0.5s", modifier = Modifier.weight(1f), onClick = { onDelayChange(500L) })
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.subs_encoding),
            color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium
        )
        Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState())) {
            com.lnxv.player.core.subtitle.SubtitleEncoding.CHOICES.forEach { name ->
                com.lnxv.player.core.design.GlassFilterChip(
                    selected = name == encoding,
                    label = if (name == "AUTO") androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.subs_encoding_auto) else name,
                    onClick = { onEncodingChange(name) }
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
        }
        Text(
            androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.subs_encoding_hint),
            color = Color(0x80FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp)
        )
        Text(
            text = "Applies to the loaded external file; playback position is kept.",
            color = Color(0x80FFFFFF),
            fontSize = 11.sp,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

@Composable
private fun DelayStepButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .bouncyClickable(0.94f) { onClick() }
            .clip(RoundedCornerShape(12.dp))
            .background(NeonCyan.copy(alpha = 0.18f))
            .padding(horizontal = 6.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = NeonCyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun PropertiesBottomSheet(
    video: VideoItem,
    streamInfo: List<Pair<String, String>>,
    stats: com.lnxv.player.core.model.PlayerStats,
    onCycleDecoder: () -> Unit,
    onCopyReport: () -> Unit,
    onShareReport: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(RowIdle)
            .border(1.dp, RowIdleBorder, shape)
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        PropertyRow(label = "Title", value = video.title)
        PropertyRow(label = "Resolution", value = "${video.width} x ${video.height} (${video.resolutionLabel})")
        PropertyRow(label = "Duration", value = video.durationFormatted)
        PropertyRow(label = "File Size", value = video.sizeFormatted)
        PropertyRow(label = "Mime Type", value = video.mimeType)
        PropertyRow(label = "Path", value = video.path)
        streamInfo.forEach { (label, value) -> PropertyRow(label = label, value = value) }
    }
    Spacer(modifier = Modifier.height(10.dp))
    Text(
        text = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.stats_header),
        color = Color.White.copy(alpha = 0.6f),
        fontSize = 12.sp,
        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(RowIdle)
            .border(1.dp, RowIdleBorder, shape)
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        val na = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.stats_na)
        val hw = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.stats_hw)
        val sw = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.stats_sw)
        fun kind(isSoftware: Boolean?) = when (isSoftware) { true -> sw; false -> hw; null -> na }
        PropertyRow("Video decoder", (stats.videoDecoder ?: na) + " [" + kind(stats.videoIsSoftware) + "]")
        PropertyRow("Video codec", stats.videoCodec ?: na)
        PropertyRow("Resolution / fps", if (stats.width > 0) "${stats.width}x${stats.height}" + (if (stats.frameRate > 0f) " @ " + "%.2f".format(stats.frameRate) else "") else na)
        PropertyRow("Video bitrate", if (stats.videoBitrateBps > 0) "%.2f Mbps".format(stats.videoBitrateBps / 1_000_000f) else na)
        PropertyRow("Dropped frames", stats.droppedFrames.toString())
        PropertyRow("Audio decoder", (stats.audioDecoder ?: na) + " [" + kind(stats.audioIsSoftware) + "]")
        PropertyRow("Audio codec", stats.audioCodec ?: na)
        PropertyRow("Buffered ahead", "%.1f s".format(stats.bufferedAheadMs / 1000f))
        if (stats.softwareFallbackUsed) {
            PropertyRow("Decoder fallback", androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.stats_fallback_used))
        }
    }
    Spacer(modifier = Modifier.height(10.dp))
    PanelOptionRow(
        label = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.settings_decoder_title) + ": " + stats.decoderMode.displayName,
        subtitle = androidx.compose.ui.res.stringResource(com.lnxv.player.R.string.decoder_tap_cycle),
        selected = false,
        icon = Icons.Default.Info,
        onClick = onCycleDecoder
    )
    PanelOptionRow(
        label = "Copy diagnostic report",
        subtitle = "Paste it in the chat to get help",
        selected = false,
        icon = Icons.Default.ContentCopy,
        onClick = onCopyReport
    )
    PanelOptionRow(
        label = "Share diagnostic report",
        selected = false,
        icon = Icons.Default.Share,
        onClick = onShareReport
    )
}

@Composable
fun PropertyRow(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Text(label, color = Color(0x80FFFFFF), fontSize = 12.sp)
        Text(
            text = value,
            color = Color.White,
            fontSize = 14.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}
