package com.taikoris.rhythmos

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsSheet(track: Track, model: MusicViewModel, close: () -> Unit) {
    val hasVideo = track.youtubeVideoId != null
    var captionsOnly by rememberSaveable(track.id) { mutableStateOf(false) }
    var attempt by remember(track.id, captionsOnly) { mutableIntStateOf(0) }
    val result by key(track, captionsOnly, attempt) {
        produceState<Result<Lyrics>?>(null) {
            value = runCatching { model.loadLyrics(track, captionsOnly) }.onFailure {
                if (it is CancellationException) throw it
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = close,
        containerColor = Surface,
        sheetGesturesEnabled = false,
        dragHandle = null,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        val artworkColor = rememberArtworkColor(track.artwork)
        Box(
            Modifier.fillMaxWidth().fillMaxHeight(.87f).background(
                Brush.verticalGradient(
                    listOf(artworkColor.copy(alpha = .5f), Surface.copy(alpha = .92f), Surface),
                ),
            ),
        ) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(track, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)))
                    Spacer(Modifier.width(12.dp))
                    Text("Lyrics", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    IconButton(onClick = close) { Icon(Icons.Outlined.Close, "Close lyrics") }
                }
                Text(
                    "${track.title} · ${track.artist}", color = Secondary,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (hasVideo) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        for ((index, label) in listOf("Lyrics", "Captions").withIndex()) {
                            val captionTab = index == 1
                            SegmentedButton(
                                selected = captionsOnly == captionTab, onClick = { captionsOnly = captionTab },
                                shape = SegmentedButtonDefaults.itemShape(index, 2),
                                colors = SegmentedButtonDefaults.colors(
                                    activeContainerColor = Raised, activeContentColor = Amber, activeBorderColor = Amber,
                                    inactiveContainerColor = Surface, inactiveContentColor = Secondary,
                                    inactiveBorderColor = Outline.copy(alpha = .56f),
                                ),
                            ) { Text(label) }
                        }
                    }
                }
            }
            HorizontalDivider(color = Outline.copy(alpha = .28f))
            val loaded = result
            when (val lyrics = loaded?.getOrNull()) {
                is Lyrics.Synced -> key(track.id, lyrics) {
                    TimedLyrics(lyrics.lines, track.id, "LRCLIB", model)
                }
                is Lyrics.Captions -> key(track.id, captionsOnly, lyrics) {
                    val transcript = lyrics.transcript
                    val source = buildList {
                        add("YouTube captions")
                        add(transcript.language)
                        if (transcript.automatic) add("Auto-generated")
                    }.joinToString(" · ")
                    TimedLyrics(transcript.lines, track.id, source, model)
                }
                is Lyrics.Plain -> LazyColumn(
                    Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    overscrollEffect = null,
                ) {
                    item { Text("Plain lyrics", color = Secondary, style = MaterialTheme.typography.labelLarge) }
                    item { Text(lyrics.text, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold), color = Ink.copy(alpha = .88f)) }
                }
                Lyrics.Instrumental -> LyricStatus("Instrumental track")
                Lyrics.Unavailable -> LyricStatus(
                    if (captionsOnly) "No YouTube captions found for this video." else "No lyrics found for this track.",
                ) { attempt++ }
                null -> if (loaded == null) {
                    LyricStatus(if (captionsOnly) "Finding captions…" else "Finding lyrics…")
                } else {
                    val item = if (captionsOnly) "captions" else "lyrics"
                    LyricStatus("Couldn't load $item. Try again.") { attempt++ }
                }
            }
        }
        }
    }
}

