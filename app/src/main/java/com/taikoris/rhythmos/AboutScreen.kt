package com.taikoris.rhythmos

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun AboutScreen(version: String, close: () -> Unit, showThirdParty: () -> Unit, modifier: Modifier) {
    val openLink = aboutLinkOpener()
    SettingsLayout("About", modifier, close) {
        AboutEntrance(0) { AboutHero(version) }
        AboutEntrance(1) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Credits", color = Secondary, style = MaterialTheme.typography.labelLarge)
                DeveloperCard(
                    name = "FarhanZihadi",
                    role = "Core development and maintenance",
                    badges = listOf("Lead developer"),
                    avatar = {
                        Image(
                            painterResource(R.drawable.farhanzihadi_avatar),
                            contentDescription = null,
                            modifier = Modifier.size(54.dp).clip(CircleShape)
                                .border(2.dp, Amber.copy(alpha = .65f), CircleShape),
                            contentScale = ContentScale.Crop,
                        )
                    },
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { openLink("https://github.com/FarhanZihadi") },
                            modifier = Modifier.heightIn(min = 48.dp)) { Text("GitHub") }
                        TextButton(onClick = { openLink("https://www.facebook.com/Farhan.Zihadi") },
                            modifier = Modifier.heightIn(min = 48.dp)) { Text("Facebook") }
                        TextButton(onClick = { openLink("https://www.instagram.com/farhan.zihadi") },
                            modifier = Modifier.heightIn(min = 48.dp)) { Text("Instagram") }
                    }
                }
                DeveloperCard(
                    name = "Sakibul Hasan Nirob (Heisenberg)",
                    role = "The idea Rhythmos was built on",
                    badges = listOf("Original idea", "Co-founder"),
                    avatar = { MonogramAvatar("SN") },
                    onClick = { openLink("https://www.facebook.com/ThunderEmper0r") },
                ) {
                    TextButton(onClick = { openLink("https://www.facebook.com/ThunderEmper0r") },
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("Facebook") }
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface)) {
                    SettingsLink(Icons.Outlined.Groups, "GitHub contributors", external = true) {
                        openLink("$PROJECT_URL/graphs/contributors")
                    }
                }
            }
        }
        AboutEntrance(2) {
            SettingsSection("Project") {
                SettingsLink(Icons.Outlined.Code, "Source code", "sakibulhasannirob/Rhythmos on GitHub", external = true) { openLink(PROJECT_URL) }
                SettingsDivider()
                SettingsLink(Icons.Outlined.History, "Release history", external = true) { openLink(RELEASES_URL) }
                SettingsDivider()
                SettingsLink(Icons.Outlined.BugReport, "Report an issue", external = true) { openLink("$PROJECT_URL/issues") }
            }
        }
        AboutEntrance(3) {
            SettingsSection("Acknowledgments") {
                SettingsLink(Icons.AutoMirrored.Outlined.Article, "Third-party credits", "Libraries, services, and design references", open = showThirdParty)
            }
        }
    }
}

/** Staggered fade + rise entrance for About sections. */
@Composable
private fun AboutEntrance(index: Int, content: @Composable () -> Unit) {
    var visible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(index * 110L)
        visible = true
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(durationMillis = 520)) +
            slideInVertically(tween(durationMillis = 520)) { it / 4 },
    ) { content() }
}

@Composable
private fun AboutHero(version: String) {
    val transition = rememberInfiniteTransition(label = "aboutHero")
    val drift by transition.animateFloat(
        initialValue = -260f, targetValue = 260f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 9000), RepeatMode.Reverse),
        label = "auroraDrift",
    )
    val glow by transition.animateFloat(
        initialValue = .97f, targetValue = 1.04f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 4200), RepeatMode.Reverse),
        label = "iconGlow",
    )
    val aurora = Brush.linearGradient(
        colors = listOf(
            Surface, Amber.copy(alpha = .14f), Surface,
        ),
        start = Offset(drift, 0f),
        end = Offset(drift + 720f, 520f),
    )
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(aurora)
            .border(1.dp, Amber.copy(alpha = .22f), RoundedCornerShape(24.dp))
            .padding(horizontal = 22.dp, vertical = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(96.dp).scale(glow).clip(CircleShape)
                    .background(Amber.copy(alpha = .16f)),
            )
            Image(
                painterResource(R.drawable.ic_rhythmos),
                contentDescription = null,
                modifier = Modifier.size(72.dp),
            )
        }
        Text("Rhythmos", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "An open-source product by TAIKORIS",
            color = Secondary, style = MaterialTheme.typography.bodyMedium,
        )
        EqualizerBars()
        Box(
            Modifier.clip(CircleShape).background(Amber.copy(alpha = .16f))
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            Text("Version $version", color = Amber, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Small animated equalizer motif under the hero title. */
@Composable
private fun EqualizerBars() {
    val transition = rememberInfiniteTransition(label = "equalizer")
    val heights = listOf(700, 1050, 820, 1200, 760).mapIndexed { index, duration ->
        transition.animateFloat(
            initialValue = 7f, targetValue = 15f - index * 1.2f,
            animationSpec = infiniteRepeatable(tween(durationMillis = duration), RepeatMode.Reverse),
            label = "bar$index",
        )
    }
    Row(
        Modifier.height(24.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (height in heights) {
            Box(
                Modifier.width(4.dp).height(height.value.dp)
                    .clip(RoundedCornerShape(2.dp)).background(Amber.copy(alpha = .65f)),
            )
        }
    }
}

@Composable
private fun DeveloperCard(
    name: String,
    role: String,
    badges: List<String>,
    avatar: @Composable () -> Unit,
    onClick: (() -> Unit)? = null,
    links: @Composable () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Surface)
            .border(1.dp, Outline.copy(alpha = .18f), RoundedCornerShape(20.dp))
            .then(
                if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier,
            )
            .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            avatar()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text(role, color = Secondary, style = MaterialTheme.typography.bodyMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (badge in badges) CreditBadge(badge)
                }
            }
            if (onClick != null) {
                Icon(
                    Icons.AutoMirrored.Outlined.OpenInNew, null,
                    tint = Secondary, modifier = Modifier.size(20.dp),
                )
            }
        }
        links()
    }
}

