package com.taikoris.rhythmos

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal enum class SettingsPage { Main, Updates, About, ThirdPartyCredits, YouTubeLogin }

@Composable
internal fun SettingsScreen(model: MusicViewModel, open: (SettingsPage) -> Unit, modifier: Modifier) {
    val updates by model.appUpdates.state.collectAsStateWithLifecycle()
    var qualityOpen by rememberSaveable { mutableStateOf(false) }
    SettingsLayout("Settings", modifier) {
        SettingsSection("Appearance") {
            AppearanceSettings(model)
            SettingsDivider()
            SettingsSwitch(
                Icons.Outlined.AutoAwesome, "Canvas visual",
                "Slow-moving artwork colours behind the Now Playing screen while a song plays.",
                model.themeSettings.canvasEnabled, model.themeSettings::updateCanvasEnabled,
            )
        }
        SettingsSection("Playback") {
            SettingsLink(Icons.Outlined.Headphones, "Audio quality", model.audioQuality.label) { qualityOpen = true }
            SettingsDivider()
            SettingsSwitch(
                Icons.Outlined.Radio, "Autoplay related songs", "Keep listening after the last song in your queue.",
                model.autoplay, model::updateAutoplay,
            )
        }
        SettingsSection("YouTube account (optional)") {
            val context = androidx.compose.ui.platform.LocalContext.current
            // Re-read the real session every time Settings is shown, so
            // the status can never go stale after sign-in or sign-out.
            var refresh by androidx.compose.runtime.remember { mutableStateOf(0) }
            androidx.compose.runtime.LaunchedEffect(Unit) { refresh++ }
            val status = androidx.compose.runtime.remember(refresh) {
                YouTubeLogin.status(context)
            }
            if (status.signedIn) {
                SettingsLink(
                    Icons.Outlined.AccountCircle, "Signed in",
                    status.detail() +
                        ". Used only when a song is refused anonymously.",
                ) { }
                SettingsDivider()
                SettingsLink(
                    Icons.Outlined.AccountCircle, "Sign out",
                    "Clears the YouTube session from this phone.",
                ) {
                    YouTubeLogin.logout(context)
                    refresh++
                }
            } else {
                SettingsLink(
                    Icons.Outlined.AccountCircle, "Sign in (optional)",
                    "Not signed in. Helps some refused songs; not a " +
                        "permanent fix, and cookies stay on this phone.",
                ) { open(SettingsPage.YouTubeLogin) }
            }
        }
        SettingsSection("Downloads") {
            SettingsSwitch(
                Icons.Outlined.Download, "Wi-Fi-only downloads", "Download songs on unmetered connections.",
                model.wifiDownloads, model::updateWifiDownloads,
            )
            SettingsDivider()
            SmartDownloadSettings(model)
        }
        SettingsSection("Rhythmos") {
            val detail = when {
                updates.ready -> "${updates.release?.tag.orEmpty()} is ready to install"
                updates.release != null -> "${updates.release?.tag.orEmpty()} is available"
                else -> "Installed version ${model.appUpdates.installedVersion}"
            }
            SettingsLink(Icons.Outlined.SystemUpdate, "App updates", detail) { open(SettingsPage.Updates) }
            SettingsDivider()
            SettingsLink(Icons.Outlined.Info, "About", "Version, credits, and project links") { open(SettingsPage.About) }
        }
    }
    if (qualityOpen) {
        AlertDialog(
            onDismissRequest = { qualityOpen = false },
            title = { Text("Audio quality") },
            text = {
                Column {
                    AudioQuality.entries.forEach { quality ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable {
                            model.updateAudioQuality(quality)
                            qualityOpen = false
                        }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = model.audioQuality == quality, onClick = null)
                            Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                                Text(quality.label, style = MaterialTheme.typography.titleMedium)
                                Text(quality.detail, color = Secondary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { qualityOpen = false }) { Text("Done") } },
        )
    }
}

@Composable
internal fun SettingsLayout(
    title: String,
    modifier: Modifier,
    back: (() -> Unit)? = null,
    backLabel: String = "Back to Settings",
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp)
                .padding(start = if (back != null) 12.dp else 22.dp, end = 22.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (back != null) {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, backLabel) }
            }
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
        }
        HorizontalDivider(color = Outline.copy(alpha = .2f))
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp), content = content,
        )
    }
}

@Composable
internal fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.semantics { heading() }, color = Secondary, style = MaterialTheme.typography.labelLarge)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface), content = content)
    }
}

