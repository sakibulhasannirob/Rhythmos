@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.SystemClock
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

internal class AudioContinuity(private val app: RhythmosApp, private val player: ExoPlayer) : Player.Listener {
    private val handler = Handler(player.applicationLooper)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private var closed = false
    private var currentItem: MediaItem? = null
    private var currentTrack: Track? = null
    private var bufferingSince = 0L
    private var errorRetries = 0
    private var retryItem: MediaItem? = null
    // CEO update 1: never dead-end on an unavailable track. Remember failed
    // ids briefly, auto-skip to the next playable song with a small toast,
    // and only stop after several skips in a row (likely no network).
    private val failedAt = mutableMapOf<String, Long>()
    private var consecutiveSkips = 0
    private val review = Runnable { inspectPlayback() }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            handler.post {
                if (closed || !player.playWhenReady) return@post
                val failure = player.playerError?.errorCode
                if (failure == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    failure == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                ) {
                    Track.fromItem(player.currentMediaItem)?.youtubeVideoId?.let { id ->
                        app.catalog.forgetStream(id)
                        player.prepare()
                    }
                }
            }
        }
    }
    private val registered = runCatching {
        connectivity?.registerDefaultNetworkCallback(callback)
        connectivity != null
    }.getOrDefault(false)

    init {
        player.addListener(this)
        handler.post(review)
    }

    override fun onPlayerError(error: PlaybackException) {
        // A gated/expired stream URL (403/410) or a dropped connection should
        // heal itself: forget the cached stream, resolve a fresh one from the
        // client ladder, and resume where playback stopped. Only give up to
        // the manual "tap play to retry" message after a few attempts.
        val item = player.currentMediaItem ?: return
        if (item != retryItem) {
            retryItem = item
            errorRetries = 0
        }
        val id = Track.fromItem(item)?.youtubeVideoId ?: return
        // A resolve timeout already spent the whole budget across every
        // client; retrying it only multiplies the spinner. Surface it.
        val timedOut = generateSequence(error as Throwable?) { it.cause }
            .any { it.message?.contains("timeout:") == true } ||
            app.catalog.lastStreamReport().contains("timeout:")
        if (timedOut) {
            skipUnavailable(id)
            return
        }
        if (!player.playWhenReady) return
        if (errorRetries >= app.catalog.cachedStreamConfig().errorRetries) {
            skipUnavailable(id)
            return
        }
        errorRetries += 1
        val position = player.currentPosition.coerceAtLeast(0)
        val index = player.currentMediaItemIndex
        if (errorRetries == 1) {
            // Auto-heal: pull the freshest client list before resolving again.
            Thread { runCatching { app.catalog.currentStreamConfig(forceRefresh = true) } }.start()
        }
        handler.postDelayed({
            if (closed || player.currentMediaItem != item || !player.playWhenReady) return@postDelayed
            app.catalog.forgetStream(id)
            player.seekTo(index, position)
            player.prepare()
            player.play()
        }, 600L * errorRetries)
    }

    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_READY) {
            errorRetries = 0
            if (player.isPlaying) consecutiveSkips = 0
        }
    }

    private fun skipUnavailable(failedId: String) {
        if (closed || !player.playWhenReady) return
        failedAt[failedId] = SystemClock.elapsedRealtime()
        failedAt.entries.removeAll { SystemClock.elapsedRealtime() - it.value > 10 * 60_000L }
        val hasNext = player.nextMediaItemIndex in 0 until player.mediaItemCount &&
            player.nextMediaItemIndex != player.currentMediaItemIndex
        if (!hasNext || consecutiveSkips >= 5) {
            // Nothing playable ahead (or everything is failing): stop cleanly
            // instead of looping; the manual retry message stays as last resort.
            player.pause()
            return
        }
        consecutiveSkips += 1
        errorRetries = 0
        retryItem = null
        Toast.makeText(
            app, "That track is unavailable — playing the next one", Toast.LENGTH_SHORT,
        ).show()
        player.seekToNextMediaItem()
        player.prepare()
        player.play()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        handler.removeCallbacks(review)
        handler.post(review)
    }

    private fun inspectPlayback() {
        val item = player.currentMediaItem
        if (item != currentItem) {
            currentItem = item
            currentTrack = Track.fromItem(item)
            bufferingSince = 0L
        }
        val state = player.playbackState
        val track = currentTrack
        if (item == null || track == null || !player.playWhenReady || state !in Player.STATE_BUFFERING..Player.STATE_READY) {
            app.setAudioPriority(false)
            configurePreload(false)
            bufferingSince = 0L
            return
        }

        val position = player.currentPosition.coerceAtLeast(0)
        val buffered = player.bufferedPosition
        val fullyBuffered = player.duration > 0 && buffered >= player.duration - 250
        val remainingBuffer = (buffered - position).coerceAtLeast(0) / player.playbackParameters.speed
        val streaming = track.youtubeVideoId != null
        val needsBuffer = streaming &&
            (state == Player.STATE_BUFFERING || (!fullyBuffered && remainingBuffer < 12_000))
        app.setAudioPriority(needsBuffer)
        val hasNext = player.nextMediaItemIndex in 0 until player.mediaItemCount &&
            player.nextMediaItemIndex != player.currentMediaItemIndex
        configurePreload(state == Player.STATE_READY && player.isPlaying && hasNext &&
            (!streaming || fullyBuffered || remainingBuffer >= 20_000) && app.streamingSettings.canPreloadAudio())
        if (streaming && state == Player.STATE_BUFFERING) {
            val now = SystemClock.elapsedRealtime()
            if (bufferingSince == 0L) bufferingSince = now
            // Watchdog: buffering forever (capped stream, hung resolve)
            // must resolve to a retry or a visible stop, not a spinner.
            if (now - bufferingSince > 45_000 && player.playWhenReady) {
                bufferingSince = now
                val id = track.youtubeVideoId
                if (id != null && app.catalog.isResolving(id)) {
                    // A resolve for this track is already in flight; a
                    // forget + prepare here would spawn a duplicate one
                    // racing it. Wait for the next watchdog pass instead.
                } else if (id != null && errorRetries < app.catalog.cachedStreamConfig().errorRetries) {
                    errorRetries += 1
                    app.catalog.forgetStream(id)
                    player.seekTo(player.currentMediaItemIndex, position)
                    player.prepare()
                    player.play()
                } else if (id != null) {
                    skipUnavailable(id)
                } else {
                    player.pause()
                }
            }
            val patience = if (position > 500) 8_000 else 12_000
            if (app.streamingSettings.allowsLowerAudio && now - bufferingSince >= patience && connectivity?.activeNetwork != null &&
                !item.isLowAudio() && app.catalog.hasLowerAudio(track.id)
            ) {
                app.streamingSettings.rememberSlowAudio()
                val index = player.currentMediaItemIndex
                player.replaceMediaItem(index, item.withAudioQuality(track, low = true))
                player.seekTo(index, position)
                bufferingSince = 0L
            }
        } else {
            bufferingSince = 0L
            updateUpcomingQuality()
        }
        handler.removeCallbacks(review)
        handler.postDelayed(review, 750L)
    }

    private fun configurePreload(enabled: Boolean) {
        val configuration = if (enabled) NEXT_TRACK_PRELOAD else ExoPlayer.PreloadConfiguration.DEFAULT
        if (player.preloadConfiguration.targetPreloadDurationUs != configuration.targetPreloadDurationUs) {
            player.preloadConfiguration = configuration
        }
    }

    private fun updateUpcomingQuality() {
        val index = player.nextMediaItemIndex
        if (index !in 0 until player.mediaItemCount || index == player.currentMediaItemIndex) return
        val item = player.getMediaItemAt(index)
        val low = app.streamingSettings.preferLowAudio()
        if (item.isLowAudio() == low) return
        val track = Track.fromItem(item)?.takeIf { it.youtubeVideoId != null } ?: return
        player.replaceMediaItem(index, item.withAudioQuality(track, low))
    }

    private fun MediaItem.isLowAudio() = localConfiguration?.uri?.lastPathSegment?.endsWith(".low.m4a") == true

    private fun MediaItem.withAudioQuality(track: Track, low: Boolean) = buildUpon()
        .setUri(track.audioUri(low)).setMimeType(null).build()

    fun close() {
        closed = true
        if (registered) connectivity?.unregisterNetworkCallback(callback)
        handler.removeCallbacksAndMessages(null)
        player.removeListener(this)
        app.setAudioPriority(false)
    }

    private companion object {
        val NEXT_TRACK_PRELOAD = ExoPlayer.PreloadConfiguration(5_000_000L)
    }
}

internal class AudioLoadErrorPolicy(private val catalog: MusicCatalog) :
    // Two retries, not five (H3): every retry re-enters the resolving
    // data source, so five retries could mean five full ladder passes.
    DefaultLoadErrorHandlingPolicy(2) {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        // A resolve that already spent its whole budget (timeout) or
        // failed on every client will not heal by immediate re-resolve;
        // surface it to AudioContinuity's skip/retry logic instead.
        val resolveFailed = generateSequence(info.exception as Throwable?) { it.cause }
            .any {
                it.message?.contains("timeout:") == true ||
                    it.message?.contains("did not offer an audio stream") == true
            }
        if (resolveFailed) return C.TIME_UNSET
        val delay = super.getRetryDelayMsFor(info)
        val uri = info.loadEventInfo.dataSpec.uri
        if (delay == C.TIME_UNSET || uri.host != Track.STREAM_HOST) return delay
        val status = (info.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        if (status in listOf(403, 404, 410) && info.errorCount == 1) {
            val id = uri.lastPathSegment.orEmpty().substringBefore('.')
            if (VideoId.matches(id)) catalog.forgetStream(id)
        }
        return if (status == 429) maxOf(delay, 2_000L) else minOf(delay, 1_500L)
    }
}
