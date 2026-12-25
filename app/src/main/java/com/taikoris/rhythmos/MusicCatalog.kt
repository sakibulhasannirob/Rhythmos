package com.taikoris.rhythmos

import android.content.Context
import android.net.Uri
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class MusicCatalog(private val appContext: Context? = null) {
    private val http = OkHttpClient.Builder()
        .callTimeout(java.time.Duration.ofSeconds(8))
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
    @Volatile private var lastReport = ""
    fun lastStreamReport(): String = lastReport
    /** Hard deadline for the current resolve; every pass checks it so a
     *  hung client/PoToken mint can never spin forever. */
    @Volatile private var resolveDeadlineMs = 0L
    private fun remainingMs(): Long =
        if (resolveDeadlineMs == 0L) Long.MAX_VALUE
        else resolveDeadlineMs - System.currentTimeMillis()
    private fun checkDeadline(stage: String) {
        if (remainingMs() <= 0) throw IOException("timeout:$stage")
    }
    /** Run a blocking library call (BotGuard WebView mint, decipher) with
     *  a hard timeout on a daemon thread; a hung WebView leaks that thread
     *  but can no longer hang playback. */
    private fun <T> bounded(ms: Long, block: () -> T): T? {
        val budget = minOf(ms, remainingMs())
        if (budget <= 0) return null
        val future = Executors.newSingleThreadExecutor { r ->
            Thread(r, "rhythmos-bounded").apply { isDaemon = true }
        }.submit<T> { block() }
        return try { future.get(budget, TimeUnit.MILLISECONDS) }
        catch (_: TimeoutException) { future.cancel(true); null }
        catch (_: Exception) { null }
    }

    /** Playback source per track id, for the Now Playing label. */
    private val sourceLabels = ConcurrentHashMap<String, String>()
    private val sourceUserAgents = ConcurrentHashMap<String, String>()
    fun sourceLabel(id: String): String? = sourceLabels[id]

    suspend fun search(query: String, filter: SearchFilter, cursor: SearchCursor? = null): SearchPage =
        coroutineScope {
            if (cursor == null) {
                linkedVideoId(query)?.let { id ->
                    return@coroutineScope SearchPage(listOf(resolve(id).track.copy(isVideo = filter != SearchFilter.Songs)))
                }
            }
            val music = if (filter != SearchFilter.Videos && (cursor == null || cursor.music != null)) {
                async(Dispatchers.IO) {
                    requestPage {
                        val params = filter.musicParams ?: SearchFilter.Songs.musicParams
                        val body = cursor?.music?.let(::continuationBody)
                            ?: JSONObject().put("query", query).put("params", params)
                        parseMusicPage(webCall(MUSIC_ORIGIN, "search", body))
                    }
                }
            } else null
            val videos = if (filter in setOf(SearchFilter.All, SearchFilter.Videos) &&
                (cursor == null || cursor.videos != null)
            ) {
                async(Dispatchers.IO) {
                    requestPage {
                        val body = cursor?.videos?.let(::continuationBody)
                            ?: JSONObject().put("query", query).put("params", "EgIQAQ%3D%3D")
                        parseVideoPage(webCall(VIDEO_ORIGIN, "search", body))
                    }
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
                musicPage?.next ?: cursor?.music?.takeIf { musicResult?.isFailure == true },
                videoPage?.next ?: cursor?.videos?.takeIf { videosResult?.isFailure == true },
            ).takeIf { it.music != null || it.videos != null }
            SearchPage(items.distinctBy(CatalogItem::catalogKey), next)
        }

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
        val startedAt = System.currentTimeMillis()
        resolveDeadlineMs = startedAt + 22_000L
        try {
        val youtube = runCatching { resolve(id) }.getOrNull()
        val audio = youtube?.let { if (lowBandwidth) it.lowAudio ?: it.audio else it.audio }
        if (audio != null) {
            sourceLabels.remove(id)
            sourceUserAgents[id] = youtube.userAgent
            return audio
        }
        // Regular YouTube alongside YouTube Music: the same song often
        // exists as an official audio/video upload with a different video
        // id that is not gated the way the Music track is. Search www,
        // strict-ish match, resolve through the same ladder + PoToken.
        resolveDeadlineMs = startedAt + RESOLVE_BUDGET_MS
        if (!title.isNullOrBlank() && !artist.isNullOrBlank() && remainingMs() > 8_000) {
            val yt = runCatching { youTubeFallback(id, title, artist, lowBandwidth) }.getOrNull()
            if (yt != null) {
                sourceLabels[id] = "YouTube"
                sourceUserAgents[id] = yt.second
                lastReport = (lastReport + " YouTube:OK").trim()
                return yt.first
            }
            lastReport = (lastReport + " YouTube:nomatch").trim()
        }
        // Last resort is JioSaavn, strict title+artist match only.
        if (!title.isNullOrBlank() && !artist.isNullOrBlank() && remainingMs() > 3_000) {
            JioSaavnFallback.resolve(title, artist, lowBandwidth)?.let { uri ->
                sourceLabels[id] = JioSaavnFallback.SOURCE_LABEL
                sourceUserAgents[id] = JioSaavnFallback.USER_AGENT
                lastReport = (lastReport + " JioSaavn:OK").trim()
                return uri
            }
            lastReport = (lastReport + " JioSaavn:nomatch").trim()
        }
        if (remainingMs() <= 0) {
            lastReport = (lastReport + " timeout:resolve").trim()
        }
        throw IOException("YouTube did not offer an audio stream.")
        } finally {
            resolveDeadlineMs = 0L
        }
    }

    /** Search regular YouTube (www) for the same song and resolve the
     *  best official-looking upload's audio. Returns uri + user agent. */
    private fun youTubeFallback(
        originalId: String, title: String, artist: String, lowBandwidth: Boolean,
    ): Pair<Uri, String>? {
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
        for ((candidate, _) in candidates) {
            if (remainingMs() <= 6_000) break
            val resolved = runCatching { resolve(candidate.id) }.getOrNull() ?: continue
            val audio = if (lowBandwidth) resolved.lowAudio ?: resolved.audio else resolved.audio
            if (audio != null) return audio to resolved.userAgent
        }
        return null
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
        val result = streams[id]?.takeIf { it.expiresAt > now }
            ?: readStreams(id, now).also { streams[id] = it }
        if (streams.size > 128) streams.entries.removeIf { it.value.expiresAt <= now }
        return result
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
        val report = StringBuilder()
        val excluded = excludedClients[id]?.takeIf { it.second > now }?.first
        var config = currentStreamConfig()
        var chosen: JSONObject? = null
        var chosenUa = AUDIO_UA
        var fallback: JSONObject? = null
        var fallbackUa = AUDIO_UA
        var chosenKey: String? = null
        var fallbackKey: String? = null
        var lastReason: String? = null
        // If the whole ladder fails, force one config refetch and retry: a
        // server-side ladder fix then reaches this device immediately instead
        // of after the cache TTL.
        for (round in 0..1) {
            if (remainingMs() <= 2_000) { report.append("timeout:ladder "); break }
            if (round == 1) {
                // A probe-failed fallback is not success: its URL already
                // refused a range request, so returning it surfaces as
                // "track unavailable". Force-refresh the config and retry
                // the (possibly fixed) ladder; fallback stays last resort.
                if (chosen != null) break
                config = currentStreamConfig(forceRefresh = true)
            }
            fun attempts(visitorData: String, regionOverride: String?): List<Triple<StreamClient, String, JSONObject>> =
                config.clients.filter { spec ->
                    excluded == null || "${spec.name}/${spec.version}" != excluded ||
                        config.clients.all { "${it.name}/${it.version}" == excluded }
                }.map { spec ->
                    val version = if (spec.version == "web") {
                        webClient(if (spec.musicOrigin) MUSIC_ORIGIN else VIDEO_ORIGIN).version
                    } else spec.version
                    val client = baseClient(spec.name, version, visitorData)
                    regionOverride?.let { client.put("gl", it) }
                    spec.fields.forEach { (key, value) -> client.put(key, value) }
                    if (spec.userAgentField) client.put("userAgent", spec.userAgent)
                    Triple(spec, spec.userAgent, client)
                }
            // Second pass without visitor data (a flagged visitor session can
            // get every client bot-checked) and with the configured region,
            // in case the track is region-limited for the device locale.
            val passes = buildList {
                add(attempts(visitor, null))
                if (config.secondPass && config.secondPassClients > 0) {
                    add(attempts("", config.secondPassRegion).take(config.secondPassClients))
                }
            }.toMutableList()
            var passIndex = 0
            outer@ while (passIndex < passes.size) {
                val pass = passes[passIndex++]
                for ((spec, ua, client) in pass) {
                    if (remainingMs() <= 2_000) { report.append("timeout:ladder "); break }
                    val origin = if (spec.musicOrigin) MUSIC_ORIGIN else VIDEO_ORIGIN
                    val candidate = runCatching {
                        call(origin, "player", spec.numericId, client, ua,
                            JSONObject().put("videoId", id), spec.consentCookie)
                    }.getOrNull() ?: continue
                    candidate.optJSONObject("responseContext")?.optString("visitorData")
                        ?.takeIf { it.length > 40 }?.let { playerVisitor = it }
                    val status = candidate.optJSONObject("playabilityStatus")
                    if (status?.optString("status") != "OK") {
                        report.append(spec.name).append(':')
                            .append(status?.optString("status") ?: "?").append(' ')
                        lastReason = status?.optString("reason")?.takeIf(String::isNotBlank) ?: lastReason
                        continue
                    }
                    val picked = pickAudioFormat(candidate)
                    if (picked == null) {
                        report.append(spec.name).append(":noaudio ")
                        continue
                    }
                    if (fallback == null) {
                        fallback = candidate
                        fallbackUa = ua
                        fallbackKey = "${spec.name}/${spec.version}"
                    }
                    if (!config.probeStreams || probeStream(picked.first, ua, picked.second)) {
                        report.append(spec.name).append(":OK ")
                        chosen = candidate
                        chosenUa = ua
                        chosenKey = "${spec.name}/${spec.version}"
                        break@outer
                    }
                    report.append(spec.name).append(":probe403 ")
                }
                // Visitor sessions are gated at random: one homepage visitor
                // can PO-cap every client while the next serves full tracks,
                // and the cached visitor lives 6h. On total failure rotate
                // through fresh homepage visitors (www, then music) and the
                // player-issued one instead of retrying the flagged session.
                if (chosen == null) {
                    val tried = passes.mapNotNull {
                        it.firstOrNull()?.third?.optString("visitorData")
                    }.toSet()
                    val fresh = sequenceOf(VIDEO_ORIGIN, MUSIC_ORIGIN)
                        .map { readWebClient(it, System.currentTimeMillis()).visitor }
                        .firstOrNull { it.isNotBlank() && it !in tried }
                        ?: playerVisitor.takeIf { it.isNotBlank() && it !in tried }
                    if (fresh != null && passes.size < 5) passes.add(attempts(fresh, null))
                }
                if (chosen != null) break
            }
            if (chosen != null) break
        }
        // WEB_REMIX + PoToken pass: when the anonymous ladder produced no
        // probe-passing stream, mint BotGuard tokens (visitor-bound for the
        // player request, video-bound for the media URL), ask WEB_REMIX with
        // signatureTimestamp, decipher signatureCipher/n on the formats and
        // probe past the 1 MiB cap like every other client. This is the
        // route Metrolist/zemer-app use; it runs before the account pass and
        // the JioSaavn fallback.
        if (chosen == null && remainingMs() > 4_000) {
            val pot = runCatching { webRemixPoTokenPass(id, visitor, config) }.getOrNull()
            if (pot != null) {
                report.append("WEB_REMIX(pot):").append(pot.second).append(' ')
                if (pot.first != null) {
                    chosen = pot.first
                    chosenUa = WEB_UA
                    chosenKey = "WEB_REMIX/pot"
                }
            } else {
                report.append("WEB_REMIX(pot):error ")
            }
        }
        // Optional account pass: only when every anonymous client was
        // refused. A signed-in WEB_REMIX request clears LOGIN_REQUIRED /
        // age gates for some tracks; it does not lift PO-token caps.
        if (chosen == null && fallback == null) {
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
                    (!config.probeStreams || probeStream(picked.first, WEB_UA, picked.second))
                ) {
                    report.append("WEB_REMIX(account):OK ")
                    chosen = candidate
                    chosenUa = WEB_UA
                    chosenKey = "WEB_REMIX/account"
                } else {
                    report.append("WEB_REMIX(account):")
                        .append(candidate?.optJSONObject("playabilityStatus")
                            ?.optString("status") ?: "error").append(' ')
                }
            }
        }
        lastReport = report.toString().trim()
        val response = chosen ?: fallback
            ?: throw IOException(lastReason ?: "YouTube is unable to play this video.")
        val userAgent = if (chosen != null) chosenUa else fallbackUa
        val formats = response.path("streamingData")?.optJSONArray("adaptiveFormats").objects().toList()
        fun audio(itag: Int): Uri? =
            formats.filter { it.optInt("itag") == itag }.mapNotNull { format ->
                format.mediaUri()?.let { it to (format.path("audioTrack")?.optBoolean("audioIsDefault") == true) }
            }.maxByOrNull { if (it.second) 1 else 0 }?.first
        val audio = pickAudio(response)
        val lowAudio = (audio(139) ?: audio(249) ?: audio(250))?.takeIf { it != audio }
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
            chosenKey ?: fallbackKey)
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
        if (config.probeStreams && !probeStream(picked.first, WEB_UA, picked.second)) {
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

    private fun pickAudio(response: JSONObject): Uri? = pickAudioFormat(response)?.first

    /** Best direct audio URL + content length, muxed formats included. */
    private fun pickAudioFormat(response: JSONObject): Pair<Uri, Long>? {
        val streaming = response.path("streamingData") ?: return null
        val adaptive = streaming.optJSONArray("adaptiveFormats").objects().toList()
        fun audio(itag: Int): Pair<Uri, Long>? =
            adaptive.filter { it.optInt("itag") == itag }.mapNotNull { format ->
                format.mediaUri()?.let {
                    Triple(it, format.optString("contentLength").toLongOrNull() ?: 0L,
                        format.path("audioTrack")?.optBoolean("audioIsDefault") == true)
                }
            }.maxByOrNull { if (it.third) 1 else 0 }?.let { it.first to it.second }
        return audio(141) ?: audio(140) ?: audio(251) ?: audio(139) ?: audio(250) ?: audio(249)
            ?: adaptive.filter { it.optString("mimeType").startsWith("audio/") }
                .sortedByDescending { it.optInt("bitrate") }
                .firstNotNullOfOrNull { f -> f.mediaUri()?.let { it to (f.optString("contentLength").toLongOrNull() ?: 0L) } }
            // SABR-only responses still carry a muxed progressive format;
            // ExoPlayer can play its audio track when nothing else exists.
            ?: streaming.optJSONArray("formats").objects()
                .sortedByDescending { it.optInt("bitrate") }
                .firstNotNullOfOrNull { f -> f.mediaUri()?.let { it to (f.optString("contentLength").toLongOrNull() ?: 0L) } }
    }

    /**
     * A stream URL is only useful if googlevideo actually serves it — the
     * whole track, not just the start. PO-token-gated clients (ANDROID,
     * ANDROID_VR, IOS since Aug 2026) serve roughly the first megabyte and
     * then 403, so a probe at byte 0 passes and playback dies mid-buffer.
     * Probe past that allowance too when the track is long enough.
     */
    private fun probeStream(uri: Uri, userAgent: String, contentLength: Long = 0): Boolean {
        fun range(offset: Long): Boolean {
            val request = Request.Builder().url(uri.toString())
                .header("User-Agent", userAgent)
                .header("Range", "bytes=$offset-${offset + 1023}")
                .build()
            return runCatching {
                http.newBuilder().callTimeout(java.time.Duration.ofSeconds(4)).build()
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

    private fun webCall(origin: String, endpoint: String, payload: JSONObject): JSONObject {
        val web = webClient(origin)
        val music = origin == MUSIC_ORIGIN
        return call(origin, endpoint, if (music) "67" else "1",
            baseClient(if (music) "WEB_REMIX" else "WEB", web.version, web.visitor), WEB_UA, payload)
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
        val budget = remainingMs()
        val client = if (budget == Long.MAX_VALUE) http else http.newBuilder()
            .callTimeout(java.time.Duration.ofMillis(budget.coerceIn(1_000, 8_000))).build()
        return client.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("YouTube responded with HTTP ${it.code}.")
        it.body?.string() ?: throw IOException("YouTube returned an empty response.")
        }
    }

    private fun baseClient(name: String, version: String, visitor: String) = JSONObject()
        .put("clientName", name).put("clientVersion", version)
        .put("hl", "en").put("gl", region())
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
    )

    companion object {
        /** Whole resolve (ladder + PoToken + account + JioSaavn) budget. */
        const val RESOLVE_BUDGET_MS = 50_000L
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
