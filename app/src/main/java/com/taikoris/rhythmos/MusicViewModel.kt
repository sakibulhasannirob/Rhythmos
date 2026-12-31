@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class QueueEntry(val key: String, val index: Int, val track: Track)

internal data class Playback(
    val track: Track? = null,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val queue: List<QueueEntry> = emptyList(),
    val queueIndex: Int = 0,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val speed: Float = 1f,
    val error: String? = null,
    val sourceLabel: String? = null,
    val viewsLabel: String? = null,
)

internal data class OfflineTrack(
    val track: Track,
    val state: Int,
    val percent: Int,
    val bytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long = 0,
    val published: Boolean = false,
    val waitingForNetwork: Boolean = false,
)

internal data class PlaylistImportUiState(
    val busy: Boolean = false,
    val progress: String? = null,
    val error: String? = null,
    val result: PlaylistImportResult? = null,
    val playlistId: String? = null,
    val playlistName: String? = null,
)

internal class MusicViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as RhythmosApp
    private val library = MusicLibrary(application)
    private val downloads = app.downloads
    private val controllerFuture = MediaController.Builder(
        app, SessionToken(app, ComponentName(app, PlaybackService::class.java)),
    ).buildAsync()
    private var controller: MediaController? = null
    private var pendingPlayback: PendingPlayback? = null
    private data class PendingPlayback(val tracks: List<Track>, val index: Int, val page: QueuePage?)

    var playback by mutableStateOf(Playback())
        private set
    var positionRevision by mutableIntStateOf(0)
        private set
    var playerOpen by mutableStateOf(false)
    var downloadsRequested by mutableStateOf(false)
        private set
    var appUpdatesRequested by mutableStateOf(false)
        private set
    var identifyRequested by mutableStateOf(false)
        private set
    val appUpdates get() = app.updates
    var query by mutableStateOf("")
        private set
    var searchFilter by mutableStateOf(SearchFilter.All)
        private set
    var results by mutableStateOf<List<CatalogItem>>(emptyList())
        private set
    var searchBusy by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<String?>(null)
        private set
    var suggestions by mutableStateOf<List<String>>(emptyList())
        private set
    var searchCursor by mutableStateOf<SearchCursor?>(null)
        private set
    // Auto-pagination termination (H4): every cursor already fetched and
    // how many pages this search has loaded. A continuation token that
    // cycles (A -> B -> A) or keeps returning only duplicates must stop,
    // not loop requests forever.
    private val seenSearchCursors = mutableSetOf<String>()
    private var searchPagesFetched = 0
    private fun cursorKey(cursor: SearchCursor) = "${cursor.music}|${cursor.videos}"
    var loadingMore by mutableStateOf(false)
        private set
    var moreError by mutableStateOf(false)
        private set
    var discoverShelves by mutableStateOf<List<CatalogShelf>>(emptyList())
        private set
    var discoverBusy by mutableStateOf(false)
        private set
    var discoverError by mutableStateOf(false)
        private set
    var recommendations by mutableStateOf<List<Track>>(emptyList())
        private set
    var dailyMix by mutableStateOf<List<Track>>(emptyList())
        private set
    val topArtist: String?
        get() = (recent + favorites).groupingBy { it.artist }.eachCount()
            .maxByOrNull { it.value }?.key
    var catalogGroup by mutableStateOf<CatalogGroup?>(null)
        private set
    var groupTracks by mutableStateOf<List<Track>>(emptyList())
        private set
    var groupBusy by mutableStateOf(false)
        private set
    var groupError by mutableStateOf(false)
        private set
    var groupNext by mutableStateOf<String?>(null)
        private set
    var watchingVideo by mutableStateOf(false)
        private set
    val audioPlayer: Player? get() = controller
    val dataSaver get() = app.streamingSettings.dataSaver
    val audioQuality get() = app.streamingSettings.audioQuality
    val wifiDownloads get() = app.streamingSettings.wifiDownloads
    var offline by mutableStateOf<List<OfflineTrack>>(emptyList())
        private set
    var favorites by mutableStateOf(library.read("favorites"))
        private set
    var recent by mutableStateOf(library.read("recent"))
        private set
    var imported by mutableStateOf(library.read("files"))
        private set
    var playlists by mutableStateOf(library.readPlaylists())
        private set
    var savingCatalog by mutableStateOf(false)
        private set
    var playlistImport by mutableStateOf(PlaylistImportUiState())
        private set
    val sleepDeadline get() = app.sleepTimer.deadline
    val themeSettings get() = app.themeSettings
    val smartDownloads get() = app.smartDownloads
    var message by mutableStateOf<String?>(null)
        private set
    private var queryJob: Job? = null
    private var groupJob: Job? = null
    private var offlineJob: Job? = null
    private var refreshAgain = false
    private var radioJob: Job? = null
    private var recommendationsJob: Job? = null
    private var recommendationInput = emptyList<String>()
    private var recommendationRefreshes = 0
    private var discoverLoadedAt = 0L
    private data class TransferSample(val bytes: Long, val time: Long, val speed: Long, val lastBytesTime: Long)
    private val transferSamples = mutableMapOf<String, TransferSample>()

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = showPlayer(player)

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            positionRevision++
        }
    }
    private val downloadListener = object : DownloadManager.Listener {
        override fun onInitialized(downloadManager: DownloadManager) = readDownloads()
        override fun onDownloadChanged(manager: DownloadManager, download: Download, finalException: Exception?) {
            readDownloads()
        }
        override fun onDownloadRemoved(manager: DownloadManager, download: Download) = readDownloads()
    }

    init {
        controllerFuture.addListener({
            runCatching { controllerFuture.get() }.onSuccess { player ->
                controller = player
                player.addListener(playerListener)
                showPlayer(player)
                pendingPlayback?.let { playQueue(it.tracks, it.index, it.page) }
                pendingPlayback = null
            }.onFailure {
                pendingPlayback = null
                message = "Music controls could not start."
            }
        }, ContextCompat.getMainExecutor(app))
        downloads.addListener(downloadListener)
        if (downloads.isInitialized) readDownloads()
    }

    fun handleIntent(intent: Intent) {
        // Shared song links, new and old:
        //   https://sakibulhasannirob.github.io/Rhythmos/track/?id=<id>
        //   rhythmos://track/<id>?t=&a=&art=   (already-shared links)
        val data = intent.data
        val sharedId = when {
            intent.action != Intent.ACTION_VIEW || data == null -> null
            data.scheme == "rhythmos" && data.host == "track" -> data.lastPathSegment
            (data.scheme == "https" || data.scheme == "http") &&
                data.host == "sakibulhasannirob.github.io" &&
                data.pathSegments.contains("track") ->
                data.getQueryParameter("id") ?: data.lastPathSegment
            else -> null
        }
        if (sharedId != null && VideoId.matches(sharedId) && data != null) {
            val title = data.getQueryParameter("t")?.ifBlank { null }
            val artist = data.getQueryParameter("a")?.ifBlank { null }
            val artwork = data.getQueryParameter("art")?.ifBlank { null }
                ?: "https://i.ytimg.com/vi/$sharedId/maxresdefault.jpg"
            playerOpen = true
            if (title != null && artist != null) {
                val shared = Track(sharedId, title, artist, artwork)
                play(listOf(shared), 0)
                message = "Shared song: $title"
            } else {
                // Clean links carry only the id; resolve title/artist so the
                // player and the fallback matcher know the song.
                viewModelScope.launch {
                    val resolved = withContext(Dispatchers.IO) { sharedTrackMeta(sharedId) }
                    val shared = Track(
                        id = sharedId,
                        title = title ?: resolved?.first ?: "Shared song",
                        artist = artist ?: resolved?.second ?: "Rhythmos",
                        artwork = artwork,
                    )
                    play(listOf(shared), 0)
                    message = "Shared song: ${shared.title}"
                }
            }
        }
        if (intent.getBooleanExtra(PlaybackService.OPEN_PLAYER, false)) playerOpen = true
        if (intent.getBooleanExtra(OfflineService.OPEN_DOWNLOADS, false)) downloadsRequested = true
        if (intent.getBooleanExtra(AppUpdates.OPEN_UPDATES, false)) appUpdatesRequested = true
        if (intent.action == IDENTIFY_ACTION) identifyRequested = true
    }

    fun handledDownloadsRequest() { downloadsRequested = false }
    fun handledAppUpdatesRequest() { appUpdatesRequested = false }
    fun handledIdentifyRequest() { identifyRequested = false }

    fun search(value: String, immediate: Boolean = false, filter: SearchFilter = searchFilter) {
        query = value
        searchFilter = filter
        val term = value.trim()
        queryJob?.cancel()
        if (term.isEmpty()) {
            results = emptyList()
            suggestions = emptyList()
        }
        searchError = null
        searchCursor = null
        seenSearchCursors.clear()
        searchPagesFetched = 0
        loadingMore = false
        moreError = false
        searchBusy = term.isNotEmpty()
        if (term.isEmpty()) return
        queryJob = viewModelScope.launch {
            if (!immediate) delay(360)
            val suggestionJob = async(Dispatchers.IO) {
                runCatching { app.catalog.suggestions(term) }.getOrDefault(emptyList())
            }
            try {
                val page = withContext(Dispatchers.IO) { app.catalog.search(term, filter) }
                results = page.items
                searchPagesFetched = 1
                page.next?.let { seenSearchCursors += cursorKey(it) }
                searchCursor = page.next
                suggestions = suggestionJob.await()
                    .filter { !it.equals(term, ignoreCase = true) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                searchError = if (error is IOException) {
                    "YouTube couldn’t return results. Check the link or your connection and try again."
                } else {
                    "This search could not be completed. Try again."
                }
            }
            searchBusy = false
        }
    }

    fun filterSearch(filter: SearchFilter) {
        if (searchFilter == filter) return
        search(query, immediate = true, filter = filter)
    }

    fun loadMoreSearch() {
        val cursor = searchCursor ?: return
        if (searchBusy || loadingMore) return
        if (searchPagesFetched >= CoreLogic.MAX_SEARCH_PAGES) {
            searchCursor = null
            return
        }
        val term = query.trim()
        val filter = searchFilter
        loadingMore = true
        moreError = false
        queryJob = viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { app.catalog.search(term, filter, cursor) }
                val merged = (results + page.items).distinctBy(CatalogItem::catalogKey)
                val newItems = merged.size - results.size
                results = merged
                searchPagesFetched++
                val nextKey = page.next?.let(::cursorKey)
                searchCursor = if (
                    CoreLogic.nextSearchCursor(
                        seenSearchCursors, searchPagesFetched, newItems, nextKey,
                    ) != null
                ) {
                    seenSearchCursors += nextKey!!
                    page.next
                } else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                moreError = true
            }
            loadingMore = false
        }
    }

    fun loadDiscover(refresh: Boolean = false) {
        if (discoverBusy) return
        if (!refresh && discoverShelves.isNotEmpty() && SystemClock.elapsedRealtime() - discoverLoadedAt < 600_000) return
        discoverBusy = true
        discoverError = false
        viewModelScope.launch {
            try {
                discoverShelves = app.catalog.discover()
                discoverLoadedAt = SystemClock.elapsedRealtime()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                discoverError = true
            }
            discoverBusy = false
        }
    }

    fun refreshDiscover() {
        loadDiscover(refresh = true)
        updateRecommendations(refresh = true)
    }

    fun updateRecommendations(refresh: Boolean = false) {
        val candidates = (recent.take(1) + favorites.take(1) + recent.drop(1) + favorites.drop(1))
            .filter { it.localUri == null && VideoId.matches(it.id) }.distinctBy(Track::id).take(15)
        val ids = candidates.map(Track::id)
        if (!refresh && ids == recommendationInput) return
        recommendationInput = ids
        recommendationsJob?.cancel()
        if (candidates.isEmpty()) {
            recommendations = emptyList()
            dailyMix = emptyList()
            return
        }
        rebuildDailyMix()
        if (refresh) {
            recommendationRefreshes++
            val visible = recommendations
            if (visible.size > 1) {
                val step = minOf(3, visible.size - 1)
                recommendations = visible.drop(step) + visible.take(step)
            }
        } else recommendationRefreshes = 0
        val offset = recommendationRefreshes % candidates.size
        val rotation = candidates.drop(offset) + candidates.take(offset)
        val seeds = rotation.distinctBy { it.artist.lowercase() }.take(3)
        val familiar = (recent + favorites).map(Track::id).toSet()
        val refreshNumber = recommendationRefreshes
        recommendationsJob = viewModelScope.launch {
            // Allow quick skips and consecutive likes to settle before requesting new radio seeds.
            if (!refresh) delay(1_400)
            val results = seeds.map { seed ->
                async(Dispatchers.IO) {
                    try {
                        app.catalog.radio(seed).filter { it.id !in familiar }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll()
            val interleaved = buildList {
                for (index in 0 until (results.maxOfOrNull { it.size } ?: 0)) {
                    for (songs in results) songs.getOrNull(index)?.let(::add)
                }
            }.distinctBy(Track::id)
            if (interleaved.isNotEmpty()) {
                val skip = (refreshNumber * 3) % interleaved.size
                recommendations = (interleaved.drop(skip) + interleaved.take(skip)).take(20)
            }
            rebuildDailyMix()
        }
    }

    /**
     * Daily Mix (CEO update 2): on-device only — liked + recent + radio
     * recommendations, reshuffled once a day so it feels new each morning
     * but stable through the day. Empty on a fresh install.
     */
    private fun rebuildDailyMix() {
        val pool = (favorites + recent + recommendations)
            .filter { it.localUri == null && VideoId.matches(it.id) }
            .distinctBy(Track::id)
        if (pool.size < 4) {
            dailyMix = pool
            return
        }
        val day = java.time.LocalDate.now().toEpochDay()
        dailyMix = pool.shuffled(kotlin.random.Random(day)).take(20)
    }

    fun openGroup(group: CatalogGroup) {
        groupJob?.cancel()
        catalogGroup = group
        groupTracks = emptyList()
        groupNext = null
        groupBusy = false
        loadGroup()
    }

    fun closeGroup() {
        groupJob?.cancel()
        catalogGroup = null
    }

    fun loadGroup(more: Boolean = false) {
        val group = catalogGroup ?: return
        if (groupBusy) return
        val cursor = if (more) groupNext ?: return else null
        groupBusy = true
        groupError = false
        groupJob = viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { app.catalog.collection(group, cursor) }
                groupTracks = (groupTracks + page.items).distinctBy(Track::id)
                groupNext = page.next?.takeIf { it != cursor }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                groupError = true
            }
            groupBusy = false
        }
    }

    fun play(tracks: List<Track>, index: Int = 0) {
        if (index !in tracks.indices) return
        watchingVideo = false
        playQueue(tracks, index)
    }

    fun watch(tracks: List<Track>, index: Int) {
        val track = tracks.getOrNull(index) ?: return
        watchingVideo = track.localUri == null
        playerOpen = true
        if (playback.track?.id != track.id) playQueue(tracks, index)
    }

    fun playCatalogGroup(index: Int = 0, video: Boolean = false) {
        val group = catalogGroup ?: return
        val track = groupTracks.getOrNull(index) ?: return
        watchingVideo = video && track.localUri == null
        if (watchingVideo) {
            playerOpen = true
            if (playback.track?.id == track.id) return
        }
        playQueue(groupTracks, index, groupNext?.let { QueuePage(group, it) })
    }

    private fun playQueue(tracks: List<Track>, index: Int, page: QueuePage? = null) {
        radioJob?.cancel()
        val player = controller ?: run {
            pendingPlayback = PendingPlayback(tracks, index, page)
            return
        }
        val lowBandwidth = app.streamingSettings.preferLowAudio()
        val downloaded = offline.filter { it.state == Download.STATE_COMPLETED }.map { it.track.id }.toSet()
        val items = tracks.mapIndexed { position, track ->
            track.mediaItem(lowBandwidth && track.id !in downloaded, page.takeIf { position == tracks.lastIndex })
        }
        player.setMediaItems(items, index, C.TIME_UNSET)
        player.prepare()
        player.play()
    }

    fun selectVideo(enabled: Boolean) {
        watchingVideo = enabled
    }

    fun startRadio(track: Track) {
        val player = controller ?: return
        if (player.currentMediaItem?.mediaId != track.id) play(listOf(track))
        radioJob?.cancel()
        radioJob = viewModelScope.launch {
            val songs = try {
                withContext(Dispatchers.IO) { app.catalog.radio(track) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (songs.isEmpty()) {
                message = "Song radio is unavailable for this track."
                return@launch
            }
            if (player.currentMediaItem?.mediaId != track.id) return@launch
            // Radio seeded from this song often returns the previous song
            // under a different video id; drop anything already queued
            // (by id or songKey) so it cannot bounce straight back.
            val queued = (0 until player.mediaItemCount)
                .mapNotNull { Track.fromItem(player.getMediaItemAt(it)) }
            val fresh = songs.filter { candidate ->
                queued.none { it.id == candidate.id || it.songKey() == candidate.songKey() }
            }.distinctBy { it.songKey() }
            if (fresh.isEmpty()) {
                message = "Song radio is unavailable for this track."
                return@launch
            }
            val lowBandwidth = app.streamingSettings.preferLowAudio()
            val downloaded = offline.filter { it.state == Download.STATE_COMPLETED }.map { it.track.id }.toSet()
            val next = player.currentMediaItemIndex + 1
            player.replaceMediaItems(next, player.mediaItemCount, fresh.map {
                it.mediaItem(lowBandwidth && it.id !in downloaded)
            })
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
            message = "Song radio added ${fresh.size} tracks"
        }
    }

    fun updateAudioQuality(quality: AudioQuality) = app.streamingSettings.updateAudioQuality(quality)
    val autoplay get() = app.streamingSettings.autoplay
    fun updateAutoplay(enabled: Boolean) = app.streamingSettings.updateAutoplay(enabled)

    fun updateWifiDownloads(enabled: Boolean) {
        app.streamingSettings.updateWifiDownloads(enabled)
        downloads.requirements = app.downloadRequirements()
        refreshProgress()
    }

    fun playNext(track: Track) {
        val player = controller ?: return
        if (player.mediaItemCount == 0) {
            play(listOf(track))
            return
        }
        val lowBandwidth = app.streamingSettings.preferLowAudio() &&
            offline.none { it.track.id == track.id && it.state == Download.STATE_COMPLETED }
        player.addMediaItem(player.currentMediaItemIndex + 1, track.mediaItem(lowBandwidth))
        message = "Added to play next"
    }

    fun addToQueue(tracks: List<Track>) {
        val player = controller
        if (tracks.isEmpty()) return
        if (player == null || player.mediaItemCount == 0) {
            play(tracks)
            return
        }
        val lowBandwidth = app.streamingSettings.preferLowAudio()
        val downloaded = offline.filter { it.state == Download.STATE_COMPLETED }.map { it.track.id }.toSet()
        player.addMediaItems(tracks.map { it.mediaItem(lowBandwidth && it.id !in downloaded) })
        message = if (tracks.size == 1) "Added to queue" else "Added ${tracks.size} songs to queue"
    }

    fun shuffleUpcoming() {
        val player = controller ?: return
        val firstUpcoming = player.currentMediaItemIndex + 1
        val order = (firstUpcoming until player.mediaItemCount).toMutableList()
        if (order.size < 2) return
        val shuffled = order.shuffled().let { if (it == order) it.drop(1) + it.first() else it }
        for ((destination, original) in shuffled.withIndex()) {
            val source = order.indexOf(original)
            if (source != destination) {
                player.moveMediaItem(firstUpcoming + source, firstUpcoming + destination)
                order.add(destination, order.removeAt(source))
            }
        }
        message = "Shuffled upcoming songs"
    }

    fun removeFromQueue(key: String) {
        val player = controller ?: return
        val index = queueIndex(player, key)
        if (index >= 0 && index != player.currentMediaItemIndex) removeQueueRange(player, index, index + 1)
    }

    fun clearPlayedQueue() {
        val player = controller ?: return
        if (player.currentMediaItemIndex > 0) removeQueueRange(player, 0, player.currentMediaItemIndex)
    }

    fun moveInQueue(key: String, target: String) {
        val player = controller ?: return
        val from = queueIndex(player, key)
        val to = queueIndex(player, target)
        if (from >= 0 && to >= 0 && from != to && from != player.currentMediaItemIndex) player.moveMediaItem(from, to)
    }

    private fun queueIndex(player: Player, key: String) = (0 until player.mediaItemCount)
        .firstOrNull { Track.queueKey(player.getMediaItemAt(it)) == key } ?: -1

    private fun removeQueueRange(player: Player, from: Int, to: Int) {
        val unfinishedPage = (to - 1 downTo from).firstNotNullOfOrNull { player.getMediaItemAt(it).queuePage() }
        player.removeMediaItems(from, to)
        if (unfinishedPage != null && player.mediaItemCount > 0 &&
            (0 until player.mediaItemCount).none { player.getMediaItemAt(it).queuePage() != null }
        ) {
            val last = player.mediaItemCount - 1
            player.replaceMediaItem(last, player.getMediaItemAt(last).withQueuePage(unfinishedPage))
        }
    }

    fun startSleepTimer(minutes: Int) = app.sleepTimer.start(minutes)
    fun cancelSleepTimer() = app.sleepTimer.cancel()

    fun toggle() {
        val player = controller ?: return
        when {
            player.playerError != null -> {
                player.currentMediaItem?.mediaId?.let(app.catalog::forgetStream)
                player.prepare()
                player.play()
            }
            player.playWhenReady && player.playbackState != Player.STATE_ENDED -> player.pause()
            else -> {
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                if (player.playbackState == Player.STATE_IDLE) {
                    val duration = player.knownTrackDuration()
                    if (duration > 0 && player.currentPosition >= duration) player.seekToDefaultPosition()
                    player.prepare()
                }
                player.play()
            }
        }
    }

    fun previous() { controller?.seekToPrevious() }
    fun next() { controller?.seekToNext() }

    fun jumpTo(key: String) {
        val player = controller ?: return
        val index = queueIndex(player, key)
        if (index < 0) return
        player.seekToDefaultPosition(index)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    fun cycleRepeat() {
        val player = controller ?: return
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val player = controller ?: return
        if (speed in PLAYBACK_SPEEDS && player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
            player.setPlaybackSpeed(speed)
        }
    }

    // The media-session position only refreshes in steps, which made the
    // synced-lyrics highlight jump late/early against the audio. Anchor to
    // the player's reported position and extrapolate with the playback
    // speed between refreshes; re-anchor on seek/pause/speed change or
    // whenever the player disagrees by more than a moment.
    private var anchorPosition = 0L
    private var anchorTime = 0L
    private var anchorSpeed = 1f
    private var anchorPlaying = false

    fun position(): Long {
        val player = controller ?: return 0
        val reported = player.currentPosition.coerceAtLeast(0)
        val now = SystemClock.elapsedRealtime()
        val playing = player.isPlaying
        val speed = player.playbackParameters.speed
        // Capped extrapolation (U3): never more than 250 ms from the
        // player's own reported position and never past the duration.
        // The old 750 ms tolerance let the lyrics highlight run visibly
        // ahead of the audio before snapping back.
        val extrapolated = if (anchorPlaying) {
            CoreLogic.extrapolatedPosition(
                anchorPosition, anchorTime, now, anchorSpeed, reported, duration(),
            )
        } else null
        if (!playing || speed != anchorSpeed || extrapolated == null) {
            anchorPosition = reported
            anchorTime = now
            anchorSpeed = speed
            anchorPlaying = playing
            return reported
        }
        return extrapolated
    }
    fun duration(): Long = controller?.knownTrackDuration() ?: 0
    fun seekTo(position: Long) {
        anchorTime = 0L
        controller?.seekTo(position)
    }

    // Per-track lyrics timing adjustment (+/- 0.5s steps), for songs whose
    // source timestamps are simply wrong. Persisted per track.
    private val lyricsPrefs = app.getSharedPreferences("lyrics_timing", Context.MODE_PRIVATE)
    var lyricsOffsetRevision by mutableIntStateOf(0)
        private set

    // Keyed by source + track (U3): adjusting LRCLIB timing must not
    // shift YouTube captions for the same song. The pre-2.8.6 shared key
    // is read as a fallback until the user adjusts that source, so an
    // existing offset is not silently lost.
    fun lyricsOffsetMs(trackId: String, source: String): Long {
        val key = CoreLogic.lyricsOffsetKey(source, trackId)
        return if (lyricsPrefs.contains(key)) lyricsPrefs.getLong(key, 0L)
        else lyricsPrefs.getLong("offset_$trackId", 0L)
    }

    fun adjustLyricsOffset(trackId: String, source: String, deltaMs: Long) {
        val next = (lyricsOffsetMs(trackId, source) + deltaMs).coerceIn(-10_000, 10_000)
        lyricsPrefs.edit()
            .putLong(CoreLogic.lyricsOffsetKey(source, trackId), next)
            .apply()
        lyricsOffsetRevision++
    }

    private fun sharedTrackMeta(id: String): Pair<String, String>? = runCatching {
        val url = "https://www.youtube.com/oembed?url=" +
            "https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D$id&format=json"
        val json = JSONObject(java.net.URL(url).readText())
        val title = json.optString("title").ifBlank { return null }
        val author = json.optString("author_name").ifBlank { "Rhythmos" }
        title to author
    }.getOrNull()
    suspend fun loadLyrics(track: Track, captionsOnly: Boolean): Lyrics =
        if (captionsOnly) app.lyrics.findCaptions(track)
        // The player's duration only describes the current track; passing
        // it for another track poisoned the LRCLIB duration match (U3).
        else app.lyrics.find(track, if (playback.track?.id == track.id) duration() else 0L)

    fun toggleFavorite(track: Track) {
        favorites = if (favorites.any { it.id == track.id }) {
            favorites.filterNot { it.id == track.id }
        } else {
            listOf(track) + favorites
        }
        library.save("favorites", favorites)
    }

    fun createPlaylist(name: String, firstTrack: Track? = null) {
        val playlist = storeNewPlaylist(name, listOfNotNull(firstTrack))
        if (firstTrack != null) message = "Added to ${playlist.name}"
    }

    fun saveQueueAsPlaylist(name: String) {
        val tracks = playback.queue.map(QueueEntry::track).distinctBy(Track::id)
        if (tracks.isEmpty()) return
        val playlist = storeNewPlaylist(name, tracks)
        message = "Saved queue to ${playlist.name}"
    }

    private fun storeNewPlaylist(name: String, tracks: List<Track>): Playlist {
        val playlist = Playlist(UUID.randomUUID().toString(), name.trim(), tracks)
        savePlaylists(listOf(playlist) + playlists)
        return playlist
    }

    fun renamePlaylist(id: String, name: String) {
        savePlaylists(playlists.map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    fun deletePlaylist(id: String) {
        savePlaylists(playlists.filterNot { it.id == id })
    }

    fun duplicatePlaylist(id: String) {
        val original = playlists.firstOrNull { it.id == id } ?: return
        val name = "${original.name.take(53)} (copy)"
        savePlaylists(listOf(Playlist(UUID.randomUUID().toString(), name, original.tracks)) + playlists)
        message = "Created $name"
    }

    fun reorderPlaylist(id: String, order: List<String>) {
        val playlist = playlists.firstOrNull { it.id == id } ?: return
        val byId = playlist.tracks.associateBy(Track::id)
        val arranged = order.distinct().mapNotNull(byId::get)
        val moved = arranged.map(Track::id).toSet()
        val tracks = arranged + playlist.tracks.filterNot { it.id in moved }
        if (tracks == playlist.tracks) return
        savePlaylists(playlists.map { if (it.id == id) it.copy(tracks = tracks) else it })
        message = "Playlist order saved"
    }

    fun saveCatalogPlaylist(download: Boolean = false) {
        val group = catalogGroup ?: return
        if (savingCatalog || !download && playlists.any { it.sourceId == group.id }) return
        val loaded = groupTracks
        val next = groupNext
        savingCatalog = true
        viewModelScope.launch {
            try {
                val tracks = withContext(Dispatchers.IO) { app.catalog.fullCollection(group, loaded, next) }
                if (tracks.isEmpty()) {
                    message = "No songs to save."
                    return@launch
                }
                if (playlists.none { it.sourceId == group.id }) {
                    val playlist = Playlist(UUID.randomUUID().toString(), group.title.take(60), tracks, group.id)
                    savePlaylists(listOf(playlist) + playlists)
                }
                if (download) addDownloads(tracks, resumePaused = true) else message = "Saved ${tracks.size} songs to Playlists"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                message = "Couldn't fetch the full playlist. Try again."
            } finally {
                savingCatalog = false
            }
        }
    }

    /** Imports a public Spotify / YouTube Music playlist link as a new local playlist. */
    fun importPlaylist(link: String) {
        if (playlistImport.busy) return
        playlistImport = PlaylistImportUiState(busy = true, progress = "Reading the playlist link…")
        viewModelScope.launch {
            try {
                val result = PlaylistImporter(app.catalog).import(link) { progress ->
                    playlistImport = playlistImport.copy(progress = progress)
                }
                val date = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault())
                    .format(java.util.Date())
                val name = (result.name?.trim()?.takeIf(String::isNotEmpty)
                    ?: "Imported playlist · $date").take(60)
                val playlist = Playlist(UUID.randomUUID().toString(), name, result.tracks)
                savePlaylists(listOf(playlist) + playlists)
                playlistImport = PlaylistImportUiState(
                    result = result, playlistId = playlist.id, playlistName = playlist.name,
                )
                message = "Imported ${result.tracks.size} songs from ${result.sourceLabel}"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                playlistImport = PlaylistImportUiState(
                    error = error.message ?: "Couldn't import that playlist. Try again.",
                )
            }
        }
    }

    fun clearPlaylistImport() {
        if (!playlistImport.busy) playlistImport = PlaylistImportUiState()
    }

    fun addToPlaylist(id: String, track: Track) {
        val playlist = playlists.firstOrNull { it.id == id } ?: return
        if (playlist.tracks.any { it.id == track.id }) return
        savePlaylists(playlists.map {
            if (it.id == id) it.copy(tracks = it.tracks + track) else it
        })
        message = "Added to ${playlist.name}"
    }

    fun removeFromPlaylist(id: String, trackId: String) {
        savePlaylists(playlists.map { playlist ->
            if (playlist.id == id) playlist.copy(tracks = playlist.tracks.filterNot { it.id == trackId })
            else playlist
        })
        message = "Removed from playlist"
    }

    private fun savePlaylists(updated: List<Playlist>) {
        library.savePlaylists(updated)
        playlists = updated
    }

    fun addDownloads(tracks: List<Track>, resumePaused: Boolean = false) {
        val existing = offline.associateBy { it.track.id }
        val available = tracks.distinctBy(Track::id).filter { it.youtubeVideoId != null }
        val pending = available.filter { track ->
            val state = existing[track.id]?.state
            state == null || state == Download.STATE_FAILED
        }
        val paused = if (resumePaused) available.filter { existing[it.id]?.state == Download.STATE_STOPPED } else emptyList()
        val count = pending.size + paused.size
        if (count == 0) {
            message = "These songs are already saved or queued."
            return
        }
        try {
            paused.forEach { setDownloadPaused(it, false) }
            for (track in pending) {
                val request = DownloadRequest.Builder(track.id, track.uri)
                    .setMimeType(MimeTypes.AUDIO_MP4)
                    .setData(track.toJson().toString().encodeToByteArray())
                    .build()
                DownloadService.sendAddDownload(app, OfflineService::class.java, request, true)
            }
            message = if (count == 1) "Saving to Downloads/Rhythmos" else "Queued $count songs"
        } catch (error: IllegalStateException) {
            message = "Open Rhythmos to start the download."
        }
    }

    fun setDownloadPaused(track: Track, paused: Boolean) {
        if (paused) downloads.setStopReason(track.id, PAUSED_BY_USER)
        else DownloadService.sendSetStopReason(app, OfflineService::class.java, track.id, 0, true)
    }

    fun publishDownload(track: Track) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { app.publishDownload(track.id) }
                readDownloads()
                message = "Saved to Downloads/Rhythmos"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Could not save to Downloads. Check available storage and try again."
            }
        }
    }

    fun removeDownload(track: Track) {
        app.smartDownloads.untag(track.id)
        DownloadService.sendRemoveDownload(app, OfflineService::class.java, track.id, false)
    }

    fun removeSmartDownloads() {
        val count = app.smartDownloads.removeAll()
        message = if (count == 0) "No smart downloads to remove"
            else "Removed $count smart ${if (count == 1) "download" else "downloads"}"
    }

    fun storagePermissionDenied() {
        message = "Allow storage access to save songs in Downloads."
    }

    fun importFiles(uris: List<Uri>) {
        viewModelScope.launch {
            val accepted = withContext(Dispatchers.IO) {
                uris.distinct().mapNotNull { uri ->
                    runCatching {
                        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        library.readLocalFile(uri)
                    }.getOrNull()
                }
            }
            val newItems = accepted.filter { item -> imported.none { it.localUri == item.localUri } }
            imported = imported + newItems
            library.save("files", imported)
            if (accepted.size < uris.size) message = "Some files could not be added."
        }
    }

    fun clearMessage() { message = null }

    fun refreshProgress() {
        val inProgress = downloads.currentDownloads.associateBy { it.request.id }
        val time = SystemClock.elapsedRealtime()
        val waiting = downloads.notMetRequirements != 0
        transferSamples.keys.retainAll(inProgress.keys)
        offline = offline.map { item ->
            val download = inProgress[item.track.id] ?: return@map item
            val bytes = download.bytesDownloaded
            item.copy(
                state = download.state, percent = download.percentDownloaded.toInt(), bytes = bytes,
                totalBytes = download.contentLength, waitingForNetwork = waiting,
                bytesPerSecond = sampleDownload(download, bytes, time),
            )
        }
    }

    fun refreshDownloads() = readDownloads()

    private fun sampleDownload(download: Download, bytes: Long, time: Long): Long {
        val id = download.request.id
        if (download.state != Download.STATE_DOWNLOADING) {
            transferSamples.remove(id)
            return 0
        }
        val previous = transferSamples[id]
        if (previous == null || bytes < previous.bytes) {
            transferSamples[id] = TransferSample(bytes, time, 0, time)
            return 0
        }
        val elapsed = time - previous.time
        if (elapsed < 350) return previous.speed
        val delta = bytes - previous.bytes
        val lastBytesTime = if (delta > 0) time else previous.lastBytesTime
        val instantaneous = delta * 1000 / elapsed
        val rate = when {
            time - lastBytesTime > 2_000 -> 0L
            previous.speed == 0L -> instantaneous
            else -> (previous.speed * 0.65 + instantaneous * 0.35).toLong()
        }
        transferSamples[id] = TransferSample(bytes, time, rate, lastBytesTime)
        return rate
    }

    private fun showPlayer(player: Player) {
        val track = Track.fromItem(player.currentMediaItem)
        val error = player.playerError
        playback = Playback(
            track = track,
            playing = player.playWhenReady && player.playbackState in Player.STATE_BUFFERING..Player.STATE_READY,
            buffering = player.playbackState == Player.STATE_BUFFERING,
            canGoBack = player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS),
            canGoForward = player.hasNextMediaItem(),
            queue = (0 until player.mediaItemCount).mapNotNull { index ->
                val item = player.getMediaItemAt(index)
                val key = Track.queueKey(item) ?: return@mapNotNull null
                Track.fromItem(item)?.let { QueueEntry(key, index, it) }
            },
            queueIndex = player.currentMediaItemIndex,
            repeat = player.repeatMode,
            speed = player.playbackParameters.speed,
            error = error?.let(::playbackError),
            sourceLabel = track?.let { app.catalog.sourceLabel(it.id) },
            viewsLabel = track?.let { app.catalog.statsLabel(it.id) },
        )
        if (player.isPlaying && track != null && recent.firstOrNull()?.id != track.id) {
            recent = (listOf(track) + recent.filterNot { it.id == track.id }).take(30)
            library.save("recent", recent)
        }
        // Fetch the original video's like count once per track, then
        // refresh the stats line if this track is still playing.
        if (track != null && track.localUri == null &&
            !app.catalog.hasLikeCount(track.id) && likeFetchAttempted.add(track.id)
        ) {
            viewModelScope.launch(Dispatchers.IO) {
                app.catalog.fetchLikeCount(track.id)
                withContext(Dispatchers.Main) {
                    if (playback.track?.id == track.id) {
                        playback = playback.copy(viewsLabel = app.catalog.statsLabel(track.id))
                    }
                }
            }
        }
    }

    private val likeFetchAttempted = mutableSetOf<String>()

    private fun playbackError(error: PlaybackException): String {
        return if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) {
            "Check your connection or choose a downloaded track."
        } else {
            "This track is unavailable right now. Tap play to retry." +
                app.catalog.lastStreamReport().takeIf { it.isNotBlank() }
                    ?.let { "\n($it)" }.orEmpty()
        }
    }

    private fun readDownloads() {
        if (offlineJob?.isActive == true) {
            refreshAgain = true
            return
        }
        offlineJob = viewModelScope.launch {
            do {
                refreshAgain = false
                offline = withContext(Dispatchers.IO) {
                    val saved = mutableListOf<OfflineTrack>()
                    downloads.downloadIndex.getDownloads().use { cursor ->
                        while (cursor.moveToNext()) {
                            val download = cursor.download
                            val track = runCatching {
                                Track.fromJson(JSONObject(download.request.data.decodeToString()))
                            }.getOrNull() ?: continue
                            val published = download.state == Download.STATE_COMPLETED && app.savedAudio.find(track.id) != null
                            val state = if (download.state == Download.STATE_COMPLETED && !published &&
                                !app.hasCachedDownload(download)
                            ) Download.STATE_FAILED else download.state
                            saved += OfflineTrack(track, state, download.percentDownloaded.toInt(),
                                download.bytesDownloaded, download.contentLength, published = published)
                        }
                    }
                    saved.asReversed()
                }
            } while (refreshAgain)
            refreshProgress()
        }
    }

    override fun onCleared() {
        downloads.removeListener(downloadListener)
        controller?.removeListener(playerListener)
        MediaController.releaseFuture(controllerFuture)
        super.onCleared()
    }

    private companion object {
        const val PAUSED_BY_USER = 1
    }
}
