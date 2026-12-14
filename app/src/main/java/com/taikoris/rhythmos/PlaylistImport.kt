package com.taikoris.rhythmos

import java.io.IOException
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** A public playlist link Rhythmos can import without any account login. */
internal sealed interface PlaylistImportSource {
    val id: String
    val label: String

    data class Spotify(override val id: String) : PlaylistImportSource {
        override val label = "Spotify"
    }

    data class YouTube(override val id: String) : PlaylistImportSource {
        override val label = "YouTube Music"
    }
}

internal data class ImportedSong(val title: String, val artist: String)

internal data class SpotifyPlaylist(val name: String?, val songs: List<ImportedSong>)

internal data class PlaylistImportResult(
    val name: String?,
    val tracks: List<Track>,
    val unmatched: List<String>,
    val truncated: Boolean,
    val sourceLabel: String,
)

internal const val PLAYLIST_IMPORT_CAP = 200

private val SPOTIFY_ID = Regex("[A-Za-z0-9]{16,30}")
private val YOUTUBE_PLAYLIST_ID = Regex("[A-Za-z0-9_-]{10,64}")

/**
 * Parses a pasted Spotify / YouTube / YouTube Music playlist link.
 * Pure (no Android types) so it can be unit tested on the JVM.
 * Returns null for anything that is not a supported public playlist link.
 */
internal fun parsePlaylistImportLink(raw: String): PlaylistImportSource? {
    val value = raw.trim()
    if (value.isEmpty()) return null
    // spotify:playlist:<id> URIs are what the desktop app copies.
    if (value.startsWith("spotify:playlist:", ignoreCase = true)) {
        val id = value.substringAfterLast(':').substringBefore('?')
        return id.takeIf(SPOTIFY_ID::matches)?.let(PlaylistImportSource::Spotify)
    }
    val uri = runCatching { URI(if ("://" in value) value else "https://$value") }.getOrNull() ?: return null
    if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return null
    val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
    val segments = uri.path.orEmpty().split('/').filter(String::isNotEmpty)
    val query = uri.rawQuery.orEmpty().split('&').mapNotNull { pair ->
        val key = pair.substringBefore('=')
        val item = pair.substringAfter('=', "")
        if (key.isEmpty()) null else key to item
    }.toMap()
    return when (host) {
        "open.spotify.com", "play.spotify.com" -> {
            // /playlist/<id>, /intl-de/playlist/<id>, /embed/playlist/<id>
            val index = segments.indexOf("playlist")
            val id = segments.getOrNull(index + 1)?.takeIf { index >= 0 }
            id?.takeIf(SPOTIFY_ID::matches)?.let(PlaylistImportSource::Spotify)
        }
        "youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be" -> {
            val id = query["list"]?.takeIf(YOUTUBE_PLAYLIST_ID::matches)
            // RD… ids are auto-generated mixes/radios, not real playlists.
            id?.takeUnless { it.startsWith("RD") }?.let(PlaylistImportSource::YouTube)
        }
        else -> null
    }
}

/**
 * Parses the public Spotify embed page. The track list lives in the
 * __NEXT_DATA__ JSON blob; private or missing playlists render a page
 * without it, which we surface as a friendly error.
 */
internal fun parseSpotifyEmbed(html: String): SpotifyPlaylist {
    val blob = NEXT_DATA.find(html)?.groupValues?.get(1)
        ?: throw IOException(PRIVATE_SPOTIFY_MESSAGE)
    val entity = runCatching {
        JSONObject(blob)
            .getJSONObject("props").getJSONObject("pageProps")
            .getJSONObject("state").getJSONObject("data")
            .getJSONObject("entity")
    }.getOrElse { throw IOException(PRIVATE_SPOTIFY_MESSAGE) }
    val trackList = entity.optJSONArray("trackList")
        ?: throw IOException(PRIVATE_SPOTIFY_MESSAGE)
    val songs = buildList {
        for (index in 0 until trackList.length()) {
            val row = trackList.optJSONObject(index) ?: continue
            if (row.optString("entityType").let { it.isNotEmpty() && it != "track" }) continue
            val title = row.optString("title").trim()
            if (title.isEmpty()) continue
            add(ImportedSong(title, row.optString("subtitle").trim()))
        }
    }
    if (songs.isEmpty()) throw IOException(PRIVATE_SPOTIFY_MESSAGE)
    val name = entity.optString("name").ifBlank { entity.optString("title") }.trim().ifBlank { null }
    return SpotifyPlaylist(name, songs)
}

private const val PRIVATE_SPOTIFY_MESSAGE =
    "Spotify didn't share this playlist. Make it public, copy its share link, and try again."
private val NEXT_DATA = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

/** Lowercases, drops bracketed extras and punctuation for loose title/artist comparison. */
internal fun normalizeForMatch(value: String): String {
    val withoutBrackets = value.replace(Regex("""[\(\[][^)\]]*[\)\]]"""), " ")
    return withoutBrackets.lowercase(Locale.ROOT)
        .replace(Regex("""\b(feat|ft|featuring|remaster(ed)?|official|audio|video|lyrics?|hd|4k)\b"""), " ")
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}

private fun tokenOverlap(left: String, right: String): Double {
    val a = left.split(' ').filter(String::isNotEmpty).toSet()
    val b = right.split(' ').filter(String::isNotEmpty).toSet()
    if (a.isEmpty() || b.isEmpty()) return 0.0
    return a.intersect(b).size.toDouble() / maxOf(a.size, b.size)
}

/**
 * Scores how well a catalog track matches a Spotify song. Title carries most
 * weight, artist confirms it, and versions the source did not ask for
 * (live, cover, karaoke…) are penalised.
 */
