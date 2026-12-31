@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.offline.Download
import coil.compose.AsyncImage

internal val PagePadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 20.dp)
private val Moods = listOf("Lo-fi", "Indie", "Bangla", "Focus")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiscoverScreen(
    model: MusicViewModel,
    actions: (Track) -> Unit,
    browse: (String) -> Unit,
    search: () -> Unit,
    modifier: Modifier,
) {
    val recent = model.recent
    val shelves = model.discoverShelves
    val feature = shelves.firstOrNull { shelf ->
        shelf.title.contains("release", ignoreCase = true) || shelf.title.contains("album", ignoreCase = true)
    }?.items?.filterIsInstance<CatalogGroup>()?.firstOrNull { it.artwork != null }
    LaunchedEffect(Unit) { model.loadDiscover() }
    LaunchedEffect(recent, model.favorites) { model.updateRecommendations() }
    PullToRefreshBox(
        isRefreshing = model.discoverBusy,
        onRefresh = model::refreshDiscover,
        modifier = modifier,
    ) {
        DiscoverFeed(model, actions, browse, search, feature)
    }
}

@Composable
private fun DiscoverFeed(
    model: MusicViewModel,
    actions: (Track) -> Unit,
    browse: (String) -> Unit,
    search: () -> Unit,
    feature: CatalogGroup?,
) {
    val recent = model.recent
    val shelves = model.discoverShelves
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PagePadding) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.Image(
                        painterResource(R.drawable.ic_rhythmos), null,
                        modifier = Modifier.size(35.dp).clip(CircleShape),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Rhythmos", style = MaterialTheme.typography.titleLarge, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Row {
                    IconButton(onClick = search) { Icon(Icons.Outlined.Search, "Search music") }
                    IconButton(onClick = model::refreshDiscover) { Icon(Icons.Outlined.Refresh, "Refresh Discover") }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(homeGreeting(), style = MaterialTheme.typography.displaySmall)
            Text(
                homeSubtitle(model),
                style = MaterialTheme.typography.bodyMedium, color = Secondary,
            )
            Spacer(Modifier.height(12.dp))
            if (feature != null) {
                FeaturedAlbum(feature) { model.openGroup(feature) }
                Spacer(Modifier.height(14.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (mood in Moods) MoodChip(mood) { browse(moodSearch(mood)) }
            }
        }
        if (model.dailyMix.isNotEmpty()) {
            item("daily-mix") {
                CatalogShelfRow(CatalogShelf("Daily Mix · Made for you", model.dailyMix), model)
            }
        }
        if (model.recommendations.isNotEmpty()) {
            val because = model.topArtist?.let { "Because you listened to $it" } ?: "For you"
            item("recommendations") { CatalogShelfRow(CatalogShelf(because, model.recommendations), model) }
        }
        itemsIndexed(shelves, key = { index, shelf -> "$index-${shelf.title}" }) { _, shelf ->
            CatalogShelfRow(shelf, model)
        }
        item {
            when {
                model.discoverBusy -> CatalogLoading("Loading YouTube Music")
                model.discoverError -> TextButton(onClick = model::refreshDiscover) {
                    Text("Retry Discover")
                }
            }
        }
        if (recent.isNotEmpty()) {
            item { Text("Jump back in", style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(top = 18.dp, bottom = 8.dp)) }
            itemsIndexed(recent, key = { _, track -> track.id }) { index, track ->
                TrackRow(track, { model.play(recent, index) }, { actions(track) })
            }
        } else if (shelves.isEmpty() && !model.discoverBusy) {
            item { FeaturedMix { model.play(nightDrive) } }
            itemsIndexed(nightDrive, key = { _, track -> track.id }) { index, track ->
                TrackRow(track, { model.play(nightDrive, index) }, { actions(track) })
            }
        }
    }
}

