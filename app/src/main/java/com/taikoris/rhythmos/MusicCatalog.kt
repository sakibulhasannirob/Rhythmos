package com.taikoris.rhythmos

import android.content.Context
import android.net.Uri
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import com.zemer.cipher.CipherDeobfuscator
import com.zemer.cipher.ZemerCipher
import com.zemer.cipher.potoken.PoTokenGenerator
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class MusicCatalog(private val appContext: Context? = null) {
    private val http = OkHttpClient.Builder()
        .callTimeout(java.time.Duration.ofSeconds(15))
        .build()
    private val captionsHttp by lazy { http.newBuilder().followRedirects(false).build() }
    private val webClients = ConcurrentHashMap<String, WebClient>()
    private val streams = ConcurrentHashMap<String, Streams>()
    @Volatile private var streamConfig: StreamConfig = StreamConfig.DEFAULT
    @Volatile private var streamConfigUntil = 0L
    /** Visitor data issued by a /player response. The homepage scrape can
     *  return nothing (consent/region interstitial on some networks), and
     *  VISIONOS/ANDROID_VR bot-check without visitor data, so the value
     *  YouTube itself issued is kept and reused. */
    @Volatile private var playerVisitor = ""
    /** Client identity that last failed in playback per track, excluded on
     *  the next resolve so retries rotate clients instead of re-asking the
     *  same gated client forever. */
    private val excludedClients = ConcurrentHashMap<String, Pair<String, Long>>()
    /** Most recently finished resolve's diagnostics, for error messages. */
    @Volatile private var lastReport = ""
    fun lastStreamReport(): String = lastReport
    private fun dedupeReport(report: String): String =
        report.split(' ').filter { it.isNotBlank() }.distinct().joinToString(" ")

    /**
     * Per-resolve state (H2): hard deadline, ladder-only deadline (well
     * inside the overall budget, so the PoToken / YouTube / JioSaavn
     * fallbacks always get their turn) and the diagnostics report.
     * Held in a ThreadLocal because resolves are synchronous on the
     * calling thread: concurrent resolves (preload, downloads, video)
     * each see only their own deadlines and report, and search/radio on
     * other threads have no context at all, so they can never inherit a
     * playback deadline. The old process-global fields let concurrent
     * resolves overwrite and reset each other's budgets.
     */
    private class ResolveContext(startedAt: Long) {
        var deadlineMs: Long = startedAt + RESOLVE_BUDGET_MS
        var ladderDeadlineMs: Long = startedAt + LADDER_BUDGET_MS
        var report: String = ""
    }
    private val resolveContext = ThreadLocal<ResolveContext?>()
    private fun remainingMs(): Long {
        val context = resolveContext.get() ?: return Long.MAX_VALUE
        return CoreLogic.remainingMs(context.deadlineMs, System.currentTimeMillis())
    }
    private fun ladderRemainingMs(): Long {
        val context = resolveContext.get() ?: return Long.MAX_VALUE
        return minOf(
            remainingMs(),
            CoreLogic.remainingMs(context.ladderDeadlineMs, System.currentTimeMillis()),
        )
    }
    private fun appendReport(token: String) {
        val context = resolveContext.get() ?: return
        context.report = dedupeReport(context.report + " " + token)
    }
    /** Single-flight resolves per track id (H2/H3): a second caller for
     *  the same track waits for the in-flight resolve instead of starting
     *  a duplicate ladder pass. */
    private val inFlight = ConcurrentHashMap<String, Pair<Thread, CompletableFuture<Streams>>>()
    fun isResolving(id: String): Boolean = inFlight.containsKey(id)
    /** Run a blocking library call (BotGuard WebView mint, decipher) with
     *  a hard timeout on a daemon thread; a hung WebView leaks that thread
     *  but can no longer hang playback. */
    private fun <T> bounded(ms: Long, block: () -> T): T? {
        val budget = minOf(ms, remainingMs())
        if (budget <= 0) return null
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "rhythmos-bounded").apply { isDaemon = true }
        }
        val future = executor.submit<T> { block() }
        return try { future.get(budget, TimeUnit.MILLISECONDS) }
        catch (_: TimeoutException) { future.cancel(true); null }
        catch (_: Exception) { null }
        finally {
            // H1: the old code never shut the executor down, leaking one
            // live thread per call (~10-15 per PoToken pass).
            executor.shutdownNow()
        }
    }

    /** Playback source per track id, for the Now Playing label. */
    private val sourceLabels = ConcurrentHashMap<String, String>()
    private val sourceUserAgents = ConcurrentHashMap<String, String>()
    fun sourceLabel(id: String): String? = sourceLabels[id]

    /** Real YouTube view count per track id, from videoDetails when the
     *  player response carried it. Absent = unknown, shown as nothing. */
    private val viewCounts = ConcurrentHashMap<String, Long>()
    private val likeCounts = ConcurrentHashMap<String, Long>()
    fun hasLikeCount(id: String): Boolean = likeCounts.containsKey(id)

    /** "460M views · 730K likes" — only the parts YouTube actually gave. */
    fun statsLabel(id: String): String? {
        val parts = listOfNotNull(
            viewCounts[id]?.let { compactCount(it) + " views" },
            likeCounts[id]?.let { compactCount(it) + " likes" },
        )
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun compactCount(count: Long): String = when {
        count >= 1_000_000_000 -> trimZero(count / 1e9) + "B"
        count >= 1_000_000 -> trimZero(count / 1e6) + "M"
        count >= 1_000 -> trimZero(count / 1e3) + "K"
        else -> count.toString()
    }

    /**
     * Like count from the original video's Innertube "next" response
     * (the like button's accessibility label carries the exact count).
     * Best-effort: any failure simply leaves likes hidden.
     */
    fun fetchLikeCount(id: String) {
        if (likeCounts.containsKey(id)) return
        runCatching {
            val response = webCall(
                VIDEO_ORIGIN, "next",
                JSONObject().put("videoId", id),
            )
            val match = LIKE_LABEL.find(response.toString())
            match?.groupValues?.get(1)?.replace(",", "")?.toLongOrNull()
                ?.takeIf { it > 0 }?.let { likeCounts[id] = it }
        }
    }
    private fun trimZero(value: Double): String =
        if (value >= 100) value.toLong().toString()
        else String.format(java.util.Locale.US, "%.1f", value).removeSuffix(".0")

    /**
     * Advanced search: YT Music mixed results (artists/albums/playlists),
     * the filtered list (songs/artists/albums/playlists) and regular
     * YouTube videos are fetched in parallel and merged, so singer names
     * and topic queries ("football songs") return results instead of an
     * empty page. If everything comes back empty it retries with a US
     * region, then with the top search suggestion (typo correction), then
     * with "<query> songs". Empty only when truly nothing exists.
     */
    suspend fun search(query: String, filter: SearchFilter, cursor: SearchCursor? = null): SearchPage {
        if (cursor == null) {
            linkedVideoId(query)?.let { id ->
                return SearchPage(listOf(resolve(id).track.copy(isVideo = filter != SearchFilter.Songs)))
            }
            val page = searchOnce(query, filter, regionOverride = null)
            if (page.items.isNotEmpty()) return page
            if (region() != "US") {
                val us = searchOnce(query, filter, regionOverride = "US")
                if (us.items.isNotEmpty()) return us
            }
            val variants = buildList {
                runCatching { withContext(Dispatchers.IO) { suggestions(query) }.firstOrNull() }.getOrNull()
                    ?.takeIf { !it.equals(query, ignoreCase = true) }?.let(::add)
                if (!query.contains("song", ignoreCase = true) &&
                    !query.contains("music", ignoreCase = true)) add("$query songs")
            }
            for (variant in variants) {
                val retry = searchOnce(variant, filter, regionOverride = "US")
                if (retry.items.isNotEmpty()) return retry
            }
            return page
        }
        return searchContinuation(query, filter, cursor)
    }

    private suspend fun searchOnce(
        query: String, filter: SearchFilter, regionOverride: String?,
    ): SearchPage = coroutineScope {
        fun musicBody(params: String?) = JSONObject().put("query", query)
            .apply { params?.let { put("params", it) } }
        val mixed = async(Dispatchers.IO) {
            requestPage { parseMusicPage(webCall(MUSIC_ORIGIN, "search", musicBody(null), regionOverride)) }
        }
        val filteredParams = when (filter) {
            SearchFilter.All -> SearchFilter.Songs.musicParams
            SearchFilter.Videos -> null
            else -> filter.musicParams
        }
        val filtered = if (filteredParams != null) async(Dispatchers.IO) {
            requestPage { parseMusicPage(webCall(MUSIC_ORIGIN, "search", musicBody(filteredParams), regionOverride)) }
        } else null
        val videos = async(Dispatchers.IO) {
            requestPage {
                parseVideoPage(webCall(VIDEO_ORIGIN, "search",
                    JSONObject().put("query", query).put("params", "EgIQAQ%3D%3D"), regionOverride))
            }
        }
        val mixedResult = mixed.await()
        val filteredResult = filtered?.await()
        val videosResult = videos.await()
        val mixedPage = mixedResult.getOrNull()
        val filteredPage = filteredResult?.getOrNull()
        val videoPage = videosResult.getOrNull()
        if (mixedPage == null && filteredPage == null && videoPage == null) {
            throw mixedResult.exceptionOrNull() ?: filteredResult?.exceptionOrNull()
                ?: videosResult.exceptionOrNull() ?: IOException("No search page is available.")
        }
        val mixedItems = mixedPage?.items.orEmpty()
        val filteredItems = filteredPage?.items.orEmpty()
        val clips = videoPage?.items.orEmpty()
        fun List<CatalogItem>.tracks() = filterIsInstance<Track>().map { it.copy(isVideo = false) }
        fun List<CatalogItem>.groups() = filterIsInstance<CatalogGroup>()
        val items = when (filter) {
            SearchFilter.All -> buildList {
                addAll(mixedItems.groups().take(4))
                addAll(filteredItems.tracks())
                addAll(mixedItems.tracks())
                addAll(mixedItems.groups().drop(4))
                addAll(clips)
            }
            SearchFilter.Songs -> filteredItems.tracks()
                .ifEmpty { mixedItems.tracks() }
                .ifEmpty { clips.map { it.copy(isVideo = false) } }
            SearchFilter.Artists -> filteredItems.groups()
                .ifEmpty { mixedItems.groups().filter { it.id.startsWith("UC") } }
            SearchFilter.Albums -> filteredItems.groups()
                .ifEmpty { mixedItems.groups().filter { it.id.startsWith("MPRE") } }
            SearchFilter.Playlists -> filteredItems.groups()
                .ifEmpty { mixedItems.groups().filter { !it.id.startsWith("UC") && !it.id.startsWith("MPRE") } }
            SearchFilter.Videos -> clips.ifEmpty { mixedItems.tracks().map { it.copy(isVideo = true) } }
        }
        val next = SearchCursor(
            filteredPage?.next ?: mixedPage?.next,
            if (filter in setOf(SearchFilter.All, SearchFilter.Videos)) videoPage?.next else null,
        ).takeIf { it.music != null || it.videos != null }
        SearchPage(items.distinctBy(CatalogItem::catalogKey), next)
    }

    private suspend fun searchContinuation(
        query: String, filter: SearchFilter, cursor: SearchCursor,
    ): SearchPage = coroutineScope {
        val music = if (filter != SearchFilter.Videos && cursor.music != null) {
            async(Dispatchers.IO) {
                requestPage { parseMusicPage(webCall(MUSIC_ORIGIN, "search", continuationBody(cursor.music))) }
            }
        } else null
        val videos = if (filter in setOf(SearchFilter.All, SearchFilter.Videos) && cursor.videos != null) {
            async(Dispatchers.IO) {
                requestPage { parseVideoPage(webCall(VIDEO_ORIGIN, "search", continuationBody(cursor.videos))) }
            }
        } else null
        val musicResult = music?.await()
        val videosResult = videos?.await()
        val musicPage = musicResult?.getOrNull()
        val videoPage = videosResult?.getOrNull()
        if (musicPage == null && videoPage == null) {
            throw musicResult?.exceptionOrNull() ?: videosResult?.exceptionOrNull()
                ?: IOException("No search page is available.")
        }
        val songs = musicPage?.items.orEmpty().map {
            if (it is Track) it.copy(isVideo = false) else it
        }
        val clips = videoPage?.items.orEmpty()
        val items = buildList {
            for (index in 0 until maxOf(songs.size, clips.size)) {
                songs.getOrNull(index)?.let(::add)
                clips.getOrNull(index)?.let(::add)
            }
        }
        val next = SearchCursor(
            musicPage?.next ?: cursor.music?.takeIf { musicResult?.isFailure == true },
            videoPage?.next ?: cursor.videos?.takeIf { videosResult?.isFailure == true },
        ).takeIf { it.music != null || it.videos != null }
        SearchPage(items.distinctBy(CatalogItem::catalogKey), next)
    }

    fun suggestions(query: String): List<String> =
        parseSuggestions(webCall(MUSIC_ORIGIN, "music/get_search_suggestions",
            JSONObject().put("input", query)))


    suspend fun discover(): List<CatalogShelf> = coroutineScope {
        val queries = listOf(
            JSONObject().put("browseId", "FEmusic_home"),
            JSONObject().put("browseId", "FEmusic_new_releases"),
            JSONObject().put("browseId", "FEmusic_explore"),
            JSONObject().put("browseId", "FEmusic_charts").put("params", "sgYPRkVtdXNpY19leHBsb3Jl")
                .put("formData", JSONObject().put("selectedValues", JSONArray(listOf(region())))),
        )
        val results = queries.map { query ->
            async(Dispatchers.IO) { requestPage { parseFeed(webCall(MUSIC_ORIGIN, "browse", query)) } }
        }.map { it.await() }
        if (results.all { it.isFailure }) {
            throw results.first().exceptionOrNull() ?: IOException("YouTube Music couldn’t load Discover.")
        }
        results.flatMap { it.getOrNull().orEmpty() }.distinctBy(CatalogShelf::title)
    }

    fun collection(group: CatalogGroup, cursor: String? = null): CatalogPage<Track> {
        val body = cursor?.let(::continuationBody) ?: JSONObject().put("browseId", group.id)
            .apply { group.params?.let { put("params", it) } }
        return parseCollection(webCall(MUSIC_ORIGIN, "browse", body))
    }

    suspend fun followCollection(source: QueuePage, existing: Set<String>): CatalogPage<Track> {
        val visited = mutableSetOf<String>()
        var cursor: String? = source.cursor
        while (cursor != null && visited.add(cursor)) {
            currentCoroutineContext().ensureActive()
            val page = collection(source.group, cursor)
            val fresh = page.items.filterNot { it.id in existing }
            cursor = page.next?.takeUnless { it in visited }
            if (fresh.isNotEmpty()) return CatalogPage(fresh, cursor)
        }
        return CatalogPage(emptyList(), null)
    }

    suspend fun fullCollection(group: CatalogGroup, loaded: List<Track>, next: String?): List<Track> {
        val first = if (loaded.isEmpty()) collection(group) else CatalogPage(loaded, next)
        val tracks = first.items.associateByTo(linkedMapOf(), Track::id)
        val visited = mutableSetOf<String>()
        var cursor = first.next
        while (cursor != null && visited.add(cursor)) {
            currentCoroutineContext().ensureActive()
            val page = collection(group, cursor)
            page.items.forEach { tracks.putIfAbsent(it.id, it) }
            cursor = page.next
        }
        return tracks.values.toList()
    }

    /** Reads a public YouTube / YouTube Music playlist by id, following continuations up to [cap]. */
    suspend fun youtubePlaylist(playlistId: String, cap: Int): YouTubePlaylistPage {
        val first = webCall(MUSIC_ORIGIN, "browse", JSONObject().put("browseId", "VL$playlistId"))
        val title = parsePlaylistTitle(first)
        var page = parseCollection(first)
        val tracks = page.items.associateByTo(linkedMapOf(), Track::id)
        val visited = mutableSetOf<String>()
        var cursor = page.next
        while (cursor != null && tracks.size < cap && visited.add(cursor)) {
            currentCoroutineContext().ensureActive()
            page = parseCollection(webCall(MUSIC_ORIGIN, "browse", continuationBody(cursor)))
            page.items.forEach { tracks.putIfAbsent(it.id, it) }
            cursor = page.next
        }
        val all = tracks.values.toList()
        return YouTubePlaylistPage(title, all.take(cap), truncated = all.size > cap || cursor != null)
    }

    fun radio(track: Track): List<Track> {
        val request = JSONObject().put("videoId", track.id).put("playlistId", "RDAMVM${track.id}")
            .put("isAudioOnly", true).put("enablePersistentPlaylistPanel", true)
        return parseRadio(webCall(MUSIC_ORIGIN, "next", request)).filter { it.id != track.id }
    }

    @Throws(IOException::class)
    fun streamUri(
        id: String,
        lowBandwidth: Boolean = false,
        title: String? = null,
        artist: String? = null,
    ): Uri {
        // Overall watchdog: resolve + fallback must surface play or error
        // within the deadline, never an endless spinner.
        val existing = resolveContext.get()
        val context = existing ?: ResolveContext(System.currentTimeMillis())
            .also { resolveContext.set(it) }
        try {
        val youtube = runCatching { resolve(id) }.getOrNull()
        val audio = youtube?.let { if (lowBandwidth) it.lowAudio ?: it.audio else it.audio }
        if (audio != null) {
            // Subtle quality label in Now Playing (e.g. "137 kbps Opus"),
            // so a low-bitrate fallback is visible instead of mysterious.
            val label = if (lowBandwidth && youtube.lowAudio != null) youtube.lowAudioLabel
                else youtube.audioLabel
            if (label != null) sourceLabels[id] = label else sourceLabels.remove(id)
            youtube.viewCount?.let { viewCounts[id] = it }
            sourceUserAgents[id] = youtube.userAgent
            return audio
        }
        // Regular YouTube alongside YouTube Music: the same song often
        // exists as an official audio/video upload with a different video
        // id that is not gated the way the Music track is. Search www,
        // strict-ish match, resolve through the same ladder + PoToken.
        // Reserve the last slice for JioSaavn: the YouTube fallback gets
        // everything except that reserve, enforced by shrinking the
        // deadline it (and its nested ladder) can see.
        if (!title.isNullOrBlank() && !artist.isNullOrBlank() && remainingMs() > 10_000) {
            val overallDeadline = context.deadlineMs
            context.deadlineMs = overallDeadline - JIOSAAVN_RESERVE_MS
            val yt = try {
                runCatching { youTubeFallback(id, title, artist, lowBandwidth) }.getOrNull()
            } finally {
                context.deadlineMs = overallDeadline
                context.ladderDeadlineMs = overallDeadline
            }
            if (yt != null) {
                sourceLabels[id] = yt.third
                sourceUserAgents[id] = yt.second
                appendReport("YouTube:OK")
                return yt.first
            }
            appendReport("YouTube:nomatch")
        }
        // Last resort is JioSaavn, strict title+artist match only. Only
        // entered with enough budget left, and it enforces this same
        // deadline internally (H3) instead of running minutes past it.
        if (!title.isNullOrBlank() && !artist.isNullOrBlank() &&
            CoreLogic.jioSaavnAllowed(remainingMs())) {
            JioSaavnFallback.resolve(
                title, artist, lowBandwidth, deadlineMs = context.deadlineMs,
            )?.let { (uri, kbps) ->
                sourceLabels[id] = "${JioSaavnFallback.SOURCE_LABEL} · $kbps kbps"
                sourceUserAgents[id] = JioSaavnFallback.USER_AGENT
                appendReport("JioSaavn:OK")
                return uri
            }
            appendReport("JioSaavn:nomatch")
        }
        if (remainingMs() <= 0) appendReport("timeout:resolve")
        throw IOException("YouTube did not offer an audio stream.")
        } finally {
            if (existing == null) {
                lastReport = context.report
                resolveContext.remove()
            }
        }
    }

    /** Search regular YouTube (www) for the same song and resolve the
     *  best official-looking upload's audio. Returns uri + user agent. */
    private fun youTubeFallback(
        originalId: String, title: String, artist: String, lowBandwidth: Boolean,
    ): Triple<Uri, String, String>? {
        val cleanTitle = title.replace(Regex("\\s*[\\(\\[][^\\)\\]]*[\\)\\]]"), "").trim()
        val cleanArtist = artist.replace(Regex("\\s*-\\s*Topic$"), "")
            .replace(Regex("VEVO$"), "").trim()
        val page = parseVideoPage(webCall(VIDEO_ORIGIN, "search",
            JSONObject().put("query", "$cleanArtist $cleanTitle official audio")))
        val bad = listOf("cover", "karaoke", "tribute", "remix", "nightcore",
            "slowed", "sped up", "instrumental", "ringtone", "reaction")
        val titleWords = normalizeWords(cleanTitle)
        val artistWords = normalizeWords(cleanArtist)
        val candidates = page.items.filter { it.id != originalId }
            .map { track ->
                val t = normalizeWords(track.title)
                val a = normalizeWords(track.artist)
                var score = 0
                if (titleWords.isNotEmpty() && titleWords.all { it in t }) score += 4
                if (artistWords.any { it in a || it in t }) score += 3
                if ("official audio" in track.title.lowercase()) score += 3
                if ("official video" in track.title.lowercase() ||
                    "official music video" in track.title.lowercase()) score += 2
                if (track.artist.endsWith("- Topic") || track.artist.contains("VEVO")) score += 2
                if (bad.any { it in track.title.lowercase() &&
                        it !in title.lowercase() }) score -= 10
                track to score
            }
            .filter { it.second >= 6 }
            .sortedByDescending { it.second }
            .take(3)
        // Do not take the first resolvable upload: a regular-YouTube
        // fallback video may only offer a low-bitrate audio format while
        // the official-audio/Topic upload offers Opus 251 / AAC 141.
        // Evaluate the top candidates (budget permitting) and keep the
        // highest-bitrate one; match score breaks near-ties.
        var best: Triple<Uri, String, String>? = null
        var bestRank = -1.0
        for ((candidate, score) in candidates) {
            if (remainingMs() <= 6_000) break
            resolveContext.get()?.let { context ->
                context.ladderDeadlineMs = minOf(context.deadlineMs - 8_000,
                    System.currentTimeMillis() + 10_000)
            }
            val resolved = runCatching { resolve(candidate.id) }.getOrNull() ?: continue
            val audio = (if (lowBandwidth) resolved.lowAudio ?: resolved.audio else resolved.audio)
                ?: continue
            val kbps = if (lowBandwidth && resolved.lowAudio != null) resolved.lowBitrateKbps
                else resolved.audioBitrateKbps
            val rank = kbps + score * 2.0
            if (rank > bestRank) {
                bestRank = rank
                val quality = resolved.audioLabel?.let { " · $it" } ?: ""
                best = Triple(audio, resolved.userAgent, "YouTube$quality")
            }
            // 160+ kbps is as good as YouTube audio gets; stop hunting.
            if (kbps >= 160) break
        }
        return best
    }

    private fun normalizeWords(value: String): Set<String> =
        value.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
            .split(" ").filter { it.length > 1 }.toSet()

    fun hasLowerAudio(id: String): Boolean = streams[id]?.lowAudio != null

    fun videoUri(id: String, maxHeight: Int): Uri {
        val variants = resolve(id).videos
        return (variants.firstOrNull { it.height <= maxHeight } ?: variants.lastOrNull())?.uri
            ?: throw IOException("YouTube did not offer a compatible video stream.")
    }

    fun forgetStream(id: String) {
        streams.remove(id)?.clientKey?.let { key ->
            excludedClients[id] = key to System.currentTimeMillis() + 10 * 60_000L
        }
    }

    fun transcript(id: String, locale: Locale): YouTubeTranscript? {
        for (caption in resolve(id).captions.preferredCaptions(locale).take(3)) {
            val url = caption.url.newBuilder().setQueryParameter("fmt", "json3").build()
            val request = Request.Builder().url(url).header("User-Agent", AUDIO_UA).build()
            val lines = captionsHttp.newCall(request).execute().use { response ->
                if (response.code == 404 || response.code == 410) return@use emptyList()
                if (!response.isSuccessful) throw IOException("YouTube captions returned HTTP ${response.code}.")
                val source = response.body?.source() ?: return@use emptyList()
                if (source.request(8 * 1024 * 1024L + 1)) throw IOException("The YouTube transcript is too large.")
                val body = source.readUtf8()
                if (body.isBlank()) return@use emptyList()
                try {
                    parseYouTubeCaptions(JSONObject(body))
                } catch (error: org.json.JSONException) {
                    throw IOException("YouTube returned unreadable captions.", error)
                }
            }
            if (lines.isNotEmpty()) return YouTubeTranscript(lines, caption.languageCode, caption.automatic)
        }
        return null
    }

    private fun resolve(id: String): Streams {
        if (!VideoId.matches(id)) throw IOException("Invalid video ID.")
        val now = System.currentTimeMillis()
        // No ConcurrentHashMap.compute: it locks the bin for the whole
        // network resolve and can stall unrelated lookups behind a hang.
        streams[id]?.takeIf { it.expiresAt > now }?.let { return it }
        // Single-flight (H2): concurrent callers for the same track
        // (playback + preload + download + watchdog retry) share one
        // ladder pass instead of racing duplicate resolves.
        val future = CompletableFuture<Streams>()
        val owner = Thread.currentThread() to future
        val existing = inFlight.putIfAbsent(id, owner)
        if (existing != null) {
            if (existing.first === Thread.currentThread()) {
                // Re-entrant call on the owning thread: resolve directly
                // rather than deadlock waiting for ourselves.
                return readStreams(id, now).also { streams[id] = it }
            }
            val waitMs = remainingMs().let {
                if (it == Long.MAX_VALUE) RESOLVE_BUDGET_MS else it.coerceAtLeast(1)
            }
            return try {
                existing.second.get(waitMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                throw IOException("timeout:resolve-wait")
            } catch (error: ExecutionException) {
                throw error.cause as? IOException
                    ?: IOException("YouTube is unable to play this video.")
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("timeout:resolve-wait")
            }
        }
        // Direct callers (video, transcripts, linked search) get their own
        // bounded context; nested calls reuse the caller's.
        val existingContext = resolveContext.get()
        val context = existingContext ?: ResolveContext(now)
            .also { resolveContext.set(it) }
        try {
            val result = streams[id]?.takeIf { it.expiresAt > System.currentTimeMillis() }
                ?: readStreams(id, now).also { streams[id] = it }
            if (streams.size > 128) {
                streams.entries.removeIf { it.value.expiresAt <= System.currentTimeMillis() }
            }
            future.complete(result)
            return result
        } catch (error: Throwable) {
            future.completeExceptionally(error)
            throw error
        } finally {
            inFlight.remove(id, owner)
            if (existingContext == null) {
                lastReport = context.report
                resolveContext.remove()
            }
        }
    }

    /** Last known config without any network fetch (safe on the main thread). */
    fun cachedStreamConfig(): StreamConfig = streamConfig

    /**
     * Current stream-client config, refreshed from the repo-hosted JSON at
     * most once per TTL. Any failure keeps the last good config (initially
     * the built-in v2.5.3 ladder), so playback never depends on the fetch.
     */
    fun currentStreamConfig(forceRefresh: Boolean = false): StreamConfig {
        val now = System.currentTimeMillis()
        if (!forceRefresh && now < streamConfigUntil) return streamConfig
        synchronized(this) {
            if (!forceRefresh && System.currentTimeMillis() < streamConfigUntil) return streamConfig
            val fetched = runCatching {
                val request = Request.Builder().url(StreamConfig.CONFIG_URL)
                    .header("User-Agent", "Rhythmos")
                    .header("Cache-Control", "no-cache")
                    .build()
                // Short timeout: a slow config host must not stall playback.
                http.newBuilder().callTimeout(java.time.Duration.ofSeconds(5)).build()
                    .newCall(request).execute().use { response ->
                        if (!response.isSuccessful) null
                        else response.body?.string()?.takeIf { it.length <= 65_536 }
                            ?.let(StreamConfig::parse)
                    }
            }.getOrNull()
            if (fetched != null) streamConfig = fetched
            // Retry sooner after a failed fetch than after a good one.
            streamConfigUntil = System.currentTimeMillis() +
                if (fetched != null) StreamConfig.CACHE_TTL_MS else 15 * 60 * 1_000L
            return streamConfig
        }
    }

    private fun readStreams(id: String, now: Long): Streams {
        // YouTube keeps retiring clients: IOS now answers SABR-only (no direct
        // URLs) and ANDROID_VR stream URLs are gated with 403s part-way
        // through a track. The ladder therefore comes from the remote config
        // (config/stream-clients.json in the repo, built-in defaults as
        // fallback) so a newly blocked client can be swapped out server-side
        // without an APK update. A candidate is only accepted once its audio
        // URL actually answers a bounded range request with the issuing
        // client's user agent, so a gated or expired URL falls through to the
        // next client instead of surfacing as "track unavailable" in playback.
        val visitor = webClient(MUSIC_ORIGIN).visitor.ifBlank { playerVisitor }
        // Diagnostics are a deduped token set: one token per client/outcome,
        // never the same failure repeated per round.
        val reportTokens = linkedSetOf<String>()
        fun report(token: String) { reportTokens.add(token) }
        val excluded = excludedClients[id]?.takeIf { it.second > now }?.first
        // Fetch (or reuse) config once, before the ladder. No mid-resolve
        // refetch-and-repeat: identical rounds only burned the budget that
        // the PoToken/YouTube/JioSaavn fallbacks needed.
        val config = currentStreamConfig()
        var chosen: JSONObject? = null
        var chosenUa = AUDIO_UA
        var fallback: JSONObject? = null
        var fallbackUa = AUDIO_UA
        var chosenKey: String? = null
        var chosenFormat: AudioFormat? = null
        var fallbackKey: String? = null
        var lastReason: String? = null
        // resolve() guarantees a context on this thread; its ladder
        // deadline was set when the context was created.
        fun attempt(spec: StreamClient, visitorData: String, regionOverride: String?): Boolean {
            // Returns true when a probe-passing stream was chosen.
            val version = if (spec.version == "web") {
                webClient(if (spec.musicOrigin) MUSIC_ORIGIN else VIDEO_ORIGIN).version
            } else spec.version
            val client = baseClient(spec.name, version, visitorData)
            regionOverride?.let { client.put("gl", it) }
            spec.fields.forEach { (key, value) -> client.put(key, value) }
            if (spec.userAgentField) client.put("userAgent", spec.userAgent)
            val origin = if (spec.musicOrigin) MUSIC_ORIGIN else VIDEO_ORIGIN
            val candidate = try {
                call(origin, "player", spec.numericId, client, spec.userAgent,
                    JSONObject().put("videoId", id), spec.consentCookie)
            } catch (error: Exception) {
                // Never silent: a client that throws (the missing
                // IOS_PRODUCER in phone diagnostics) must name itself.
                report(spec.name + ":error")
                return false
            }
            candidate.optJSONObject("responseContext")?.optString("visitorData")
                ?.takeIf { it.length > 40 }?.let { playerVisitor = it }
            val status = candidate.optJSONObject("playabilityStatus")
            if (status?.optString("status") != "OK") {
                report(spec.name + ":" + (status?.optString("status") ?: "?"))
                lastReason = status?.optString("reason")?.takeIf(String::isNotBlank) ?: lastReason
                return false
            }
            val formats = audioFormats(candidate)
            if (formats.isEmpty()) {
                report(spec.name + ":noaudio")
                return false
            }
            if (fallback == null) {
                fallback = candidate
                fallbackUa = spec.userAgent
                fallbackKey = "${spec.name}/${spec.version}"
            }
            // Highest bitrate first; if that format is gated (probe403),
            // try this client's next format instead of rejecting the
            // whole client and falling to a worse source.
            for (format in formats.take(4)) {
                if (ladderRemainingMs() <= 1_500) break
                if (!config.probeStreams ||
                    probeStream(format.uri, spec.userAgent, format.contentLength)) {
                    report(spec.name + ":OK")
                    chosen = candidate
                    chosenUa = spec.userAgent
                    chosenKey = "${spec.name}/${spec.version}"
                    chosenFormat = format
                    return true
                }
            }
            report(spec.name + ":probe403")
            return false
        }
        // ONE ladder pass. The previously-failed client is moved to the
        // end, never removed — removing it silently dropped IOS_PRODUCER
        // (the only consistently uncapped client) from phone resolves.
        val ladder = config.clients.sortedBy {
            if ("${it.name}/${it.version}" == excluded) 1 else 0
        }
        val deadClients = mutableSetOf<String>()
        for (spec in ladder) {
            if (ladderRemainingMs() <= 1_500) { report("timeout:ladder"); break }
            if (attempt(spec, visitor, null)) break
            // probe403 / LOGIN_REQUIRED / error: dead for this resolve,
            // excluded immediately from any further pass.
            deadClients.add("${spec.name}/${spec.version}")
        }
        // Single targeted second chance: clients known to work without
        // visitor data, only if they were bot-checked with it. Not a
        // repeat of the ladder.
        if (chosen == null && config.secondPass && ladderRemainingMs() > 3_000) {
            val retry = ladder.filter {
                it.name in setOf("IOS_PRODUCER", "ANDROID") &&
                    reportTokens.any { t -> t == it.name + ":LOGIN_REQUIRED" }
            }.take(config.secondPassClients.coerceAtLeast(0))
            for (spec in retry) {
                if (ladderRemainingMs() <= 1_500) { report("timeout:ladder"); break }
                if (attempt(spec, "", config.secondPassRegion)) break
            }
        }
        // WEB_REMIX + PoToken pass: when the anonymous ladder produced no
        // probe-passing stream, mint BotGuard tokens (visitor-bound for the
        // player request, video-bound for the media URL), ask WEB_REMIX with
        // signatureTimestamp, decipher signatureCipher/n on the formats and
        // probe past the 1 MiB cap like every other client. This is the
        // route Metrolist/zemer-app use; it runs before the account pass and
        // the JioSaavn fallback.
        if (chosen == null && remainingMs() > 6_000) {
            resolveContext.get()?.let { context ->
                context.ladderDeadlineMs = minOf(context.deadlineMs - 4_000,
                    System.currentTimeMillis() + 14_000)
            }
            val pot = runCatching { webRemixPoTokenPass(id, visitor, config) }.getOrNull()
            if (pot != null) {
                report("WEB_REMIX(pot):" + pot.second)
                if (pot.first != null) {
                    chosen = pot.first
                    chosenUa = WEB_UA
                    chosenKey = "WEB_REMIX/pot"
                    chosenFormat = pot.first?.let(::pickAudioFormat)
                }
            } else {
                report("WEB_REMIX(pot):error")
            }
        }
        // Optional account pass: only when every anonymous client was
        // refused. A signed-in WEB_REMIX request clears LOGIN_REQUIRED /
        // age gates for some tracks; it does not lift PO-token caps.
        if (chosen == null && remainingMs() > 3_000) {
            resolveContext.get()?.let { context ->
                context.ladderDeadlineMs = minOf(context.deadlineMs - 2_000,
                    System.currentTimeMillis() + 6_000)
            }
            val cookies = appContext?.let(YouTubeLogin::cookies)
            if (cookies != null) {
                val web = webClient(MUSIC_ORIGIN)
                val client = baseClient("WEB_REMIX", web.version, web.visitor)
                val candidate = runCatching {
                    call(MUSIC_ORIGIN, "player", "67", client, WEB_UA,
                        JSONObject().put("videoId", id), consentCookie = false,
                        authCookies = cookies)
                }.getOrNull()
                val picked = candidate?.takeIf {
                    it.optJSONObject("playabilityStatus")?.optString("status") == "OK"
                }?.let(::pickAudioFormat)
                if (candidate != null && picked != null &&
                    (!config.probeStreams || probeStream(picked.uri, WEB_UA, picked.contentLength))
                ) {
                    report("WEB_REMIX(account):OK")
                    chosen = candidate
                    chosenUa = WEB_UA
                    chosenKey = "WEB_REMIX/account"
                    chosenFormat = picked
                } else {
                    report("WEB_REMIX(account):" +
                        (candidate?.optJSONObject("playabilityStatus")
                            ?.optString("status") ?: "error"))
                }
            }
        }
        // Merge into this resolve's report (never another resolve's).
        reportTokens.forEach(::appendReport)
        // A probe-failed fallback is NOT success: returning it made
        // ExoPlayer die on the capped URL and starved the YouTube /
        // JioSaavn fallbacks, which only run when resolve throws.
        val response = chosen
            ?: throw IOException(lastReason ?: "YouTube is unable to play this video.")
        val userAgent = chosenUa
        val formats = response.path("streamingData")?.optJSONArray("adaptiveFormats").objects().toList()
        fun audio(itag: Int): Uri? =
            formats.filter { it.optInt("itag") == itag }.mapNotNull { format ->
                format.mediaUri()?.let { it to (format.path("audioTrack")?.optBoolean("audioIsDefault") == true) }
            }.maxByOrNull { if (it.second) 1 else 0 }?.first
        val bestFormat = chosenFormat ?: pickAudioFormat(response)
        val audio = bestFormat?.uri
        // Low mode: best format at or under ~80 kbps (Opus 250 ~70k),
        // not the 48k AAC 139 that made quality fall off a cliff.
        val lowFormat = audioFormats(response)
            .filter { it.bitrateKbps in 1..85 && it.uri != audio }
            .maxByOrNull { it.bitrateKbps }
        val lowAudio = lowFormat?.uri
        val videos = formats.asSequence().filter {
            val mime = it.optString("mimeType")
            mime.startsWith("video/mp4") && mime.contains("avc1") && it.optInt("height") in 1..720
        }.sortedWith(compareByDescending<JSONObject> { it.optInt("height") }.thenBy { it.optInt("fps", 30) })
            .mapNotNull { format -> format.mediaUri()?.let { VideoStream(format.optInt("height"), it) } }
            .distinctBy(VideoStream::height).toList()
        val details = response.optJSONObject("videoDetails")
        val track = Track(
            id, details?.optString("title")?.ifBlank { null } ?: "YouTube video",
            details?.optString("author")?.ifBlank { null } ?: "YouTube",
            details?.optJSONObject("thumbnail").cover(), isVideo = true,
        )
        val captions = captionTracks(response, id)
        val expiry = (listOfNotNull(audio, lowAudio) + videos.map(VideoStream::uri)).mapNotNull {
            it.getQueryParameter("expire")?.toLongOrNull()?.times(1_000)
        }.minOrNull()
        return Streams(track, audio, lowAudio, videos, captions,
            minOf(expiry?.minus(60_000) ?: Long.MAX_VALUE, now + 1_200_000), userAgent,
            chosenKey, bestFormat?.bitrateKbps ?: 0, bestFormat?.label,
            lowFormat?.bitrateKbps ?: 0, lowFormat?.label,
            details?.optString("viewCount")?.toLongOrNull()?.takeIf { it > 0 })
    }

    /**
     * One WEB_REMIX attempt with BotGuard PoToken + cipher deciphering.
     * Returns the (possibly null) player response paired with a short
     * diagnostic token: OK, nomint, a playability status, noaudio, probe403.
     */
    private fun webRemixPoTokenPass(
        id: String,
        visitor: String,
        config: StreamConfig,
    ): Pair<JSONObject?, String> {
        appContext?.let { runCatching { ZemerCipher.initialize(it) } }
        val web = webClient(MUSIC_ORIGIN)
        val sessionId = visitor.ifBlank { web.visitor }
        // BotGuard minting runs a WebView and can hang indefinitely on
        // some devices; bound it hard.
        val tokens = bounded(10_000) {
            PoTokenGenerator().getWebClientPoToken(id, sessionId)
        } ?: return null to "nomint"
        val sts = bounded(5_000) {
            runBlocking { CipherDeobfuscator.signatureTimestamp() }
        }
        val body = JSONObject().put("videoId", id)
            .put(
                "playbackContext",
                JSONObject().put(
                    "contentPlaybackContext",
                    JSONObject().apply { sts?.let { put("signatureTimestamp", it) } },
                ),
            )
            .put(
                "serviceIntegrityDimensions",
                JSONObject().put("poToken", tokens.playerRequestPoToken),
            )
        val client = baseClient("WEB_REMIX", web.version, sessionId)
        val candidate = runCatching {
            call(MUSIC_ORIGIN, "player", "67", client, WEB_UA, body, consentCookie = false)
        }.getOrNull() ?: return null to "error"
        candidate.optJSONObject("responseContext")?.optString("visitorData")
            ?.takeIf { it.length > 40 }?.let { playerVisitor = it }
        val status = candidate.optJSONObject("playabilityStatus")?.optString("status")
        if (status != "OK") return null to (status ?: "?")
        decipherFormats(candidate, id, tokens.streamingDataPoToken)
        val picked = pickAudioFormat(candidate) ?: return null to "noaudio"
        if (config.probeStreams && !probeStream(picked.uri, WEB_UA, picked.contentLength)) {
            // A deciphered URL the CDN still refuses may mean a rotated
            // player config; let the library self-heal for the next try.
            bounded(3_000) { runBlocking { CipherDeobfuscator.onStreamRejected() } }
            return null to "probe403"
        }
        return candidate to "OK"
    }

    /** Decipher signatureCipher formats in place, transform n, attach pot. */
    private fun decipherFormats(response: JSONObject, videoId: String, streamingPoToken: String) {
        val streaming = response.path("streamingData") ?: return
        val arrays = listOfNotNull(
            streaming.optJSONArray("adaptiveFormats"),
            streaming.optJSONArray("formats"),
        )
        for (array in arrays) {
            for (format in array.objects()) {
                // Only formats playback can use; deciphering every video
                // format was dozens of unbounded WebView round-trips.
                val mime = format.optString("mimeType")
                if (!mime.startsWith("audio/") && format.optInt("itag") !in 17..22 &&
                    format.optInt("itag") != 18) continue
                if (remainingMs() <= 2_000) return
                val cipher = format.optString("signatureCipher")
                var url = format.optString("url")
                if (url.isBlank() && cipher.isNotBlank()) {
                    url = bounded(4_000) {
                        runBlocking { CipherDeobfuscator.deobfuscateStreamUrl(cipher, videoId) }
                    }.orEmpty()
                }
                if (url.isBlank()) continue
                url = bounded(4_000) {
                    runBlocking { CipherDeobfuscator.transformNParamInUrl(url) }
                } ?: url
                if (streamingPoToken.isNotBlank() && "pot=" !in url) {
                    url += (if ("?" in url) "&" else "?") +
                        "pot=" + Uri.encode(streamingPoToken)
                }
                format.put("url", url)
            }
        }
    }

    private data class AudioFormat(
        val uri: Uri, val contentLength: Long, val bitrateKbps: Int,
        val itag: Int, val mimeType: String,
    ) {
        val label: String get() {
            val codec = when {
                mimeType.contains("opus") || itag in setOf(249, 250, 251) -> "Opus"
                mimeType.startsWith("audio/mp4") -> "AAC"
                else -> "audio"
            }
            return if (bitrateKbps > 0) "$bitrateKbps kbps $codec" else codec
        }
    }

    /** All direct audio formats, highest bitrate first. The old fixed
     *  itag order (141 > 140 > 251) picked 128k AAC over higher-bitrate
     *  Opus 251 whenever both existed — the perceived quality drop. */
    private fun audioFormats(response: JSONObject): List<AudioFormat> {
        val streaming = response.path("streamingData") ?: return emptyList()
        val adaptive = streaming.optJSONArray("adaptiveFormats").objects()
            .filter { it.optString("mimeType").startsWith("audio/") }
            .mapNotNull { format ->
                format.mediaUri()?.let { uri ->
                    AudioFormat(
                        uri,
                        format.optString("contentLength").toLongOrNull() ?: 0L,
                        (format.optInt("bitrate") / 1000).takeIf { it > 0 }
                            ?: (format.optInt("averageBitrate") / 1000),
                        format.optInt("itag"),
                        format.optString("mimeType"),
                    ) to (format.path("audioTrack")?.optBoolean("audioIsDefault") == true)
                }
            }
            .sortedWith(compareByDescending<Pair<AudioFormat, Boolean>> { it.first.bitrateKbps }
                .thenByDescending { it.second })
            .map { it.first }.toList()
        if (adaptive.isNotEmpty()) return adaptive
        // SABR-only responses still carry a muxed progressive format;
        // ExoPlayer can play its audio track when nothing else exists.
        return streaming.optJSONArray("formats").objects()
            .sortedByDescending { it.optInt("bitrate") }
            .mapNotNull { format ->
                format.mediaUri()?.let { uri ->
                    AudioFormat(uri,
                        format.optString("contentLength").toLongOrNull() ?: 0L,
                        format.optInt("bitrate") / 1000,
                        format.optInt("itag"), format.optString("mimeType"))
                }
            }.toList()
    }

    private fun pickAudioFormat(response: JSONObject): AudioFormat? =
        audioFormats(response).firstOrNull()

    /**
     * A stream URL is only useful if googlevideo actually serves it — the
     * whole track, not just the start. PO-token-gated clients (ANDROID,
     * ANDROID_VR, IOS since Aug 2026) serve roughly the first megabyte and
     * then 403, so a probe at byte 0 passes and playback dies mid-buffer.
     * Probe past that allowance too when the track is long enough.
     */
    private fun probeStream(uri: Uri, userAgent: String, contentLength: Long = 0): Boolean {
        fun range(offset: Long): Boolean {
            // H3: probes obey the resolve/ladder deadlines. The old fixed
            // 4s timeout let 4 formats x 2 ranges overrun the budget by
            // half a minute per client.
            val timeoutMs = CoreLogic.probeTimeoutMs(remainingMs(), ladderRemainingMs())
            if (timeoutMs < 400) return false
            val request = Request.Builder().url(uri.toString())
                .header("User-Agent", userAgent)
                .header("Range", "bytes=$offset-${offset + 1023}")
                .build()
            return runCatching {
                http.newBuilder()
                    .callTimeout(java.time.Duration.ofMillis(timeoutMs)).build()
                    .newCall(request).execute().use { it.code in 200..299 }
            }.getOrDefault(false)
        }
        if (!range(0)) return false
        return contentLength <= 1_300_000 || range(minOf(1_200_000L, contentLength - 1024))
    }

    /** User agent googlevideo expects for the cached stream of [id]. */
    fun streamUserAgent(id: String): String =
        sourceUserAgents[id] ?: streams[id]?.userAgent ?: AUDIO_UA

    private fun JSONObject.mediaUri(): Uri? = Uri.parse(optString("url")).takeIf {
        it.scheme == "https" && it.host?.endsWith(".googlevideo.com") == true
    }

    private fun linkedVideoId(value: String): String? {
        val uri = Uri.parse(if ("://" in value) value else "https://$value")
        if (uri.scheme !in setOf("http", "https")) return null
        val segments = uri.pathSegments
        val id = when (uri.host?.lowercase(Locale.ROOT)) {
            "youtu.be", "www.youtu.be" -> segments.firstOrNull()
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com" -> {
                when (segments.firstOrNull()) {
                    "watch" -> uri.getQueryParameter("v")
                    "shorts", "live", "embed" -> segments.getOrNull(1)
                    else -> null
                }
            }
            else -> null
        }
        return id?.takeIf(VideoId::matches)
    }

    private fun webCall(
        origin: String, endpoint: String, payload: JSONObject, regionOverride: String? = null,
    ): JSONObject {
        val web = webClient(origin)
        val music = origin == MUSIC_ORIGIN
        return call(origin, endpoint, if (music) "67" else "1",
            baseClient(if (music) "WEB_REMIX" else "WEB", web.version, web.visitor, regionOverride),
            WEB_UA, payload)
    }

    private fun webClient(origin: String): WebClient {
        val now = System.currentTimeMillis()
        return webClients.compute(origin) { _, saved ->
            saved?.takeIf { it.until > now } ?: readWebClient(origin, now)
        }!!
    }

    private fun readWebClient(origin: String, now: Long): WebClient {
        val request = Request.Builder().url("$origin/").header("User-Agent", WEB_UA)
            .header("Cookie", CONSENT).build()
        val fallback = if (origin == MUSIC_ORIGIN) "1.20261124.13.00" else "2.20261125.01.00"
        return try {
            val html = execute(request)
            val version = CLIENT_VERSION.find(html)?.groupValues?.get(1) ?: fallback
            val visitor = VISITOR.find(html)?.groupValues?.get(1).orEmpty()
            WebClient(version, visitor, now + 6 * 60 * 60 * 1_000)
        } catch (_: IOException) {
            WebClient(fallback, webClients[origin]?.visitor.orEmpty(), now + 60_000)
        }
    }

    private fun call(
        origin: String,
        endpoint: String,
        numericClient: String,
        client: JSONObject,
        userAgent: String,
        body: JSONObject,
        consentCookie: Boolean = true,
        authCookies: String? = null,
    ): JSONObject {
        val context = JSONObject().put("client", client)
        val request = Request.Builder()
            .url("$origin/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", userAgent)
            .header("Origin", origin)
            .header("Referer", "$origin/")
            .header("X-YouTube-Client-Name", numericClient)
            .header("X-YouTube-Client-Version", client.getString("clientVersion"))
            .post(body.put("context", context).toString().toRequestBody(JSON))
        val visitor = client.optString("visitorData")
        if (visitor.isNotBlank()) request.header("X-Goog-Visitor-Id", visitor)
        if (consentCookie) request.header("Cookie", CONSENT)
        if (authCookies != null) {
            request.header("Cookie", authCookies)
            YouTubeLogin.authorization(authCookies, origin)
                ?.let { request.header("Authorization", it) }
            request.header("X-Goog-AuthUser", "0")
        }
        return try {
            JSONObject(execute(request.build()))
        } catch (error: org.json.JSONException) {
            throw IOException("YouTube returned an unreadable response.", error)
        }
    }

    private fun execute(request: Request): String {
        // Only threads inside a resolve are budget-capped; search, radio
        // and discover have no resolve context and keep the default
        // timeout instead of inheriting a playback deadline (H2).
        val budget = if (resolveContext.get() == null) Long.MAX_VALUE
            else minOf(remainingMs(), ladderRemainingMs() + 2_000)
        val client = if (budget == Long.MAX_VALUE) http else http.newBuilder()
            .callTimeout(java.time.Duration.ofMillis(budget.coerceIn(1_000, 8_000))).build()
        return client.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("YouTube responded with HTTP ${it.code}.")
        it.body?.string() ?: throw IOException("YouTube returned an empty response.")
        }
    }

    private fun baseClient(
        name: String, version: String, visitor: String, regionOverride: String? = null,
    ) = JSONObject()
        .put("clientName", name).put("clientVersion", version)
        .put("hl", "en").put("gl", regionOverride ?: region())
        .apply { if (visitor.isNotBlank()) put("visitorData", visitor) }

    private fun continuationBody(token: String) = JSONObject().put("continuation", token)
    private fun region() = Locale.getDefault().country.ifBlank { "US" }

    private inline fun <T> requestPage(load: () -> T): Result<T> = try {
        Result.success(load())
    } catch (error: IOException) {
        Result.failure(error)
    }

    private data class WebClient(val version: String, val visitor: String, val until: Long)
    private data class VideoStream(val height: Int, val uri: Uri)
    private data class Streams(
        val track: Track,
        val audio: Uri?,
        val lowAudio: Uri?,
        val videos: List<VideoStream>,
        val captions: List<CaptionTrack>,
        val expiresAt: Long,
        val userAgent: String = AUDIO_UA,
        val clientKey: String? = null,
        val audioBitrateKbps: Int = 0,
        val audioLabel: String? = null,
        val lowBitrateKbps: Int = 0,
        val lowAudioLabel: String? = null,
        val viewCount: Long? = null,
    )

    companion object {
        /** Whole resolve (ladder + PoToken + account + JioSaavn) budget. */
        const val RESOLVE_BUDGET_MS = 50_000L
        val LIKE_LABEL = Regex("""like this video along with ([0-9,]+) other people""")
        /** Anonymous ladder cap; fallbacks get the rest, guaranteed. */
        const val LADDER_BUDGET_MS = 14_000L
        const val JIOSAAVN_RESERVE_MS = 8_000L
        const val TV_UA = "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5) AppleWebkit/538.1 (KHTML, like Gecko) SamsungBrowser/1.1 TV Safari/538.1"
        const val ANDROID_UA = "com.google.android.youtube/20.10.38 (Linux; U; Android 14; Pixel 8 Build/AP2A.240905.003) gzip"
        const val ANDROID_VR_UA = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        const val IOS_PRODUCER_UA = "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        const val AUDIO_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        const val WEB_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"
        private const val MUSIC_ORIGIN = "https://music.youtube.com"
        private const val VIDEO_ORIGIN = "https://www.youtube.com"
        private const val CONSENT = "SOCS=CAISAiAD"
        private val CLIENT_VERSION = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")
        private val VISITOR = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""")
        private val JSON = "application/json".toMediaType()
    }
}
