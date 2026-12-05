@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.ui.text.ExperimentalTextApi::class)

package com.ssytdlp.app

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssytdlp.app.core.*
import kotlinx.coroutines.launch

val LocalWaveAppearance = staticCompositionLocalOf { true }
internal val LocalThemeLogo = staticCompositionLocalOf { R.mipmap.ic_launcher }

@Composable
internal fun isLandscape(): Boolean =
    LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

@Composable
fun MusicTheme(preferences: Preferences = Preferences(), waveAppearance: Boolean = true,
    skin: AppSkin? = null, content: @Composable () -> Unit) {
    val theme = preferences.effectiveTheme
    val accent = when (theme) {
        "midnight" -> Color(0xFF5F7FF0)
        "royal-purple" -> Color(0xFF7139C6)
        "gold" -> Color(0xFF8C6600)
        "pink" -> Color(0xFFBF3D78)
        else -> Color(0xFF227452)
    }
    val dark = preferences.isDarkAppearance
    val colors = if (waveAppearance) darkColorScheme(
        primary = Color(0xFF68DEFF), onPrimary = Color(0xFF00212D),
        primaryContainer = Color(0xFF1049A2), onPrimaryContainer = Color(0xFFF0F6FF),
        secondary = Color(0xFFB5C9E8), onSecondary = Color(0xFF162336),
        secondaryContainer = Color(0xFF192D46), onSecondaryContainer = Color(0xFFD8E7FF),
        tertiary = Color(0xFFB9D2C8), onTertiary = Color(0xFF132820),
        background = Color(0xFF030508), onBackground = Color(0xFFEDF3FC),
        surface = Color(0xFF080C12), onSurface = Color(0xFFEDF3FC),
        surfaceDim = Color(0xFF06090E), surfaceBright = Color(0xFF252E3A),
        surfaceContainerLowest = Color(0xFF030508), surfaceContainerLow = Color(0xFF0B1018),
        surfaceContainer = Color(0xFF101720), surfaceContainerHigh = Color(0xFF17212D),
        surfaceContainerHighest = Color(0xFF202D3E),
        surfaceVariant = Color(0xFF1A2636), onSurfaceVariant = Color(0xFFA5B6CC),
        outline = Color(0xFF55667D), outlineVariant = Color(0xFF253347)
    ) else if (theme == "black") serverBlackColorScheme(dark)
    else if (dark) darkColorScheme(primary = accent.copy(alpha = 1f), secondary = Color(0xFFF3B6AA),
        background = Color(0xFF141817), surface = Color(0xFF191E1C), onPrimary = Color.White)
    else lightColorScheme(primary = accent, secondary = Color(0xFF9F4C3B), background = Color(0xFFF6F8F6), surface = Color(0xFFF6F8F6))
    fun bundledFont(resource: Int) = FontFamily(
        Font(resource, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
        Font(resource, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
        Font(resource, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600)))
    )
    val display = remember { bundledFont(R.font.space_grotesk) }
    val body = remember { bundledFont(R.font.manrope) }
    fun textStyle(family: FontFamily, size: Int, lineHeight: Int, weight: FontWeight = FontWeight.Normal) =
        TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = lineHeight.sp, fontWeight = weight, letterSpacing = 0.sp)
    val typography = Typography(
        displayLarge = textStyle(display, 44, 50, FontWeight.SemiBold),
        displayMedium = textStyle(display, 38, 44, FontWeight.SemiBold),
        displaySmall = textStyle(display, 34, 40, FontWeight.SemiBold),
        headlineLarge = textStyle(display, 32, 38, FontWeight.SemiBold),
        headlineMedium = textStyle(display, 28, 34, FontWeight.SemiBold),
        headlineSmall = textStyle(display, 24, 30, FontWeight.Medium),
        titleLarge = textStyle(display, 22, 28, FontWeight.Medium),
        titleMedium = textStyle(body, 16, 23, FontWeight.SemiBold),
        titleSmall = textStyle(body, 14, 20, FontWeight.SemiBold),
        bodyLarge = textStyle(body, 16, 24), bodyMedium = textStyle(body, 14, 21), bodySmall = textStyle(body, 12, 18),
        labelLarge = textStyle(body, 13, 18, FontWeight.SemiBold),
        labelMedium = textStyle(body, 12, 17, FontWeight.Medium), labelSmall = textStyle(body, 11, 16, FontWeight.Medium)
    )
    val context = LocalContext.current
    val logo = remember(context, preferences, waveAppearance) { LauncherIcon.artwork(context, preferences, waveAppearance) }
    CompositionLocalProvider(LocalWaveAppearance provides waveAppearance, LocalAppSkin provides skin, LocalThemeLogo provides logo) {
        MaterialTheme(colorScheme = colors, typography = typography,
            shapes = Shapes(extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(6.dp),
                medium = RoundedCornerShape(8.dp), large = RoundedCornerShape(8.dp), extraLarge = RoundedCornerShape(8.dp)),
            content = content)
    }
}

