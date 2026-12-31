package com.taikoris.rhythmos

import org.json.JSONArray
import org.json.JSONObject

internal sealed interface CatalogItem {
    val catalogKey: String
}

internal enum class SearchFilter(val label: String, val musicParams: String? = null) {
    All("All"),
    Songs("Songs", "EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"),
    Artists("Artists", "EgWKAQIgAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"),
    Videos("Videos"),
    Albums("Albums", "EgWKAQIYAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"),
    Playlists("Playlists", "EgeKAQQoADgBahIQAxAEEAkQDhAKEAUQERAQEBU%3D"),
}

internal data class CatalogGroup(
    val id: String,
    val title: String,
    val subtitle: String,
    val artwork: String?,
    val params: String?,
) : CatalogItem {
    override val catalogKey get() = "group:$id"
    val kind get() = when {
        id.startsWith("MPRE") -> "Album"
        id.startsWith("UC") -> "Artist"
        else -> "Playlist"
    }
}

internal data class CatalogShelf(val title: String, val items: List<CatalogItem>)
internal data class CatalogPage<T>(val items: List<T>, val next: String?)
internal data class SearchCursor(val music: String?, val videos: String?)
internal data class SearchPage(val items: List<CatalogItem>, val next: SearchCursor? = null)
internal data class YouTubePlaylistPage(val title: String?, val tracks: List<Track>, val truncated: Boolean)

internal val VideoId = Regex("[A-Za-z0-9_-]{11}")

internal fun parseMusicPage(response: JSONObject): CatalogPage<CatalogItem> {
    val scope = response.data()
    val items = scope.renderers("musicResponsiveListItemRenderer", "musicTwoRowItemRenderer")
        .mapNotNull(::musicItem).distinctBy(CatalogItem::catalogKey).toList()
    return CatalogPage(items, scope.continuation())
}

internal fun parseSuggestions(response: JSONObject): List<String> =
    response.data().renderers("searchSuggestionRenderer")
        .mapNotNull { it.optJSONObject("suggestion").text().takeIf(String::isNotBlank) }
        .distinct().take(8).toList()

internal fun parseVideoPage(response: JSONObject): CatalogPage<Track> {
    val scope = response.data()
    val videos = scope.renderers("videoRenderer", "gridVideoRenderer").mapNotNull { row ->
        val id = row.optString("videoId").takeIf(VideoId::matches) ?: return@mapNotNull null
        val title = row.optJSONObject("title").text().takeIf(String::isNotBlank) ?: return@mapNotNull null
        val artist = (row.optJSONObject("ownerText") ?: row.optJSONObject("shortBylineText")).text()
        Track(id, title, artist.ifBlank { "YouTube" }, row.optJSONObject("thumbnail").cover(),
            isVideo = true, durationLabel = row.optJSONObject("lengthText").text().ifBlank { null })
    }.distinctBy(Track::id).toList()
    return CatalogPage(videos, scope.continuation())
}

internal fun parseCollection(response: JSONObject): CatalogPage<Track> {
    val scope = response.data()
    val shelf = scope.renderers("musicPlaylistShelfRenderer", "musicShelfRenderer",
        "musicPlaylistShelfContinuation", "musicShelfContinuation").firstOrNull()
    val rows = shelf?.optJSONArray("contents") ?: scope
    val tracks = rows.renderers("musicResponsiveListItemRenderer").mapNotNull { musicItem(it) as? Track }
        .distinctBy(Track::id).toList()
    return CatalogPage(tracks, (shelf ?: scope).continuation())
}

internal fun parsePlaylistTitle(response: JSONObject): String? {
    val microformat = response.path("microformat", "microformatDataRenderer")
        ?.optString("title")?.trim()?.takeIf(String::isNotEmpty)
    if (microformat != null) return microformat
    val header = response.data().renderers("musicResponsiveHeaderRenderer", "musicDetailHeaderRenderer")
        .firstOrNull()
    return header?.optJSONObject("title").text().takeIf(String::isNotEmpty)
}

