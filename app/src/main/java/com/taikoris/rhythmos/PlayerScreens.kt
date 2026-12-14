@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.RepeatOne
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.media3.common.Player
import androidx.media3.exoplayer.offline.Download
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable
internal fun MiniPlayer(
    track: Track,
    model: MusicViewModel,
    open: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback = model.playback
    var progress by remember(track.id) { mutableFloatStateOf(0f) }
    LaunchedEffect(track.id, playback.playing, playback.buffering, model.positionRevision) {
        do {
            val duration = model.duration()
            progress = if (duration > 0) (model.position().toFloat() / duration).coerceIn(0f, 1f) else 0f
            if (!playback.playing && !playback.buffering) break
            delay(450)
        } while (true)
    }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Raised)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).heightIn(min = 60.dp)
                    .clickable(onClickLabel = "Open Now Playing", role = Role.Button, onClick = open)
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Artwork(track, Modifier.size(43.dp).clip(RoundedCornerShape(7.dp)))
                Column(Modifier.weight(1f)) {
                    Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        playback.error ?: track.artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (playback.error == null) Secondary else MaterialTheme.colorScheme.error,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = model::toggle) {
                if (playback.buffering) {
                    CircularProgressIndicator(
                        Modifier.size(20.dp).semantics { contentDescription = "Buffering audio. Tap to pause" },
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(playbackIcon(playback), playbackLabel(playback), tint = Amber)
                }
            }
        }
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().height(2.dp),
            color = Amber,
            trackColor = Outline.copy(alpha = .23f),
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }
}