private fun serverBlackColorScheme(dark: Boolean): ColorScheme {
    val accent = if (dark) Color(0xFFF5D442) else Color(0xFF806000)
    val paper = if (dark) Color(0xFF0E0E0E) else Color(0xFFF5F5F5)
    val surface = if (dark) Color(0xFF181818) else Color.White
    val raised = if (dark) Color(0xFF262626) else Color(0xFFEAEAEA)
    val field = if (dark) Color(0xFF141414) else Color(0xFFFAFAFA)
    val ink = if (dark) Color(0xFFF0F0EE) else Color(0xFF202124)
    val muted = if (dark) Color(0xFFADADAD) else Color(0xFF686868)
    val line = if (dark) Color(0xFF373737) else Color(0xFFD8D8D8)
    val onAccent = if (dark) Color(0xFF141414) else Color.White
    val danger = if (dark) Color(0xFFFF9AAB) else Color(0xFFB03250)
    val selection = lerp(surface, accent, 0.12f)
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = accent, onPrimary = onAccent,
        primaryContainer = selection, onPrimaryContainer = accent, inversePrimary = if (dark) Color(0xFF806000) else Color(0xFFF5D442),
        secondary = accent, onSecondary = onAccent,
        secondaryContainer = selection, onSecondaryContainer = accent,
        tertiary = accent, onTertiary = onAccent,
        tertiaryContainer = selection, onTertiaryContainer = accent,
        background = paper, onBackground = ink,
        surface = surface, onSurface = ink, surfaceTint = accent,
        surfaceDim = if (dark) paper else raised, surfaceBright = if (dark) raised else surface,
        surfaceContainerLowest = paper, surfaceContainerLow = field,
        surfaceContainer = surface, surfaceContainerHigh = raised, surfaceContainerHighest = raised,
        surfaceVariant = raised, onSurfaceVariant = muted,
        inverseSurface = if (dark) Color(0xFFF5F5F5) else Color(0xFF181818),
        inverseOnSurface = if (dark) Color(0xFF202124) else Color(0xFFF0F0EE),
        outline = line, outlineVariant = line,
        error = danger, onError = onAccent,
        errorContainer = lerp(surface, danger, 0.09f), onErrorContainer = danger
    )
}