@Composable
private fun TimedLyrics(lines: List<LyricLine>, trackId: String, source: String, model: MusicViewModel) {
    val playback = model.playback
    val isCurrent = playback.track?.id == trackId
    var position by remember { mutableLongStateOf(if (isCurrent) model.position() else 0L) }
    LaunchedEffect(isCurrent, playback.playing, playback.buffering, model.positionRevision) {
        if (!isCurrent) return@LaunchedEffect
        do {
            position = model.position()
            if (!playback.playing) break
            delay(50)
        } while (true)
    }
    // User timing adjustment for songs whose source timestamps are off.
    model.lyricsOffsetRevision // recompose when the offset changes
    val offsetMs = model.lyricsOffsetMs(trackId)
    val effectivePosition = position + offsetMs
    val cueIndex = run {
        val found = lines.binarySearchBy(effectivePosition, selector = LyricLine::position)
        if (found >= 0) found else -found - 2
    }
    val activeIndex = run {
        val line = lines.getOrNull(cueIndex)
        if (line != null && (line.endPosition == null || effectivePosition < line.endPosition)) cueIndex else -1
    }
    val list = rememberLazyListState()
    var following by rememberSaveable { mutableStateOf(true) }
    val manualScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) following = false
                return Offset.Zero
            }
        }
    }
    // Manual scrolling pauses following; it resumes on its own after a few seconds.
    LaunchedEffect(following) {
        if (!following) {
            delay(6_000)
            following = true
        }
    }
    LaunchedEffect(cueIndex, following, isCurrent) {
        if (!following || !isCurrent || lines.isEmpty()) return@LaunchedEffect
        val target = cueIndex.coerceAtLeast(0)
        // Keep the current line around the upper third, gliding between lines.
        list.animateScrollToItem(target, -list.layoutInfo.viewportSize.height / 3)
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(source, color = Ink, style = MaterialTheme.typography.labelLarge)
                Text("Tap a line to seek", color = Secondary, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!following) TextButton(onClick = { following = true }) { Text("Follow playback") }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Lyrics timing", color = Secondary,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { model.adjustLyricsOffset(trackId, -500) }) { Text("−0.5s") }
            Text(
                if (offsetMs == 0L) "0.0s"
                else String.format("%+.1fs", offsetMs / 1000f),
                color = Ink, style = MaterialTheme.typography.labelLarge,
            )
            TextButton(onClick = { model.adjustLyricsOffset(trackId, 500) }) { Text("+0.5s") }
        }
        LazyColumn(
            state = list, modifier = Modifier.fillMaxWidth().weight(1f).nestedScroll(manualScroll),
            contentPadding = PaddingValues(top = 24.dp, bottom = 220.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            overscrollEffect = null,
        ) {
            itemsIndexed(lines) { index, line ->
                if (line.text.isBlank()) {
                    val activeBreak = isCurrent && index == activeIndex
                    Text(
                        "♪ ♪ ♪",
                        Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
                            .alpha(if (activeBreak) .9f else .3f),
                        color = if (activeBreak) Amber else Secondary,
                        style = MaterialTheme.typography.titleMedium,
                    )
                } else {
                    val active = isCurrent && index == activeIndex
                    val distance = if (activeIndex < 0) 3 else kotlin.math.abs(index - activeIndex)
                    val targetAlpha = when {
                        !isCurrent -> .85f
                        active -> 1f
                        distance == 1 -> .55f
                        else -> .38f
                    }
                    val lineAlpha by animateFloatAsState(
                        targetAlpha, tween(durationMillis = 350), label = "lyricAlpha",
                    )
                    val lineScale by animateFloatAsState(
                        if (active) 1f else .97f, tween(durationMillis = 350), label = "lyricScale",
                    )
                    val lineColor by animateColorAsState(
                        if (active) Ink else Secondary, tween(durationMillis = 350), label = "lyricColor",
                    )
                    val timestamp = timeLabel(line.position)
                    Text(
                        line.text,
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = isCurrent, onClickLabel = "Seek to $timestamp", role = Role.Button) {
                                val target = (line.position - offsetMs).coerceAtLeast(0)
                                model.seekTo(target)
                                position = target
                                following = true
                            }
                            .semantics { selected = active }
                            .padding(horizontal = 24.dp, vertical = 10.dp)
                            .alpha(lineAlpha)
                            .scale(lineScale),
                        color = lineColor,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontSize = if (active) 27.sp else 24.sp,
                            lineHeight = 34.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricStatus(text: String, retry: (() -> Unit)? = null) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, color = Secondary, style = MaterialTheme.typography.bodyLarge)
            if (retry != null) TextButton(onClick = retry) { Text("Retry") }
        }
    }
}

/**
 * Dominant colour of the album artwork (sampled, saturation-weighted), used
 * for the lyrics gradient. Falls back to the theme accent.
 */
@Composable
internal fun rememberArtworkColor(url: String?): Color {
    val context = LocalContext.current
    var sampled by remember(url) { mutableStateOf<Color?>(null) }
    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        sampled = withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context).data(url)
                    .allowHardware(false).size(96).build()
                val result = ImageLoader(context).execute(request)
                val bitmap = (result as? SuccessResult)?.drawable
                    ?.let { (it as? BitmapDrawable)?.bitmap }
                    ?: return@runCatching null
                dominantColor(bitmap)
            }.getOrNull()
        }
    }
    val target = sampled ?: Amber
    val animated by animateColorAsState(target, tween(durationMillis = 600), label = "artworkColor")
    return animated
}

private fun dominantColor(bitmap: Bitmap): Color? {
    val width = bitmap.width
    val height = bitmap.height
    if (width == 0 || height == 0) return null
    var red = 0.0
    var green = 0.0
    var blue = 0.0
    var weight = 0.0
    val stepX = maxOf(1, width / 24)
    val stepY = maxOf(1, height / 24)
    var y = 0
    while (y < height) {
        var x = 0
        while (x < width) {
            val pixel = bitmap.getPixel(x, y)
            val r = android.graphics.Color.red(pixel)
            val g = android.graphics.Color.green(pixel)
            val b = android.graphics.Color.blue(pixel)
            val saturation = maxOf(r, g, b) - minOf(r, g, b)
            val w = 1.0 + saturation / 32.0
            red += r * w
            green += g * w
            blue += b * w
            weight += w
            x += stepX
        }
        y += stepY
    }
    if (weight == 0.0) return null
    return Color(
        (red / weight).toInt().coerceIn(0, 255),
        (green / weight).toInt().coerceIn(0, 255),
        (blue / weight).toInt().coerceIn(0, 255),
    )
}