@Composable
internal fun SettingsSwitch(icon: ImageVector, title: String, description: String, checked: Boolean, update: (Boolean) -> Unit) {
    SettingsRow(icon, title, description,
        Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = update)) {
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun SettingsLink(icon: ImageVector, title: String, description: String? = null, external: Boolean = false, open: () -> Unit) {
    SettingsRow(icon, title, description, Modifier.clickable(role = Role.Button, onClick = open)) {
        val cue = if (external) Icons.AutoMirrored.Outlined.OpenInNew else Icons.AutoMirrored.Outlined.KeyboardArrowRight
        Icon(cue, contentDescription = null, tint = Secondary, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun SettingsRow(
    icon: ImageVector,
    title: String,
    description: String?,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).then(modifier).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Amber, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (description != null) Text(description, color = Secondary, style = MaterialTheme.typography.bodyMedium)
        }
        trailing()
    }
}

@Composable
internal fun SettingsDivider() = HorizontalDivider(Modifier.padding(start = 52.dp), color = Outline.copy(alpha = .2f))

@Composable
private fun AppearanceSettings(model: MusicViewModel) {
    val theme = model.themeSettings
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(Icons.Outlined.Palette, contentDescription = null, tint = Amber, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Theme", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${theme.mode.label} · ${theme.accent.label} accent",
                    color = Secondary, style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in ThemeMode.entries) {
                val selected = theme.mode == mode
                Box(
                    Modifier.clip(CircleShape)
                        .background(if (selected) Amber else Raised)
                        .clickable(role = Role.RadioButton) { theme.updateMode(mode) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        mode.label,
                        color = if (selected) OnAmber else Ink,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        Text("Accent colour", color = Secondary, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (accent in AccentTheme.entries) {
                val selected = theme.accent == accent
                val swatch = if (theme.isDark(systemDark)) accent.dark else accent.light
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape).background(swatch)
                            .clickable(role = Role.RadioButton) { theme.updateAccent(accent) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            Icon(
                                Icons.Outlined.Check, contentDescription = "${accent.label} selected",
                                tint = if (theme.isDark(systemDark)) accent.onAccent else Color.White,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    Text(
                        accent.label,
                        color = if (selected) Ink else Secondary,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun SmartDownloadSettings(model: MusicViewModel) {
    val smart = model.smartDownloads
    val smartTracks = model.offline.filter { it.track.id in smart.smartIds }
    val smartBytes = smartTracks.sumOf { maxOf(it.totalBytes, it.bytes) }
    val sizeLabel = when {
        smartBytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(smartBytes / (1024.0 * 1024 * 1024))
        smartBytes > 0 -> "%.0f MB".format(smartBytes / (1024.0 * 1024))
        else -> "0 MB"
    }
    SettingsSwitch(
        Icons.Outlined.Download, "Smart downloads",
        "Automatically download liked and recently played songs for offline listening.",
        smart.enabled, smart::updateEnabled,
    )
    if (smart.enabled) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "${smartTracks.size} smart ${if (smartTracks.size == 1) "song" else "songs"} · " +
                    "$sizeLabel of ${smart.cap.label}" +
                    if (smart.paused) " · Paused" else "",
                color = Secondary, style = MaterialTheme.typography.bodyMedium,
            )
            Text("Storage limit", color = Secondary, style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (cap in SmartDownloadCap.entries) {
                    val selected = smart.cap == cap
                    Box(
                        Modifier.clip(CircleShape)
                            .background(if (selected) Amber else Raised)
                            .clickable(role = Role.RadioButton) { smart.updateCap(cap) }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    ) {
                        Text(
                            cap.label, color = if (selected) OnAmber else Ink,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { smart.updatePaused(!smart.paused) }) {
                    Text(if (smart.paused) "Resume" else "Pause")
                }
                TextButton(onClick = { smart.refreshNow() }, enabled = !smart.paused) {
                    Text("Refresh now")
                }
                TextButton(onClick = { model.removeSmartDownloads() }, enabled = smartTracks.isNotEmpty()) {
                    Text("Remove smart downloads")
                }
            }
        }
        SettingsDivider()
        SettingsSwitch(
            Icons.Outlined.Download, "Smart downloads on Wi-Fi only",
            "Only fetch smart downloads on unmetered connections.",
            smart.wifiOnly, smart::updateWifiOnly,
        )
    }
}