@Composable
fun MusicApp(model: MusicViewModel, requestNotifications: () -> Unit) {
    UpdateNotification()
    val landscape = isLandscape()
    val serverOrigin by model.serverOrigin.collectAsStateWithLifecycle()
    val account by model.sessions.account.collectAsStateWithLifecycle()
    val playback by model.playback.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var screen by rememberSaveable { mutableIntStateOf(0) }
    var playerExpanded by rememberSaveable(account?.origin, account?.user?.id) {
        mutableStateOf(if (playback.connected) playback.queue.isNotEmpty() && !model.viewingPrivateMedia
            else account?.let { model.sessions.playback.playback(it) }?.queue?.isNotEmpty() == true)
    }
    var settingsReturnPlayer by rememberSaveable(account?.origin, account?.user?.id) { mutableStateOf(false) }
    var libraryBrowser by rememberSaveable(screen) { mutableStateOf(false) }
    val libraryUi = key(account?.origin, account?.user?.id) { rememberLibraryBrowsingState(model.library) }
    LaunchedEffect(account, playback.connected, playback.track) {
        if (account == null || (playback.connected && playback.track == null)) playerExpanded = false
    }
    LaunchedEffect(account?.user?.isShared, screen) {
        if (account?.user?.isShared == true && screen == 3) screen = 2
    }
    var consumedReturnGeneration by rememberSaveable(account?.origin, account?.user?.id) { mutableLongStateOf(0L) }
    LaunchedEffect(model.libraryReturnGeneration) {
        if (model.libraryReturnGeneration != consumedReturnGeneration) {
            if (model.libraryReturnGeneration > 0) {
                playerExpanded = false
                screen = 0
                libraryBrowser = false
            }
            consumedReturnGeneration = model.libraryReturnGeneration
        }
    }
    val hasPlayer = account != null && (playback.track != null || playerExpanded && !playback.connected)
    val back: () -> Unit = {
        if (playerExpanded && hasPlayer) playerExpanded = false
        else if (screen == 0 && account != null) libraryBrowser = true
        else screen = when (screen) {
            3 -> 2
            2 -> {
                playerExpanded = settingsReturnPlayer && account != null &&
                    (playback.track != null || !playback.connected &&
                        account?.let { model.sessions.playback.playback(it) }?.queue?.isNotEmpty() == true)
                0
            }
            else -> 0
        }
    }
    BackHandler(onBack = back)
    var downloadPath by rememberSaveable { mutableStateOf<String?>(null) }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) downloadPath?.let { model.saveDownload(it, uri) }
        downloadPath = null
    }
    val download: (String, String) -> Unit = { path, filename -> downloadPath = path; saveFile.launch(filename.substringAfterLast('/')) }
    LaunchedEffect(model.notice) {
        val message = model.notice ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        if (model.notice == message) model.message(null)
    }
    val openSettings: () -> Unit = {
        DebugLog.verbose(DebugEvent.SETTINGS_NAVIGATION_REQUESTED, status = screen)
        if (screen < 2 || playerExpanded && hasPlayer) settingsReturnPlayer = playerExpanded && hasPlayer
        playerExpanded = false
        screen = 2
    }
    val playLibrary: (Int) -> Unit = { index ->
        requestNotifications()
        model.playLibrary(index)
        playerExpanded = true
    }
    CompositionLocalProvider(LocalMetadataArtworkOwner provides account?.let(::MetadataOwner)) {
      MusicTheme(model.preferences, waveAppearance = model.waveAppearance, skin = model.skin.takeIf { model.skinsEnabled }) {
        SystemBarAppearance()
        Box(Modifier.fillMaxSize()) {
          key(account?.origin, account?.user?.id) {
          PlayerScreenTransition(screen, playerExpanded, hasPlayer) { visibleScreen, pageModifier, dock ->
            SkinBackground(pageModifier.fillMaxSize()) {
            if (account != null && visibleScreen == 1) {
                NowPlayingScreen(model, playback, onBack = back, onSettings = openSettings,
                    snackbar = snackbar, download = download)
                return@SkinBackground
            }
            Scaffold(containerColor = appBackgroundColor(), contentColor = MaterialTheme.colorScheme.onBackground,
                snackbarHost = { if (!playerExpanded) SnackbarHost(snackbar) }, topBar = {
                if (account != null) {
                    if (visibleScreen == 0) LibraryTopBar(model.library, !model.busy,
                        onBrowse = { libraryBrowser = true }, onSearch = model::search,
                        onRefresh = model::refresh, onSettings = openSettings, showBrowser = !landscape)
                    else MusicTopBar(account!!.user.name, !model.busy,
                        onRefresh = if (visibleScreen == 3) model::refreshJobs else model::refresh,
                        onSettings = openSettings, onBack = back)
                }
            }, bottomBar = {
                if (account != null && playback.track != null && visibleScreen != 1) {
                    Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
                      dock {
                        PlayerDock(playback, model, { playerExpanded = true }, requestNotifications, download)
                      }
                    }
                }
            }) { padding ->
                when {
                    serverOrigin == null -> ServerSetupScreen(model, Modifier.padding(padding))
                    account == null -> LoginScreen(model, Modifier.padding(padding))
                    else -> Column(Modifier.padding(padding).fillMaxSize()) {
                        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        when (visibleScreen) {
                            0 -> {
                                LibraryScreen(model, playback, playLibrary, download, libraryUi)
                                if (libraryBrowser && !playerExpanded && !landscape && model.playlistEditTarget == null) {
                                    LibraryBrowser(model, libraryUi) { libraryBrowser = false }
                                }
                            }
                            2 -> SettingsScreen(model, download, onJobs = { screen = 3 })
                            3 -> if (account?.user?.isShared != true) JobsScreen(model, requestNotifications, download)
                        }
                    }
                }
            }
            }
          }
          }
            PlaybackEdgeLighting(account != null && playback.playing, Modifier.matchParentSize(),
                enabled = model.edgeLightingEnabled, style = model.edgeLightingStyle)
            PlaylistEditor(model)
            FolderAccessEditor(model)
        }
      }
    }
}

@Composable
fun ServerSetupScreen(model: MusicViewModel, modifier: Modifier = Modifier) {
    var value by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var appSettings by rememberSaveable { mutableStateOf(false) }
    ServerSetupContent(value, error, false, modifier, onValueChange = { value = it; error = null },
        onContinue = { error = model.setServerOrigin(value) }, onAppSettings = { appSettings = true })
    if (appSettings) AppSettingsSheet { appSettings = false }
}

@Composable
fun LoginScreen(model: MusicViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val server by model.serverOrigin.collectAsStateWithLifecycle()
    val serverOrigin = server ?: return
    var pending by rememberSaveable { mutableStateOf(model.sessions.pending != null) }
    var appSettings by rememberSaveable { mutableStateOf(false) }
    LoginContent(serverOrigin, model.signingIn, pending, modifier, onSignIn = {
            val url = model.beginLogin()
            if (url != null) {
                try { CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url)); pending = true }
                catch (_: Exception) { model.cancelLogin(); model.message("Install a browser with passkey support to sign in.") }
            }
        }, onCancel = { model.cancelLogin(); pending = false }, onRegister = {
            try {
                val origin = AuthProtocol.normalizeOrigin(serverOrigin)
                CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(origin))
            } catch (error: Exception) { model.message(error.message ?: "Unable to open registration.") }
        }, onAppSettings = { appSettings = true }, onChangeServer = { model.changeServer() })
    if (appSettings) AppSettingsSheet { appSettings = false }
}