@Composable
internal fun NowPlaying(
    track: Track,
    model: MusicViewModel,
    close: () -> Unit,
    queue: () -> Unit,
    timer: () -> Unit,
    lyrics: () -> Unit,
    actions: () -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier.background(Brush.verticalGradient(listOf(Raised, Background), endY = 850f))
            .padding(horizontal = 20.dp),
    ) {
        val watching = model.watchingVideo && track.localUri == null
        val artworkAspect = if (watching) 16f / 9f else 1f
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = close) { Icon(Icons.Outlined.ExpandMore, "Close Now Playing") }
            Text(
                "Now playing", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row {
                IconButton(onClick = timer) {
                    val active = model.sleepDeadline > 0
                    Icon(
                        Icons.Outlined.Timer, if (active) "Sleep timer active" else "Sleep timer",
                        tint = if (active) Amber else Secondary,
                    )
                }
                IconButton(onClick = actions) { Icon(Icons.Outlined.MoreHoriz, "Options for ${track.title}") }
            }
        }
        if (track.localUri == null) {
            SingleChoiceSegmentedButtonRow(
                Modifier.align(Alignment.CenterHorizontally).widthIn(max = 320.dp)
                    .fillMaxWidth().padding(bottom = 12.dp),
            ) {
                for (index in 0..1) {
                    val video = index == 1
                    SegmentedButton(
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                        onClick = { model.selectVideo(video) },
                        selected = watching == video,
                        icon = { Icon(if (video) Icons.Outlined.Videocam else Icons.Outlined.Headphones, null) },
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = Amber, activeContentColor = OnAmber,
                            activeBorderColor = Amber, inactiveContainerColor = Surface,
                            inactiveContentColor = Ink, inactiveBorderColor = Outline.copy(alpha = .56f),
                        ),
                    ) { Text(if (video) "Video" else "Audio") }
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            if (maxWidth >= 540.dp && maxHeight < 500.dp) {
                Row(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlaybackArtwork(
                        track, model,
                        Modifier.weight(0.8f).aspectRatio(artworkAspect).clip(RoundedCornerShape(20.dp)),
                    )
                    PlayingControls(track, model, queue, lyrics, Modifier.weight(1f))
                }
            } else {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(top = 8.dp, bottom = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PlaybackArtwork(
                        track, model,
                        Modifier.widthIn(max = if (watching) 640.dp else 380.dp)
                            .fillMaxWidth().aspectRatio(artworkAspect)
                            .clip(RoundedCornerShape(20.dp)),
                    )
                    Spacer(Modifier.height(10.dp))
                    SaReGaMaBars(model.playback.playing, Modifier.widthIn(max = 380.dp).fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    PlayingControls(track, model, queue, lyrics, Modifier.widthIn(max = 460.dp).fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun PlaybackArtwork(track: Track, model: MusicViewModel, modifier: Modifier) {
    if (model.watchingVideo && track.localUri == null && model.playback.error == null) {
        VideoSurface(track, model, modifier)
    } else {
        Artwork(track, modifier, hd = true)
    }
}

@Composable
private fun PlayingControls(
    track: Track,
    model: MusicViewModel,
    queue: () -> Unit,
    lyrics: () -> Unit,
    modifier: Modifier,
) {
    val playback = model.playback
    val favorite = model.favorites.any { it.id == track.id }
    var position by remember(track.id) { mutableLongStateOf(model.position()) }
    var duration by remember(track.id) { mutableLongStateOf(model.duration()) }
    var seeking by remember(track.id) { mutableStateOf(false) }
    var seekFraction by remember(track.id) { mutableFloatStateOf(0f) }
    var speedOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(track.id, playback.playing, playback.buffering, model.positionRevision) {
        do {
            position = model.position()
            duration = model.duration()
            if (!playback.playing && !playback.buffering) break
            delay(320)
        } while (true)
    }
    val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(track.title, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(track.artist, style = MaterialTheme.typography.bodyLarge, color = Secondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { model.toggleFavorite(track) }) {
                Icon(
                    if (favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    if (favorite) "Remove from liked" else "Add to liked",
                    tint = if (favorite) Amber else Secondary,
                )
            }
        }
        playback.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
        }
        Slider(
            value = if (seeking) seekFraction else progress,
            onValueChange = { seeking = true; seekFraction = it },
            onValueChangeFinished = {
                val target = (seekFraction * duration).toLong()
                model.seekTo(target)
                position = target
                seeking = false
            },
            enabled = duration > 0,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Playback position" },
            colors = SliderDefaults.colors(
                thumbColor = Amber,
                activeTrackColor = Amber,
                inactiveTrackColor = Outline.copy(alpha = .33f),
            ),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(timeLabel(if (seeking) (seekFraction * duration).toLong() else position), style = MaterialTheme.typography.bodySmall, color = Secondary)
            Text(timeLabel(duration), style = MaterialTheme.typography.bodySmall, color = Secondary)
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val repeatMode = when (playback.repeat) {
                Player.REPEAT_MODE_ALL -> "Repeat all"
                Player.REPEAT_MODE_ONE -> "Repeat one"
                else -> "Repeat off"
            }
            IconButton(onClick = model::cycleRepeat) {
                Icon(
                    if (playback.repeat == Player.REPEAT_MODE_ONE) Icons.Outlined.RepeatOne else Icons.Outlined.Repeat,
                    repeatMode, tint = if (playback.repeat == Player.REPEAT_MODE_OFF) Secondary else Amber,
                )
            }
            IconButton(onClick = model::previous, enabled = playback.canGoBack) {
                Icon(Icons.Outlined.SkipPrevious, "Previous song", Modifier.size(29.dp))
            }
            FilledIconButton(
                onClick = model::toggle, modifier = Modifier.size(62.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Amber, contentColor = OnAmber),
            ) {
                if (playback.buffering) {
                    CircularProgressIndicator(
                        Modifier.size(27.dp).semantics { contentDescription = "Buffering. Tap to pause" },
                        color = OnAmber, strokeWidth = 2.dp,
                    )
                } else {
                    Icon(playbackIcon(playback), playbackLabel(playback), Modifier.size(34.dp))
                }
            }
            IconButton(onClick = model::next, enabled = playback.canGoForward) {
                Icon(Icons.Outlined.SkipNext, "Next song", Modifier.size(29.dp))
            }
            IconButton(onClick = queue) { Icon(Icons.AutoMirrored.Outlined.QueueMusic, "Play queue", tint = Secondary) }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            TextButton(onClick = lyrics, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Outlined.Lyrics, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Lyrics")
            }
            TextButton(onClick = { speedOpen = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Speed ${speedLabel(playback.speed)}")
            }
        }
        val upNext = playback.queue.filter { it.index > playback.queueIndex }.take(3)
        if (upNext.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Raised)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text("Up next", style = MaterialTheme.typography.titleSmall, color = Amber)
                upNext.forEach { entry ->
                    Row(
                        Modifier.fillMaxWidth().clickable { model.jumpTo(entry.key) }
                            .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Artwork(entry.track, Modifier.size(42.dp).clip(RoundedCornerShape(8.dp)))
                        Column(Modifier.weight(1f)) {
                            Text(entry.track.title, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(entry.track.artist, style = MaterialTheme.typography.bodySmall,
                                color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Filled.PlayArrow, "Play next song", tint = Secondary, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
    if (speedOpen) {
        PlaybackSpeedDialog(playback.speed, { speedOpen = false }) {
            model.setPlaybackSpeed(it)
            speedOpen = false
        }
    }
}

@Composable
private fun PlaybackSpeedDialog(current: Float, close: () -> Unit, select: (Float) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Playback speed") },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                for (speed in PLAYBACK_SPEEDS) {
                    val selected = speed == current
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected, role = Role.RadioButton, onClick = { select(speed) })
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected, onClick = null)
                        Text(if (speed == 1f) "1× (Normal)" else speedLabel(speed), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}

private fun speedLabel(speed: Float) = "${speed.toString().removeSuffix(".0")}×"

private fun playbackIcon(state: Playback) = when {
    state.error != null -> Icons.Outlined.Refresh
    state.playing -> Icons.Filled.Pause
    else -> Icons.Filled.PlayArrow
}

private fun playbackLabel(state: Playback) = when {
    state.error != null -> "Retry playback"
    state.playing -> "Pause"
    else -> "Play"
}

internal fun timeLabel(milliseconds: Long): String {
    val seconds = milliseconds / 1_000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrackActions(
    track: Track,
    favorite: Boolean,
    download: OfflineTrack?,
    close: () -> Unit,
    onFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onWatch: (() -> Unit)?,
    onSettings: (() -> Unit)?,
    onAddToPlaylist: () -> Unit,
    onRemoveFromPlaylist: (() -> Unit)?,
    onDownload: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: () -> Unit,
    onPublishDownload: () -> Unit,
    onRadio: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Surface,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(track, Modifier.size(50.dp).clip(RoundedCornerShape(7.dp)))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (track.localUri == null) {
                when (download?.state) {
                    null -> SheetAction(Icons.Outlined.Download, if (track.isVideo) "Download audio" else "Download") {
                        close()
                        onDownload()
                    }
                    Download.STATE_FAILED -> SheetAction(Icons.Outlined.Refresh, "Retry download") { close(); onDownload() }
                    Download.STATE_COMPLETED -> {
                        if (!download.published) {
                            SheetAction(Icons.Outlined.Download, "Save to Downloads") { close(); onPublishDownload() }
                        }
                        SheetAction(Icons.Outlined.DeleteOutline, "Remove download") { close(); onRemove() }
                    }
                    Download.STATE_REMOVING -> Text(
                        "Removing download", color = Secondary, modifier = Modifier.padding(20.dp),
                    )
                    else -> {
                        if (download.state == Download.STATE_STOPPED) {
                            SheetAction(Icons.Filled.PlayArrow, "Resume download") { close(); onResumeDownload() }
                        } else {
                            SheetAction(Icons.Filled.Pause, "Pause download") { close(); onPauseDownload() }
                        }
                        SheetAction(Icons.Outlined.DeleteOutline, "Cancel download") { close(); onRemove() }
                    }
                }
            }
            SheetAction(Icons.AutoMirrored.Outlined.PlaylistPlay, "Play next") { close(); onPlayNext() }
            SheetAction(Icons.AutoMirrored.Outlined.QueueMusic, "Add to queue") { close(); onAddToQueue() }
            if (onRadio != null) SheetAction(Icons.Outlined.Radio, "Start song radio") { close(); onRadio() }
            if (onWatch != null) {
                SheetAction(Icons.Outlined.Videocam, "Watch video") { close(); onWatch() }
            }
            if (onSettings != null) {
                SheetAction(Icons.Outlined.Tune, "Playback settings") { close(); onSettings() }
            }
            SheetAction(
                if (favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                if (favorite) "Remove from liked" else "Add to liked",
            ) { close(); onFavorite() }
            SheetAction(Icons.AutoMirrored.Outlined.PlaylistAdd, "Add to playlist") { close(); onAddToPlaylist() }
            if (onRemoveFromPlaylist != null) {
                SheetAction(Icons.Outlined.DeleteOutline, "Remove from playlist") { close(); onRemoveFromPlaylist() }
            }
        }
    }
}

@Composable
internal fun SheetAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { Icon(icon, contentDescription = null, tint = Amber) },
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueSheet(
    playback: Playback,
    close: () -> Unit,
    shuffle: () -> Unit,
    remove: (String) -> Unit,
    clearPlayed: () -> Unit,
    move: (String, String) -> Unit,
    save: () -> Unit,
    select: (String) -> Unit,
) {
    val list = rememberLazyListState()
    val entries by rememberUpdatedState(playback.queue)
    val moveItem by rememberUpdatedState(move)
    val drag = remember(list) { QueueDrag(list, { entries }) { key, target -> moveItem(key, target) } }
    val edge = with(LocalDensity.current) { 56.dp.toPx() }
    LaunchedEffect(playback.queue, playback.queueIndex) { drag.cancel() }
    LaunchedEffect(drag.key) {
        while (drag.key != null) {
            val remaining = list.layoutInfo.viewportSize.height - drag.center
            val step = when {
                drag.center < edge -> (drag.center - edge) * .2f
                remaining < edge -> (edge - remaining) * .2f
                else -> 0f
            }.coerceIn(-24f, 24f)
            if (step != 0f && list.scrollBy(step) != 0f) drag.advance(0f)
            delay(16)
        }
    }
    ModalBottomSheet(
        onDismissRequest = close, containerColor = Surface, sheetGesturesEnabled = false,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), dragHandle = null,
    ) {
        LaunchedEffect(Unit) {
            val current = playback.queue.indexOfFirst { it.index == playback.queueIndex }
            if (current > 3) list.scrollToItem(current - 2)
        }
        Column(Modifier.fillMaxWidth().heightIn(max = 560.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Play queue", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = close) { Icon(Icons.Outlined.Close, "Close queue") }
            }
            FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (playback.queue.count { it.index > playback.queueIndex } > 1) {
                    TextButton(onClick = shuffle) { Text("Shuffle upcoming") }
                }
                if (playback.queueIndex > 0) {
                    TextButton(onClick = clearPlayed) { Text("Clear played") }
                }
                if (playback.queue.isNotEmpty()) {
                    TextButton(onClick = save) { Text("Save as playlist") }
                }
            }
            HorizontalDivider(color = Outline.copy(alpha = .28f))
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = list, overscrollEffect = null) {
                items(drag.preview ?: playback.queue, key = QueueEntry::key) { item ->
                    val track = item.track
                    val current = item.index == playback.queueIndex
                    val lifted = drag.key == item.key
                    val holdToMove = if (current) Modifier else Modifier.pointerInput(item.key) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { drag.start(item.key) }, onDragEnd = drag::drop, onDragCancel = drag::cancel,
                        ) { change, delta ->
                            change.consume()
                            drag.advance(delta.y)
                        }
                    }
                    ListItem(
                        headlineContent = { Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            val description = when {
                                current -> "Now playing"
                                item.index < playback.queueIndex -> "Played · ${track.artist}"
                                else -> track.artist
                            }
                            Text(description, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        leadingContent = { Artwork(track, Modifier.size(45.dp).clip(RoundedCornerShape(7.dp))) },
                        trailingContent = if (!current) {
                            {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    QueueMoveHandle(item, playback.queue, drag, move)
                                    IconButton(onClick = { remove(item.key) }) {
                                        Icon(Icons.Outlined.DeleteOutline, "Remove ${track.title} from queue")
                                    }
                                }
                            }
                        } else null,
                        modifier = (if (lifted) Modifier.zIndex(1f).graphicsLayer { translationY = drag.translation(item.key) }
                            else Modifier.animateItem()).then(holdToMove)
                            .clickable(onClickLabel = "Play", role = Role.Button, onClick = { select(item.key) }),
                        colors = ListItemDefaults.colors(containerColor = if (current || lifted) Raised else Surface),
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueMoveHandle(item: QueueEntry, entries: List<QueueEntry>, drag: QueueDrag, move: (String, String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.pointerInput(item.key) {
                detectVerticalDragGestures(
                    onDragStart = { drag.start(item.key) }, onDragEnd = drag::drop, onDragCancel = drag::cancel,
                ) { change, delta ->
                    change.consume()
                    drag.advance(delta)
                }
            },
        ) {
            Icon(Icons.Outlined.DragHandle, "Reorder ${item.track.title}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val index = entries.indexOfFirst { it.key == item.key }
            entries.getOrNull(index - 1)?.let { previous ->
                DropdownMenuItem(text = { Text("Move up") }, onClick = {
                    move(item.key, previous.key)
                    open = false
                })
            }
            entries.getOrNull(index + 1)?.let { next ->
                DropdownMenuItem(text = { Text("Move down") }, onClick = {
                    move(item.key, next.key)
                    open = false
                })
            }
        }
    }
}

private class QueueDrag(
    private val list: LazyListState,
    private val entries: () -> List<QueueEntry>,
    private val move: (String, String) -> Unit,
) {
    var key by mutableStateOf<String?>(null)
        private set
    var center by mutableFloatStateOf(0f)
        private set
    var preview by mutableStateOf<List<QueueEntry>?>(null)
        private set
    private var lastTarget: String? = null

    fun start(id: String) {
        val position = rowCenter(id) ?: return
        if (key != null) return
        center = position
        key = id
        preview = entries()
        lastTarget = null
    }

    fun advance(delta: Float) {
        val id = key ?: return
        center += delta
        val layout = list.layoutInfo
        val target = layout.visibleItemsInfo
            .minByOrNull { abs(it.offset - layout.viewportStartOffset + it.size / 2f - center) }
            ?.key as? String ?: return
        val order = preview ?: return
        if (target != id && target != lastTarget) {
            val from = order.indexOfFirst { it.key == id }
            val to = order.indexOfFirst { it.key == target }
            if (from >= 0 && to >= 0) preview = order.toMutableList().apply { add(to, removeAt(from)) }
        }
        lastTarget = target
    }

    fun translation(id: String) = rowCenter(id)?.let { center - it } ?: 0f

    private fun rowCenter(id: String): Float? {
        val layout = list.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.key == id } ?: return null
        return row.offset - layout.viewportStartOffset + row.size / 2f
    }

    fun drop() {
        val id = key ?: return
        val index = preview?.indexOfFirst { it.key == id } ?: -1
        val destination = entries().getOrNull(index)?.key
        cancel()
        if (destination != null && destination != id) move(id, destination)
    }

    fun cancel() {
        key = null
        preview = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SleepTimerSheet(deadline: Long, close: () -> Unit, start: (Int) -> Unit, cancel: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("30") }
    val minutes = input.toIntOrNull()
    var remaining by remember(deadline) { mutableLongStateOf(deadline - SystemClock.elapsedRealtime()) }
    LaunchedEffect(deadline) {
        while (remaining > 0) {
            delay(minOf(1_000, remaining))
            remaining = deadline - SystemClock.elapsedRealtime()
        }
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = Surface) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Sleep timer", style = MaterialTheme.typography.headlineSmall)
            Text(
                if (remaining > 0) "Pauses in ${timeLabel(remaining + 999)}"
                else "Automatically pause playback after a set time.",
                color = Secondary,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (preset in listOf(15, 30, 60)) {
                    FilterChip(minutes == preset, { input = preset.toString() }, { Text("$preset min") })
                }
            }
            OutlinedTextField(
                value = input,
                onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) input = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Minutes") },
                supportingText = { Text("1 to 180 minutes") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = minutes != null && minutes in 1..180,
                    onClick = {
                        if (minutes != null) start(minutes)
                        close()
                    },
                ) { Text(if (remaining > 0) "Restart timer" else "Start timer") }
                if (remaining > 0) {
                    TextButton(onClick = { cancel(); close() }) { Text("Cancel timer") }
                }
            }
        }
    }
}


@Composable
private fun SaReGaMaBars(playing: Boolean, modifier: Modifier = Modifier) {
    val notes = listOf("সা", "রে", "গা", "মা", "পা", "ধা", "নি", "সা")
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing) {
        while (playing) { delay(140); tick++ }
    }
    Row(
        modifier.height(44.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Bottom,
    ) {
        notes.forEachIndexed { index, note ->
            val wave = if (playing) {
                val phase = (tick + index * 2) % 8
                listOf(0.35f, 0.65f, 1f, 0.8f, 0.5f, 0.9f, 0.6f, 0.4f)[phase.toInt()]
            } else 0.25f
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                Box(
                    Modifier.width(14.dp).fillMaxHeight(wave)
                        .background(
                            Brush.verticalGradient(listOf(Amber, Amber.copy(alpha = .35f))),
                            RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp),
                        ),
                )
                Text(note, style = MaterialTheme.typography.labelSmall, color = Secondary)
            }
        }
    }
}
