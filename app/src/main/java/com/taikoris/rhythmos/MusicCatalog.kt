package com.taikoris.rhythmos

import android.net.Uri
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal class MusicCatalog {
    private val http = OkHttpClient.Builder()
        .callTimeout(java.time.Duration.ofSeconds(16))
        .build()
    private val captionsHttp by lazy { http.newBuilder().followRedirects(false).build() }
    private val webClients = ConcurrentHashMap<String, WebClient>()
    private val streams = ConcurrentHashMap<String, Streams>()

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
    fun streamUri(id: String, lowBandwidth: Boolean = false): Uri {
        val result = resolve(id)
        return (if (lowBandwidth) result.lowAudio ?: result.audio else result.audio)
            ?: throw IOException("YouTube did not offer an audio stream.")
    }

    fun hasLowerAudio(id: String): Boolean = streams[id]?.lowAudio != null

    fun videoUri(id: String, maxHeight: Int): Uri {
        val variants = resolve(id).videos
        return (variants.firstOrNull { it.height <= maxHeight } ?: variants.lastOrNull())?.uri
            ?: throw IOException("YouTube did not offer a compatible video stream.")
    }

    fun forgetStream(id: String) { streams.remove(id) }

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
        val result = streams.compute(id) { _, saved ->
            saved?.takeIf { it.expiresAt > now } ?: readStreams(id, now)
        } ?: throw IOException("YouTube did not offer a stream.")
        if (streams.size > 128) streams.entries.removeIf { it.value.expiresAt <= now }
        return result
    }

    private fun readStreams(id: String, now: Long): Streams {
        // YouTube keeps retiring clients: IOS now answers SABR-only (no direct
        // URLs) and ANDROID_VR stream URLs are gated with 403s part-way
        // through a track. VISIONOS and IOS_PRODUCER still return direct,
        // cipher-free URLs with no PO token, so they lead the ladder. A
        // candidate is only accepted once its audio URL actually answers a
        // bounded range request with the issuing client's user agent, so a
        // gated or expired URL falls through to the next client instead of
        // surfacing as "track unavailable" during playback.
        val visitor = webClient(MUSIC_ORIGIN).visitor
        fun attempts(visitorData: String, regionOverride: String?): List<Triple<String, String, JSONObject>> {
            fun client(name: String, version: String) = baseClient(name, version, visitorData)
                .apply { regionOverride?.let { put("gl", it) } }
            return listOf(
                Triple("101", AUDIO_UA, client("VISIONOS", "1.02")
                    .put("deviceMake", "Apple")
                    .put("deviceModel", "RealityDevice17,1")
                    .put("osName", "visionOS")
                    .put("osVersion", "26.5.23O471")
                    .put("userAgent", AUDIO_UA)),
                Triple("92", IOS_PRODUCER_UA, client("IOS_PRODUCER", "0.147.945")
                    .put("deviceMake", "Apple")
                    .put("deviceModel", "iPhone16,2")
                    .put("osName", "iPhone")
                    .put("osVersion", "18.3.2.22D82")
                    .put("userAgent", IOS_PRODUCER_UA)),
                Triple("67", WEB_UA, client("WEB_REMIX", webClient(MUSIC_ORIGIN).version)),
                Triple("7", TV_UA, client("TVHTML5", "7.20250101.10.00")
                    .put("userAgent", TV_UA)),
                Triple("3", ANDROID_UA, client("ANDROID", "20.10.38")
                    .put("deviceMake", "Google")
                    .put("deviceModel", "Pixel 8")
                    .put("osName", "Android")
                    .put("osVersion", "14")
                    .put("androidSdkVersion", 34)
                    .put("userAgent", ANDROID_UA)),
                Triple("28", ANDROID_VR_UA, client("ANDROID_VR", "1.65.10")
                    .put("deviceMake", "Oculus")
                    .put("deviceModel", "Quest 3")
                    .put("osName", "Android")
                    .put("osVersion", "12L")
                    .put("androidSdkVersion", 32)
                    .put("userAgent", ANDROID_VR_UA)),
                Triple("1", WEB_UA, client("WEB", webClient(VIDEO_ORIGIN).version)),
            )
        }
        var chosen: JSONObject? = null
        var chosenUa = AUDIO_UA
        var fallback: JSONObject? = null
        var fallbackUa = AUDIO_UA
        var lastReason: String? = null
        // Second pass without visitor data (a flagged visitor session can get
        // every client bot-checked) and with a US region, in case the track
        // is region-limited for the device locale.
        val passes = listOf(attempts(visitor, null), attempts("", "US").take(2))
        outer@ for (pass in passes) {
            for ((clientId, ua, client) in pass) {
                val origin = if (clientId == "67") MUSIC_ORIGIN else VIDEO_ORIGIN
                val candidate = runCatching {
                    call(origin, "player", clientId, client, ua, JSONObject().put("videoId", id))
                }.getOrNull() ?: continue
                val status = candidate.optJSONObject("playabilityStatus")
                if (status?.optString("status") != "OK") {
                    lastReason = status?.optString("reason")?.takeIf(String::isNotBlank) ?: lastReason
                    continue
                }
                val audioUri = pickAudio(candidate)
                if (audioUri == null) continue
                if (fallback == null) {
                    fallback = candidate
                    fallbackUa = ua
                }
                if (probeStream(audioUri, ua)) {
                    chosen = candidate
                    chosenUa = ua
                    break@outer
                }
            }
            if (chosen != null) break
        }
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
            minOf(expiry?.minus(60_000) ?: Long.MAX_VALUE, now + 1_200_000), userAgent)
    }

    /** Best direct audio URL in a player response, muxed formats included. */
    private fun pickAudio(response: JSONObject): Uri? {
        val streaming = response.path("streamingData") ?: return null
        val adaptive = streaming.optJSONArray("adaptiveFormats").objects().toList()
        fun audio(itag: Int): Uri? =
            adaptive.filter { it.optInt("itag") == itag }.mapNotNull { format ->
                format.mediaUri()?.let { it to (format.path("audioTrack")?.optBoolean("audioIsDefault") == true) }
            }.maxByOrNull { if (it.second) 1 else 0 }?.first
        return audio(141) ?: audio(140) ?: audio(251) ?: audio(139) ?: audio(250) ?: audio(249)
            ?: adaptive.filter { it.optString("mimeType").startsWith("audio/") }
                .sortedByDescending { it.optInt("bitrate") }
                .firstNotNullOfOrNull { it.mediaUri() }
            // SABR-only responses still carry a muxed progressive format;
            // ExoPlayer can play its audio track when nothing else exists.
            ?: streaming.optJSONArray("formats").objects()
                .sortedByDescending { it.optInt("bitrate") }
                .firstNotNullOfOrNull { it.mediaUri() }
    }

    /** A stream URL is only useful if googlevideo actually serves it. */
    private fun probeStream(uri: Uri, userAgent: String): Boolean {
        val request = Request.Builder().url(uri.toString())
            .header("User-Agent", userAgent)
            .header("Range", "bytes=0-1023")
            .build()
        return runCatching {
            http.newCall(request).execute().use { it.code in 200..299 }
        }.getOrDefault(false)
    }

    /** User agent googlevideo expects for the cached stream of [id]. */
    fun streamUserAgent(id: String): String = streams[id]?.userAgent ?: AUDIO_UA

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
        if (numericClient != "101" && numericClient != "92") request.header("Cookie", CONSENT)
        return try {
            JSONObject(execute(request.build()))
        } catch (error: org.json.JSONException) {
            throw IOException("YouTube returned an unreadable response.", error)
        }
    }

    private fun execute(request: Request): String = http.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("YouTube responded with HTTP ${it.code}.")
        it.body?.string() ?: throw IOException("YouTube returned an empty response.")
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
    )

    companion object {
        const val TV_UA = "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5) AppleWebkit/538.1 (KHTML, like Gecko) SamsungBrowser/1.1 TV Safari/538.1"
        const val ANDROID_UA = "com.google.android.youtube/20.10.38 (Linux; U; Android 14; Pixel 8 Build/AP2A.240905.003) gzip"
        const val ANDROID_VR_UA = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        const val IOS_PRODUCER_UA = "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        const val AUDIO_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        private const val WEB_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"
        private const val MUSIC_ORIGIN = "https://music.youtube.com"
        private const val VIDEO_ORIGIN = "https://www.youtube.com"
        private const val CONSENT = "SOCS=CAISAiAD"
        private val CLIENT_VERSION = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""")
        private val VISITOR = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""")
        private val JSON = "application/json".toMediaType()
    }
}