@Composable
private fun AppSettingsSheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Updates and diagnostics", style = MaterialTheme.typography.titleLarge)
            UpdateSettings()
            HorizontalDivider()
            DebugLogSettings()
        }
    }
}

@Composable
fun LibraryScreen(model: MusicViewModel, playback: PlaybackState, onPlay: (Int) -> Unit, download: (String, String) -> Unit) {
    LibraryScreen(model, playback, onPlay, download, rememberLibraryBrowsingState(model.library))
}

@Composable
fun LibraryScreen(model: MusicViewModel, playback: PlaybackState, onPlay: (Int) -> Unit, download: (String, String) -> Unit,
    browsing: LibraryBrowsingState) {
    val account by model.sessions.account.collectAsStateWithLifecycle()
    var ratingTrack by remember { mutableStateOf<Track?>(null) }
    var menuTrack by remember(model.library.tracks, account?.origin, account?.user?.id, account?.session) {
        mutableStateOf<String?>(null)
    }
    val songs: @Composable () -> Unit = {
        LibraryContent(model.library, playback, onPlay = onPlay, onPage = model::page,
            browsing = browsing, onSort = model::sortLibrary,
            artwork = { rememberTrackArtwork(it, model.api, account) },
            onReorder = if (model.busy || model.pendingSongs.isNotEmpty() || model.recoveringSongOrder || account?.user?.isShared != false) null
                else { track, target, after -> model.reorder(track, target, after) },
            onRating = { ratingTrack = it },
            onLongClick = { track, _ -> if (!model.busy) menuTrack = track.key }) { track, index ->
                TrackMenu(model, track, index, expanded = menuTrack == track.key,
                    onExpandedChange = { menuTrack = if (it) track.key else null }, download = download)
            }
    }
    if (isLandscape()) Row(Modifier.fillMaxSize()) {
        LibraryBrowserPane(model, Modifier.weight(0.35f).fillMaxHeight().testTag("library-playlists-pane"), browsing)
        Box(Modifier.weight(0.65f).fillMaxHeight().testTag("library-songs-pane")) { songs() }
    } else songs()
    ratingTrack?.let { track -> MetadataDialog(model, track, ratingOnly = true) { ratingTrack = null } }
}

@Stable
class LibraryBrowsingState internal constructor(
    val tracks: LazyListState,
    val browser: LazyListState,
    private val expanded: MutableState<Boolean>,
    private val folders: MutableState<List<String>>
) {
    var showNoVocals by expanded
    var expandedFolders by folders

    fun toggleFolder(id: String) {
        expandedFolders = if (id in expandedFolders) expandedFolders - id else expandedFolders + id
    }
}

@Composable
fun rememberLibraryBrowsingState(state: LibraryState): LibraryBrowsingState {
    val tracks = rememberSaveable(state.selectedId, state.search, state.currentPage, state.pageSize, state.sort,
        saver = LazyListState.Saver) { LazyListState() }
    val browser = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val expanded = rememberSaveable(state.selectedId, state.search, state.currentPage, state.pageSize) { mutableStateOf(false) }
    val selectedFolders = remember(state.selectedId, state.library.entries) {
        val entries = state.library.entries.associateBy { it.id }
        buildList {
            val visited = mutableSetOf<String>()
            var entry = entries[state.selectedId]
            while (entry != null && visited.add(entry.id)) {
                if (entry.type == "folder" && !entry.locked) add(entry.id)
                entry = entries[entry.parentId]
            }
        }
    }
    val folders = rememberSaveable(state.selectedId, selectedFolders) { mutableStateOf(selectedFolders) }
    return remember(tracks, browser, expanded, folders) { LibraryBrowsingState(tracks, browser, expanded, folders) }
}

