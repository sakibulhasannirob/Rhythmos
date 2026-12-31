package com.taikoris.rhythmos

import android.content.Context
import android.net.ConnectivityManager
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class LyricLine(val position: Long, val text: String, val endPosition: Long? = null)

internal sealed interface Lyrics {
    data class Synced(val lines: List<LyricLine>) : Lyrics
    data class Plain(val text: String) : Lyrics
    data class Captions(val transcript: YouTubeTranscript) : Lyrics
    data object Instrumental : Lyrics
    data object Unavailable : Lyrics
}

internal class LyricsRepository(context: Context, private val catalog: MusicCatalog) {
    private val directory = File(context.cacheDir, "lyrics")
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val http = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()

    suspend fun find(track: Track, durationMs: Long): Lyrics = withContext(Dispatchers.IO) {
        val song = songSearch(track, durationMs)
        val cachedSong = song?.let { readCache(it.file)?.let(it::match)?.lyrics }
        if (cachedSong is Lyrics.Synced || cachedSong == Lyrics.Instrumental) return@withContext cachedSong
        val cachedCaption = cachedCaptions(track)
        if (cachedCaption != null && (cachedSong != null || connectivity?.activeNetwork == null)) {
            return@withContext cachedCaption
        }

        var lookupError: IOException? = null
        val lyrics = cachedSong ?: try {
            song?.let { fetchLyrics(it) }
        } catch (error: IOException) {
            lookupError = error
            null
        }
        if (lyrics is Lyrics.Synced || lyrics == Lyrics.Instrumental) return@withContext lyrics

        val captions = try {
            cachedCaption ?: fetchCaptions(track)
        } catch (error: IOException) {
            if (lyrics == null) throw lookupError ?: error
            null
        }
        captions ?: lyrics ?: lookupError?.let { throw it } ?: Lyrics.Unavailable
    }

    suspend fun findCaptions(track: Track): Lyrics = withContext(Dispatchers.IO) {
        cachedCaptions(track) ?: fetchCaptions(track) ?: Lyrics.Unavailable
    }

    private fun cachedCaptions(track: Track): Lyrics.Captions? {
        val id = track.youtubeVideoId ?: return null
        val cached = readCache(captionFile(id)) ?: return null
        return runCatching { YouTubeTranscript.fromJson(cached) }.getOrNull()?.let { Lyrics.Captions(it) }
    }

    private suspend fun fetchCaptions(track: Track): Lyrics.Captions? {
        val id = track.youtubeVideoId ?: return null
        currentCoroutineContext().ensureActive()
        val transcript = catalog.transcript(id, Locale.getDefault()) ?: return null
        currentCoroutineContext().ensureActive()
        cache(captionFile(id), transcript.toJson())
        return Lyrics.Captions(transcript)
    }

    private fun captionFile(id: String) = File(directory, "youtube-$id.json")

    private fun songSearch(track: Track, durationMs: Long): SongSearch? {
        val artist = topicSuffix.replace(track.artist, "").trim()
        val unadornedTitle = videoLabel.replace(track.title, "").trim()
        val titleParts = artistSeparator.split(unadornedTitle, limit = 2)
        val title = if (titleParts.size == 2 && normalized(titleParts[0]) == normalized(artist)) {
            titleParts[1].trim()
        } else unadornedTitle
        if (title.isBlank() || artist.isBlank() || artist == "On this device") return null

        val expectedTitle = normalized(title)
        val expectedArtist = normalized(artist)
        val duration = durationMs.takeIf { it > 0 }?.div(1_000.0) ?: track.durationLabel?.durationSeconds()
        val key = listOf(track.id, expectedTitle, expectedArtist).joinToString("\n").toByteArray().sha256()
        return SongSearch(title, artist, expectedTitle, expectedArtist, duration, File(directory, "$key.json"))
    }

