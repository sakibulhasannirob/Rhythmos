package com.taikoris.rhythmos

import org.json.JSONObject

/**
 * Remote stream-client configuration.
 *
 * YouTube keeps retiring/gating the Innertube clients used to resolve audio
 * streams, which used to require an APK update every time. The client ladder
 * now lives in `config/stream-clients.json` in the Rhythmos GitHub repo and
 * is fetched from raw.githubusercontent.com, so a future block can be fixed
 * by editing that one JSON file — installed apps pick it up within the cache
 * TTL (or immediately after a total ladder failure, which forces a refetch),
 * with no APK update.
 *
 * The built-in defaults below mirror the shipped v2.5.3 ladder exactly, so
 * behaviour is unchanged if the fetch fails or the remote config is invalid.
 * Remote entries are validated defensively: unknown/invalid entries are
 * dropped, and an empty ladder always falls back to the defaults.
 */
internal data class StreamClient(
    val name: String,
    val numericId: String,
    /** Client version, or "web" to use the live scraped web client version. */
    val version: String,
    val userAgent: String,
    /** true = music.youtube.com origin, false = www.youtube.com. */
    val musicOrigin: Boolean,
    val consentCookie: Boolean,
    /** Whether the client context carries a "userAgent" field (v2.5.3 set it
     *  for every client except WEB_REMIX/WEB). */
    val userAgentField: Boolean = false,
    /** Extra client-context fields (deviceMake, osName, androidSdkVersion…). */
    val fields: Map<String, Any>,
)