@Composable
fun LibraryContent(state: LibraryState, playback: PlaybackState, onPlay: (Int) -> Unit,
    onPage: (Int) -> Unit, onRating: (Track) -> Unit = {},
    artwork: @Composable (Track) -> ImageBitmap? = { null },
    browsing: LibraryBrowsingState = rememberLibraryBrowsingState(state),
    onReorder: ((Track, Track, Boolean) -> Unit)? = null,
    onSort: ((TrackSort) -> Unit)? = null,
    onLongClick: ((Track, Int) -> Unit)? = null,
    trackActions: @Composable (Track, Int) -> Unit) {
    val files = remember(state.tracks.files, state.sort, state.ratings, state.allPagesLoaded, state.currentPage, state.pageSize) {
        state.orderedTracks
    }
    val groups = remember(files) {
        files.withIndex().partition { !it.value.name.startsWith("[NoVocals]/", ignoreCase = true) }
    }
    val tracksByKey = remember(files) { files.withIndex().associateBy { it.value.key } }
    val visibleKeys = (groups.first + if (browsing.showNoVocals) groups.second else emptyList()).map { it.value.key }
    val canReorder = onReorder != null && state.selectedId != null && state.search.isEmpty() && !state.loading &&
        state.sort == TrackSort.ORDER
    val reorder = rememberSongReorderState(browsing.tracks, visibleKeys, canReorder,
        canMove = { source, target ->
            val from = tracksByKey.getValue(source).value
            val to = tracksByKey.getValue(target).value
            from.playlistId == state.selectedId && to.playlistId == state.selectedId &&
                from.name.startsWith("[NoVocals]/", true) == to.name.startsWith("[NoVocals]/", true)
        }) { source, target, after ->
        onReorder?.invoke(tracksByKey.getValue(source).value, tracksByKey.getValue(target).value, after)
    }
    val ordered = reorder.keys.map { tracksByKey.getValue(it) }
    val row: @Composable (IndexedValue<Track>) -> Unit = { (index, track) ->
      Box(Modifier.songReorderItem(reorder, track.key)
          .background(if (reorder.isDragging(track.key)) MaterialTheme.colorScheme.surface else Color.Transparent)) {
        TrackRow(track.copy(rating = state.rating(track)), active = playback.track?.key == track.key,
            enabled = playback.connected && !state.loading, transcription = state.transcription(track),
            artwork = { artwork(track.copy(artworkUrl = state.artworkUrl(track))) },
            dragHandle = if (state.selectedId != null && track.playlistId == state.selectedId && state.search.isEmpty())
                ({ SongDragHandle(reorder, track.key, track.displayTitle, enabled = canReorder) }) else null,
            onRatingClick = { onRating(track) },
            onLongClick = onLongClick?.let { { it(track, index) } }, onClick = { onPlay(index) }) {
            trackActions(track, index)
        }
      }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = if (onSort == null) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (state.search.isEmpty()) "TRACKS" else "SEARCH RESULTS", modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${state.currentPage} / ${state.totalPages}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (onSort != null) TrackSortMenu("Sort tracks", selected = state.sort,
                enabled = !state.loading && files.isNotEmpty(), onSort = onSort)
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f).testTag("library-tracks"), state = browsing.tracks,
            contentPadding = PaddingValues(bottom = 12.dp)) {
            if (state.tracks.files.isEmpty() && !state.loading) item {
                EmptyState(Icons.Rounded.LibraryMusic, if (state.search.isNotBlank()) "No matching music" else "Your library is empty")
            }
            items(ordered.filter { !it.value.name.startsWith("[NoVocals]/", true) }, key = { it.value.key }) { row(it) }
            if (groups.second.isNotEmpty()) {
                item(key = "no-vocals-header") {
                    ListItem(headlineContent = { Text("[NoVocals] (${groups.second.size})") },
                        trailingContent = { Icon(if (browsing.showNoVocals) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            if (browsing.showNoVocals) "Collapse NoVocals" else "Expand NoVocals") },
                        modifier = Modifier.clickable(role = Role.Button) { browsing.showNoVocals = !browsing.showNoVocals })
                }
                if (browsing.showNoVocals) items(ordered.filter { it.value.name.startsWith("[NoVocals]/", true) },
                    key = { it.value.key }) { row(it) }
            }
        }
        if (state.totalPages > 1) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            ToolButton(Icons.AutoMirrored.Rounded.ArrowBack, "Previous page", enabled = !state.loading && state.currentPage > 1) { onPage(state.currentPage - 1) }
            Text("Page ${state.currentPage}", style = MaterialTheme.typography.labelLarge)
            ToolButton(Icons.AutoMirrored.Rounded.ArrowForward, "Next page", enabled = !state.loading && state.currentPage < state.totalPages) { onPage(state.currentPage + 1) }
        }
    }
}

@Composable
internal fun TrackSortMenu(description: String, enabled: Boolean, selected: TrackSort? = null,
    onSort: (TrackSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolButton(Icons.AutoMirrored.Rounded.Sort, description, enabled = enabled) { open = true }
        DropdownMenu(open && enabled, { open = false }) {
            TrackSort.entries.filter { selected != null || it != TrackSort.ORDER }.forEach { sort ->
                DropdownMenuItem(text = { Text(when (sort) {
                    TrackSort.ORDER -> "Order number"
                    TrackSort.NAME -> "Name (A–Z)"
                    TrackSort.RATING -> "Rating (highest first)"
                }) }, trailingIcon = { if (selected == sort) Icon(Icons.Rounded.Check, "Selected") },
                    onClick = { open = false; onSort(sort) })
            }
        }
    }
}

@Composable
fun LibraryBrowser(model: MusicViewModel, browsing: LibraryBrowsingState = rememberLibraryBrowsingState(model.library), dismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet, modifier = Modifier.testTag("library-browser-sheet"),
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false)) {
        BackHandler {
            scope.launch { sheet.hide() }.invokeOnCompletion {
                if (!sheet.isVisible) dismiss()
            }
        }
        LibraryBrowserPane(model, Modifier.fillMaxHeight(), browsing, dismiss)
    }
}

