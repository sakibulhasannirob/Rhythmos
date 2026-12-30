@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import android.net.ConnectivityManager
import android.os.Handler
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val QUEUE_PAGE_EXTRA = "com.taikoris.rhythmos.QUEUE_PAGE"
internal const val AUTOPLAY_EXTRA = "com.taikoris.rhythmos.AUTOPLAY"

internal data class QueuePage(val group: CatalogGroup, val cursor: String) {
    fun toJson() = JSONObject().put("id", group.id).put("title", group.title)
        .put("params", group.params).put("cursor", cursor)

    companion object {
        fun fromJson(json: JSONObject) = QueuePage(
            CatalogGroup(json.getString("id"), json.getString("title"), "", null,
                json.optString("params").ifBlank { null }),
            json.getString("cursor"),
        )
    }
}

internal fun MediaItem.queuePage(): QueuePage? = mediaMetadata.extras?.getString(QUEUE_PAGE_EXTRA)?.let {
    runCatching { QueuePage.fromJson(JSONObject(it)) }.getOrNull()
}

/**
 * Identity of a song regardless of upload: the same track exists on
 * YouTube Music under several video ids (album cut, single, official
 * video), so id-only dedupe let autoplay bounce A -> B -> A again.
 * Normalised title + primary artist catches those alternate uploads.
 */