internal fun parseRadio(response: JSONObject): List<Track> =
    response.data().renderers("playlistPanelVideoRenderer").mapNotNull { row ->
        val id = row.optString("videoId").takeIf(VideoId::matches) ?: return@mapNotNull null
        val title = row.optJSONObject("title").text().takeIf(String::isNotBlank) ?: return@mapNotNull null
        val artist = row.optJSONObject("shortBylineText").text().ifBlank { "YouTube Music" }
        Track(id, title, artist, row.optJSONObject("thumbnail").cover(),
            durationLabel = row.optJSONObject("lengthText").text().ifBlank { null })
    }.distinctBy(Track::id).toList()

internal fun parseFeed(response: JSONObject): List<CatalogShelf> {
    val scope = response.data()
    return scope.renderers("musicCarouselShelfRenderer", "musicShelfRenderer").mapNotNull { shelf ->
        val title = (shelf.path("header", "musicCarouselShelfBasicHeaderRenderer", "title")
            ?: shelf.optJSONObject("title")).text()
        val contents = shelf.optJSONArray("contents")
        val items = contents.renderers("musicTwoRowItemRenderer", "musicResponsiveListItemRenderer")
            .mapNotNull(::musicItem).distinctBy(CatalogItem::catalogKey).toList()
        if (title.isBlank() || items.isEmpty()) null else CatalogShelf(title, items)
    }.toList()
}

private fun musicItem(row: JSONObject): CatalogItem? {
    val columns = row.optJSONArray("flexColumns")
    fun column(index: Int) = columns?.optJSONObject(index)
        ?.path("musicResponsiveListItemFlexColumnRenderer", "text")
    val titleBlock = row.optJSONObject("title") ?: column(0)
    val title = titleBlock.text().takeIf(String::isNotBlank) ?: return null
    val credits = row.optJSONObject("subtitle") ?: column(1)
    val navigation = row.optJSONObject("navigationEndpoint")
        ?: titleBlock?.optJSONArray("runs").objects().firstNotNullOfOrNull { it.optJSONObject("navigationEndpoint") }
    val artwork = row.renderers("musicThumbnailRenderer").firstOrNull()
        ?.optJSONObject("thumbnail").cover()
    val browse = navigation?.optJSONObject("browseEndpoint")
    val browseId = browse?.optString("browseId").orEmpty()
    if (browseId.startsWith("MPRE") || browseId.startsWith("VL") ||
        browseId.startsWith("UC") || browseId.startsWith("PL") ||
        browseId.startsWith("RD")) {
        return CatalogGroup(browseId, title, credits.text(), artwork,
            browse?.optString("params")?.ifBlank { null })
    }
    val watch = navigation?.optJSONObject("watchEndpoint")
    val id = row.path("playlistItemData")?.optString("videoId")?.takeIf(VideoId::matches)
        ?: watch?.optString("videoId")?.takeIf(VideoId::matches) ?: return null
    val parts = credits?.optJSONArray("runs").objects().toList()
    val artists = parts.filter {
        it.path("navigationEndpoint", "browseEndpoint", "browseEndpointContextSupportedConfigs",
            "browseEndpointContextMusicConfig")?.optString("pageType") in ARTIST_TYPES
    }.map { it.optString("text") }.filter(String::isNotBlank).distinct()
    val artist = artists.joinToString(", ").ifBlank {
        parts.map { it.optString("text").trim() }.firstOrNull {
            it.isNotBlank() && it !in ROW_LABELS && !DURATION.matches(it)
        } ?: "YouTube Music"
    }
    val kind = watch?.path("watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig")
        ?.optString("musicVideoType")
    val duration = parts.map { it.optString("text").trim() }.firstOrNull(DURATION::matches)
    return Track(id, title, artist, artwork, isVideo = kind in VIDEO_KINDS, durationLabel = duration)
}

