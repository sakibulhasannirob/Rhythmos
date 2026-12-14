@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.offline.Download

@Composable
internal fun PlaylistRow(playlist: Playlist, onOpen: () -> Unit) {
    ListItem(
        headlineContent = {
            Text(playlist.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = { Text(songCount(playlist.tracks.size), color = Secondary) },
        leadingContent = { PlaylistArtwork(playlist) },
        trailingContent = {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Secondary)
        },
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onOpen),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
internal fun PlaylistDetail(
    playlist: Playlist,
    model: MusicViewModel,
    close: () -> Unit,
    actions: (Track) -> Unit,
    search: () -> Unit,
    save: (List<Track>) -> Unit,
    modifier: Modifier,
) {
    var showMenu by remember { mutableStateOf(false) }
    var rename by rememberSaveable(playlist.id) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(playlist.id) { mutableStateOf(false) }
    var editing by rememberSaveable(playlist.id) { mutableStateOf(false) }
    var searching by rememberSaveable(playlist.id) { mutableStateOf(false) }
    var query by rememberSaveable(playlist.id) { mutableStateOf("") }
    val context = LocalContext.current
    val tracks = playlist.tracks
    if (editing) {
        PlaylistOrderEditor(playlist, {
            model.reorderPlaylist(playlist.id, it)
            editing = false
        }, { editing = false }, modifier)
        return
    }
    val visible = tracks.filter {
        val term = query.trim()
        term.isEmpty() || it.title.contains(term, ignoreCase = true) || it.artist.contains(term, ignoreCase = true)
    }
    val downloads = model.offline.associateBy { it.track.id }
    val sources = tracks.filter { it.youtubeVideoId != null }
    val complete = sources.count { downloads[it.id]?.state == Download.STATE_COMPLETED }
    val downloadable = sources.filter {
        downloads[it.id]?.state in setOf(null, Download.STATE_FAILED, Download.STATE_STOPPED)
    }
    LazyColumn(modifier, contentPadding = PagePadding) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = close) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back to playlists")
                }
                Row {
                    if (tracks.isNotEmpty()) {
                        IconButton(onClick = {
                            searching = !searching
                            if (!searching) query = ""
                        }) {
                            Icon(if (searching) Icons.Outlined.Close else Icons.Outlined.Search,
                                if (searching) "Close playlist search" else "Search this playlist")
                        }
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(Icons.Outlined.MoreHoriz, "Playlist options")
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            if (tracks.size > 1) {
                                DropdownMenuItem(text = { Text("Reorder songs") }, onClick = {
                                    showMenu = false
                                    editing = true
                                })
                                DropdownMenuItem(text = { Text("Sort by title") }, onClick = {
                                    showMenu = false
                                    model.reorderPlaylist(playlist.id, tracks.sortedBy { it.title.lowercase() }.map(Track::id))
                                })
                                DropdownMenuItem(text = { Text("Sort by artist") }, onClick = {
                                    showMenu = false
                                    model.reorderPlaylist(playlist.id, tracks.sortedWith(
                                        compareBy<Track> { it.artist.lowercase() }.thenBy { it.title.lowercase() },
                                    ).map(Track::id))
                                })
                            }
                            if (tracks.isNotEmpty()) {
                                DropdownMenuItem(text = { Text("Add playlist to queue") }, onClick = {
                                    showMenu = false
                                    model.addToQueue(tracks)
                                })
                                DropdownMenuItem(text = { Text("Share track list") }, onClick = {
                                    showMenu = false
                                    val text = buildString {
                                        appendLine(playlist.name)
                                        for (track in tracks) {
                                            appendLine("${track.title} · ${track.artist}")
                                            track.youtubeVideoId?.let { appendLine("https://youtu.be/$it") }
                                        }
                                    }
                                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(Intent.EXTRA_TEXT, text), "Share playlist"))
                                })
                            }
                            DropdownMenuItem(text = { Text("Duplicate playlist") }, onClick = {
                                showMenu = false
                                model.duplicatePlaylist(playlist.id)
                            })
                            DropdownMenuItem(text = { Text("Rename playlist") }, onClick = {
                                showMenu = false
                                rename = true
                            })
                            DropdownMenuItem(text = { Text("Delete playlist") }, onClick = {
                                showMenu = false
                                confirmDelete = true
                            })
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(playlist.name, style = MaterialTheme.typography.displaySmall)
            Text(songCount(tracks.size), color = Secondary)
            Spacer(Modifier.height(16.dp))
            if (tracks.isEmpty()) {
                Text("Add songs from their options menu.", color = Secondary)
                TextButton(onClick = search) { Text("Find songs") }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { model.play(tracks) }) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Play all")
                    }
                    if (tracks.size > 1) {
                        OutlinedButton(onClick = { model.play(tracks.shuffled()) }) {
                            Icon(Icons.Outlined.Shuffle, null, Modifier.size(19.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Shuffle play")
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = search) {
                        Icon(Icons.Outlined.Add, null, Modifier.size(19.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add songs")
                    }
                    if (downloadable.isNotEmpty()) {
                        TextButton(onClick = { save(downloadable) }) {
                            Icon(Icons.Outlined.Download, null, Modifier.size(19.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download playlist")
                        }
                    }
                }
                if (sources.isNotEmpty() && sources.any { it.id in downloads }) {
                    Text("$complete of ${sources.size} songs downloaded", color = Secondary,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (searching) {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(top = 8.dp),
                        singleLine = true, label = { Text("Find in playlist") })
                }
                if (visible.isEmpty()) Text("No matching songs", color = Secondary, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(10.dp))
            }
        }
        items(visible, key = Track::id) { track ->
            TrackRow(track, { model.play(tracks, tracks.indexOf(track)) }, { actions(track) },
                isDownloaded = downloads[track.id]?.state == Download.STATE_COMPLETED)
        }
    }
    if (rename) {
        PlaylistNameDialog("Rename playlist", playlist.name, { rename = false }) {
            model.renamePlaylist(playlist.id, it)
            rename = false
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete playlist?") },
            text = { Text(playlist.name) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    model.deletePlaylist(playlist.id)
                    close()
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddToPlaylistSheet(track: Track, model: MusicViewModel, close: () -> Unit) {
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating) {
        PlaylistNameDialog("New playlist", "", { creating = false }) {
            model.createPlaylist(it, track)
            close()
        }
    } else {
        ModalBottomSheet(onDismissRequest = close, containerColor = Surface) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                        Text("Add to playlist", style = MaterialTheme.typography.headlineSmall)
                        Text(track.title, color = Secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    SheetAction(Icons.Outlined.Add, "New playlist") { creating = true }
                }
                items(model.playlists, key = Playlist::id) { playlist ->
                    val includesTrack = playlist.tracks.any { it.id == track.id }
                    ListItem(
                        headlineContent = { Text(playlist.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text(if (includesTrack) "Already added" else songCount(playlist.tracks.size), color = Secondary)
                        },
                        leadingContent = { PlaylistArtwork(playlist) },
                        modifier = Modifier.clickable(enabled = !includesTrack, role = Role.Button) {
                            model.addToPlaylist(playlist.id, track)
                            close()
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlaylistImportDialog(model: MusicViewModel, close: () -> Unit, openPlaylist: (String) -> Unit) {
    val state = model.playlistImport
    var link by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!state.busy) close() },
        title = { Text("Import playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    state.busy -> {
                        Text(state.progress ?: "Importing…", color = Secondary)
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Amber)
                    }
                    state.result != null -> {
                        val result = state.result
                        Text(
                            "“${state.playlistName}” is in your playlists — " +
                                "${result.tracks.size} ${if (result.tracks.size == 1) "song" else "songs"} " +
                                "added from ${result.sourceLabel}.",
                        )
                        if (result.truncated) {
                            Text(
                                "Only the first songs were imported. Very long playlists are capped " +
                                    "so matching stays quick.",
                                color = Secondary, style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (result.unmatched.isNotEmpty()) {
                            Text(
                                "${result.unmatched.size} couldn't be matched:",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Column(
                                Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                for (song in result.unmatched) {
                                    Text(song, color = Secondary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    else -> {
                        Text(
                            "Paste a public Spotify or YouTube Music playlist link. " +
                                "Spotify songs are matched on YouTube Music automatically.",
                            color = Secondary,
                        )
                        OutlinedTextField(
                            value = link,
                            onValueChange = { link = it },
                            label = { Text("Playlist link") },
                            placeholder = { Text("https://open.spotify.com/playlist/…") },
                            singleLine = true,
                            isError = state.error != null,
                            supportingText = state.error?.let { { Text(it) } },
                            modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = { if (link.isNotBlank()) model.importPlaylist(link) },
                            ),
                        )
                    }
                }
            }
        },
        confirmButton = {
            when {
                state.busy -> TextButton(onClick = {}, enabled = false) { Text("Importing…") }
                state.result != null -> TextButton(onClick = {
                    val id = state.playlistId
                    close()
                    if (id != null) openPlaylist(id)
                }) { Text("Open playlist") }
                else -> TextButton(
                    enabled = link.isNotBlank(),
                    onClick = { model.importPlaylist(link) },
                ) { Text("Import") }
            }
        },
        dismissButton = {
            TextButton(onClick = close, enabled = !state.busy) {
                Text(if (state.result != null) "Done" else "Cancel")
            }
        },
    )
}

@Composable
internal fun PlaylistNameDialog(
    title: String,
    initialName: String,
    close: () -> Unit,
    save: (String) -> Unit,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    val canSave = name.isNotBlank()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 60) name = it },
                label = { Text("Playlist name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (canSave) save(name) }),
            )
        },
        confirmButton = { TextButton(enabled = canSave, onClick = { save(name) }) { Text("Save playlist") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
private fun PlaylistArtwork(playlist: Playlist) {
    val modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
    val cover = playlist.tracks.firstOrNull()
    if (cover != null) {
        Artwork(cover, modifier)
    } else {
        Box(modifier.background(Raised), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Outlined.QueueMusic, null, tint = Amber)
        }
    }
}

private fun songCount(count: Int) = "$count ${if (count == 1) "song" else "songs"}"