internal data class StreamConfig(
    val clients: List<StreamClient>,
    val probeStreams: Boolean,
    val secondPass: Boolean,
    val secondPassClients: Int,
    val secondPassRegion: String,
    val errorRetries: Int,
) {
    companion object {
        const val CONFIG_URL =
            "https://raw.githubusercontent.com/sakibulhasannirob/Rhythmos/main/config/stream-clients.json"
        const val CACHE_TTL_MS = 6 * 60 * 60 * 1_000L

        /** Built-in ladder mirroring the remote config, IOS_PRODUCER first. */
        val DEFAULT = StreamConfig(
            clients = listOf(
                // IOS_PRODUCER leads: the only consistently uncapped client
                // in testing. Built-in defaults must match the remote
                // ladder order, or a stale/failed config fetch demotes it.
                StreamClient(
                    "IOS_PRODUCER", "92", "0.147.945", MusicCatalog.IOS_PRODUCER_UA,
                    musicOrigin = false, consentCookie = false, userAgentField = true,
                    fields = mapOf(
                        "deviceMake" to "Apple",
                        "deviceModel" to "iPhone16,2",
                        "osName" to "iPhone",
                        "osVersion" to "18.3.2.22D82",
                    ),
                ),
                StreamClient(
                    "VISIONOS", "101", "1.02",
                    "com.google.ios.youtube/1.02 (RealityDevice17,1; U; visionOS 2_3)",
                    musicOrigin = false, consentCookie = false,
                    fields = mapOf(
                        "deviceMake" to "Apple",
                        "deviceModel" to "RealityDevice17,1",
                        "osName" to "visionOS",
                        "osVersion" to "2.3.21O5565d",
                    ),
                ),
                StreamClient(
                    "VISIONOS", "101", "1.04",
                    "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; US)",
                    musicOrigin = false, consentCookie = false,
                    fields = mapOf(
                        "deviceMake" to "Apple",
                        "deviceModel" to "RealityDevice17,1",
                        "osName" to "visionOS",
                        "osVersion" to "26.6.0.23O770",
                    ),
                ),
                StreamClient(
                    "ANDROID", "3", "20.10.38", MusicCatalog.ANDROID_UA,
                    musicOrigin = false, consentCookie = true, userAgentField = true,
                    fields = mapOf(
                        "deviceMake" to "Google",
                        "deviceModel" to "Pixel 8",
                        "osName" to "Android",
                        "osVersion" to "14",
                        "androidSdkVersion" to 34,
                    ),
                ),
                StreamClient(
                    "ANDROID_VR", "28", "1.61.48",
                    "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12; en_US; Oculus Quest 3; Build/SQ3A.220605.009.A1; Cronet/132.0.6808.3)",
                    musicOrigin = false, consentCookie = true, userAgentField = true,
                    fields = mapOf(
                        "deviceMake" to "Oculus",
                        "deviceModel" to "Quest 3",
                        "osName" to "Android",
                        "osVersion" to "12L",
                        "androidSdkVersion" to 32,
                    ),
                ),
                StreamClient(
                    "WEB_REMIX", "67", "web", MusicCatalog.WEB_UA,
                    musicOrigin = true, consentCookie = true, fields = emptyMap(),
                ),
                StreamClient(
                    "TVHTML5", "7", "7.20250101.10.00", MusicCatalog.TV_UA,
                    musicOrigin = false, consentCookie = true, userAgentField = true, fields = emptyMap(),
                ),
                StreamClient(
                    "WEB", "1", "web", MusicCatalog.WEB_UA,
                    musicOrigin = false, consentCookie = true, fields = emptyMap(),
                ),
            ),
            probeStreams = true,
            secondPass = true,
            secondPassClients = 2,
            secondPassRegion = "US",
            errorRetries = 1,
        )

        private val NAME = Regex("[A-Z][A-Z0-9_]{1,31}")
        private val NUMERIC_ID = Regex("[0-9]{1,4}")
        private val FIELD_KEY = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
        private val REGION = Regex("[A-Z]{2}")

        /** Parses remote JSON; returns null if unusable (caller keeps defaults). */
        fun parse(json: String): StreamConfig? {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
            if (root.optInt("schemaVersion", -1) != 1) return null
            val array = root.optJSONArray("clients") ?: return null
            val clients = buildList {
                for (index in 0 until minOf(array.length(), 16)) {
                    parseClient(array.optJSONObject(index))?.let(::add)
                }
            }.distinctBy { Triple(it.name, it.numericId, it.version + it.userAgent) }
            if (clients.isEmpty()) return null
            return StreamConfig(
                clients = clients,
                probeStreams = root.optBoolean("probeStreams", DEFAULT.probeStreams),
                secondPass = root.optBoolean("secondPass", DEFAULT.secondPass),
                secondPassClients = root.optInt("secondPassClients", DEFAULT.secondPassClients)
                    .coerceIn(0, clients.size),
                secondPassRegion = root.optString("secondPassRegion")
                    .takeIf { REGION.matches(it) } ?: DEFAULT.secondPassRegion,
                errorRetries = root.optInt("errorRetries", DEFAULT.errorRetries).coerceIn(0, 6),
            )
        }

        private fun parseClient(obj: JSONObject?): StreamClient? {
            if (obj == null) return null
            val name = obj.optString("name").takeIf { NAME.matches(it) } ?: return null
            val numericId = obj.optString("id").takeIf { NUMERIC_ID.matches(it) } ?: return null
            val version = obj.optString("version")
                .takeIf { it.isNotBlank() && it.length <= 64 && it.none(Char::isWhitespace) }
                ?: return null
            val userAgent = obj.optString("userAgent")
                .takeIf { it.isNotBlank() && it.length <= 300 && '\n' !in it && '\r' !in it }
                ?: return null
            val fields = buildMap<String, Any> {
                val raw = obj.optJSONObject("fields") ?: return@buildMap
                for (key in raw.keys()) {
                    if (!FIELD_KEY.matches(key) || size >= 10) continue
                    when (val value = raw.opt(key)) {
                        is String -> if (value.length <= 100) put(key, value)
                        is Int, is Long, is Boolean -> put(key, value)
                    }
                }
            }
            return StreamClient(
                name = name,
                numericId = numericId,
                version = version,
                userAgent = userAgent,
                musicOrigin = obj.optString("origin") == "music",
                consentCookie = obj.optBoolean("consentCookie", true),
                userAgentField = obj.optBoolean("userAgentField", false),
                fields = fields,
            )
        }
    }
}
