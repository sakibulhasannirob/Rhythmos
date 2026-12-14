@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

internal enum class SmartDownloadCap(val label: String, val megabytes: Int) {
    Mb500("500 MB", 500),
    Gb1("1 GB", 1_024),
    Gb2("2 GB", 2_048),
    Gb5("5 GB", 5_120),
}

/**
 * Smart Downloads: keeps liked + recently played songs downloaded for offline
 * listening, within a storage cap. Only songs this feature added itself are
 * ever trimmed or removed — manual downloads are never touched. The set of
 * smart-downloaded ids (in the order they were added) is persisted so
 * trimming survives restarts.
 */
internal class SmartDownloads(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = context.getSharedPreferences("smart_downloads", Context.MODE_PRIVATE)

    var enabled by mutableStateOf(preferences.getBoolean("enabled", false))
        private set
    var paused by mutableStateOf(preferences.getBoolean("paused", false))
        private set
    var wifiOnly by mutableStateOf(preferences.getBoolean("wifi_only", true))
        private set
    var cap by mutableStateOf(
        SmartDownloadCap.entries.firstOrNull { it.name == preferences.getString("cap", null) }
            ?: SmartDownloadCap.Gb1,
    )
        private set
    var smartIds by mutableStateOf(readIds())
        private set

    private fun readIds(): List<String> =
        preferences.getString("smart_ids", "").orEmpty()
            .split('\n').filter(String::isNotBlank).distinct()

    private fun saveIds(ids: List<String>) {
        smartIds = ids
        preferences.edit().putString("smart_ids", ids.joinToString("\n")).apply()
    }

    fun tag(ids: List<String>) = saveIds((smartIds + ids).distinct())

    fun untag(id: String) = saveIds(smartIds.filterNot { it == id })

    fun updateEnabled(value: Boolean) {
        enabled = value
        preferences.edit().putBoolean("enabled", value).apply()
        if (value) {
            schedule()
            refreshNow()
        } else {
            WorkManager.getInstance(appContext).cancelUniqueWork(PERIODIC_WORK)
            WorkManager.getInstance(appContext).cancelUniqueWork(REFRESH_WORK)
        }
    }

    fun updatePaused(value: Boolean) {
        paused = value
        preferences.edit().putBoolean("paused", value).apply()
        if (!value && enabled) refreshNow()
    }

    fun updateWifiOnly(value: Boolean) {
        wifiOnly = value
        preferences.edit().putBoolean("wifi_only", value).apply()
        if (enabled) schedule(replace = true)
    }

    fun updateCap(value: SmartDownloadCap) {
        cap = value
        preferences.edit().putString("cap", value.name).apply()
        if (enabled) refreshNow()
    }

    fun schedule(replace: Boolean = false) {
        if (!enabled) return
        val policy = if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            PERIODIC_WORK, policy,
            PeriodicWorkRequestBuilder<SmartDownloadWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints()).build(),
        )
    }

    fun refreshNow() {
        if (!enabled || paused) return
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            REFRESH_WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<SmartDownloadWorker>()
                .setConstraints(constraints()).build(),
        )
    }

    private fun constraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(true)
        .build()

    /**
     * Queues liked + recent songs that are not downloaded yet, newest first,
     * until the projected smart-download size reaches the cap. Trims the
     * oldest smart downloads first if already over the cap.
     * Returns how many songs were queued.
     */
    fun sync(): Int {
        if (!enabled || paused) return 0
        val app = appContext as RhythmosApp
        val library = MusicLibrary(appContext)
        val candidates = (library.read("favorites") + library.read("recent"))
            .distinctBy(Track::id)
            .filter { it.youtubeVideoId != null }
        val existing = mutableMapOf<String, Download>()
        app.downloads.downloadIndex.getDownloads().use { cursor ->
            while (cursor.moveToNext()) existing[cursor.download.request.id] = cursor.download
        }
        // Forget tags for downloads the user removed themselves.
        saveIds(smartIds.filter { it in existing })
        val capBytes = cap.megabytes.toLong() * 1024 * 1024
        fun sizeOf(id: String): Long {
            val download = existing[id] ?: return ESTIMATED_SONG_BYTES
            return maxOf(download.contentLength, download.bytesDownloaded, ESTIMATED_SONG_BYTES / 2)
        }
        var smartBytes = smartIds.sumOf(::sizeOf)
        // Trim oldest smart downloads (never manual ones) when over the cap.
        val candidateIds = candidates.map(Track::id).toSet()
        for (id in smartIds.toList()) {
            if (smartBytes <= capBytes) break
            if (id in candidateIds) continue
            DownloadService.sendRemoveDownload(app, OfflineService::class.java, id, false)
            smartBytes -= sizeOf(id)
            untag(id)
        }
        var queued = 0
        for (track in candidates) {
            if (smartBytes + ESTIMATED_SONG_BYTES > capBytes) break
            val state = existing[track.id]?.state
            if (state != null && state != Download.STATE_FAILED) continue
            val request = DownloadRequest.Builder(track.id, track.uri)
                .setMimeType(MimeTypes.AUDIO_MP4)
                .setData(track.toJson().toString().encodeToByteArray())
                .build()
            DownloadService.sendAddDownload(app, OfflineService::class.java, request, true)
            tag(listOf(track.id))
            smartBytes += ESTIMATED_SONG_BYTES
            queued++
        }
        return queued
    }

    /** Removes only the songs Smart Downloads added; manual downloads stay. */
    fun removeAll(): Int {
        val app = appContext as RhythmosApp
        val ids = smartIds
        for (id in ids) {
            DownloadService.sendRemoveDownload(app, OfflineService::class.java, id, false)
        }
        saveIds(emptyList())
        return ids.size
    }

    private companion object {
        const val PERIODIC_WORK = "smart-downloads-periodic"
        const val REFRESH_WORK = "smart-downloads-refresh"
        const val ESTIMATED_SONG_BYTES = 5L * 1024 * 1024
    }
}

internal class SmartDownloadWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        (applicationContext as RhythmosApp).smartDownloads.sync()
        Result.success()
    } catch (_: Exception) {
        Result.retry()
    }
}