internal fun Track.songKey(): String {
    fun clean(value: String) = value.lowercase()
        .replace(Regex("\\([^)]*\\)|\\[[^]]*]"), " ")
        .replace(Regex("\\b(feat|ft|featuring)\\b.*$"), " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
    val artist = clean(artist.removeSuffix("- Topic")).substringBefore(" ")
    return clean(title) + "|" + artist
}

internal fun MediaItem.isAutoplay() = mediaMetadata.extras?.getBoolean(AUTOPLAY_EXTRA) == true

internal fun MediaItem.withQueuePage(page: QueuePage?): MediaItem {
    val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply {
        if (page == null) remove(QUEUE_PAGE_EXTRA)
        else putString(QUEUE_PAGE_EXTRA, page.toJson().toString())
    }
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

internal class QueueAutoplay(private val app: RhythmosApp, private val player: Player) : Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(player.applicationLooper)
    private val connection = app.getSystemService(ConnectivityManager::class.java)
    private val review = Runnable { inspect() }
    private var fetching: Job? = null
    private var tail: Tail? = null
    private var attempts = 0
    // Songs actually heard this session (ids + songKeys), newest last.
    // Autoplay must never re-pick these, even under a different video id
    // or after old queue items were trimmed away.
    private val played = LinkedHashSet<String>()
    private var retryAt = 0L
    private var closed = false

    init {
        player.addListener(this)
        app.streamingSettings.onAutoplayChanged = { schedule(0) }
    }

    override fun onEvents(player: Player, events: Player.Events) = schedule(0)

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        Track.fromItem(mediaItem)?.let(::rememberPlayed)
    }

    private fun rememberPlayed(track: Track) {
        played.remove(track.id); played.add(track.id)
        val key = track.songKey()
        played.remove(key); played.add(key)
        while (played.size > 120) played.remove(played.first())
    }

    private fun schedule(delay: Long) {
        if (closed) return
        handler.removeCallbacks(review)
        handler.postDelayed(review, delay)
    }

    private fun inspect() {
        if (!app.streamingSettings.autoplay || player.repeatMode != Player.REPEAT_MODE_OFF) {
            for (index in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1) {
                if (player.getMediaItemAt(index).isAutoplay()) player.removeMediaItem(index)
            }
        }
        if (!player.playWhenReady || player.playerError != null || player.playbackState == Player.STATE_IDLE ||
            player.repeatMode == Player.REPEAT_MODE_ONE
        ) return
        val ended = player.playbackState == Player.STATE_ENDED
        if (player.currentMediaItemIndex < player.mediaItemCount - 1) return
        val timeRemaining = (player.duration - player.currentPosition) / player.playbackParameters.speed
        if (!ended && (player.duration <= 0 || timeRemaining > 35_000)) {
            schedule(1_500)
            return
        }
        val current = snapshot() ?: return
        if (tail != current) {
            tail = current
            attempts = 0
            retryAt = 0L
        }
        if (current.page == null && (!app.streamingSettings.autoplay || player.repeatMode != Player.REPEAT_MODE_OFF)) return
        if (fetching?.isActive == true || attempts >= 2) return
        if (connection?.activeNetwork == null) {
            if (!ended) schedule(4_000)
            return
        }
        val remaining = retryAt - SystemClock.elapsedRealtime()
        if (remaining > 0) {
            schedule(remaining)
            return
        }

        val tracks = List(current.count) { Track.fromItem(player.getMediaItemAt(it)) }.filterNotNull()
        Track.fromItem(player.currentMediaItem)?.let(::rememberPlayed)
        val seeds = tracks.asReversed().filter { it.youtubeVideoId != null }.distinctBy(Track::id).take(3)
        if (current.page == null && seeds.isEmpty()) return
        val existing = tracks.map(Track::id).toSet()
        // Everything already queued, heard this session, or in the saved
        // recent list is off-limits for autoplay picks - by id and by
        // songKey, so an alternate upload of a just-played song cannot
        // bounce back in as the "next" song.
        val recent = runCatching { MusicLibrary(app).read("recent") }.getOrDefault(emptyList())
        val excludedIds = existing + played + recent.map(Track::id)
        val excludedKeys = tracks.map { it.songKey() }.toSet() + played +
            recent.map { it.songKey() }
        attempts++
        fetching = scope.launch {
            try {
                val batch = withContext(Dispatchers.IO) {
                    current.page?.let { page ->
                        app.catalog.followCollection(page, existing)
                    } ?: CatalogPage(
                        buildList {
                            val seenIds = excludedIds.toMutableSet()
                            val seenKeys = excludedKeys.toMutableSet()
                            for (seed in seeds) {
                                if (size >= 6) break
                                for (candidate in app.catalog.radio(seed)) {
                                    if (size >= 6) break
                                    if (candidate.id in seenIds || candidate.songKey() in seenKeys) continue
                                    seenIds += candidate.id
                                    seenKeys += candidate.songKey()
                                    add(candidate)
                                }
                            }
                        }, null,
                    )
                }
                if (snapshot() != current) return@launch
                if (!player.playWhenReady || player.repeatMode == Player.REPEAT_MODE_ONE ||
                    (current.page == null && (!app.streamingSettings.autoplay || player.repeatMode != Player.REPEAT_MODE_OFF))
                ) {
                    attempts--
                    return@launch
                }
                val nextPage = current.page?.let { source -> batch.next?.let { QueuePage(source.group, it) } }
                val low = app.streamingSettings.preferLowAudio()
                val suggestions = current.page == null
                val items = batch.items.mapIndexed { index, track ->
                    track.mediaItem(low, nextPage.takeIf { index == batch.items.lastIndex }, suggestions)
                }
                if (items.isNotEmpty()) {
                    val wasEnded = player.playbackState == Player.STATE_ENDED
                    clearPage(current.pageIndex)
                    player.addMediaItems(items)
                    if (wasEnded) player.seekToDefaultPosition(current.count)
                    if (suggestions) trimPlayedSuggestions()
                } else if (current.page != null && nextPage == null) {
                    clearPage(current.pageIndex)
                } else {
                    attempts = 2
                }
            } catch (_: IOException) {
                retryAt = SystemClock.elapsedRealtime() + 5_000L
            } finally {
                schedule(0)
            }
        }
    }

    private fun trimPlayedSuggestions() {
        val cutoff = player.currentMediaItemIndex - 50
        for (index in cutoff downTo 0) {
            if (player.getMediaItemAt(index).isAutoplay()) player.removeMediaItem(index)
        }
    }

    private fun snapshot(): Tail? {
        val count = player.mediaItemCount
        if (count == 0) return null
        val last = player.getMediaItemAt(count - 1)
        for (index in count - 1 downTo 0) {
            val page = player.getMediaItemAt(index).queuePage()
            if (page != null) return Tail(count, Track.queueKey(last) ?: last.mediaId, index, page)
        }
        return Tail(count, Track.queueKey(last) ?: last.mediaId, -1, null)
    }

    private fun clearPage(index: Int) {
        if (index < 0) return
        player.replaceMediaItem(index, player.getMediaItemAt(index).withQueuePage(null))
    }

    fun close() {
        closed = true
        app.streamingSettings.onAutoplayChanged = null
        scope.cancel()
        player.removeListener(this)
        handler.removeCallbacks(review)
    }

    private data class Tail(val count: Int, val id: String, val pageIndex: Int, val page: QueuePage?)
}
