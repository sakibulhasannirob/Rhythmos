@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.taikoris.rhythmos

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.exoplayer.offline.Download
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val library by viewModels<MusicViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (savedInstanceState == null) library.handleIntent(intent)
        val systemDark = resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        (application as RhythmosApp).themeSettings.apply(systemDark)
        (application as RhythmosApp).smartDownloads.schedule()
        setContent { RhythmosTheme { MusicApp(library) } }
    }

    override fun onStart() {
        super.onStart()
        library.appUpdates.start()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) library.appUpdates.stop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        library.handleIntent(intent)
    }
}

// App-wide colours as Compose state so Settings → Appearance can retheme
// every screen immediately. ThemeSettings.apply() is the only writer.
internal var Background by mutableStateOf(Color(0xFF101114))
internal var Surface by mutableStateOf(Color(0xFF191B20))
internal var Raised by mutableStateOf(Color(0xFF252831))
internal var Ink by mutableStateOf(Color(0xFFF5F3EF))
internal var Secondary by mutableStateOf(Color(0xFFBEC3CE))
internal var Amber by mutableStateOf(Color(0xFFFFC17A))
internal var OnAmber by mutableStateOf(Color(0xFF332416))
internal var Outline by mutableStateOf(Color(0xFF797F89))

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val Instrument = FontFamily(
    Font(R.font.instrument_sans, weight = FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.instrument_sans, weight = FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.instrument_sans, weight = FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.instrument_sans, weight = FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
)

@Composable
private fun RhythmosTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val settings = (context.applicationContext as RhythmosApp).themeSettings
    val systemDark = isSystemInDarkTheme()
    val dark = settings.isDark(systemDark)
    // Re-apply whenever the choice (or the system theme) changes.
    SideEffect {
        settings.apply(systemDark)
        val activity = context as? android.app.Activity
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            activity?.window?.decorView?.windowInsetsController
                ?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
        }
    }
    val colors = if (dark) darkColorScheme(
        primary = Amber, onPrimary = OnAmber,
        primaryContainer = Raised, onPrimaryContainer = Ink,
        secondary = Secondary, onSecondary = Background,
        background = Background, onBackground = Ink,
        surface = Surface, onSurface = Ink, onSurfaceVariant = Secondary,
        surfaceContainer = Surface, surfaceContainerHigh = Raised,
        outline = Outline, outlineVariant = Raised,
        error = Color(0xFFFFB4A8),
    ) else lightColorScheme(
        primary = Amber, onPrimary = OnAmber,
        primaryContainer = Raised, onPrimaryContainer = Ink,
        secondary = Secondary, onSecondary = Background,
        background = Background, onBackground = Ink,
        surface = Surface, onSurface = Ink, onSurfaceVariant = Secondary,
        surfaceContainer = Surface, surfaceContainerHigh = Raised,
        outline = Outline, outlineVariant = Raised,
        error = Color(0xFFBA1A1A),
    )
    val base = Typography()
    MaterialTheme(
        colorScheme = colors,
        typography = base.copy(
            displaySmall = TextStyle(fontFamily = Instrument, color = Ink, fontSize = 37.sp,
                lineHeight = 43.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.4).sp),
            headlineSmall = base.headlineSmall.copy(fontFamily = Instrument, fontWeight = FontWeight.Bold),
            titleLarge = base.titleLarge.copy(fontFamily = Instrument, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
            titleMedium = base.titleMedium.copy(fontFamily = Instrument, fontWeight = FontWeight.SemiBold),
            bodyLarge = base.bodyLarge.copy(fontFamily = Instrument),
            bodyMedium = base.bodyMedium.copy(fontFamily = Instrument),
            bodySmall = base.bodySmall.copy(fontFamily = Instrument),
            labelLarge = base.labelLarge.copy(fontFamily = Instrument, fontWeight = FontWeight.SemiBold),
        ),
        content = content,
    )
}

