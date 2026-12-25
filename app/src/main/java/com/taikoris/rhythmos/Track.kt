package com.taikoris.rhythmos

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import java.util.UUID
import org.json.JSONObject

internal data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val artwork: String? = null,
    val localUri: String? = null,
    val isVideo: Boolean = false,
    val durationLabel: String? = null,
) : CatalogItem {
    override val catalogKey get() = "track:$id"
    val youtubeVideoId get() = id.takeIf { localUri == null && VideoId.matches(it) }
    val uri: Uri
        get() = localUri?.let(Uri::parse) ?: streamUri("$id.m4a")

    // Title/artist ride along so the resolver can fall back to JioSaavn
    // (strict match) when every YouTube client refuses this track.
    private fun streamUri(file: String): Uri = Uri.parse("https://$STREAM_HOST/$file")
        .buildUpon()
        .appendQueryParameter("t", title)
        .appendQueryParameter("a", artist)
        .build()

    fun videoUri(height: Int) = Uri.parse("https://$STREAM_HOST/$id.$height.mp4")

    fun audioUri(lowBandwidth: Boolean) = if (lowBandwidth && localUri == null) {
        streamUri("$id.low.m4a")
    } else uri

    fun mediaItem(lowBandwidth: Boolean = false, queuePage: QueuePage? = null, autoplay: Boolean = false): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setArtworkUri(artwork?.let { Uri.parse(hdArtworkUrl(it)) })
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(Bundle().apply {
                putString(TRACK_EXTRA, toJson().toString())
                putString(QUEUE_KEY_EXTRA, UUID.randomUUID().toString())
                if (queuePage != null) putString(QUEUE_PAGE_EXTRA, queuePage.toJson().toString())
                if (autoplay) putBoolean(AUTOPLAY_EXTRA, true)
            })
            .build()
        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(audioUri(lowBandwidth))
            .setMimeType(if (localUri == null && !lowBandwidth) MimeTypes.AUDIO_MP4 else null)
            .setMediaMetadata(metadata)
            .build()
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("artist", artist)
        .put("artwork", artwork)
        .put("localUri", localUri)
        .put("isVideo", isVideo)
        .put("duration", durationLabel)

    companion object {
        const val STREAM_HOST = "streams.rhythmos.invalid"
        private const val TRACK_EXTRA = "com.taikoris.rhythmos.TRACK"
        private const val QUEUE_KEY_EXTRA = "com.taikoris.rhythmos.QUEUE_KEY"

        fun queueKey(item: MediaItem) = item.mediaMetadata.extras?.getString(QUEUE_KEY_EXTRA)

        fun fromJson(json: JSONObject): Track = Track(
            json.getString("id"),
            json.getString("title"),
            json.getString("artist"),
            json.optString("artwork").ifBlank { null }?.let { hdArtworkUrl(it) },
            json.optString("localUri").ifBlank { null },
            json.optBoolean("isVideo"),
            json.optString("duration").ifBlank { null },
        )

        fun fromItem(item: MediaItem?): Track? {
            val serialized = item?.mediaMetadata?.extras?.getString(TRACK_EXTRA) ?: return null
            return runCatching { fromJson(JSONObject(serialized)) }.getOrNull()
        }
    }
}

private fun catalogTrack(id: String, title: String, artist: String, imageId: String? = null): Track {
    val artwork = if (imageId == null) "https://i.ytimg.com/vi/$id/maxresdefault.jpg"
        else "https://yt3.googleusercontent.com/$imageId=w1080-h1080-l90-rj"
    return Track(id, title, artist, artwork)
}

internal val nightDrive = listOf(
    catalogTrack(
        "dm4tkSNKfFI", "Awake", "Tycho",
        "LtailZVQiHKRAqh1NDEURDddsl8ulsnNBV0auFa-lVL5zq5HMmxzhNc0sA6LhVIRyuQcxEvdmmHYqDA",
    ),
    catalogTrack(
        "0_M2JX-Olv8", "Feather", "Nujabes, Cise Starr & Akin",
        "qy-mvoWSpN_RHYA-3wV3BCOJYe_Pp_fGida6hqOo966KAleFo87xHNggk4K4Rq5wBNEgtwob94Yf1ehRdw",
    ),
    catalogTrack("9_quEmGP6YI", "Snowman", "WYS"),
    catalogTrack(
        "PP8IDd0eO6M", "Carefree", "Kevin MacLeod",
        "Gl1huN8YC0Tv8oDdvL3grQw4nG3YAf6H7nwaMuQzkJjwcs-zNlH3bKuLH5RBzJSKFQwGSUbM-M0Wb7BI",
    ),
)