@Composable
private fun LibraryBrowserPane(model: MusicViewModel, modifier: Modifier = Modifier,
    browsing: LibraryBrowsingState, onSelect: () -> Unit = {}) {
    val library = model.library.library
    val visibleEntries = remember(library.entries, browsing.expandedFolders) {
        val children = library.entries.groupBy { it.parentId }
        buildList {
            val visited = mutableSetOf<String>()
            fun appendChildren(parent: String?, depth: Int) {
                children[parent].orEmpty().forEach { entry ->
                    if (visited.add(entry.id)) {
                        add(entry to depth)
                        if (entry.type == "folder" && !entry.locked && entry.id in browsing.expandedFolders)
                            appendChildren(entry.id, depth + 1)
                    }
                }
            }
            appendChildren(null, 0)
        }
    }
    val account by model.sessions.account.collectAsStateWithLifecycle()
    var createPublicFolder by remember { mutableStateOf(false) }
    var createFolderParent by remember { mutableStateOf<String?>(null) }
    var createPlaylist by rememberSaveable(account?.origin, account?.user?.id, account?.session?.token) { mutableStateOf(false) }
    val canCreatePlaylist = account?.user?.let { !it.isShared && it.id.isNotBlank() } == true
    val createFolder: (String?) -> Unit = { parent ->
        if (canCreatePlaylist) model.openFolderAccess(parentId = parent)
        else {
            createFolderParent = parent
            createPublicFolder = true
        }
    }
    LazyColumn(modifier, state = browsing.browser) {
        item {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Library", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 2)
            ToolButton(Icons.Rounded.CreateNewFolder, "Create folder", enabled = !model.busy) { createFolder(null) }
            if (canCreatePlaylist) ToolButton(Icons.AutoMirrored.Rounded.PlaylistAdd, "New playlist",
                enabled = !model.busy) { model.clearPlaylistCreationResult(); createPlaylist = true }
        }
        }
        item {
        ListItem(headlineContent = { Text("All Music") },
            supportingContent = { Text("${library.songCount} tracks") }, leadingContent = { Icon(Icons.Rounded.LibraryMusic, null) },
            colors = ListItemDefaults.colors(containerColor = if (model.library.selectedId == null)
                MaterialTheme.colorScheme.primaryContainer else Color.Transparent),
            modifier = Modifier.semantics { selected = model.library.selectedId == null }
                .clickable { model.selectLibrary(null); onSelect() })
        HorizontalDivider()
        }
        items(visibleEntries, key = { it.first.id }) { (entry, depth) ->
        val playlist = library.playlists.find { it.id == entry.id }
        val title = playlist?.playlistTitle?.ifBlank { entry.name } ?: entry.name
        val folder = entry.type == "folder"
        val expanded = folder && !entry.locked && entry.id in browsing.expandedFolders
        val active = model.library.selectedId == entry.id
        val toggleFolder: () -> Unit = {
            if (entry.locked) model.openFolderAccess(entry, unlock = true,
                onUnlocked = { browsing.expandedFolders = browsing.expandedFolders + entry.id })
            else browsing.toggleFolder(entry.id)
        }
        ListItem(headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(if (entry.type == "folder") {
                (if (entry.locked) "Folder - Locked" else if (entry.isPrivate) "Folder - PIN unlocked" else "Folder") +
                    if (entry.tertiaryOnly) " · Tertiary only" else ""
            } else "${playlist?.songCount ?: 0} tracks" +
                if (playlist?.tertiaryOnly == true) " · Private · Tertiary only"
                else if (playlist?.isPrivate == true) " · Private" else "") },
            leadingContent = {
              Row(verticalAlignment = Alignment.CenterVertically) {
                if (folder) ToolButton(
                    if (expanded) Icons.Rounded.ExpandMore else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    "${if (expanded) "Collapse" else "Expand"} ${entry.name}", onClick = toggleFolder)
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    if (entry.type == "folder") Icon(if (entry.locked) Icons.Rounded.Lock else Icons.Rounded.Folder, null)
                    else {
                        val cover = rememberThumbnail(playlist?.playlistArtworkUrl, model.api, account)
                        if (cover == null) Icon(Icons.AutoMirrored.Rounded.QueueMusic, null)
                        else Image(cover, "Playlist artwork for $title", Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)),
                            contentScale = ContentScale.Crop)
                    }
                }
              }
            },
            colors = ListItemDefaults.colors(containerColor = if (active)
                MaterialTheme.colorScheme.primaryContainer else Color.Transparent),
            trailingContent = { EntryMenu(model, entry,
                onCreateFolder = { createFolder(entry.id) },
                onSelectFolder = { model.selectLibrary(entry.id); onSelect() }) },
            modifier = Modifier.padding(start = (depth.coerceAtMost(6) * 16).dp).semantics {
                selected = active
                if (folder) stateDescription = if (expanded) "Expanded" else "Collapsed"
            }.clickable {
                if (folder) toggleFolder()
                else if (entry.locked) model.openFolderAccess(entry, unlock = true,
                    onUnlocked = { model.selectLibrary(entry.id); onSelect() })
                else { model.selectLibrary(entry.id); onSelect() }
            })
        }
    }
    if (createPublicFolder) NameDialog("New folder", "", { createPublicFolder = false }) {
        model.createFolder(it, createFolderParent)
        createPublicFolder = false
    }
    if (createPlaylist && canCreatePlaylist) NewPlaylistDialog(model, dismiss = { createPlaylist = false }) {
        createPlaylist = false
        onSelect()
    }
}