private enum class Page(val label: String, val icon: ImageVector) {
    Discover("Discover", Icons.Outlined.Explore),
    Search("Search", Icons.Outlined.Search),
    Identify("Identify", Icons.Outlined.GraphicEq),
    Library("Library", Icons.Outlined.LibraryMusic),
    Settings("Settings", Icons.Outlined.Settings),
}

internal enum class Collection(val label: String) {
    Liked("Liked"), Downloads("Downloads"), Playlists("Playlists"), Device("On this device"),
}

@Composable
private fun MusicApp(model: MusicViewModel) {
    var page by rememberSaveable { mutableStateOf(Page.Discover) }
    var collection by rememberSaveable { mutableStateOf(Collection.Liked) }
    var playlistId by rememberSaveable { mutableStateOf<String?>(null) }
    var actions by remember { mutableStateOf<Track?>(null) }
    var addingToPlaylist by remember { mutableStateOf<Track?>(null) }
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    var saveQueueOpen by rememberSaveable { mutableStateOf(false) }
    var lyricsOpen by rememberSaveable { mutableStateOf(false) }
    var timerOpen by rememberSaveable { mutableStateOf(false) }
    var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.Main) }
    var settingsOrigin by rememberSaveable { mutableStateOf(Page.Discover) }
    var returnToPlayer by rememberSaveable { mutableStateOf(false) }
    val settingsState = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    val activity = androidx.compose.ui.platform.LocalContext.current
    val importFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        model.importFiles(it)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var hasRequestedPermission by rememberSaveable { mutableStateOf(false) }
    var onStorageGranted by remember { mutableStateOf<(() -> Unit)?>(null) }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onStorageGranted?.invoke()
        else model.storagePermissionDenied()
        onStorageGranted = null
    }

    fun withStoragePermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < 29 &&
            activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            onStorageGranted = action
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else action()
    }

    fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !hasRequestedPermission &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            hasRequestedPermission = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun save(tracks: List<Track>) = withStoragePermission {
        model.addDownloads(tracks)
        requestNotifications()
    }

    fun savePlaylist(tracks: List<Track>) = withStoragePermission {
        model.addDownloads(tracks, resumePaused = true)
        requestNotifications()
    }

    fun downloadCatalogPlaylist() = withStoragePermission {
        model.saveCatalogPlaylist(download = true)
        requestNotifications()
    }

    fun openSettings(target: SettingsPage = SettingsPage.Main) {
        if (page != Page.Settings) {
            settingsOrigin = page
            returnToPlayer = model.playerOpen
        }
        model.playerOpen = false
        model.closeGroup()
        page = Page.Settings
        settingsPage = target
    }

    val message = model.message
    LaunchedEffect(message) {
        if (message != null) {
            snackbar.showSnackbar(message)
            model.clearMessage()
        }
    }
    val downloadRequest = model.downloadsRequested
    LaunchedEffect(downloadRequest) {
        if (downloadRequest) {
            model.playerOpen = false
            page = Page.Library
            collection = Collection.Downloads
            playlistId = null
            model.closeGroup()
            model.handledDownloadsRequest()
        }
    }
    val updatesRequest = model.appUpdatesRequested
    LaunchedEffect(updatesRequest) {
        if (updatesRequest) {
            openSettings(SettingsPage.Updates)
            model.handledAppUpdatesRequest()
        }
    }
    val identifyRequest = model.identifyRequested
    LaunchedEffect(identifyRequest) {
        if (identifyRequest) {
            model.playerOpen = false
            model.closeGroup()
            page = Page.Identify
            model.handledIdentifyRequest()
        }
    }
    val activeDownloads = model.offline.any { it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED }
    LaunchedEffect(activeDownloads) {
        while (activeDownloads) {
            delay(450)
            model.refreshProgress()
        }
    }
    val nowPlaying = model.playback.track
    val fullscreen = model.playerOpen && nowPlaying != null
    LaunchedEffect(fullscreen) {
        if (!fullscreen) {
            queueOpen = false
            saveQueueOpen = false
            lyricsOpen = false
            timerOpen = false
        }
    }
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val catalogGroup = model.catalogGroup
    val updates = model.appUpdates
    val updateState by updates.state.collectAsStateWithLifecycle()
    val updatePrompt = updateState.pendingPrompt
    val showingUpdates = !fullscreen && catalogGroup == null &&
        page == Page.Settings && settingsPage == SettingsPage.Updates
    LaunchedEffect(showingUpdates, updatePrompt) {
        if (showingUpdates && updatePrompt != null) updates.markUpdateSeen(updatePrompt)
    }
    val viewingPlaylist = page == Page.Library && collection == Collection.Playlists && playlistId != null
    BackHandler(fullscreen || catalogGroup != null || page != Page.Discover) {
        when {
            fullscreen -> model.playerOpen = false
            page == Page.Settings && settingsPage == SettingsPage.ThirdPartyCredits -> settingsPage = SettingsPage.About
            page == Page.Settings && settingsPage != SettingsPage.Main -> settingsPage = SettingsPage.Main
            page == Page.Settings -> {
                page = settingsOrigin
                model.playerOpen = returnToPlayer
                returnToPlayer = false
            }
            catalogGroup != null -> model.closeGroup()
            viewingPlaylist -> playlistId = null
            else -> page = Page.Discover
        }
    }

    Scaffold(
        containerColor = Background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!fullscreen && !keyboardVisible) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (nowPlaying != null) {
                        MiniPlayer(
                            nowPlaying, model, { model.playerOpen = true },
                            Modifier.widthIn(max = 760.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    HorizontalDivider(color = Outline.copy(alpha = .22f))
                    NavigationBar(containerColor = Surface, tonalElevation = 0.dp) {
                        for (destination in Page.entries) {
                            NavigationBarItem(
                                selected = page == destination,
                                onClick = {
                                    if (destination == Page.Settings) openSettings() else {
                                        model.closeGroup()
                                        page = destination
                                    }
                                },
                                icon = { Icon(destination.icon, contentDescription = null) },
                                label = { Text(destination.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    indicatorColor = Raised, selectedIconColor = Amber, selectedTextColor = Ink,
                                    unselectedIconColor = Secondary, unselectedTextColor = Secondary,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            val content = Modifier.widthIn(max = 760.dp).fillMaxSize()
            if (fullscreen) {
                NowPlaying(
                    track = nowPlaying, model = model, close = { model.playerOpen = false },
                    queue = { queueOpen = true }, timer = { timerOpen = true }, lyrics = { lyricsOpen = true },
                    actions = { actions = nowPlaying }, modifier = content,
                )
            } else if (catalogGroup != null) {
                CatalogGroupScreen(catalogGroup, model, { actions = it }, ::downloadCatalogPlaylist, content)
            } else when (page) {
                Page.Discover -> DiscoverScreen(
                    model, { actions = it },
                    { query ->
                        model.search(query, immediate = true, filter = SearchFilter.Songs)
                        page = Page.Search
                    },
                    { page = Page.Search }, content,
                )
                Page.Search -> SearchScreen(model, { actions = it }, content)
                Page.Identify -> IdentifyScreen((LocalContext.current.applicationContext as RhythmosApp).recognition, { match ->
                    model.search("${match.title} ${match.artist}", immediate = true, filter = SearchFilter.Songs)
                    page = Page.Search
                }, content)
                Page.Library -> LibraryScreen(
                    model, collection, { collection = it; playlistId = null },
                    playlistId, { playlistId = it }, model::play, { actions = it },
                    { importFiles.launch(arrayOf("audio/*")) },
                    { page = Page.Search },
                    ::savePlaylist, { openSettings() },
                    content,
                )
                Page.Settings -> settingsState.SaveableStateProvider(settingsPage.name) {
                    when (settingsPage) {
                        SettingsPage.Main -> SettingsScreen(model, { settingsPage = it }, content)
                        SettingsPage.Updates -> AppUpdatesScreen(
                            model.appUpdates, ::requestNotifications, { settingsPage = SettingsPage.Main }, content,
                        )
                        SettingsPage.About -> AboutScreen(
                            model.appUpdates.installedVersion, { settingsPage = SettingsPage.Main },
                            { settingsPage = SettingsPage.ThirdPartyCredits }, content,
                        )
                        SettingsPage.ThirdPartyCredits -> ThirdPartyCreditsScreen({ settingsPage = SettingsPage.About }, content)
                        SettingsPage.YouTubeLogin -> YouTubeLoginScreen(content) { settingsPage = SettingsPage.Main }
                    }
                }
            }
        }
    }

    actions?.let { track ->
        val currentPlaylistId = playlistId?.takeIf { viewingPlaylist && !fullscreen }
        TrackActions(
            track = track, favorite = model.favorites.any { it.id == track.id },
            download = model.offline.firstOrNull { it.track.id == track.id },
            close = { actions = null },
            onFavorite = { model.toggleFavorite(track) },
            onPlayNext = { model.playNext(track) },
            onAddToQueue = { model.addToQueue(listOf(track)) },
            onWatch = if (track.localUri == null && !fullscreen) {
                { model.watch(listOf(track), 0) }
            } else null,
            onSettings = if (fullscreen) ({ openSettings() }) else null,
            onAddToPlaylist = { addingToPlaylist = track },
            onRemoveFromPlaylist = currentPlaylistId?.let { id ->
                { model.removeFromPlaylist(id, track.id) }
            },
            onDownload = { save(listOf(track)) },
            onPauseDownload = { model.setDownloadPaused(track, true) },
            onResumeDownload = { withStoragePermission { model.setDownloadPaused(track, false) } },
            onPublishDownload = { withStoragePermission { model.publishDownload(track) } },
            onRadio = if (track.localUri == null) ({ model.startRadio(track) }) else null,
            onShare = { ShareCard.share(activity, track) },
            onRemove = { model.removeDownload(track) },
        )
    }
    addingToPlaylist?.let { AddToPlaylistSheet(it, model) { addingToPlaylist = null } }
    if (fullscreen && queueOpen) {
        QueueSheet(
            playback = model.playback,
            close = { queueOpen = false },
            shuffle = model::shuffleUpcoming,
            remove = model::removeFromQueue,
            clearPlayed = model::clearPlayedQueue,
            move = model::moveInQueue,
            save = {
                queueOpen = false
                saveQueueOpen = true
            },
            select = {
                model.jumpTo(it)
                queueOpen = false
            },
        )
    }
    if (fullscreen && saveQueueOpen) {
        PlaylistNameDialog("Save queue as playlist", "", { saveQueueOpen = false }) { name ->
            model.saveQueueAsPlaylist(name)
            saveQueueOpen = false
        }
    }
    if (fullscreen && lyricsOpen) {
        LyricsSheet(nowPlaying, model) { lyricsOpen = false }
    }
    if (fullscreen && timerOpen) {
        SleepTimerSheet(
            deadline = model.sleepDeadline,
            close = { timerOpen = false },
            start = model::startSleepTimer,
            cancel = model::cancelSleepTimer,
        )
    }
    val playerSheetOpen = fullscreen && (queueOpen || saveQueueOpen || lyricsOpen || timerOpen)
    if (updatePrompt != null && !showingUpdates && !updatesRequest && !keyboardVisible &&
        actions == null && addingToPlaylist == null && !playerSheetOpen
    ) {
        UpdateAvailableDialog(
            release = updatePrompt,
            installedVersion = updates.installedVersion,
            ready = updateState.ready,
            dismiss = { updates.markUpdateSeen(updatePrompt) },
            openUpdates = {
                updates.markUpdateSeen(updatePrompt)
                openSettings(SettingsPage.Updates)
            },
        )
    }
}
