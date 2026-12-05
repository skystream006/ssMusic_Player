package com.ssytdlp.app

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.core.view.drawToBitmap
import androidx.test.core.app.ApplicationProvider
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.Library
import com.ssytdlp.app.core.LibraryEntry
import com.ssytdlp.app.core.LibraryPlaylist
import com.ssytdlp.app.core.LyricLine
import com.ssytdlp.app.core.Session
import com.ssytdlp.app.core.SongMetadata
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.TrackPage
import com.ssytdlp.app.core.User
import java.security.Provider
import java.security.Security
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h360dp-land")
class LandscapeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val models = ViewModelStore()
    private val provider = object : Provider("LandscapeTestKeyStore", 1.0, "Empty test session keystore") {}
    private lateinit var model: MusicViewModel
    private val track = Track("source", "first.mp3", title = "First song")
    private val queued = Track("source", "second.mp3", title = "Second song")
    private val playback = PlaybackState(track = track, queue = listOf(track, queued), connected = true, duration = 60_000)

    @Before fun setup() {
        provider.put("KeyStore.AndroidKeyStore", Security.getProvider("SUN").getService("KeyStore", "JKS").className)
        Security.addProvider(provider)
        val context = ApplicationProvider.getApplicationContext<Application>()
        val application = MusicApplication()
        ReflectionHelpers.callInstanceMethod<Unit>(application, "attach", ClassParameter.from(Context::class.java, context))
        application.onCreate()
        compose.runOnUiThread {
            model = MusicViewModel(application)
            models.put("landscape", model)
            model.viewModelScope.cancel()
        }
    }

    @After fun cleanup() {
        compose.runOnUiThread { models.clear() }
        Security.removeProvider(provider.name)
    }

    @Test fun landscapeAppUsesMiniPlayerAndBackWithoutBottomNavigation() {
        assertAppNavigationWithoutBottomBar()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun portraitAppUsesMiniPlayerAndBackWithoutBottomNavigation() {
        assertAppNavigationWithoutBottomBar()
    }

    @Test fun landscapeAppOpensPlayerForCachedQueue() {
        assertCachedQueueOpensPlayer()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun portraitAppOpensPlayerForCachedQueue() {
        assertCachedQueueOpensPlayer()
    }

    @Test fun liveQueueOpensScrolledToCurrentSongInLandscape() {
        assertLiveQueueOpensAtCurrentSong()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun liveQueueOpensScrolledToCurrentSongInPortrait() {
        assertLiveQueueOpensAtCurrentSong()
    }

    @Test fun emptyCachedQueueOpensLibraryAndLaterQueueChangesDoNotOpenPlayer() {
        prepareStartup(SavedPlayback())
        compose.setContent { MusicApp(model) {} }
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
        compose.runOnIdle { playbackState().value = playback }
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
        compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
    }

    @Test fun liveQueueOpensPlayerWithoutCachedSnapshotAndBackSurvivesRecreation() {
        prepareStartup(initialPlayback = playback)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MusicApp(model) {} }
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
        compose.runOnIdle { playbackState().value = playback.copy(track = queued, index = 1) }
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
    }

    @Test fun emptyLiveQueueTakesPrecedenceOverCachedQueue() {
        prepareStartup(SavedPlayback(queue = listOf(track)), PlaybackState(connected = true))
        compose.setContent { MusicApp(model) {} }
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
    }

    @Test fun cachedQueueFallsBackToLibraryIfPlaybackRestoresNoTracks() {
        prepareStartup(SavedPlayback(queue = listOf(track)))
        compose.setContent { MusicApp(model) {} }
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        compose.runOnIdle { playbackState().value = PlaybackState(connected = true) }
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
    }

    @Test fun settingsBackFallsBackToLibraryWhenPlayerTargetDisappears() {
        prepareStartup(initialPlayback = playback)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MusicApp(model) {} }
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.runOnIdle { playbackState().value = PlaybackState(connected = true) }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.runOnIdle { playbackState().value = playback }
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun settingsSystemBackFallsBackToLibraryAfterSigningInAgain() {
        prepareStartup(initialPlayback = playback)
        compose.setContent { MusicApp(model) {} }
        compose.onNodeWithContentDescription("Settings").performClick()
        val accounts = ReflectionHelpers.getField<MutableStateFlow<Account?>>(model.sessions, "mutableAccount")
        val account = accounts.value!!
        compose.runOnIdle {
            accounts.value = null
            playbackState().value = PlaybackState(connected = true)
        }
        compose.onNodeWithText("Sign in with passkey").assertIsDisplayed()
        compose.runOnIdle { accounts.value = account.copy(session = account.session.copy(token = "new-session")) }
        compose.onNodeWithText("Settings").assertIsDisplayed()
        pressBackWithoutLeavingApp()
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.runOnIdle { playbackState().value = playback }
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun systemBackKeepsSetupAndSignInOpen() {
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[AppUpdater::class.java].viewModelScope.cancel()
        }
        compose.setContent { MusicApp(model) {} }
        repeat(3) {
            pressBackWithoutLeavingApp()
            compose.onNodeWithText("Set up your server").assertIsDisplayed()
        }
        compose.runOnIdle {
            model.getApplication<MusicApplication>().serverConfig.set("https://music.example.com")
        }
        repeat(3) {
            compose.onNodeWithText("Sign in with passkey").assertIsDisplayed()
            pressBackWithoutLeavingApp()
            compose.onNodeWithText("Sign in with passkey").assertIsDisplayed()
        }
    }

    @Test fun landscapeLibrarySongSelectionOpensNowPlaying() {
        assertLibrarySongSelectionOpensNowPlaying()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun portraitLibrarySongSelectionOpensNowPlaying() {
        assertLibrarySongSelectionOpensNowPlaying()
    }

    @Test fun libraryUsesThirtyFiveSixtyFiveSplitAndKeepsPlaylistSelectionInline() {
        val library = ReflectionHelpers.getField<MutableState<LibraryState>>(model, "library\$delegate")
        compose.runOnIdle {
            library.value = LibraryState(
                library = Library(entries = listOf(
                    LibraryEntry("folder", "folder", "Favorites"),
                    LibraryEntry("playlist", "playlist", "Evening", parentId = "folder")),
                    playlists = listOf(LibraryPlaylist("playlist", "Evening playlist", 1))),
                tracks = TrackPage(files = listOf(track)))
        }
        var played = -1
        compose.setContent {
            MusicTheme {
                Box(Modifier.fillMaxSize().testTag("screen")) {
                    LibraryScreen(model, playback, { played = it }) { _, _ -> }
                }
            }
        }
        assertSplit("library-playlists-pane", "library-songs-pane", 0.35f)
        compose.onNodeWithText("First song").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(0, played) }
        compose.onNodeWithText("All Music").assertIsSelected()
        compose.onNodeWithText("Evening playlist").assertDoesNotExist()
        compose.onNodeWithText("Favorites").performClick()
        compose.runOnIdle { assertEquals(null, model.library.selectedId) }
        compose.onNodeWithText("All Music").assertIsSelected()
        compose.onNodeWithText("Favorites").assertIsNotSelected()
        compose.onNodeWithContentDescription("Collapse Favorites").assertIsDisplayed()
        compose.onNodeWithText("Evening playlist").performClick()
        compose.runOnIdle { assertEquals("playlist", model.library.selectedId) }
        compose.onNodeWithText("Evening playlist").assertIsSelected()
        compose.onNodeWithText("All Music").assertIsNotSelected()
        compose.onNodeWithText("Favorites").assertIsDisplayed()
        compose.onNodeWithTag("library-playlists-pane").assertIsDisplayed()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("All Music").performClick()
        compose.onNodeWithText("All Music").assertIsSelected()
        compose.onNodeWithText("Evening playlist").assertDoesNotExist()
        compose.runOnIdle { assertEquals(null, model.library.selectedId) }
    }

    @Test
    @Config(sdk = [28, 34], qualifiers = "w360dp-h800dp-port")
    fun browserOpensAtTheTopRatherThanLeavingAFractionalGap() {
        setNestedLibrary()
        compose.setContent { MusicTheme { LibraryBrowser(model) {} } }
        compose.onNodeWithText("Evening playlist").assertIsDisplayed()
        val sheet = compose.onNodeWithTag("library-browser-sheet").getUnclippedBoundsInRoot()
        val windowHeight = (ShadowDialog.getLatestDialog().window!!.decorView.height /
            compose.activity.resources.displayMetrics.density).dp
        assertTrue("Library browser should fill the window up to its top safe area: $sheet in $windowHeight",
            sheet.height >= windowHeight - 32.dp)
    }

    @Test
    @Config(sdk = [28, 34], qualifiers = "w360dp-h800dp-port")
    fun browserBackDismissesWithoutChangingTheSelectedPlaylist() {
        setNestedLibrary()
        var open by mutableStateOf(true)
        compose.setContent {
            MusicTheme { if (open) LibraryBrowser(model) { open = false } }
        }
        compose.onNodeWithText("Evening playlist").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("All Music").assertIsDisplayed().assertIsNotSelected()
        val dialog = ShadowDialog.getLatestDialog()
        compose.runOnUiThread { dialog.onBackPressed() }
        compose.waitUntil(5_000) { !open }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(open)
            assertEquals("playlist", model.library.selectedId)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun backFromPlaylistOpensLibraryBrowserAndKeepsTheSelection() {
        prepareStartup(initialPlayback = PlaybackState(connected = true))
        setNestedLibrary()
        compose.setContent { MusicApp(model) {} }
        compose.onNode(isDialog()).assertDoesNotExist()
        pressBackWithoutLeavingApp()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.onNode(hasText("Evening playlist") and hasAnyAncestor(isDialog())).assertIsDisplayed().assertIsSelected()
        compose.runOnIdle { assertEquals("playlist", model.library.selectedId) }
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertEquals("playlist", model.library.selectedId) }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun returningFromPrivatePlayerShowsPublicLibraryWithoutStoppingLivePlayback() {
        val privatePlayback = playback.copy(track = track.copy(isPrivate = true))
        prepareStartup(initialPlayback = privatePlayback)
        setNestedLibrary()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MusicApp(model) {} }
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
        compose.onNode(hasText("First song") and hasAnyAncestor(hasTestTag("library-tracks")))
            .performClick()
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        compose.runOnIdle { model.onAppStopped(); model.onAppStarted() }
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.runOnIdle { assertEquals(privatePlayback, playbackState().value) }
        compose.onNodeWithText("First song").performClick()
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun browserExpandsOnlyTheSelectedPathAndRestoresCollapsedBranches() {
        setNestedLibrary()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MusicTheme { LibraryBrowser(model) {} } }
        compose.onNodeWithText("Evening playlist").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("Other playlist").assertDoesNotExist()
        compose.onNodeWithText("Collection").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNodeWithText("Other").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithContentDescription("Collapse Collection").performClick()
        compose.onNodeWithText("Favorites").assertDoesNotExist()
        compose.onNodeWithText("Evening playlist").assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Collection").assertIsDisplayed()
        compose.onNodeWithText("Favorites").assertDoesNotExist()
        compose.onNodeWithText("All Music").assertIsDisplayed()
        compose.onNodeWithContentDescription("Expand Collection").performClick()
        compose.onNodeWithText("Favorites").assertIsDisplayed()
        compose.onNodeWithText("Evening playlist").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithContentDescription("Expand Other").performClick()
        compose.onNodeWithText("Other playlist").assertIsDisplayed().assertIsNotSelected()
        compose.onNodeWithContentDescription("Collapse Favorites").performClick()
        compose.onNodeWithText("Evening playlist").assertDoesNotExist()
        compose.onNodeWithText("Collection").assertIsDisplayed()
        compose.onNodeWithText("All Music").assertIsDisplayed()
        compose.onNodeWithContentDescription("Parent folder").assertDoesNotExist()
        compose.runOnIdle { assertEquals("playlist", model.library.selectedId) }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun selectingAnotherPlaylistExpandsItsPathAndHighlightsOnlyThatPlaylist() {
        setNestedLibrary()
        compose.setContent { MusicTheme { LibraryBrowser(model) {} } }
        compose.onNodeWithText("Evening playlist").assertIsSelected()
        compose.onNodeWithContentDescription("Expand Other").performClick()
        compose.onNodeWithText("Other playlist").performClick()
        compose.onNodeWithText("Other playlist").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("Other").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNodeWithText("Collection").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithText("Evening playlist").assertDoesNotExist()
        compose.onNodeWithText("All Music").assertIsNotSelected()
        compose.runOnIdle { assertEquals("other-playlist", model.library.selectedId) }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun browserDragDownDismissesFromNestedFolder() {
        setNestedLibrary()
        var open by mutableStateOf(true)
        compose.setContent {
            MusicTheme { if (open) LibraryBrowser(model) { open = false } }
        }
        compose.onNodeWithText("Evening playlist").assertIsDisplayed()
        compose.onNodeWithTag("library-browser-sheet").performTouchInput {
            swipe(percentOffset(0.5f, 0.02f), percentOffset(0.5f, 0.9f), durationMillis = 300)
        }
        compose.waitUntil(5_000) { !open }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertFalse(open) }
    }

    @Test
    @Config(qualifiers = "w320dp-h800dp-port")
    fun childDialogBackDoesNotNavigateTheBrowser() {
        setNestedLibrary()
        compose.setContent { MusicTheme { LibraryBrowser(model) {} } }
        compose.onNodeWithText("Evening playlist").assertIsDisplayed()
        compose.onNodeWithContentDescription("Create folder").performClick()
        compose.onNodeWithText("New folder").assertIsDisplayed()
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.onNodeWithText("New folder").assertDoesNotExist()
        compose.onNodeWithText("Evening playlist").assertIsDisplayed()
    }

    @Test fun landscapeBackPreservesExpandedFoldersAndPlaylistSelection() {
        setNestedLibrary()
        fun browserRow(title: String): SemanticsNodeInteraction {
            compose.onNodeWithTag("library-playlists-pane").performScrollToNode(hasText(title))
            return compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("library-playlists-pane")))
                .assertIsDisplayed()
        }
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[AppUpdater::class.java].viewModelScope.cancel()
            model.getApplication<MusicApplication>().serverConfig.set("https://music.example.com")
            ReflectionHelpers.getField<MutableStateFlow<Account?>>(model.sessions, "mutableAccount").value =
                Account("https://music.example.com", User(name = "Listener"),
                    Session("test-session", "2099-01-01T00:00:00Z"))
            ReflectionHelpers.getField<MutableStateFlow<PlaybackState>>(model.playback, "mutableState").value = playback
        }
        compose.setContent { MusicApp(model) {} }
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        browserRow("Evening playlist").assertIsSelected()

        compose.onNodeWithContentDescription("Search").performClick()
        pressBackWithoutLeavingApp()
        compose.onNodeWithText("Search your music").assertDoesNotExist()
        browserRow("Favorites")

        compose.onNodeWithText("First song").performClick()
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        pressBackWithoutLeavingApp()
        browserRow("Favorites")

        pressBackWithoutLeavingApp()
        browserRow("Collection")
        browserRow("Favorites")
        pressBackWithoutLeavingApp()
        browserRow("All Music")
        compose.onNodeWithContentDescription("Parent folder").assertDoesNotExist()
        browserRow("Evening playlist").assertIsSelected()
        compose.onNodeWithTag("library-playlists-pane").assertIsDisplayed()
        pressBackWithoutLeavingApp()
        compose.onNodeWithTag("library-playlists-pane").assertIsDisplayed()
        compose.runOnIdle { assertEquals("playlist", model.library.selectedId) }
    }

    @Test fun shortLibraryPanesScrollIndependently() {
        val library = ReflectionHelpers.getField<MutableState<LibraryState>>(model, "library\$delegate")
        compose.runOnIdle {
            library.value = LibraryState(
                library = Library(entries = List(20) { LibraryEntry("playlist-$it", "playlist", "Playlist $it") }),
                tracks = TrackPage(files = List(20) { Track("source", "$it.mp3", title = "Song $it") }))
        }
        compose.setContent {
            MusicTheme {
                Box(Modifier.height(150.dp)) { LibraryScreen(model, playback, {}) { _, _ -> } }
            }
        }
        compose.onNodeWithTag("library-playlists-pane").performScrollToNode(hasText("Playlist 19"))
        compose.onNodeWithText("Playlist 19").assertIsDisplayed()
        compose.onNodeWithText("Song 0").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("library-songs-pane")))
            .performScrollToNode(hasText("Song 19"))
        compose.onNodeWithText("Song 19").assertIsDisplayed()
        compose.onNodeWithText("Playlist 19").assertIsDisplayed()
    }

    @Test fun nowPlayingKeepsQueueBesideBothTabsAndControlsVisibleInShortViewport() {
        val metadata = ReflectionHelpers.getField<MutableState<SongMetadata?>>(model, "metadata\$delegate")
        compose.runOnIdle { metadata.value = SongMetadata(uslt = "Landscape lyrics") }
        compose.setContent {
            MusicTheme {
                Box(Modifier.height(200.dp).testTag("screen")) {
                    NowPlayingScreen(model, playback) { _, _ -> }
                }
            }
        }
        assertSplit("now-playing-pane", "now-playing-queue-pane", 0.65f)
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertCountEquals(2)
        compose.onNodeWithText("Player").assertIsSelected()
        compose.onNodeWithTag("landscape-player-artwork").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(1.dp)
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("now-playing-queue-pane")))
            .performScrollToNode(hasText("Second song"))
        compose.onNodeWithText("Second song").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
        compose.onNodeWithText("0:00").assertIsDisplayed()
        compose.onNodeWithText("1:00").assertIsDisplayed()
        compose.onNodeWithText("USLT Lyrics").performClick().assertIsSelected()
        compose.onNodeWithText("Landscape lyrics").assertIsDisplayed()
        compose.onNodeWithText("Second song").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Remove from queue").assertCountEquals(0)
        compose.onNodeWithContentDescription("Options for Second song").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Save file").assertIsDisplayed()
        listOf("Add to queue", "Move to playlist", "Remove from playlist").forEach {
            compose.onNodeWithText(it).assertDoesNotExist()
        }
        compose.onNodeWithText("Remove from queue").performScrollTo().assertIsDisplayed().performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.onNodeWithText("Player").performClick().assertIsSelected()
        compose.onNodeWithText("Second song").assertIsDisplayed()
    }

    @Test fun emptyLandscapePlayerStillShowsTheQueuePane() {
        compose.setContent { MusicTheme { NowPlayingScreen(model, PlaybackState()) { _, _ -> } } }
        compose.onNodeWithText("Choose a song from Library to start playing.").assertIsDisplayed()
        compose.onNodeWithText("Your queue is empty.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Play").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun albumArtFillsTheAvailableHeightAsTheLandscapePlayerResizes() {
        val height = mutableStateOf(460.dp)
        compose.setContent {
            MusicTheme {
                Box(Modifier.height(height.value)) { NowPlayingScreen(model, playback) { _, _ -> } }
            }
        }
        var previousHeight = 0.dp
        for (screenHeight in listOf(460.dp, 660.dp)) {
            compose.runOnIdle { height.value = screenHeight }
            val options = compose.onNodeWithContentDescription("Player display").getUnclippedBoundsInRoot()
            val artwork = compose.onNodeWithTag("landscape-player-artwork").assertIsDisplayed().getUnclippedBoundsInRoot()
            val rating = compose.onNode(hasContentDescription("Rating: 0 out of 5") and
                hasAnyAncestor(hasTestTag("now-playing-pane"))).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(artwork.top >= options.bottom && artwork.top <= options.bottom + 8.dp)
            assertEquals(rating.top.value, artwork.bottom.value, 1f)
            assertEquals(artwork.width, artwork.height)
            assertTrue(artwork.height > previousHeight)
            previousHeight = artwork.height
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun shortLandscapeLyricsKeepBothSourcesVisible() {
        val metadata = ReflectionHelpers.getField<MutableState<SongMetadata?>>(model, "metadata\$delegate")
        val preferUslt = mutableStateOf(false)
        compose.runOnIdle {
            metadata.value = SongMetadata(sylt = listOf(LyricLine(0.0, "Synchronized lyrics")),
                uslt = "Plain lyrics")
        }
        compose.setContent {
            MusicTheme {
                Box(Modifier.height(40.dp).testTag("screen")) {
                    Lyrics(model, playback, Modifier.fillMaxSize(), preferUslt.value)
                }
            }
        }
        fun assertLyricsVisible(text: String) {
            val screen = compose.onNodeWithTag("screen").getUnclippedBoundsInRoot()
            val lyrics = compose.onNodeWithText(text).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(lyrics.top >= screen.top)
            assertTrue(lyrics.bottom <= screen.bottom)
        }
        assertLyricsVisible("Synchronized lyrics")
        compose.runOnIdle {
            preferUslt.value = true
            Snapshot.sendApplyNotifications()
        }
        assertLyricsVisible("Plain lyrics")
    }

    @Test fun narrowCompactTransportKeepsTheSeekSliderVisible() {
        compose.setContent {
            MusicTheme {
                Box(Modifier.width(320.dp)) {
                    PlayerTransport(playback, {}, {}, {}, {}, {}, {}, compact = true)
                }
            }
        }
        compose.onNodeWithContentDescription("Playback position").assertIsDisplayed().assertWidthIsAtLeast(1.dp)
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        compose.onNodeWithText("0:00").assertIsDisplayed()
        compose.onNodeWithText("1:00").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun playedTrackMeetsThePositionMarkerInBothDirectionsAndTransportLayouts() {
        val state = mutableStateOf(playback)
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val compact = mutableStateOf(false)
        var accent = Color.Unspecified
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f),
                LocalLayoutDirection provides direction.value) {
                MusicTheme {
                    accent = MaterialTheme.colorScheme.primary
                    Box(Modifier.width(480.dp)) {
                        PlayerTransport(state.value, {}, {}, {}, {}, {}, {}, compact = compact.value)
                    }
                }
            }
        }
        for (layout in listOf(false, true)) {
            for (layoutDirection in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
                for (position in listOf(6_000L, 30_000L, 54_000L)) {
                    compose.runOnIdle {
                        compact.value = layout
                        direction.value = layoutDirection
                        state.value = playback.copy(position = position)
                    }
                    val bounds = compose.onNodeWithContentDescription("Playback position")
                        .fetchSemanticsNode().boundsInRoot
                    compose.runOnIdle {
                        val content = compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                        val image = content.drawToBitmap()
                        try {
                            val color = accent.toArgb()
                            val markerPixels = (bounds.left.toInt() until bounds.right.toInt()).filter { x ->
                                image.getPixel(x, (bounds.center.y - 12f).toInt()) == color
                            }
                            assertTrue("Expected a position marker", markerPixels.isNotEmpty())
                            val markerCenter = markerPixels.average().toInt()
                            val playedStart = if (layoutDirection == LayoutDirection.Ltr)
                                markerCenter - 8 else markerCenter + 8
                            for (x in minOf(playedStart, markerCenter)..maxOf(playedStart, markerCenter)) {
                                val pixel = image.getPixel(x, bounds.center.y.toInt())
                                // Allow small native-canvas color rounding differences.
                                assertTrue("Gap before marker at $position, $layoutDirection, compact=$layout, x=$x, " +
                                    "bounds=$bounds, marker=$markerCenter, expected=$color, actual=$pixel",
                                    listOf(24, 16, 8, 0).all { shift ->
                                        kotlin.math.abs((color shr shift and 255) - (pixel shr shift and 255)) <= 4
                                    })
                            }
                        } finally {
                            image.recycle()
                        }
                    }
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port")
    fun portraitLibraryStillUsesTheModalBrowser() {
        compose.setContent {
            MusicTheme { LibraryScreen(model, playback, {}) { _, _ -> } }
        }
        compose.onNodeWithTag("library-playlists-pane").assertDoesNotExist()
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithText("All Music").assertDoesNotExist()
    }

    @Test fun rotatingFromQueueRestoresAValidPlayerTabAndPreservesLyricsSelection() {
        val orientation = mutableStateOf(Configuration.ORIENTATION_PORTRAIT)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { this.orientation = orientation.value }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                MusicTheme { NowPlayingScreen(model, playback) { _, _ -> } }
            }
        }
        compose.onNodeWithText("Queue").performClick().assertIsSelected()
        compose.runOnIdle {
            orientation.value = Configuration.ORIENTATION_LANDSCAPE
            Snapshot.sendApplyNotifications()
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Player").assertIsSelected()
        compose.onNodeWithTag("now-playing-queue-pane").assertIsDisplayed()
        compose.onNodeWithText("Lyrics").performClick().assertIsSelected()
        compose.runOnIdle {
            orientation.value = Configuration.ORIENTATION_PORTRAIT
            Snapshot.sendApplyNotifications()
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Lyrics").assertIsSelected()
        compose.onNodeWithText("Queue").assertHasClickAction()
        compose.onNodeWithTag("now-playing-queue-pane").assertDoesNotExist()
    }

    private fun playbackState(): MutableStateFlow<PlaybackState> =
        ReflectionHelpers.getField(model.playback, "mutableState")

    private fun prepareStartup(saved: SavedPlayback? = null, initialPlayback: PlaybackState = PlaybackState()) {
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[AppUpdater::class.java].viewModelScope.cancel()
            val account = Account("https://music.example.com", User(id = "listener", name = "Listener"),
                Session("test-session", "2099-01-01T00:00:00Z"))
            model.getApplication<MusicApplication>().serverConfig.set(account.origin)
            model.sessions.playback.setAccount(account)
            saved?.let { model.sessions.playback.savePlayback(account, it) }
            ReflectionHelpers.getField<MutableStateFlow<Account?>>(model.sessions, "mutableAccount").value = account
            playbackState().value = initialPlayback
        }
    }

    private fun assertCachedQueueOpensPlayer() {
        val saved = SavedPlayback(queue = List(130) {
            track.copy(name = "$it.mp3", title = "Song $it", streamUrl = "/api/files/$it.mp3")
        }, index = 87, position = 42_000)
        prepareStartup(saved)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MusicApp(model) {} }
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        compose.runOnIdle {
            playbackState().value = playback.copy(track = saved.queue[saved.index], queue = saved.queue,
                index = saved.index, position = saved.position)
        }
        assertInitialQueueTab()
        compose.onNodeWithText("Page 2 / 3").assertIsDisplayed()
        compose.onNodeWithTag("queue-row-87").assertIsDisplayed()
        compose.onNode(hasText("Song 87") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertIsDisplayed()
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        compose.onNodeWithTag("queue-row-87").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.runOnIdle { playbackState().value = playbackState().value.copy(position = 43_000) }
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
    }

    private fun assertInitialQueueTab() {
        compose.onNodeWithText("Player").assertIsSelected()
        val landscape = compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (!landscape) {
            compose.onNodeWithText("Queue").performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText("Queue").assertIsSelected()
        }
    }

    private fun assertLiveQueueOpensAtCurrentSong() {
        compose.mainClock.autoAdvance = false
        val tracks = List(130) { track.copy(name = "$it.mp3", title = "Song $it") }
        val live = playback.copy(track = tracks[87], queue = tracks, index = 87,
            playing = true, position = 42_000)
        prepareStartup(initialPlayback = live)
        compose.setContent { MusicApp(model) {} }
        compose.mainClock.advanceTimeBy(500)
        assertInitialQueueTab()
        compose.onNodeWithText("Page 2 / 3").assertIsDisplayed()
        compose.onNodeWithTag("queue-row-87").assertIsDisplayed()
        compose.runOnIdle { assertEquals(live, playbackState().value) }
    }

    private fun assertLibrarySongSelectionOpensNowPlaying() {
        val state = ReflectionHelpers.getField<MutableStateFlow<PlaybackState>>(model.playback, "mutableState")
        val library = ReflectionHelpers.getField<MutableState<LibraryState>>(model, "library\$delegate")
        var notificationRequests = 0
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[AppUpdater::class.java].viewModelScope.cancel()
            model.getApplication<MusicApplication>().serverConfig.set("https://music.example.com")
            ReflectionHelpers.getField<MutableStateFlow<Account?>>(model.sessions, "mutableAccount").value =
                Account("https://music.example.com", User(name = "Listener"),
                    Session("test-session", "2099-01-01T00:00:00Z"))
            library.value = LibraryState(tracks = TrackPage(files = listOf(track, queued)))
            state.value = PlaybackState(connected = true)
        }
        compose.setContent { MusicApp(model) { notificationRequests++ } }
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-top-bar").assertDoesNotExist()

        listOf(track, queued, queued).forEachIndexed { selection, selected ->
            compose.onNode(hasText(selected.displayTitle) and hasAnyAncestor(hasTestTag("library-tracks")))
                .performClick()
            compose.runOnIdle {
                state.value = playback.copy(track = selected, index = if (selected == track) 0 else 1)
            }
            compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
            compose.onNodeWithText("Player").assertIsSelected()
            compose.onNode(hasText(selected.displayTitle) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
            compose.runOnIdle { assertEquals(selection + 1, notificationRequests) }
            if (selection == 0) compose.onNodeWithContentDescription("Back").performClick()
            else compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("TRACKS").assertIsDisplayed()
            compose.onNodeWithTag("now-playing-top-bar").assertDoesNotExist()
            compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
        }

        compose.runOnIdle { state.value = playback }
        compose.onNodeWithText("TRACKS").assertIsDisplayed()
        compose.onNodeWithTag("now-playing-top-bar").assertDoesNotExist()
    }

    private fun assertAppNavigationWithoutBottomBar() {
        val state = ReflectionHelpers.getField<MutableStateFlow<PlaybackState>>(model.playback, "mutableState")
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[AppUpdater::class.java].viewModelScope.cancel()
            model.getApplication<MusicApplication>().serverConfig.set("https://music.example.com")
            ReflectionHelpers.getField<MutableStateFlow<Account?>>(model.sessions, "mutableAccount").value =
                Account("https://music.example.com", User(name = "Listener"),
                    Session("test-session", "2099-01-01T00:00:00Z"))
        }
        compose.setContent { MusicApp(model) {} }
        fun assertNoBottomNavigation() {
            compose.onNodeWithContentDescription("Library").assertDoesNotExist()
            compose.onNodeWithContentDescription("Now Playing").assertDoesNotExist()
            compose.onNodeWithText("Now Playing").assertDoesNotExist()
        }
        fun assertLibrary() {
            compose.onNodeWithText("TRACKS").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").assertDoesNotExist()
            compose.onNodeWithTag("now-playing-top-bar").assertDoesNotExist()
            assertNoBottomNavigation()
        }
        fun assertNowPlayingTopBar() {
            val topBar = compose.onNodeWithTag("now-playing-top-bar").assertIsDisplayed().getUnclippedBoundsInRoot()
            val pane = compose.onNodeWithTag("now-playing-pane").assertIsDisplayed().getUnclippedBoundsInRoot()
            compose.onNodeWithText("NOW PLAYING").assertIsDisplayed()
                .assert(hasAnyAncestor(hasTestTag("now-playing-top-bar")))
            compose.onNode(hasText("First song") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                .assertIsDisplayed().assert(hasAnyAncestor(hasTestTag("now-playing-top-bar")))
            compose.onAllNodesWithContentDescription("More song actions").assertCountEquals(1)
            compose.onNodeWithContentDescription("More song actions").assertIsDisplayed()
                .assert(hasAnyAncestor(hasTestTag("now-playing-top-bar")))
            listOf("Back", "Refresh", "Settings").forEach {
                compose.onNodeWithContentDescription(it).assertIsDisplayed().assertHasClickAction()
                    .assert(hasAnyAncestor(hasTestTag("now-playing-top-bar")))
            }
            compose.onNodeWithText("ssMusic").assertDoesNotExist()
            compose.onNodeWithText("Listener's Music").assertDoesNotExist()
            assertEquals(topBar.bottom, pane.top)
            val playerTab = compose.onNode(hasText("Player") and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).getUnclippedBoundsInRoot()
            assertEquals(pane.top, playerTab.top)
        }
        assertLibrary()
        repeat(3) {
            pressBackWithoutLeavingApp()
            assertLibrary()
        }
        compose.onNodeWithContentDescription("Playback position").assertDoesNotExist()
        compose.runOnIdle { state.value = playback }
        compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
        assertLibrary()
        repeat(3) {
            pressBackWithoutLeavingApp()
            assertLibrary()
            compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
        }
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithText("Search your music").performTextInput("First")
        pressBackWithoutLeavingApp()
        compose.onNodeWithText("Search your music").assertDoesNotExist()
        compose.runOnIdle { assertEquals("", model.library.search) }
        pressBackWithoutLeavingApp()
        assertLibrary()
        compose.onNodeWithText("First song").performClick()
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        assertInitialQueueTab()
        assertNowPlayingTopBar()
        assertNoBottomNavigation()
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
        compose.onNodeWithTag("now-playing-top-bar").assertDoesNotExist()
        compose.onNodeWithText("ssMusic").assertIsDisplayed()
        compose.onNodeWithText("Listener's Music").assertIsDisplayed()
        assertNoBottomNavigation()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        assertNowPlayingTopBar()
        compose.onNodeWithContentDescription("Back").performClick()
        assertLibrary()
        compose.onNodeWithText("First song").performClick()
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithTag("now-playing-pane").assertDoesNotExist()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("now-playing-pane").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertLibrary()
        compose.onNodeWithText("First song").assertIsDisplayed()
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        assertLibrary()
        compose.onNodeWithContentDescription("Settings").performClick()
        pressBackWithoutLeavingApp()
        assertLibrary()
        repeat(3) {
            pressBackWithoutLeavingApp()
            assertLibrary()
        }
    }

    private fun pressBackWithoutLeavingApp() {
        compose.runOnIdle {
            assertTrue("Back must be handled inside the app",
                compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
            compose.activity.onBackPressedDispatcher.onBackPressed()
            assertFalse(compose.activity.isFinishing)
        }
    }

    private fun setNestedLibrary() {
        compose.runOnUiThread {
            ReflectionHelpers.getField<MutableState<LibraryState>>(model, "library\$delegate").value =
                LibraryState(selectedId = "playlist", library = Library(
                    entries = listOf(
                        LibraryEntry("parent", "folder", "Collection"),
                        LibraryEntry("child", "folder", "Favorites", parentId = "parent"),
                        LibraryEntry("playlist", "playlist", "Evening playlist", parentId = "child"),
                        LibraryEntry("other", "folder", "Other"),
                        LibraryEntry("other-playlist", "playlist", "Other playlist", parentId = "other")),
                    playlists = listOf(LibraryPlaylist("playlist", "Evening playlist", 1))),
                    tracks = TrackPage(files = listOf(track)))
        }
    }

    private fun assertSplit(leftTag: String, rightTag: String, leftFraction: Float) {
        val screen = compose.onNodeWithTag("screen").getUnclippedBoundsInRoot()
        val left = compose.onNodeWithTag(leftTag).getUnclippedBoundsInRoot()
        val right = compose.onNodeWithTag(rightTag).getUnclippedBoundsInRoot()
        assertEquals(screen.width.value * leftFraction, left.width.value, 1f)
        assertEquals(screen.width.value * (1f - leftFraction), right.width.value, 1f)
        assertEquals(left.right.value, right.left.value, 1f)
        assertEquals(left.top, right.top)
        assertEquals(left.height, right.height)
        assertTrue(left.height.value > 0f)
    }
}