private fun JSONObject.data(): Any? = opt("continuationContents") ?: opt("onResponseReceivedActions")
    ?: opt("onResponseReceivedCommands") ?: opt("onResponseReceivedEndpoints") ?: opt("contents")

private fun Any?.continuation(): String? =
    renderers("continuationItemRenderer").mapNotNull {
        it.path("continuationEndpoint", "continuationCommand")?.optString("token")?.ifBlank { null }
    }.lastOrNull() ?: renderers("nextContinuationData").mapNotNull {
        it.optString("continuation").ifBlank { null }
    }.lastOrNull()

internal fun JSONObject?.text(): String {
    val short = this?.optString("simpleText").orEmpty()
    return short.ifBlank {
        this?.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
    }.trim()
}

internal fun JSONObject?.cover(): String? = this?.optJSONArray("thumbnails").objects()
    .maxByOrNull { it.optInt("width") * it.optInt("height") }
    ?.optString("url")?.takeIf { it.startsWith("https://") }
    ?.let { hdArtworkUrl(it) }

/**
 * Upgrades a thumbnail URL to a high-resolution variant. YouTube Music often
 * hands out tiny googleusercontent sizes (=w120-h120, =s88) that look like
 * 144p full-screen; the same image is available much larger by rewriting the
 * size parameters. Video thumbnails move to maxresdefault (the Artwork
 * composable falls back to sd/hq if a video has no maxres image).
 */
internal fun hdArtworkUrl(url: String, size: Int = 1080): String {
    val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull() ?: return url
    return when {
        host.endsWith("googleusercontent.com") || host.endsWith("ggpht.com") -> {
            val upgraded = url
                .replace(Regex("=w\\d+-h\\d+"), "=w$size-h$size")
                .replace(Regex("=s\\d+(?=[-/?#]|$)"), "=s$size")
                .replace(Regex("-w\\d+-h\\d+"), "-w$size-h$size")
            // No size parameters at all: the server may hand back a small
            // default. Ask for the large square explicitly.
            if (upgraded == url && !url.contains('=')) "$url=w$size-h$size" else upgraded
        }
        host.endsWith("ytimg.com") -> url.substringBefore('?')
            .replace(
                Regex("/(maxresdefault|hq720|sddefault|hqdefault|mqdefault|default)\\.(jpg|webp)"),
                "/maxresdefault.$2",
            )
        else -> url
    }
}

/** Fallback chain for a video thumbnail that may not have a maxres image. */
internal fun artworkFallbacks(url: String): List<String> {
    if (!url.contains("ytimg.com")) return listOf(url)
    return listOf("maxresdefault", "hq720", "sddefault", "hqdefault").map { quality ->
        url.substringBefore('?')
            .replace(Regex("/(maxresdefault|hq720|sddefault|hqdefault|mqdefault|default)\\.(jpg|webp)"), "/$quality.$2")
    }.distinct()
}

internal fun JSONObject.path(vararg keys: String): JSONObject? =
    keys.fold(this as JSONObject?) { node, key -> node?.optJSONObject(key) }

internal fun JSONArray?.objects(): Sequence<JSONObject> = sequence {
    if (this@objects != null) {
        for (index in 0 until length()) optJSONObject(index)?.let { yield(it) }
    }
}

private fun Any?.renderers(vararg names: String): Sequence<JSONObject> = visit(this, names.toSet())

private fun visit(value: Any?, names: Set<String>): Sequence<JSONObject> = sequence {
    when (value) {
        is JSONObject -> for (key in value.keys()) {
            val child = value.opt(key)
            if (key in names && child is JSONObject) yield(child) else yieldAll(visit(child, names))
        }
        is JSONArray -> for (index in 0 until value.length()) yieldAll(visit(value.opt(index), names))
    }
}

private val ARTIST_TYPES = setOf("MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL")
private val ROW_LABELS = setOf("Song", "Video", "Episode", "•", "·")
private val VIDEO_KINDS = setOf("MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC")
private val DURATION = Regex("[0-9]+(?::[0-9]{2}){1,2}")
