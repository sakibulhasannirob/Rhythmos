@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter

internal enum class AudioQuality(val label: String, val detail: String) {
    Standard("High", "Always the highest-bitrate audio available, even on a weak connection."),
    Adaptive("Adaptive", "Switch to a lighter stream if audio stalls."),
    Saver("Data Saver", "Prefer smaller audio and video streams."),
}

internal class StreamingSettings(context: Context) {
    private val preferences = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val bandwidthMeter = DefaultBandwidthMeter.getSingletonInstance(context)
    private var slowNetwork: Network? = null
    private var preferLowUntil = 0L

    var audioQuality by mutableStateOf(
        AudioQuality.entries.firstOrNull { it.name == preferences.getString("audio_quality", null) } ?:
            if (preferences.getBoolean("data_saver", false)) AudioQuality.Saver else AudioQuality.Standard,
    )
        private set
    val dataSaver get() = audioQuality == AudioQuality.Saver
    val allowsLowerAudio get() = audioQuality != AudioQuality.Standard
    var wifiDownloads by mutableStateOf(preferences.getBoolean("wifi_downloads", false))
        private set
    var autoplay by mutableStateOf(preferences.getBoolean("autoplay", true))
        private set
    var onAutoplayChanged: (() -> Unit)? = null

    fun updateAudioQuality(quality: AudioQuality) {
        audioQuality = quality
        preferences.edit().putString("audio_quality", quality.name).putBoolean("data_saver", dataSaver).apply()
    }

    fun updateWifiDownloads(enabled: Boolean) {
        wifiDownloads = enabled
        preferences.edit().putBoolean("wifi_downloads", enabled).apply()
    }

    fun updateAutoplay(enabled: Boolean) {
        autoplay = enabled
        preferences.edit().putBoolean("autoplay", enabled).apply()
        onAutoplayChanged?.invoke()
    }

    fun preferLowAudio(): Boolean {
        if (dataSaver) return true
        if (!allowsLowerAudio) return false
        val active = connectivity?.activeNetwork ?: return false
        return estimatedBitsPerSecond() < 200_000 ||
            (active == slowNetwork && SystemClock.elapsedRealtime() < preferLowUntil)
    }

    fun canPreloadAudio(): Boolean = !dataSaver && connectivity?.activeNetwork != null &&
        estimatedBitsPerSecond() >= 1_000_000L

    fun rememberSlowAudio() {
        slowNetwork = connectivity?.activeNetwork
        preferLowUntil = SystemClock.elapsedRealtime() + 30_000L
    }

    fun videoHeight(): Int {
        val bandwidth = estimatedBitsPerSecond()
        return when {
            bandwidth < 250_000 -> 144
            preferLowAudio() || bandwidth < 650_000 -> 240
            bandwidth < 1_500_000 -> 360
            bandwidth < 3_500_000 -> 480
            else -> 720
        }
    }

    private fun estimatedBitsPerSecond(): Long {
        val advertised = connectivity?.let { it.getNetworkCapabilities(it.activeNetwork) }
            ?.linkDownstreamBandwidthKbps?.takeIf { it > 0 }?.times(1_000L) ?: Long.MAX_VALUE
        return minOf(advertised, bandwidthMeter.bitrateEstimate)
    }
}