@Composable
private fun FeaturedAlbum(album: CatalogGroup, open: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(Brush.horizontalGradient(listOf(Raised, Surface)))
            .clickable(onClickLabel = "Open album", role = Role.Button, onClick = open)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Artwork(album.artwork, Modifier.size(98.dp).clip(RoundedCornerShape(10.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(album.kind, style = MaterialTheme.typography.labelLarge, color = Amber)
            Text(album.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (album.subtitle.isNotBlank()) {
                Text(album.subtitle, style = MaterialTheme.typography.bodySmall, color = Secondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Secondary)
    }
}

private fun homeGreeting(): String {
    val hour = java.time.LocalTime.now().hour
    return when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..20 -> "Good evening"
        else -> "Late-night listening"
    }
}

private fun homeSubtitle(model: MusicViewModel): String {
    val hour = java.time.LocalTime.now().hour
    val top = model.topArtist
    return when {
        top != null && hour >= 21 -> "Start your night with $top"
        top != null -> "Your $top mix is ready"
        hour in 5..11 -> "Start your day with something fresh"
        hour >= 21 -> "Wind down before bed"
        else -> "Discover something new"
    }
}

private fun moodSearch(label: String) = when (label) {
    "Lo-fi" -> "lofi chill beats"
    "Indie" -> "indie acoustic"
    "Bangla" -> "Bangla popular songs"
    else -> "instrumental music"
}

@Composable
private fun FeaturedMix(play: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp)
            .clip(RoundedCornerShape(20.dp)).background(Raised),
        contentAlignment = Alignment.BottomStart,
    ) {
        Artwork(nightDrive.first(), Modifier.matchParentSize(), ContentScale.Crop)
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(listOf(Color(0x2048200E), Color(0xE621130B)))
            ),
        )
        Row(
            Modifier.fillMaxWidth().padding(18.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Night Drive", style = MaterialTheme.typography.headlineSmall, color = Ink)
                Text(
                    "Tycho, Nujabes, WYS and more", style = MaterialTheme.typography.bodyMedium, color = Ink,
                )
            }
            FilledIconButton(
                onClick = play, modifier = Modifier.size(52.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Amber, contentColor = OnAmber),
            ) { Icon(Icons.Filled.PlayArrow, "Play Night Drive") }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchScreen(
    model: MusicViewModel,
    actions: (Track) -> Unit,
    modifier: Modifier,
) {
    val focus = LocalFocusManager.current
    val results = model.results
    val tracks = results.filterIsInstance<Track>()
    val error = model.searchError
    val list = rememberLazyListState()
    LaunchedEffect(model.query, model.searchFilter) { list.scrollToItem(0) }
    LaunchedEffect(model.searchCursor, model.moreError) {
        if (model.searchCursor != null && !model.moreError) {
            snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }.collect { last ->
                if (results.size >= 12 && last >= results.size - 2) model.loadMoreSearch()
            }
        }
    }
    LazyColumn(modifier, state = list, contentPadding = PagePadding) {
        item { PageTitle("Search") }
        stickyHeader {
            Column(Modifier.fillMaxWidth().background(Background)) {
                OutlinedTextField(
                    value = model.query, onValueChange = { model.search(it) },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Songs, artists, topics or YouTube link") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = {
                        if (model.query.isNotEmpty()) {
                            IconButton(onClick = { model.search("") }) { Icon(Icons.Outlined.Close, "Clear search") }
                        }
                    },
                    singleLine = true, shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Surface,
                        unfocusedContainerColor = Surface,
                        unfocusedBorderColor = Outline.copy(alpha = .50f),
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        model.search(model.query, immediate = true)
                        focus.clearFocus()
                    }),
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (filter in SearchFilter.entries) {
                        MoodChip(filter.label, model.searchFilter == filter) {
                            focus.clearFocus()
                            model.filterSearch(filter)
                        }
                    }
                }
                if (model.query.isNotBlank() && model.suggestions.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (suggestion in model.suggestions) {
                            MoodChip(suggestion) {
                                focus.clearFocus()
                                model.search(suggestion, immediate = true)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        when {
            model.query.isBlank() -> item {
                Text("Browse by mood", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (mood in Moods) MoodChip(mood) {
                        focus.clearFocus()
                        model.search(moodSearch(mood), immediate = true, filter = SearchFilter.Songs)
                    }
                }
            }
            model.searchBusy && results.isEmpty() -> item { CatalogLoading("Searching YouTube") }
            error != null && results.isEmpty() -> item {
                EmptyState(Icons.Outlined.Search, "Search unavailable", error, "Try again") {
                    model.search(model.query, immediate = true)
                }
            }
            results.isEmpty() -> item {
                EmptyState(Icons.Outlined.Search, "No results", "Try a different filter, title or YouTube link.")
            }
            else -> {
                items(results, key = CatalogItem::catalogKey) { result ->
                    when (result) {
                        is CatalogGroup -> CatalogGroupRow(result) {
                            focus.clearFocus()
                            model.openGroup(result)
                        }
                        is Track -> TrackRow(result, {
                            focus.clearFocus()
                            model.playCatalogTrack(tracks, result)
                        }, { actions(result) }, watch = result.isVideo)
                    }
                }
                item {
                    if (model.loadingMore) {
                        CatalogLoading("Loading more results")
                    } else if (model.searchCursor != null) {
                        TextButton(onClick = model::loadMoreSearch) {
                            Text(if (model.moreError) "Retry loading results" else "Load more results")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryScreen(
    model: MusicViewModel,
    collection: Collection,
    select: (Collection) -> Unit,
    playlistId: String?,
    openPlaylist: (String?) -> Unit,
    play: (List<Track>, Int) -> Unit,
    actions: (Track) -> Unit,
    import: () -> Unit,
    search: () -> Unit,
    save: (List<Track>) -> Unit,
    settings: () -> Unit,
    modifier: Modifier,
) {
    LaunchedEffect(collection) {
        if (collection == Collection.Downloads) model.refreshDownloads()
    }
    val playlist = if (collection == Collection.Playlists) {
        model.playlists.firstOrNull { it.id == playlistId }
    } else null
    if (playlist != null) {
        PlaylistDetail(playlist, model, { openPlaylist(null) }, actions, search, save, modifier)
        return
    }
    var creatingPlaylist by rememberSaveable { mutableStateOf(false) }
    var importingPlaylist by rememberSaveable { mutableStateOf(false) }
    val tracks = when (collection) {
        Collection.Liked -> model.favorites
        Collection.Downloads -> model.offline.filter { it.state == Download.STATE_COMPLETED }.map { it.track }
        Collection.Device -> model.imported
        Collection.Playlists -> emptyList()
    }
    LazyColumn(modifier, contentPadding = PagePadding) {
        item {
            PageTitle("Library")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (tab in Collection.entries) {
                    MoodChip(tab.label, selected = collection == tab) { select(tab) }
                }
            }
            Spacer(Modifier.height(9.dp))
            if (collection == Collection.Playlists) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { creatingPlaylist = true }) {
                        Icon(Icons.Outlined.Add, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New playlist")
                    }
                    TextButton(onClick = { importingPlaylist = true }) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import playlist")
                    }
                }
            } else if (collection == Collection.Downloads || tracks.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (tracks.isNotEmpty()) {
                        TextButton(onClick = { play(tracks, 0) }) {
                            Icon(Icons.Filled.PlayArrow, null, Modifier.size(21.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Play all")
                        }
                    }
                    if (collection == Collection.Device) TextButton(onClick = import) { Text("Import files") }
                    if (collection == Collection.Downloads) TextButton(onClick = settings) { Text("Download settings") }
                }
            }
        }
        if (collection == Collection.Playlists && model.playlists.isNotEmpty()) {
            items(model.playlists, key = Playlist::id) { saved ->
                PlaylistRow(saved) { openPlaylist(saved.id) }
            }
        } else if (collection == Collection.Downloads && model.offline.isNotEmpty()) {
            val ordered = model.offline.sortedBy { it.state == Download.STATE_COMPLETED }
            items(ordered, key = { it.track.id }) { item ->
                DownloadRow(
                    item, model.wifiDownloads,
                    onPlay = { play(tracks, tracks.indexOfFirst { it.id == item.track.id }) },
                    onActions = { actions(item.track) },
                    pause = { model.setDownloadPaused(item.track, true) },
                    resume = { model.setDownloadPaused(item.track, false) },
                    retry = { save(listOf(item.track)) },
                )
            }
        } else if (tracks.isNotEmpty()) {
            itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                TrackRow(track, { play(tracks, index) }, { actions(track) })
            }
        } else {
            item {
                when (collection) {
                    Collection.Liked -> EmptyState(
                        Icons.Outlined.FavoriteBorder, "Your favorite songs",
                        "Like a song from its options to keep it here.", "Find songs", search,
                    )
                    Collection.Downloads -> EmptyState(
                        Icons.Outlined.DownloadDone, "Listen offline",
                        "Save songs to Downloads/Rhythmos from their options.", "Find songs", search,
                    )
                    Collection.Device -> EmptyState(
                        Icons.Outlined.AudioFile, "Play your own music",
                        "Add audio files from your phone.", "Import files", import,
                    )
                    Collection.Playlists -> EmptyState(
                        Icons.AutoMirrored.Outlined.QueueMusic, "Your playlists",
                        "Group songs you like to play together.", "New playlist",
                    ) { creatingPlaylist = true }
                }
            }
        }
    }
    if (creatingPlaylist) {
        PlaylistNameDialog("New playlist", "", { creatingPlaylist = false }) {
            model.createPlaylist(it)
            creatingPlaylist = false
        }
    }
    if (importingPlaylist) {
        PlaylistImportDialog(model, {
            importingPlaylist = false
            model.clearPlaylistImport()
        }) { id ->
            importingPlaylist = false
            model.clearPlaylistImport()
            openPlaylist(id)
        }
    }
}

@Composable
internal fun TrackRow(
    track: Track,
    onPlay: () -> Unit,
    onActions: () -> Unit,
    detail: String? = null,
    isDownloaded: Boolean = false,
    watch: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 70.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                .clickable(onClickLabel = when {
                    watch -> "Watch"
                    detail == null || isDownloaded -> "Play"
                    else -> "Download options"
                },
                    role = Role.Button, onClick = onPlay)
                .padding(vertical = 7.dp, horizontal = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(track, Modifier.size(if (watch) 94.dp else 53.dp, 53.dp).clip(RoundedCornerShape(8.dp)))
            Column(Modifier.weight(1f)) {
                Text(
                    track.title, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    detail ?: listOfNotNull(track.artist, track.durationLabel).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isDownloaded) Amber else Secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onActions) { Icon(Icons.Outlined.MoreHoriz, "Options for ${track.title}", tint = Secondary) }
    }
}

@Composable
internal fun Artwork(
    track: Track,
    modifier: Modifier = Modifier,
    scale: ContentScale = ContentScale.Crop,
    hd: Boolean = false,
    fitWide: Boolean = false,
) = Artwork(track.artwork, modifier, scale, hd, fitWide)

/**
 * Artwork image. With [fitWide] (Now Playing), a wide 16:9 video thumbnail
 * is shown in full over a blurred, darkened fill of itself instead of being
 * centre-cropped into a square and losing its sides. Square album art fills
 * the frame as before.
 */
@Composable
internal fun Artwork(
    url: String?,
    modifier: Modifier = Modifier,
    scale: ContentScale = ContentScale.Crop,
    hd: Boolean = false,
    fitWide: Boolean = false,
) {
    Box(modifier.background(Raised), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.minDimension * .34f
            for (ring in 1..5) {
                drawCircle(Amber.copy(alpha = .13f), radius * ring / 5f, style = Stroke(width = 1.dp.toPx()))
            }
            drawCircle(Amber.copy(alpha = .4f), radius * .16f)
        }
        if (url != null) {
            // HD source, decoded at a size that matches where it is shown:
            // lists stay light, now-playing gets the full-resolution image.
            val candidates = remember(url) { artworkFallbacks(hdArtworkUrl(url)) }
            var attempt by remember(url) { mutableIntStateOf(0) }
            val context = LocalContext.current
            val request = remember(candidates, attempt, hd) {
                coil.request.ImageRequest.Builder(context)
                    .data(candidates.getOrNull(attempt))
                    .size(if (hd) 1080 else 480)
                    .crossfade(true)
                    .build()
            }
            var wide by remember(url) { mutableStateOf(false) }
            if (fitWide && wide) {
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().blur(28.dp),
                    contentScale = ContentScale.Crop,
                )
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .35f)))
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = if (fitWide && wide) ContentScale.Fit else scale,
                onSuccess = { state ->
                    val size = state.painter.intrinsicSize
                    wide = size.height > 0 && size.width > size.height * 1.2f
                },
                onError = { if (attempt < candidates.lastIndex) attempt++ },
            )
        }
    }
}

@Composable
private fun MoodChip(label: String, selected: Boolean = false, onClick: () -> Unit) {
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label) },
        modifier = Modifier.heightIn(min = 48.dp), shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Surface, labelColor = Ink, selectedContainerColor = Amber, selectedLabelColor = OnAmber,
        ),
        border = null,
    )
}

@Composable
private fun PageTitle(title: String) {
    Spacer(Modifier.height(12.dp))
    Text(title, style = MaterialTheme.typography.displaySmall, modifier = Modifier.semantics { heading() })
    Spacer(Modifier.height(17.dp))
}

@Composable
private fun EmptyState(
    icon: ImageVector,
    title: String,
    caption: String,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(icon, null, tint = Amber, modifier = Modifier.size(32.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(caption, color = Secondary, style = MaterialTheme.typography.bodyLarge)
        if (action != null) {
            Button(onClick = onAction, colors = ButtonDefaults.buttonColors()) {
                if (action == "Import files") {
                    Icon(Icons.Outlined.FileOpen, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(7.dp))
                }
                Text(action, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
