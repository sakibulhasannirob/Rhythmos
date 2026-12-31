package com.taikoris.rhythmos

import android.net.Uri
import android.text.Html
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Last-resort playback source, used only after every YouTube client has
 * failed. Searches JioSaavn's unofficial web API by title + artist and
 * accepts a result only on a strict title and primary-artist match, so a
 * cover, karaoke or tribute version never plays silently in place of the
 * track the user tapped. The catalogue skews South Asian (Bangla/Hindi
 * coverage is good, most English tracks simply have no strict match and
 * stay unavailable with the usual diagnostics).
 */
internal object JioSaavnFallback {
    const val SOURCE_LABEL = "JioSaavn fallback"
    const val USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"

    private val http = OkHttpClient.Builder()
        .callTimeout(java.time.Duration.ofSeconds(6))
        .build()

    // Words that mark a different recording of the same song. A result
    // carrying one is rejected unless the tapped track's own title does.
    private val versionMarkers = listOf(
        "cover", "karaoke", "tribute", "remix", "instrumental", "lofi", "lo fi",
        "slowed", "reverb", "nightcore", "mashup", "ringtone", "bgm", "epic version",
        "piano version", "acoustic version", "female version", "male version",
        "unplugged", "reprise", "sped up",
    )

    /** Returns a playable stream URI + kbps, or null on no strict match.
     *  320 kbps first unless truly low-bandwidth mode is on.
     *  [deadlineMs] is the caller's overall resolve deadline (H3): every
     *  request timeout is capped by the time left and no new attempt
     *  starts past it, so this fallback can no longer run minutes beyond
     *  the playback budget. */
    fun resolve(
        title: String,
        artist: String,
        lowBandwidth: Boolean = false,
        deadlineMs: Long = 0L,
    ): Pair<Uri, Int>? {
        fun remainingMs(): Long =
            if (deadlineMs == 0L) Long.MAX_VALUE
            else deadlineMs - System.currentTimeMillis()
        fun clientFor(capMs: Long) = http.newBuilder()
            .callTimeout(java.time.Duration.ofMillis(
                minOf(capMs, remainingMs()).coerceAtLeast(1)))
            .build()
        val cleanTitle = cleanTitle(title)
        val cleanArtist = cleanArtist(artist)
        if (cleanTitle.isBlank() || cleanArtist.isBlank()) return null
        val query = Uri.encode("$cleanTitle $cleanArtist")
        val url = "https://www.jiosaavn.com/api.php?__call=search.getResults" +
            "&_format=json&_marker=0&api_version=4&ctx=web6dot0&q=$query&p=1&n=10"
        if (remainingMs() < 1_000) return null
        val body = runCatching {
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            clientFor(6_000).newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()
            }
        }.getOrNull() ?: return null
        val results = runCatching { JSONObject(body).optJSONArray("results") }.getOrNull() ?: return null
        for (index in 0 until results.length()) {
            if (remainingMs() < 500) return null
            val result = results.optJSONObject(index) ?: continue
            if (!strictMatch(cleanTitle, cleanArtist, result)) continue
            val encrypted = result.optJSONObject("more_info")
                ?.optString("encrypted_media_url")?.takeIf(String::isNotBlank) ?: continue
            val decrypted = decrypt(encrypted) ?: continue
            // The decrypted URL is the 96 kbps variant; higher bitrates are
            // the same path with a different suffix.
            val qualities = if (lowBandwidth) listOf("_96.mp4", "_160.mp4")
                else listOf("_320.mp4", "_160.mp4", "_96.mp4")
            for (quality in qualities) {
                if (remainingMs() < 500) return null
                val candidate = decrypted.replace("_96.mp4", quality)
                if (probe(candidate, remainingMs())) {
                    return Pair(Uri.parse(candidate),
                        quality.removePrefix("_").removeSuffix(".mp4").toInt())
                }
            }
        }
        return null
    }

    private fun strictMatch(title: String, artist: String, result: JSONObject): Boolean {
        val resultTitle = decode(result.optString("title"))
        if (normalize(stripParenthetical(resultTitle)) != normalize(stripParenthetical(title))) {
            return false
        }
        // Reject alternate recordings unless the original asks for one.
        val wanted = normalize(title)
        val offered = normalize(resultTitle)
        if (versionMarkers.any { marker -> marker in offered && marker !in wanted }) return false
        val primary = result.optJSONObject("more_info")
            ?.optJSONObject("artistMap")?.optJSONArray("primary_artists")
        val names = buildList {
            if (primary != null) {
                for (i in 0 until primary.length()) {
                    primary.optJSONObject(i)?.optString("name")?.let(::add)
                }
            }
        }.map { normalize(decode(it)) }
        if (names.isEmpty()) return false
        // Every artist the user tapped (split on separators) must appear
        // among the result's primary artists, and vice versa is not
        // required: JioSaavn often credits the composer as primary too.
        val wantedArtists = artist.split(',', '&', '/')
            .map { normalize(it.substringBefore("feat").substringBefore("ft.")) }
            .filter { it.length > 1 }
        return wantedArtists.isNotEmpty() && wantedArtists.all { wantedName ->
            names.any { it == wantedName || it.contains(wantedName) || wantedName.contains(it) }
        }
    }

    /** DES/ECB with JioSaavn's long-standing web key, as used by its player. */
    private fun decrypt(encrypted: String): String? = runCatching {
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec("38346591".toByteArray(), "DES"))
        String(cipher.doFinal(Base64.getDecoder().decode(encrypted)))
            .takeIf { it.startsWith("https://") }
    }.getOrNull()

    private fun probe(url: String, remainingMs: Long): Boolean = runCatching {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Range", "bytes=0-1023")
            .build()
        http.newBuilder()
            .callTimeout(java.time.Duration.ofMillis(
                minOf(4_000L, remainingMs).coerceAtLeast(1)))
            .build()
            .newCall(request).execute().use { it.code in 200..299 }
    }.getOrDefault(false)

    private fun decode(value: String): String =
        Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString().trim()

    /** Drops "(Official Video)"-style suffixes YouTube titles carry. */
    private fun cleanTitle(title: String): String = title
        .replace(Regex("""\s*[\(\[][^\)\]]*(official|video|audio|lyric|visualiser|visualizer|hd|4k)[^\)\]]*[\)\]]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*-\s*(official\s*)?(music\s*)?(video|audio)\s*$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun cleanArtist(artist: String): String = artist
        .replace(Regex("""\s*-\s*Topic\s*$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""VEVO\s*$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun stripParenthetical(value: String): String =
        value.replace(Regex("""\s*[\(\[][^\)\]]*[\)\]]"""), "").trim()

    private fun normalize(value: String): String =
        Normalizer.normalize(decode(value).lowercase(), Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
}