    private suspend fun fetchLyrics(song: SongSearch): Lyrics? {
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", song.title)
            .addQueryParameter("artist_name", song.artist)
            .build()
        val request = Request.Builder().url(url)
            .header("User-Agent", "Rhythmos (https://github.com/taikoris/Rhythmos)")
            .build()
        val entries = http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("LRCLIB returned HTTP ${response.code}.")
            try {
                JSONArray(response.body?.string() ?: throw IOException("LRCLIB returned an empty response."))
            } catch (error: JSONException) {
                throw IOException("LRCLIB returned an unreadable response.", error)
            }
        }
        var best = entries.objects().mapNotNull(song::match).minWithOrNull(
            compareBy<Match> { it.difference }.thenBy { it.lyrics !is Lyrics.Synced },
        )
        if (best == null) {
            // Fallback: free-text search, looser matching for regional catalogues
            val qUrl = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", "${song.artist} ${song.title}").build()
            val qEntries = runCatching {
                http.newCall(Request.Builder().url(qUrl)
                    .header("User-Agent", "Rhythmos (https://github.com/sakibulhasannirob/Rhythmos)")
                    .build()).execute().use { r ->
                    if (r.isSuccessful) JSONArray(r.body?.string() ?: "[]") else JSONArray()
                }
            }.getOrDefault(JSONArray())
            best = qEntries.objects().mapNotNull(song::match).minWithOrNull(
                compareBy<Match> { it.difference }.thenBy { it.lyrics !is Lyrics.Synced },
            )
        }
        best ?: return null
        currentCoroutineContext().ensureActive()
        cache(song.file, best.entry)
        return best.lyrics
    }

    private fun readCache(file: File): JSONObject? = runCatching { JSONObject(file.readText()) }.getOrNull()

    private fun cache(file: File, entry: JSONObject) {
        if (!directory.mkdirs() && !directory.isDirectory) return
        try {
            val staging = File.createTempFile("lyrics-", ".tmp", directory)
            try {
                staging.writeText(entry.toString())
                Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                staging.delete()
            }
        } catch (_: IOException) {
            // The lyrics are still usable if storage is unavailable.
        }
    }

    private data class Match(val entry: JSONObject, val lyrics: Lyrics, val difference: Double)

    private data class SongSearch(
        val title: String,
        val artist: String,
        val expectedTitle: String,
        val expectedArtist: String,
        val duration: Double?,
        val file: File,
    ) {
        fun match(entry: JSONObject): Match? {
            val entryTitle = normalized(entry.optString("trackName"))
            val entryArtist = normalized(entry.optString("artistName"))
            val titleOk = entryTitle == expectedTitle ||
                entryTitle.startsWith(expectedTitle) || expectedTitle.startsWith(entryTitle)
            val artistOk = entryArtist == expectedArtist ||
                entryArtist.contains(expectedArtist) || expectedArtist.contains(entryArtist) ||
                entryArtist.split(" ").firstOrNull() == expectedArtist.split(" ").firstOrNull()
            if (!titleOk || !artistOk) return null
            val entryDuration = entry.optDouble("duration")
            val difference = if (duration == null) 0.0 else abs(entryDuration - duration)
            if (!difference.isFinite() || difference > 15) return null
            var lyrics = entry.toLyrics() ?: return null
            // A synced entry from a different cut of the song (longer intro,
            // radio edit…) drifts seconds away from the audio even though the
            // title matches. When the durations differ noticeably, stretch
            // the timestamps onto this track's duration; when they differ so
            // much that stretching cannot be trusted, drop the synced timing
            // and let captions/plain lyrics win instead of wrong sync.
            if (lyrics is Lyrics.Synced && duration != null && entryDuration > 0 && difference > 3) {
                val ratio = duration / entryDuration
                lyrics = if (ratio in 0.85..1.18) {
                    Lyrics.Synced(lyrics.lines.map { line ->
                        line.copy(
                            position = (line.position * ratio).toLong(),
                            endPosition = line.endPosition?.let { (it * ratio).toLong() },
                        )
                    })
                } else {
                    val plain = entry.optString("plainLyrics", "").trim()
                    if (plain.isNotEmpty() && plain != "null") Lyrics.Plain(plain)
                    else return null
                }
            }
            return Match(entry, lyrics, difference)
        }
    }

    private companion object {
        val topicSuffix = Regex("""\s+-\s+Topic$""", RegexOption.IGNORE_CASE)
        val artistSeparator = Regex("""\s+[-–—]\s+""")
        val videoLabel = Regex(
            """\s*[\[(](?:official(?: music)? video|official audio|music video|lyrics? video|visualizer|audio)[\])]\s*$""",
            RegexOption.IGNORE_CASE,
        )
        val separators = Regex("""[^\p{L}\p{M}\p{N}]+""")

        fun normalized(text: String): String {
            var t = Normalizer.normalize(text, Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "")
            t = Normalizer.normalize(t, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            t = t.replace(Regex("\\s*\\([^)]*\\)"), " ")
                .replace(Regex("\\s+feat\\.?\\s+.*$"), "")
                .replace(Regex("\\s+ft\\.?\\s+.*$"), "")
            return t.replace("'", "").replace("’", "").replace(separators, " ").trim()
        }
    }
}

private fun String.durationSeconds(): Double? {
    val parts = trim().split(':')
    if (parts.size !in 2..3) return null
    val seconds = parts.map { it.toIntOrNull()?.takeIf { part -> part >= 0 } ?: return null }
    if (seconds.drop(1).any { it >= 60 }) return null
    return seconds.fold(0.0) { total, part -> total * 60 + part }.takeIf { it > 0 }
}

private fun JSONObject.toLyrics(): Lyrics? {
    if (optBoolean("instrumental")) return Lyrics.Instrumental
    val synced = parseLrc(optString("syncedLyrics", ""))
    if (synced.isNotEmpty()) return Lyrics.Synced(synced)
    return optString("plainLyrics", "").trim().takeIf { it.isNotEmpty() && it != "null" }?.let { Lyrics.Plain(it) }
}

private val lrcTime = Regex("""\[(\d{1,3}):([0-5]\d)(?:[.:](\d{1,3}))?]""")
private val lrcOffset = Regex("""(?im)^\s*\[offset:([+-]?\d+)]\s*$""")

internal fun parseLrc(text: String): List<LyricLine> {
    val offset = lrcOffset.find(text)?.groupValues?.get(1)?.toIntOrNull()?.toLong() ?: 0L
    val lines = mutableListOf<LyricLine>()
    for (raw in text.lineSequence()) {
        val line = raw.trimStart()
        val times = mutableListOf<Long>()
        var end = 0
        while (end < line.length) {
            val stamp = lrcTime.matchAt(line, end) ?: break
            val (minutes, seconds, fraction) = stamp.destructured
            val milliseconds = fraction.padEnd(3, '0').toLong()
            times += ((minutes.toLong() * 60 + seconds.toLong()) * 1_000 + milliseconds - offset).coerceAtLeast(0)
            end = stamp.range.last + 1
        }
        val words = line.substring(end).trim()
        times.forEach { lines += LyricLine(it, words) }
    }
    if (lines.none { it.text.isNotEmpty() }) return emptyList()
    return lines.groupBy(LyricLine::position).toSortedMap().map { (position, entries) ->
        LyricLine(position, entries.map(LyricLine::text).filter(String::isNotEmpty).distinct().joinToString("\n"))
    }
}