@Composable
private fun CreditBadge(text: String) {
    Box(
        Modifier.clip(CircleShape).background(Amber)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, color = OnAmber, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MonogramAvatar(initials: String) {
    Box(
        Modifier.size(54.dp).clip(CircleShape)
            .background(
                Brush.linearGradient(listOf(Amber.copy(alpha = .45f), Amber.copy(alpha = .8f))),
            )
            .border(2.dp, Amber.copy(alpha = .65f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(initials, color = OnAmber, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun ThirdPartyCreditsScreen(close: () -> Unit, modifier: Modifier) {
    val openLink = aboutLinkOpener()
    var license by rememberSaveable { mutableStateOf<ThirdPartyLicense?>(null) }
    SettingsLayout("Third-party credits", modifier, close, backLabel = "Back to About") {
        SettingsSection("Libraries and assets") {
            CreditLinks(libraryCredits, openLink)
            for (notice in ThirdPartyLicense.entries) {
                SettingsDivider()
                SettingsLink(Icons.AutoMirrored.Outlined.Article, notice.title, notice.type) { license = notice }
            }
        }
        SettingsSection("Services") { CreditLinks(serviceCredits, openLink) }
        SettingsSection("Inspiration") { CreditLinks(inspirationCredits, openLink) }
    }
    license?.let { LicenseDialog(it) { license = null } }
}

private enum class ThirdPartyLicense(val title: String, val type: String, val fileName: String) {
    InstrumentSans("Instrument Sans license", "SIL Open Font License 1.1", "Instrument-Sans-OFL.txt"),
    ShazamIO("ShazamIO license", "MIT License", "ShazamIO-MIT.txt"),
    ZemerCipher("zemer-cipher license", "GNU GPL v3.0", "zemer-cipher-GPL-3.0.txt"),
}

private data class CreditLink(val name: String, val contribution: String, val url: String)

private val libraryCredits = listOf(
    CreditLink("Jetpack Compose and Material 3", "Android interface", "https://developer.android.com/compose"),
    CreditLink("Jetpack Media3", "Playback, media sessions, and downloads", "https://developer.android.com/media/media3"),
    CreditLink("WorkManager", "Scheduled update checks", "https://developer.android.com/topic/libraries/architecture/workmanager"),
    CreditLink("Coil", "Artwork loading", "https://coil-kt.github.io/coil/"),
    CreditLink("OkHttp", "Network requests", "https://square.github.io/okhttp/"),
    CreditLink("Instrument Sans", "Typeface by the Instrument Sans Project Authors", "https://github.com/Instrument/instrument-sans"),
    CreditLink("ShazamIO and shazamio-core", "Audio fingerprint format and recognition client reference", "https://github.com/shazamio/ShazamIO"),
    CreditLink("zemer-cipher by ZemerTeam", "YouTube cipher deciphering and PoToken generation (GPL-3.0)", "https://github.com/ZemerTeam/zemer-cipher"),
)

private val serviceCredits = listOf(
    CreditLink("YouTube Music", "Catalog and media", "https://music.youtube.com/"),
    CreditLink("LRCLIB", "Song lyrics", "https://lrclib.net/"),
    CreditLink("Shazam", "Default song recognition provider", "https://www.shazam.com/"),
    CreditLink("AudD", "Song recognition", "https://audd.io/"),
)

private val inspirationCredits = listOf(
    CreditLink("ytm-rs", "Native music player reference", "https://github.com/grapedjuice/ytm-rs"),
    CreditLink("Brave Shields", "Content filtering reference", "https://brave.com/shields/"),
)

@Composable
private fun CreditLinks(credits: List<CreditLink>, open: (String) -> Unit) {
    credits.forEachIndexed { index, credit ->
        if (index > 0) SettingsDivider()
        SettingsLink(Icons.Outlined.Link, credit.name, credit.contribution, external = true) { open(credit.url) }
    }
}

@Composable
private fun LicenseDialog(license: ThirdPartyLicense, close: () -> Unit) {
    val assets = LocalContext.current.assets
    val text by produceState<String?>(null, assets, license) {
        value = withContext(Dispatchers.IO) {
            try {
                assets.open(license.fileName).bufferedReader().use { it.readText() }
            } catch (_: IOException) {
                "The license text couldn't be opened."
            }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(license.title) },
        text = {
            SelectionContainer {
                Text(text ?: "Loading license…", Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()))
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}

@Composable
private fun aboutLinkOpener(): (String) -> Unit {
    val handler = LocalUriHandler.current
    val context = LocalContext.current
    return { url ->
        try {
            handler.openUri(url)
        } catch (_: IllegalArgumentException) {
            Toast.makeText(context, "No app could open this link.", Toast.LENGTH_SHORT).show()
        }
    }
}
