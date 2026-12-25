@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import com.zemer.cipher.ZemerCipher
import okhttp3.OkHttpClient

class RhythmosApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Signature/n deciphering + BotGuard PoToken for the WEB_REMIX pass.
        runCatching { ZemerCipher.initialize(this) }
    }

    internal val catalog = MusicCatalog(this)
    internal val sleepTimer by lazy { PlaybackSleepTimer() }
    internal val streamingSettings by lazy { StreamingSettings(this) }
    internal val themeSettings by lazy { ThemeSettings(this) }
    internal val smartDownloads by lazy { SmartDownloads(this) }
    internal val savedAudio by lazy { SavedAudio(this) }
    internal val updates by lazy { AppUpdates(this) }
    internal val lyrics by lazy { LyricsRepository(this, catalog) }
    internal val recognition by lazy { SongRecognition(this) }
    private val database by lazy { StandaloneDatabaseProvider(this) }
    private val offlineCache by lazy {
        SimpleCache(File(filesDir, "music"), NoOpCacheEvictor(), database)
    }
    private val playbackCache by lazy {
        SimpleCache(File(cacheDir, "streamed-audio"), LeastRecentlyUsedCacheEvictor(64L * 1024 * 1024), database)
    }
    private val http by lazy {
        DefaultHttpDataSource.Factory()
            .setUserAgent(MusicCatalog.AUDIO_UA)
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(15_000)
    }
    private val audioHttp by lazy {
        DefaultHttpDataSource.Factory()
            .setUserAgent(MusicCatalog.AUDIO_UA)
            // Mobile data in BD can stall well past 6s on a healthy stream;
            // a read timeout here surfaces as "track unavailable".
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
    }
    private fun resolveStream(uri: Uri): Uri {
        if (uri.host != Track.STREAM_HOST) return uri
        val file = uri.lastPathSegment.orEmpty()
        val id = file.substringBefore('.')
        if (file.endsWith(".mp4")) {
            val height = file.substringAfter('.').substringBefore('.').toIntOrNull() ?: 360
            return catalog.videoUri(id, height)
        }
        return catalog.streamUri(
            id,
            lowBandwidth = file.endsWith(".low.m4a"),
            title = uri.getQueryParameter("t"),
            artist = uri.getQueryParameter("a"),
        )
    }
    private fun upstream(network: HttpDataSource.Factory = http) = ResolvingDataSource.Factory(
        DefaultDataSource.Factory(this, network),
    ) { spec ->
        val uri = resolveStream(spec.uri)
        if (uri.host?.endsWith(".googlevideo.com") == true) {
            // googlevideo checks the user agent against the issuing client.
            val id = spec.uri.lastPathSegment.orEmpty().substringBefore('.')
            spec.buildUpon().setUri(uri)
                .setHttpRequestHeaders(mapOf("User-Agent" to catalog.streamUserAgent(id)))
                .build()
        } else {
            spec.withUri(uri)
        }
    }
    private val videoUpstream by lazy { upstream() }
    @Volatile private var audioPriority = false
    private val downloadManager = lazy {
        val client = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS).build()
        val downloadHttp = OkHttpDataSource.Factory(client).setUserAgent(MusicCatalog.AUDIO_UA)
        val source = CacheDataSource.Factory().setCache(offlineCache)
            .setUpstreamDataSourceFactory(upstream(downloadHttp))
        val workers = Executors.newFixedThreadPool(3)
        val probe = client.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
        val connectivity = getSystemService(ConnectivityManager::class.java)
        DownloadManager(this, DefaultDownloadIndex(database)) { request ->
            AudioDownloader(request, offlineCache, source, downloadHttp, probe, workers,
                { !audioPriority && connectivity?.activeNetwork != null && !connectivity.isActiveNetworkMetered },
                ::resolveStream, catalog::forgetStream, savedAudio,
            )
        }.apply {
            maxParallelDownloads = if (audioPriority) 1 else 3
            requirements = downloadRequirements()
            resumeDownloads()
        }
    }
    internal val downloads by downloadManager

    internal fun setAudioPriority(enabled: Boolean) {
        if (audioPriority == enabled) return
        audioPriority = enabled
        if (downloadManager.isInitialized()) downloads.maxParallelDownloads = if (enabled) 1 else 3
    }

    internal fun downloadRequirements() = Requirements(
        if (streamingSettings.wifiDownloads) Requirements.NETWORK_UNMETERED else Requirements.NETWORK,
    )

    internal fun hasCachedDownload(download: Download) = savedAudio.cachedLength(download.request, offlineCache) > 0

    internal fun publishDownload(id: String) {
        val download = downloads.downloadIndex.getDownload(id)?.takeIf { it.state == Download.STATE_COMPLETED }
            ?: throw IOException("The download is no longer available.")
        savedAudio.publishCached(download.request, offlineCache)
    }

    internal fun audioSourceFactory(): DefaultMediaSourceFactory {
        val recentAudio = CacheDataSource.Factory()
            .setCache(playbackCache)
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(this, audioHttp))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val resolvedAudio = ResolvingDataSource.Factory(recentAudio) { spec ->
            val uri = resolveStream(spec.uri)
            val format = uri.getQueryParameter("itag")
            // Byte ranges belong to one encoding, including when the requested quality falls back to another format.
            val key = format?.let { "${spec.uri}#$it" } ?: uri.toString()
            val id = spec.uri.lastPathSegment.orEmpty().substringBefore('.')
            spec.buildUpon().setUri(uri).setKey(key)
                .setHttpRequestHeaders(mapOf("User-Agent" to catalog.streamUserAgent(id)))
                .build()
        }
        val remoteAudio = CacheDataSource.Factory()
            .setCache(offlineCache)
            .setCacheWriteDataSinkFactory(null)
            .setUpstreamDataSourceFactory(resolvedAudio)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val sources = ResolvingDataSource.Factory(DefaultDataSource.Factory(this, remoteAudio)) { spec ->
            val uri = spec.uri
            if (uri.host != Track.STREAM_HOST) return@Factory spec
            val file = uri.lastPathSegment.orEmpty()
            val id = file.substringBefore('.')
            savedAudio.find(id)?.let { return@Factory spec.withUri(it) }
            if (file.endsWith(".low.m4a")) {
                val standard = "https://${Track.STREAM_HOST}/$id.m4a"
                val bytes = ContentMetadata.getContentLength(offlineCache.getContentMetadata(standard))
                if (bytes > 0 && offlineCache.isCached(standard, 0, bytes)) return@Factory spec.withUri(Uri.parse(standard))
            }
            spec
        }
        return DefaultMediaSourceFactory(sources).setLoadErrorHandlingPolicy(AudioLoadErrorPolicy(catalog))
    }

    internal fun videoSourceFactory() = DefaultMediaSourceFactory(videoUpstream)
        .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(2))
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var resume: PlaybackResume? = null
    private var continuity: AudioContinuity? = null
    private var autoplay: QueueAutoplay? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as RhythmosApp
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(app.audioSourceFactory())
            .setBandwidthMeter(app.streamingSettings.bandwidthMeter)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMsForStreaming(35_000, 120_000, 1_200, 3_500)
                    .setPrioritizeTimeOverSizeThresholdsForStreaming(true)
                    .build(),
            )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        resume = PlaybackResume(this, player, app.streamingSettings)
        continuity = AudioContinuity(app, player)
        autoplay = QueueAutoplay(app, player)
        app.sleepTimer.attach(player)
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).putExtra(OPEN_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> {
                    return Futures.immediateFuture(
                        if (controller.isTrusted || controller.packageName == packageName) mediaItems
                        else mutableListOf()
                    )
                }
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        (application as RhythmosApp).sleepTimer.detach()
        autoplay?.close()
        autoplay = null
        continuity?.close()
        continuity = null
        resume?.close()
        resume = null
        session?.let {
            it.player.release()
            it.release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        const val OPEN_PLAYER = "open_player"
    }
}

class OfflineService : DownloadService(
    10, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, "offline_music",
    R.string.download_channel, R.string.download_channel_description,
) {
    override fun getDownloadManager(): DownloadManager = (application as RhythmosApp).downloads
    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val openApp = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).putExtra(OPEN_DOWNLOADS, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return DownloadNotificationHelper(this, "offline_music")
            .buildProgressNotification(this, R.drawable.ic_download, openApp, null, downloads, notMetRequirements)
    }

    companion object {
        const val OPEN_DOWNLOADS = "open_downloads"
    }
}