@Composable
internal fun NewPlaylistDialog(model: MusicViewModel, dismiss: () -> Unit, onCreated: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val result = model.playlistCreationResult
    val error = result?.error
    val currentOnCreated by rememberUpdatedState(onCreated)
    LaunchedEffect(result) {
        if (result != null && result.error == null) currentOnCreated()
    }
    val validName = isValidPlaylistTitle(name)
    AlertDialog(onDismissRequest = { if (!model.busy) dismiss() }, title = { Text("New playlist") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it.take(200) }, label = { Text("Playlist name") },
                modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !model.busy,
                isError = error != null || name.isNotEmpty() && !validName)
            Text("Create an empty playlist in the library. No URL is required.")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }, confirmButton = {
        TextButton(onClick = { model.createPlaylist(name) },
            enabled = validName && !model.busy) { Text("Create") }
    }, dismissButton = { TextButton(onClick = dismiss, enabled = !model.busy) { Text("Cancel") } })
}

@Composable
fun EntryMenu(model: MusicViewModel, entry: LibraryEntry, onCreateFolder: (() -> Unit)? = null,
    onSelectFolder: (() -> Unit)? = null) {
    val account by model.sessions.account.collectAsStateWithLifecycle()
    val playlist = model.library.library.playlists.find { it.id == entry.id }
    var open by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var move by remember { mutableStateOf(false) }
    var lock by remember { mutableStateOf(false) }
    var share by remember(entry.id, account?.origin, account?.user?.id, account?.session) { mutableStateOf(false) }
    val canEdit = entry.type == "playlist" && playlist != null &&
        account?.user?.let { !it.isShared && it.id.isNotBlank() } == true
    Box {
        ToolButton(Icons.Rounded.MoreVert, "Options for ${entry.name}", enabled = !model.busy) { open = true }
        DropdownMenu(open, { open = false }) {
            if (entry.type == "folder" && !entry.locked) {
                if (onSelectFolder != null) DropdownMenuItem(text = { Text("All music in this folder") },
                    leadingIcon = { Icon(Icons.Rounded.LibraryMusic, null) },
                    onClick = { open = false; onSelectFolder() })
                if (onCreateFolder != null) DropdownMenuItem(text = { Text("Create folder") },
                    leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null) },
                    onClick = { open = false; onCreateFolder() })
            }
            if (entry.type == "folder" && !entry.locked && account?.user?.isShared == false) {
                DropdownMenuItem(text = { Text("Folder access") },
                    leadingIcon = { Icon(Icons.Rounded.Lock, null) },
                    onClick = { open = false; model.openFolderAccess(entry) })
                if (entry.isPrivate) DropdownMenuItem(text = { Text("Lock folder") },
                    leadingIcon = { Icon(Icons.Rounded.Lock, null) },
                    onClick = { open = false; lock = true })
            }
            if (canEdit) DropdownMenuItem(text = { Text("Edit playlist") },
                leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                enabled = !model.busy && playlist?.active == false,
                onClick = { open = false; model.openPlaylistEditor(entry.id) })
            if (entry.type == "playlist" && playlist?.canChangePrivacy(account?.user) == true) {
                DropdownMenuItem(text = { Text(if (playlist.isPrivate) "Make playlist public" else "Make playlist private") },
                    leadingIcon = { Icon(if (playlist.isPrivate) Icons.Rounded.Lock else Icons.Rounded.LockOpen, null) },
                    enabled = !model.busy && !playlist.active, onClick = {
                        open = false
                        model.setPlaylistPrivate(playlist, !playlist.isPrivate)
                    })
            }
            DropdownMenuItem(text = { Text("Move to folder") }, onClick = { open = false; move = true }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, null) })
            if (entry.type == "folder") DropdownMenuItem(text = { Text("Remove folder") }, onClick = { open = false; remove = true }, leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) })
            if (entry.type == "folder") DropdownMenuItem(text = { Text("Rename") }, onClick = { open = false; rename = true }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
            if (entry.type == "playlist" && playlist?.canShare(account?.user) == true) {
                DropdownMenuItem(text = { Text("Share Playlist") },
                    leadingIcon = { Icon(Icons.Rounded.Share, null) },
                    enabled = !model.busy && !playlist.isPrivate && playlist.songCount > 0,
                    onClick = { open = false; share = true })
            }
            if (entry.type == "folder" && entry.locked && account?.user?.isShared == false) {
                DropdownMenuItem(text = { Text("Unlock folder") }, leadingIcon = { Icon(Icons.Rounded.LockOpen, null) },
                    onClick = { open = false; model.openFolderAccess(entry, unlock = true) })
            }
        }
    }
    if (lock) ConfirmDialog("Lock folder?", "This also stops playback and clears the queue and local media cache.",
        { lock = false }) { model.lockFolder(entry); lock = false }
    if (rename) NameDialog("Rename folder", entry.name, { rename = false }) { model.folder(it, entry); rename = false }
    if (remove) ConfirmDialog("Remove folder?", "Contents will move to its parent folder.", { remove = false }) { model.folder(entry.name, entry, true); remove = false }
    if (move) DestinationDialog("Move to folder", listOf(null to "Library root") + model.library.library.entries
        .filter { it.type == "folder" && it.id != entry.id }.map { it.id to it.name }, { move = false }) { model.moveEntry(entry, it); move = false }
    if (share && entry.type == "playlist" && playlist?.canShare(account?.user) == true) {
        SharePlaylistDialog(model, playlist) { share = false }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TrackRow(track: Track, active: Boolean = false, enabled: Boolean = true, transcription: Transcription? = null,
    artwork: @Composable () -> ImageBitmap? = { null }, showCompactArtwork: Boolean = false,
    dragHandle: (@Composable () -> Unit)? = null,
    onRatingClick: () -> Unit = {}, onLongClick: (() -> Unit)? = null,
    queueLabel: String? = null,
    onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < if (dragHandle == null) 240.dp else 360.dp
        val compactArtwork = compact && showCompactArtwork
        // Leave room for the cover and title before wrapping the queue actions.
        val compactActionsWidth = (maxWidth - 128.dp).coerceAtLeast(48.dp)
        Row(Modifier.fillMaxWidth().background(if (active && queueLabel == null) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent)
            .combinedClickable(enabled = enabled, onLongClickLabel = "Song options",
                onLongClick = onLongClick, onClick = onClick).heightIn(min = 78.dp)
            .padding(start = if (compact) 8.dp else 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (!compact || compactArtwork) TrackArtwork(track, active, artwork())
            Column(Modifier.weight(1f).padding(start = if (compact) 4.dp else 14.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (queueLabel != null) Text(queueLabel, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.displayTitle, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                    color = if (active) {
                        if (queueLabel == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
                    } else MaterialTheme.colorScheme.onSurface)
                val subtitle = if (track.mediaType == "video") {
                    val extension = track.name.substringAfterLast('/').substringAfterLast('.', "")
                        .uppercase(java.util.Locale.ROOT).ifBlank { "Video" }
                    val length = track.durationSeconds?.takeIf { it.isFinite() && it > 0 }
                        ?.let { timestamp((it * 1000).toLong()) } ?: "Unknown length"
                    "$extension | $length"
                } else track.displayArtist
                Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val actions: @Composable () -> Unit = {
                TranscriptionStatus(transcription, iconOnly = true)
                if (track.mediaType == "audio") Row(Modifier.clickable(role = Role.Button, onClickLabel = "Rate song", onClick = onRatingClick)
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 4.dp).clearAndSetSemantics {
                    contentDescription = "Rating: ${track.rating} out of 5"
                }, verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                    Icon(if (track.rating > 0) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    if (!compact) Text("${track.rating}/5", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                dragHandle?.invoke()
                trailing()
            }
            if (compactArtwork) FlowRow(Modifier.widthIn(max = compactActionsWidth),
                horizontalArrangement = Arrangement.End, itemVerticalAlignment = Alignment.CenterVertically) { actions() }
            else Row(verticalAlignment = Alignment.CenterVertically) { actions() }
        }
    }
}

@Composable
internal fun SettingsToolbarButton(onClick: () -> Unit) {
    ToolButton(Icons.Rounded.Settings, "Settings") {
        DebugLog.verbose(DebugEvent.SETTINGS_BUTTON_TAPPED)
        onClick()
    }
}

@Composable
fun ToolButton(icon: ImageVector, label: String, enabled: Boolean = true, modifier: Modifier = Modifier,
    onClick: () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        IconButton(onClick = onClick, enabled = enabled, modifier = modifier) { Icon(icon, label) }
    }
}

@Composable
fun EmptyState(icon: ImageVector, text: String) {
    Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(icon, null, Modifier.size(42.dp), tint = MaterialTheme.colorScheme.primary)
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun NameDialog(title: String, initial: String, dismiss: () -> Unit, confirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        OutlinedTextField(name, { name = it.take(200) }, modifier = Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
    }, confirmButton = { TextButton(onClick = { confirm(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
fun ConfirmDialog(title: String, message: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = confirm) { Text("Confirm") } }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
fun DestinationDialog(title: String, options: List<Pair<String?, String>>, dismiss: () -> Unit, select: (String?) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            items(options, key = { it.first ?: "root" }) { (id, name) -> ListItem(headlineContent = { Text(name) }, modifier = Modifier.clickable { select(id) }) }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}