internal fun matchScore(song: ImportedSong, candidate: Track): Double {
    val wantedTitle = normalizeForMatch(song.title)
    val foundTitle = normalizeForMatch(candidate.title)
    if (wantedTitle.isEmpty() || foundTitle.isEmpty()) return 0.0
    var score = when {
        wantedTitle == foundTitle -> 60.0
        foundTitle.startsWith(wantedTitle) || wantedTitle.startsWith(foundTitle) -> 48.0
        else -> tokenOverlap(wantedTitle, foundTitle) * 45.0
    }
    val wantedArtist = normalizeForMatch(song.artist.substringBefore(','))
    val foundArtist = normalizeForMatch(candidate.artist)
    score += when {
        wantedArtist.isEmpty() -> 8.0
        foundArtist.contains(wantedArtist) || wantedArtist.contains(foundArtist) && foundArtist.isNotEmpty() -> 30.0
        else -> tokenOverlap(wantedArtist, foundArtist) * 25.0
    }
    if (candidate.artist.endsWith("- Topic", ignoreCase = true)) score += 6.0
    if (candidate.title.contains("official audio", ignoreCase = true)) score += 4.0
    val rawWanted = song.title.lowercase(Locale.ROOT)
    for (version in VERSION_WORDS) {
        if (version in foundTitle && version !in rawWanted) score -= 18.0
    }
    return score
}

private val VERSION_WORDS = listOf("live", "cover", "karaoke", "remix", "sped up", "slowed", "instrumental", "tribute")

internal fun bestMatch(song: ImportedSong, candidates: List<Track>): Track? =
    candidates.maxByOrNull { matchScore(song, it) }
        ?.takeIf { matchScore(song, it) >= MATCH_THRESHOLD }

internal const val MATCH_THRESHOLD = 55.0

internal class PlaylistImporter(private val catalog: MusicCatalog) {
    private val http = OkHttpClient.Builder()
        .callTimeout(java.time.Duration.ofSeconds(20))
        .build()

    suspend fun import(link: String, progress: (String) -> Unit): PlaylistImportResult {
        val source = parsePlaylistImportLink(link)
            ?: throw IOException("That link isn't a Spotify or YouTube Music playlist. Paste a public playlist share link.")
        return when (source) {
            is PlaylistImportSource.YouTube -> importYouTube(source, progress)
            is PlaylistImportSource.Spotify -> importSpotify(source, progress)
        }
    }

    private suspend fun importYouTube(
        source: PlaylistImportSource.YouTube,
        progress: (String) -> Unit,
    ): PlaylistImportResult {
        progress("Reading the YouTube Music playlist…")
        val page = withContext(Dispatchers.IO) { catalog.youtubePlaylist(source.id, PLAYLIST_IMPORT_CAP) }
        if (page.tracks.isEmpty()) {
            throw IOException("No songs found. The playlist may be private — make it public and try again.")
        }
        return PlaylistImportResult(
            name = page.title,
            tracks = page.tracks.distinctBy(Track::id),
            unmatched = emptyList(),
            truncated = page.truncated,
            sourceLabel = source.label,
        )
    }

    private suspend fun importSpotify(
        source: PlaylistImportSource.Spotify,
        progress: (String) -> Unit,
    ): PlaylistImportResult = coroutineScope {
        progress("Reading the Spotify playlist…")
        val playlist = withContext(Dispatchers.IO) { fetchSpotify(source.id) }
        val songs = playlist.songs.take(PLAYLIST_IMPORT_CAP)
        // The embed preview lists at most ~100 tracks, so a full page may be cut short.
        val truncated = playlist.songs.size > songs.size || songs.size >= SPOTIFY_EMBED_LIMIT
        val matched = arrayOfNulls<Track>(songs.size)
        var done = 0
        for (chunk in songs.indices.chunked(MATCH_PARALLELISM)) {
            currentCoroutineContext().ensureActive()
            chunk.map { index ->
                async(Dispatchers.IO) {
                    val song = songs[index]
                    val query = listOf(song.title, song.artist).filter(String::isNotBlank).joinToString(" ")
                    val candidates = runCatching {
                        catalog.search(query, SearchFilter.Songs).items.filterIsInstance<Track>()
                    }.getOrDefault(emptyList())
                    index to bestMatch(song, candidates)
                }
            }.awaitAll().forEach { (index, track) -> matched[index] = track }
            done += chunk.size
            progress("Matching songs on YouTube Music… $done of ${songs.size}")
        }
        val tracks = matched.filterNotNull().distinctBy(Track::id)
        val unmatched = songs.filterIndexed { index, _ -> matched[index] == null }
            .map { song -> if (song.artist.isBlank()) song.title else "${song.title} · ${song.artist}" }
            .distinct()
        if (tracks.isEmpty()) {
            throw IOException("None of the songs could be matched on YouTube Music.")
        }
        PlaylistImportResult(playlist.name, tracks, unmatched, truncated, source.label)
    }

    private fun fetchSpotify(id: String): SpotifyPlaylist {
        val request = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/$id")
            .header("User-Agent", EMBED_UA)
            .build()
        val html = http.newCall(request).execute().use { response ->
            if (response.code == 404) throw IOException(PRIVATE_SPOTIFY_MESSAGE)
            if (!response.isSuccessful) throw IOException("Spotify responded with HTTP ${response.code}. Try again.")
            response.body?.string() ?: throw IOException("Spotify returned an empty page. Try again.")
        }
        return parseSpotifyEmbed(html)
    }

    private companion object {
        const val MATCH_PARALLELISM = 4
        const val SPOTIFY_EMBED_LIMIT = 100
        const val EMBED_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"
    }
}
