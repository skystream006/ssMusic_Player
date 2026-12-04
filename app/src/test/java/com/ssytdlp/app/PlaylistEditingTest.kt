package com.ssytdlp.app

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.ssytdlp.app.core.*
import java.security.Provider
import java.security.Security
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp")
class PlaylistEditingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val provider = object : Provider("PlaylistEditingKeyStore", 1.0, "Empty test session keystore") {}
    private val models = ViewModelStore()
    private lateinit var application: MusicApplication
    private lateinit var model: MusicViewModel
    private val requests = CopyOnWriteArrayList<Request>()
    private val owner = User("owner")
    private val entry = LibraryEntry("playlist /?#", "playlist", "Playlist")
    private val job = Job("job /?#", playlistTitle = "Playlist", status = "completed",
        initiatedBy = owner, privateFiles = emptyList())
    private val playlist = LibraryPlaylist(entry.id, "Playlist", songCount = 2, jobId = job.id,
        initiatedBy = owner, contributors = listOf(User("contributor")))
    private val folders = listOf(LibraryEntry("parent", "folder", "Collection"),
        LibraryEntry("child", "folder", "Favorites", parentId = "parent"))
    private val catalog = AtomicReference(Library(version = 7, songCount = 2,
        entries = listOf(entry) + folders, playlists = listOf(playlist), jobs = listOf(job)))
    private val titlePath = "/api/jobs/job%20%2F%3F%23/title"
    private val privacyPath = "/api/library/playlists/playlist%20%2F%3F%23/privacy"
    private val filesPath = "/api/jobs/job%20%2F%3F%23/files"
    private val account get() =
        ReflectionHelpers.getField<MutableStateFlow<Account?>>(application.sessions, "mutableAccount")
    private val state get() =
        ReflectionHelpers.getField<MutableState<LibraryState>>(model, "library\$delegate")
    private var contentSet = false

    @Before fun setup() {
        provider.put("KeyStore.AndroidKeyStore", Security.getProvider("SUN").getService("KeyStore", "JKS").className)
        Security.addProvider(provider)
        val context = ApplicationProvider.getApplicationContext<Application>()
        listOf("private_session", "playback", "settings").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        application = MusicApplication()
        ReflectionHelpers.callInstanceMethod<Unit>(application, "attach", ClassParameter.from(Context::class.java, context))
        application.onCreate()
    }

    @After fun cleanup() {
        compose.runOnUiThread { models.clear() }
        Security.removeProvider(provider.name)
    }

    @Test fun requestIterationUsesASnapshotWhileAnotherThreadRecordsARequest() {
        val first = Request.Builder().url("https://music.example/first").build()
        val second = Request.Builder().url("https://music.example/second").build()
        requests.add(first)
        val iterator = requests.iterator()
        val writer = Thread { requests.add(second) }
        writer.start()
        writer.join()

        assertEquals(listOf(first), iterator.asSequence().toList())
        assertEquals(listOf(first, second), requests.toList())
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun lockedFolderPromptsForPinRetriesErrorsAndExpandsAfterUnlock() {
        val locked = folders.first().copy(isPrivate = true, locked = true)
        catalog.set(catalog.get().copy(entries = listOf(entry, locked, folders.last())))
        val attempts = AtomicInteger()
        startModel { request ->
            if (request.url.encodedPath == "/api/library/folders/parent/unlock") {
                if (attempts.incrementAndGet() == 1) 403 to """{"error":"Incorrect folder PIN."}"""
                else {
                    val updated = catalog.get().copy(entries = listOf(entry, locked.copy(locked = false), folders.last()))
                    catalog.set(updated)
                    200 to ApiJson.encodeToString(updated)
                }
            } else null
        }
        lateinit var browsing: LibraryBrowsingState
        var dismissed = false
        compose.setContent { MusicTheme {
            browsing = rememberLibraryBrowsingState(model.library)
            LibraryBrowser(model, browsing) { dismissed = true }
            FolderAccessEditor(model)
        } }
        compose.onNodeWithText("Favorites").assertDoesNotExist()
        compose.onNodeWithText("Collection").performClick()
        assertFalse("parent" in browsing.expandedFolders)
        compose.onNodeWithText("Unlock").assertIsNotEnabled()
        compose.onNodeWithText("PIN").performTextInput("12345")
        compose.onNodeWithText("Unlock").assertIsNotEnabled()
        compose.onNodeWithText("PIN").performTextReplacement("123456")
        compose.onNodeWithText("Unlock").performClick()
        waitFor { !model.busy }
        compose.onNodeWithText("Incorrect folder PIN.").assertIsDisplayed()
        compose.onNodeWithText("Unlock").performClick()
        waitFor { !model.busy && model.folderAccessTarget == null }
        assertTrue("parent" in browsing.expandedFolders)
        compose.onNodeWithText("Favorites").assertIsDisplayed()
        assertNull(model.library.selectedId)
        assertFalse(dismissed)
        assertTrue(requests.filter { it.url.encodedPath == "/api/library/tracks" }
            .all { it.url.queryParameter("entryId") == null })
        assertEquals(2, attempts.get())
        val sent = requests.filter { it.method == "POST" }
        assertTrue(sent.all { body(it) == json("pin" to "123456") })
    }

    @Test fun folderRowTapsToggleChildrenWithoutChangingSelectionOrDismissingBrowser() {
        startModel()
        compose.runOnUiThread { state.value = model.library.copy(selectedId = entry.id) }
        var dismissed = false
        compose.setContent { MusicTheme { LibraryBrowser(model) { dismissed = true } } }
        compose.onNodeWithText("Playlist").assertIsSelected()
        compose.onNodeWithText("Favorites").assertDoesNotExist()
        compose.onNodeWithText("Collection").performClick()
        compose.onNodeWithText("Favorites").assertIsDisplayed()
        compose.onNodeWithContentDescription("Collapse Collection").assertIsDisplayed()
        compose.onNodeWithText("Collection").performClick()
        compose.onNodeWithText("Favorites").assertDoesNotExist()
        compose.onNodeWithContentDescription("Expand Collection").assertIsDisplayed()
        compose.onNodeWithText("Playlist").assertIsSelected()
        assertEquals(entry.id, model.library.selectedId)
        assertFalse(dismissed)
        assertTrue(requests.isEmpty())
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun expandedFolderMenuCreatesSubfoldersAtThatLocation() {
        startModel { request ->
            if (request.url.encodedPath == "/api/library/entries") 200 to ApiJson.encodeToString(catalog.get())
            else null
        }
        compose.setContent { MusicTheme {
            LibraryBrowser(model) {}
            FolderAccessEditor(model)
        } }
        compose.onNodeWithContentDescription("Expand Collection").performClick()
        compose.onNodeWithContentDescription("Options for Favorites").performClick()
        compose.onNodeWithText("Create folder").performClick()
        compose.onNodeWithText("Folder name").performTextInput("Nested")
        compose.onNodeWithText("Save folder").performClick()
        waitFor { !model.busy && model.folderAccessTarget == null }
        val payload = body(requests.single { it.method == "POST" })
        assertEquals("create-folder", payload.getValue("action").jsonPrimitive.content)
        assertEquals("child", payload.getValue("parentId").jsonPrimitive.content)
        assertEquals("Nested", payload.getValue("name").jsonPrimitive.content)
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun expandedFolderMenuKeepsFolderWideMusicAvailable() {
        startModel()
        var dismissed = false
        compose.setContent { MusicTheme { LibraryBrowser(model) { dismissed = true } } }
        compose.onNodeWithContentDescription("Expand Collection").performClick()
        compose.onNodeWithContentDescription("Options for Collection").performClick()
        compose.onNodeWithText("All music in this folder").performClick()
        waitFor { !model.library.loading }
        compose.onNodeWithText("Collection").assertIsSelected()
        compose.onNodeWithText("Favorites").assertIsDisplayed()
        assertTrue(dismissed)
        assertEquals("parent", model.library.selectedId)
        assertTrue(requests.none { it.method != "GET" })
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun newPinFolderValidatesConfirmationAndSendsPrivateWithoutSavingPinInCatalog() {
        startModel { request ->
            if (request.url.encodedPath == "/api/library/entries") 200 to ApiJson.encodeToString(catalog.get())
            else null
        }
        compose.runOnUiThread { model.openFolderAccess(parentId = "parent") }
        compose.setContent { MusicTheme { FolderAccessEditor(model) } }
        compose.onNodeWithText("Folder name").performTextInput("Hidden folder")
        compose.onNodeWithTag("folder-pin-required").performClick()
        compose.onNodeWithText("PIN", substring = false).performTextInput("123456")
        compose.onNodeWithText("Confirm PIN").performTextInput("654321")
        compose.onNodeWithText("Save folder").assertIsNotEnabled()
        compose.onNodeWithText("Confirm PIN").performTextReplacement("123456")
        compose.onNodeWithText("Save folder").performClick()
        waitFor { !model.busy && model.folderAccessTarget == null }
        val payload = body(requests.single { it.method == "POST" })
        assertEquals("create-folder", payload.getValue("action").jsonPrimitive.content)
        assertEquals("parent", payload.getValue("parentId").jsonPrimitive.content)
        assertEquals("Hidden folder", payload.getValue("name").jsonPrimitive.content)
        assertEquals(true, payload.getValue("private").jsonPrimitive.boolean)
        assertEquals("123456", payload.getValue("pin").jsonPrimitive.content)
    }

    @Test fun relockingClearsDeliveredLibraryEvenWhenTheServerResponseIsLost() {
        val unlocked = folders.first().copy(isPrivate = true)
        catalog.set(catalog.get().copy(entries = listOf(entry, unlocked)))
        startModel { request ->
            if (request.url.encodedPath == "/api/library/folders/parent/unlock")
                503 to """{"error":"Connection interrupted"}""" else null
        }
        compose.runOnUiThread {
            state.value = model.library.withAllTracks(TrackPage(files = reorderSongs()))
            model.lockFolder(unlocked)
        }
        waitFor { !model.busy }
        assertTrue(model.library.tracks.files.isEmpty())
        assertTrue(model.library.ratings.isEmpty())
        assertTrue(model.library.library.entries.isEmpty())
        assertTrue(application.sessions.libraryAccess.value > 0)
        assertEquals("DELETE", requests.single().method)
        assertEquals("Connection interrupted", model.notice)
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun newTertiaryOnlyFolderDoesNotRequirePinOrAddressDiscovery() {
        startModel { request ->
            if (request.url.encodedPath == "/api/library/entries") 200 to ApiJson.encodeToString(catalog.get())
            else null
        }
        compose.runOnUiThread { model.openFolderAccess(parentId = "parent") }
        compose.setContent { MusicTheme { FolderAccessEditor(model) } }
        compose.onNodeWithText("Folder name").performTextInput("LAN collection")
        compose.onNodeWithTag("folder-tertiary").performScrollTo().performClick()
        compose.onNodeWithTag("folder-pin-required").assertIsOff()
        compose.onNodeWithText("PIN", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Save folder").assertIsEnabled().performClick()
        waitFor { !model.busy && model.folderAccessTarget == null }
        val payload = body(requests.single { it.method == "POST" })
        assertEquals("create-folder", payload.getValue("action").jsonPrimitive.content)
        assertEquals("parent", payload.getValue("parentId").jsonPrimitive.content)
        assertEquals(7, payload.getValue("version").jsonPrimitive.int)
        assertTrue(payload.getValue("tertiaryOnly").jsonPrimitive.boolean)
        assertFalse(payload.getValue("private").jsonPrimitive.boolean)
        assertFalse(payload.containsKey("pin"))
        assertTrue(model.notice.orEmpty().contains("tertiary address"))
        assertTrue(application.sessions.libraryAccess.value > 0)
        assertTrue(requests.none { it.url.encodedPath.contains("/api/auth/") })
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun enablingFolderTertiaryAccessAcceptsHiddenDescendantsAndClearsDeliveredMedia() {
        startModel { request ->
            if (request.url.encodedPath == "/api/library/entries") {
                catalog.set(catalog.get().copy(entries = listOf(entry)))
                200 to ApiJson.encodeToString(catalog.get())
            } else null
        }
        compose.runOnUiThread {
            state.value = model.library.copy(selectedId = "parent").withAllTracks(TrackPage(files = reorderSongs()))
            model.openFolderAccess(folders.first())
        }
        compose.setContent { MusicTheme { FolderAccessEditor(model) } }
        compose.onNodeWithTag("folder-tertiary").performScrollTo().performClick()
        compose.onNodeWithText("Save folder").performClick()
        waitFor { !model.busy && model.folderAccessTarget == null && !model.library.loading }
        val payload = body(requests.single { it.method == "POST" })
        assertTrue(payload.getValue("tertiaryOnly").jsonPrimitive.boolean)
        assertEquals("parent", payload.getValue("id").jsonPrimitive.content)
        assertFalse(model.library.library.entries.any { it.id == "parent" || it.id == "child" })
        assertNull(model.library.selectedId)
        assertTrue(model.library.ratings.isEmpty())
        assertTrue(application.sessions.libraryAccess.value > 0)
        assertTrue(model.notice.orEmpty().contains("tertiary address"))
        assertNull(model.folderAccessError)
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun existingTertiaryFolderCanRemovePinWithoutRemovingTertiaryRestrictionAndCanDisableRestriction() {
        val folder = folders.first().copy(isPrivate = true, tertiaryOnly = true)
        catalog.set(catalog.get().copy(entries = listOf(entry, folder)))
        startModel { request ->
            if (request.url.encodedPath == "/api/library/entries") 200 to ApiJson.encodeToString(catalog.get())
            else null
        }
        compose.runOnUiThread { model.openFolderAccess(folder) }
        compose.setContent { MusicTheme { FolderAccessEditor(model) } }
        compose.onNodeWithTag("folder-tertiary").assertIsOn().assertIsEnabled()
        compose.onNodeWithTag("folder-pin-required").performScrollTo().performClick()
        compose.onNodeWithTag("folder-tertiary").assertIsOn().assertIsEnabled()
        compose.onNodeWithText("Save folder").performClick()
        waitFor { !model.busy && model.folderAccessTarget == null }
        var payload = body(requests.single { it.method == "POST" })
        assertFalse(payload.getValue("private").jsonPrimitive.boolean)
        assertFalse(payload.containsKey("tertiaryOnly"))

        requests.clear()
        compose.runOnUiThread { model.openFolderAccess(folder.copy(isPrivate = false)) }
        compose.onNodeWithTag("folder-tertiary").performScrollTo().performClick()
        compose.onNodeWithText("Save folder").performClick()
        waitFor { !model.busy && model.folderAccessTarget == null }
        payload = body(requests.single { it.method == "POST" })
        assertFalse(payload.getValue("tertiaryOnly").jsonPrimitive.boolean)
        assertFalse(payload.containsKey("pin"))
    }

    @Test fun rejectedFolderTertiaryChangeKeepsEditorErrorAndRevokesDeliveredMedia() {
        startModel { request ->
            if (request.url.encodedPath == "/api/library/entries")
                400 to """{"error":"Tertiary Access Only requires a configured tertiary address."}"""
            else null
        }
        compose.runOnUiThread {
            state.value = model.library.withAllTracks(TrackPage(files = reorderSongs()))
            model.openFolderAccess(folders.first())
            model.saveFolderAccess("Collection", false, "", tertiaryOnly = true)
        }
        waitFor { !model.busy }
        assertNotNull(model.folderAccessTarget)
        assertEquals("Tertiary Access Only requires a configured tertiary address.", model.folderAccessError)
        assertTrue(model.library.tracks.files.isEmpty())
        assertTrue(model.library.library.entries.isEmpty())
        assertTrue(application.sessions.libraryAccess.value > 0)
        assertEquals(1, requests.count { it.method == "POST" })
    }

    @Test fun tertiaryOnlyPrivacyNeedsNoAddressSetupAndAcceptsAHiddenPlaylistAfterSaving() {
        startModel { request ->
            when (request.url.encodedPath) {
                privacyPath -> {
                    val updated = catalog.get().copy(entries = folders, playlists = emptyList(), jobs = emptyList())
                    catalog.set(updated)
                    200 to ApiJson.encodeToString(updated)
                }
                else -> null
            }
        }
        compose.runOnUiThread {
            model.savePlaylist(entry.id, playlist.playlistTitle, true, null, tertiaryOnly = true)
        }
        waitFor { !model.busy }
        assertNull(model.playlistSaveResult?.error)
        assertEquals(json("private" to true, "tertiaryOnly" to true),
            body(requests.single { it.url.encodedPath == privacyPath }))
        assertFalse(model.library.library.entries.any { it.id == entry.id })
        assertTrue(model.notice.orEmpty().contains("tertiary address"))
        assertTrue(requests.none { it.url.encodedPath.contains("/api/auth/") })
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun tertiaryControlSavesFromThePlaylistEditorWithoutAnyAddressDiscovery() {
        startModel()
        openEdit()
        compose.onNodeWithTag("playlist-private").performClick()
        compose.onNodeWithTag("playlist-tertiary").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("Load server addresses").assertDoesNotExist()
        save()
        assertNull(model.playlistSaveResult?.error)
        assertEquals(json("private" to true, "tertiaryOnly" to true),
            body(requests.single { it.url.encodedPath == privacyPath }))
        assertTrue(requests.none { it.url.encodedPath.contains("/api/auth/") })
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun selectingALockedFolderPromptsAndSelectsTheFolderAfterUnlock() {
        val locked = folders.first().copy(isPrivate = true, locked = true)
        catalog.set(catalog.get().copy(entries = listOf(entry, locked)))
        startModel(user = User("admin", role = "admin")) { request ->
            if (request.url.encodedPath == "/api/library/folders/parent/unlock") {
                val updated = catalog.get().copy(entries = listOf(entry, locked.copy(locked = false)))
                catalog.set(updated)
                200 to ApiJson.encodeToString(updated)
            } else null
        }
        compose.setContent { MusicTheme { FolderAccessEditor(model) } }
        compose.runOnUiThread { model.selectLibrary(locked.id) }
        assertTrue(requests.isEmpty())
        compose.onNodeWithText("Unlock folder").assertIsDisplayed()
        compose.onNodeWithText("PIN").performTextInput("123456")
        compose.onNodeWithText("Unlock").performClick()
        waitFor { !model.busy && !model.library.loading }
        assertNull(model.folderAccessTarget)
        assertEquals(locked.id, model.library.selectedId)
        assertEquals(locked.id, requests.last().url.queryParameter("entryId"))
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun newPlaylistButtonCreatesAnEmptyPlaylistAndSelectsIt() {
        startModel()
        var dismissed = false
        compose.setContent { MusicTheme { LibraryBrowser(model) { dismissed = true } } }
        val folder = compose.onNodeWithContentDescription("Create folder").getUnclippedBoundsInRoot()
        val add = compose.onNodeWithContentDescription("New playlist").getUnclippedBoundsInRoot()
        assertEquals(folder.top, add.top)
        assertTrue(add.left >= folder.right)
        compose.onNodeWithContentDescription("New playlist").performClick()
        compose.onNodeWithText("Create").assertIsNotEnabled()
        compose.onNodeWithText("Playlist name").performTextInput("  New collection  ")
        compose.onNodeWithText("Create").performClick()
        waitFor { !model.busy && !model.library.loading }
        compose.waitForIdle()
        assertTrue(dismissed)
        assertEquals("created-playlist", model.library.selectedId)
        assertEquals("", model.library.search)
        assertEquals(1, model.library.page)
        assertTrue(model.library.tracks.files.isEmpty())
        val created = model.library.library.playlists.single { it.id == "created-playlist" }
        assertEquals("New collection", created.playlistTitle)
        assertEquals(0, created.songCount)
        assertNull(model.library.library.entries.single { it.id == created.id }.parentId)
        compose.onNodeWithText("New collection").assertIsDisplayed()
        compose.onNodeWithText("Playlist name").assertDoesNotExist()
        val post = requests.single { it.method == "POST" }
        assertEquals("/api/library/playlists", post.url.encodedPath)
        assertEquals(json("playlistTitle" to "New collection"), body(post))
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun newPlaylistFromAnExpandedFolderSelectsTheNewRootPlaylist() {
        startModel()
        lateinit var browsing: LibraryBrowsingState
        compose.setContent { MusicTheme {
            browsing = rememberLibraryBrowsingState(model.library)
            LibraryBrowser(model, browsing) {}
        } }
        compose.onNodeWithContentDescription("Expand Collection").performClick()
        assertTrue("parent" in browsing.expandedFolders)
        compose.onNodeWithContentDescription("New playlist").performClick()
        compose.onNodeWithText("Playlist name").performTextInput("New collection")
        compose.onNodeWithText("Create").performClick()
        waitFor { !model.busy && !model.library.loading }
        compose.waitForIdle()
        assertTrue(browsing.expandedFolders.isEmpty())
        compose.onNodeWithText("New collection").assertIsDisplayed()
        assertEquals("created-playlist", model.library.selectedId)
        assertEquals(1, requests.count { it.method == "POST" })
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun newPlaylistNameIsRequiredLimitedAndCanBeCancelled() {
        startModel()
        compose.setContent { MusicTheme { LibraryBrowser(model) {} } }
        compose.onNodeWithContentDescription("New playlist").performClick()
        compose.onNodeWithText("Playlist name").performTextInput("   ")
        compose.onNodeWithText("Create").assertIsNotEnabled()
        compose.onNodeWithText("Playlist name").performTextReplacement("x".repeat(201))
        compose.onNodeWithText("Playlist name").assertTextContains("x".repeat(200))
        compose.onNodeWithText("Create").assertIsEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Playlist name").assertDoesNotExist()
        assertTrue(requests.isEmpty())
    }

    @Test fun playlistCreationRejectsInvalidTitlesBeforeRequesting() {
        startModel()
        for (title in listOf("", "   ", "x".repeat(201), "Invalid\nname", "Invalid\u007fname")) {
            compose.runOnUiThread { model.createPlaylist(title) }
            waitFor { !model.busy }
            assertEquals("Playlist title must be between 1 and 200 characters without control characters.",
                model.playlistCreationResult?.error)
        }
        assertTrue(requests.isEmpty())
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun failedPlaylistCreationKeepsTheNameAndAllowsRetry() {
        val attempts = AtomicInteger()
        startModel { request ->
            if (request.url.encodedPath == "/api/library/playlists" && attempts.incrementAndGet() == 1)
                400 to """{"error":"Choose another playlist name."}"""
            else null
        }
        val showing = mutableStateOf(true)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MusicTheme {
            if (showing.value) NewPlaylistDialog(model, { showing.value = false }) { showing.value = false }
        } }
        compose.onNodeWithText("Playlist name").performTextInput("New collection")
        compose.onNodeWithText("Create").performClick()
        waitFor { !model.busy }
        compose.onNodeWithText("Choose another playlist name.").assertIsDisplayed()
        compose.onNodeWithText("Playlist name").assertTextContains("New collection")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Choose another playlist name.").assertIsDisplayed()
        compose.onNodeWithText("Playlist name").assertTextContains("New collection")
        compose.onNodeWithText("Create").assertIsEnabled().performClick()
        waitFor { !model.busy && !model.library.loading }
        compose.onNodeWithText("Playlist name").assertDoesNotExist()
        assertEquals(2, attempts.get())
        assertEquals("created-playlist", model.library.selectedId)
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun playlistCreationDisablesTheFormAndSurvivesRecreationWithoutDuplicates() {
        val started = AtomicBoolean(false)
        val release = CountDownLatch(1)
        startModel { request ->
            if (request.url.encodedPath == "/api/library/playlists") {
                started.set(true)
                check(release.await(10, TimeUnit.SECONDS))
            }
            null
        }
        val showing = mutableStateOf(true)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MusicTheme {
            if (showing.value) NewPlaylistDialog(model, { showing.value = false }) { showing.value = false }
        } }
        compose.onNodeWithText("Playlist name").performTextInput("New collection")
        try {
            compose.onNodeWithText("Create").performClick()
            waitFor { started.get() }
            compose.onNodeWithText("Create").assertIsNotEnabled()
            compose.onNodeWithText("Cancel").assertIsNotEnabled()
            compose.onNodeWithText("Playlist name").assertIsNotEnabled()
            compose.runOnUiThread { model.createPlaylist("Duplicate") }
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("Create").assertIsNotEnabled()
        } finally { release.countDown() }
        waitFor { !model.busy && !model.library.loading }
        compose.onNodeWithText("Playlist name").assertDoesNotExist()
        assertEquals(1, requests.count { it.method == "POST" })
        assertEquals("New collection", model.library.library.playlists.single { it.id == "created-playlist" }.playlistTitle)
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun successfulPlaylistCreationClosesTheFormEvenWhenRefreshFails() {
        val failRefresh = AtomicBoolean(false)
        startModel { request ->
            when (request.url.encodedPath) {
                "/api/library/playlists" -> { failRefresh.set(true); null }
                "/api/library" -> if (failRefresh.get()) 503 to """{"error":"Library unavailable"}""" else null
                else -> null
            }
        }
        compose.setContent { MusicTheme { LibraryBrowser(model) {} } }
        compose.onNodeWithContentDescription("New playlist").performClick()
        compose.onNodeWithText("Playlist name").performTextInput("New collection")
        compose.onNodeWithText("Create").performClick()
        waitFor { !model.busy }
        compose.onNodeWithText("Playlist name").assertDoesNotExist()
        assertTrue(model.notice!!.contains("Playlist created, but the library could not be refreshed."))
        assertEquals(1, requests.count { it.method == "POST" })
        failRefresh.set(false)
        compose.runOnUiThread { model.refresh() }
        waitFor { !model.busy && !model.library.loading }
        compose.onNodeWithText("New collection").assertIsDisplayed()
        assertEquals(1, requests.count { it.method == "POST" })
    }

    @Test fun sharedAccountsCannotCreatePlaylists() {
        startModel(user = User("shared-listener", role = "shared"))
        compose.setContent { MusicTheme { LibraryBrowser(model) {} } }
        compose.onNodeWithContentDescription("New playlist").assertDoesNotExist()
        compose.runOnUiThread { model.createPlaylist("Not allowed") }
        waitFor { !model.busy }
        assertEquals("This library is read-only.", model.playlistCreationResult?.error)
        assertTrue(requests.isEmpty())
    }

    @Test fun playerAddsTheSelectedSongToAPlaylistEvenIfPlaybackAdvances() {
        val destination = LibraryPlaylist("destination", "Road trip")
        catalog.updateAndGet { it.copy(playlists = it.playlists + destination) }
        val path = "/api/library/songs/transfer"
        startModel { if (it.url.encodedPath == path) 200 to "{}" else null }
        val song = Track(job.id, "first.mp3", playlistId = entry.id)
        val next = song.copy(name = "next.mp3", playlistId = destination.id)
        val current = mutableStateOf(song)
        compose.setContent { MusicTheme { NowPlayingScreen(model, PlaybackState(track = current.value)) { _, _ -> } } }

        compose.onNodeWithContentDescription("More song actions").performClick()
        compose.onNodeWithText("Add to playlist").performScrollTo().performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.runOnIdle { current.value = next }
        compose.onNodeWithText(destination.playlistTitle).performClick()
        waitFor { model.pendingSongs.isEmpty() }
        compose.onNode(isDialog()).assertDoesNotExist()
        val post = requests.single { it.method == "POST" }
        assertEquals(path, post.url.encodedPath)
        assertEquals(buildJsonObject {
            put("action", "link")
            put("sourcePlaylistId", entry.id)
            put("playlistId", destination.id)
            put("keys", buildJsonArray { add(song.key) })
            put("version", catalog.get().version)
        }, body(post))
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun expandedMenuSavesTheWholeQueueInOrderToAFolderWithoutChangingPlayback() {
        startModel()
        val songs = (0 until 52).map { index ->
            Track(job.id, when (index) {
                0 -> "[NoVocals]/instrumental.mp3"
                51 -> "video.mp4"
                else -> "$index.mp3"
            }, playlistId = entry.id, mediaType = if (index == 51) "video" else "audio")
        }
        val queue = songs.reversed() + songs.last()
        val snapshot = PlaybackState(connected = true, track = queue[3], queue = queue, index = 3,
            position = 42_123, duration = 60_000, playing = true, shuffle = true, repeat = Player.REPEAT_MODE_ALL)
        val playback = ReflectionHelpers.getField<MutableStateFlow<PlaybackState>>(model.playback, "mutableState")
        compose.runOnUiThread { playback.value = snapshot }
        compose.setContent { MusicTheme { NowPlayingScreen(model, snapshot) { _, _ -> } } }
        compose.onNodeWithContentDescription("More song actions").performClick()
        val queueHeading = compose.onNodeWithText("Queue list actions").getUnclippedBoundsInRoot()
        val save = compose.onNodeWithText("Save As New Playlist").assertIsEnabled().getUnclippedBoundsInRoot()
        val mediaHeading = compose.onNodeWithText("Current Media").getUnclippedBoundsInRoot()
        assertTrue(queueHeading.bottom <= save.top && save.bottom <= mediaHeading.top)
        compose.onNodeWithText("Save As New Playlist").performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.onNodeWithText("53 queued tracks. Source files and the queue are unchanged.").assertIsDisplayed()
        compose.onNodeWithText("Save playlist").assertIsNotEnabled()
        compose.onNodeWithText("Playlist name").performTextInput("  Queue collection  ")
        chooseFolder()
        compose.onNodeWithText("Save playlist").performClick()
        waitFor { !model.busy && !model.library.loading }
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(snapshot, playback.value)
        assertEquals("created-playlist", model.library.selectedId)
        assertEquals("child", model.library.library.entries.single { it.id == "created-playlist" }.parentId)
        assertEquals(52, model.library.library.playlists.single { it.id == "created-playlist" }.songCount)
        assertEquals(playlist, model.library.library.playlists.single { it.id == playlist.id })
        val posts = requests.filter { it.method == "POST" }
        assertEquals(listOf("/api/library/playlists", "/api/library/links",
            "/api/library/playlists/created-playlist/queue"), posts.map { it.url.encodedPath })
        assertEquals(json("playlistTitle" to "Queue collection"), body(posts[0]))
        assertEquals(json("jobId" to "created-playlist"), body(posts[1]))
        assertEquals(buildJsonObject {
            put("version", 9)
            put("parentId", "child")
            put("keys", buildJsonArray { queue.distinctBy { it.key }.forEach { add(it.key) } })
        }, body(posts[2]))
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun failedQueueSaveRetriesTheSameCreatedPlaylistAndSnapshotAfterRecreation() {
        val attempts = AtomicInteger()
        startModel { request ->
            if (request.url.encodedPath == "/api/library/playlists/created-playlist/queue" &&
                attempts.incrementAndGet() == 1) 409 to """{"error":"Your library changed."}"""
            else null
        }
        val queue = mutableListOf(Track(job.id, "first.mp3"), Track(job.id, "second.mp3"))
        val keys = queue.map { it.key }
        compose.runOnUiThread { model.openQueuePlaylist(queue) }
        queue.reverse()
        val showing = mutableStateOf(true)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MusicTheme { if (showing.value) QueuePlaylistDialog(model) } }
        compose.onNodeWithText("Playlist name").performTextInput("Saved queue")
        compose.onNodeWithText("Save playlist").performClick()
        waitFor { !model.busy }
        compose.onNodeWithText("Playlist created, but the queue could not be saved: Your library changed. " +
            "Retry to finish saving to the same playlist.").assertIsDisplayed()
        compose.onNodeWithText("Playlist name").assertIsNotEnabled().assertTextContains("Saved queue")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Playlist name").assertTextContains("Saved queue")
        compose.runOnIdle { showing.value = false }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { showing.value = true }
        compose.onNodeWithText("Playlist name").assertTextContains("Saved queue").assertIsNotEnabled()
        compose.onNodeWithText("Save playlist").assertIsEnabled().performClick()
        waitFor { !model.busy && !model.library.loading }
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(1, requests.count { it.url.encodedPath == "/api/library/playlists" })
        assertEquals(2, requests.count { it.url.encodedPath == "/api/library/links" })
        val saves = requests.filter { it.url.encodedPath == "/api/library/playlists/created-playlist/queue" }
        assertEquals(2, saves.size)
        assertEquals(listOf(9L, 10L), saves.map { body(it).getValue("version").jsonPrimitive.long })
        assertTrue(saves.all { body(it).getValue("keys").jsonArray.map { key -> key.jsonPrimitive.content } == keys })
        assertTrue(saves.all { body(it).getValue("parentId") == JsonNull })
    }

    @Test fun queueSavingRejectsEmptyQueuesMissingFoldersAndReadOnlyAccountsBeforeCreation() {
        startModel()
        val track = Track(job.id, "song.mp3")
        compose.runOnUiThread { model.openQueuePlaylist(emptyList()) }
        assertNull(model.queuePlaylistDraft)
        assertEquals("Your queue is empty.", model.notice)
        compose.runOnUiThread {
            model.openQueuePlaylist(listOf(track))
            model.saveQueuePlaylist("Saved queue", "missing")
        }
        waitFor { !model.busy }
        assertEquals("Destination folder is no longer available.", model.queuePlaylistDraft?.error)
        compose.runOnUiThread {
            model.closeQueuePlaylist()
            model.viewModelScope.cancel()
            account.value = testAccount(owner.copy(role = "shared"))
        }
        compose.setContent { MusicTheme {
            NowPlayingScreen(model, PlaybackState(track = track, queue = listOf(track))) { _, _ -> }
        } }
        compose.onNodeWithContentDescription("More song actions").performClick()
        compose.onNodeWithText("Save As New Playlist").assertIsNotEnabled()
        compose.runOnUiThread { model.openQueuePlaylist(listOf(track)) }
        assertNull(model.queuePlaylistDraft)
        assertEquals("This library is read-only.", model.notice)
        assertTrue(requests.none { it.method == "POST" })
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun inFlightQueueSaveDisablesTheFormAndCannotContinueUnderAnotherSession() {
        val started = AtomicBoolean(false)
        val release = CountDownLatch(1)
        startModel { request ->
            if (request.url.encodedPath == "/api/library/links") {
                started.set(true)
                check(release.await(10, TimeUnit.SECONDS))
            }
            null
        }
        compose.runOnUiThread { model.openQueuePlaylist(listOf(Track(job.id, "song.mp3"))) }
        compose.setContent { MusicTheme { QueuePlaylistDialog(model) } }
        compose.onNodeWithText("Playlist name").performTextInput("Saved queue")
        try {
            compose.onNodeWithText("Save playlist").performClick()
            waitFor { started.get() }
            compose.onNodeWithText("Save playlist").assertIsNotEnabled()
            compose.onNodeWithText("Cancel").assertIsNotEnabled()
            compose.onNodeWithText("Playlist name").assertIsNotEnabled()
            compose.runOnUiThread {
                model.saveQueuePlaylist("Duplicate", null)
                account.value = testAccount(owner).copy(session = Session("new-session", "2099-01-01T00:00:00Z"))
            }
            waitFor { model.queuePlaylistDraft == null }
            compose.onNode(isDialog()).assertDoesNotExist()
        } finally { release.countDown() }
        waitFor { !model.busy }
        assertNull(model.queuePlaylistDraft)
        assertEquals(1, requests.count { it.url.encodedPath == "/api/library/playlists" })
        assertTrue(requests.none { it.url.encodedPath.endsWith("/queue") })
    }

    @Test fun playlistSortsAcrossAllPagesLocallyAndKeepsPlaybackIndicesAligned() {
        val songs = (0 until 103).map {
            Track(job.id, "$it.mp3", title = "Song ${(102 - it).toString().padStart(3, '0')}",
                rating = it % 6, playlistId = entry.id)
        }
        startModel { request ->
            if (request.url.queryParameter("entryId") == entry.id)
                200 to ApiJson.encodeToString(TrackPage(files = songs, total = songs.size))
            else null
        }
        compose.runOnUiThread { model.selectLibrary(entry.id) }
        waitFor { model.library.allPagesLoaded && !model.library.loading }
        assertEquals(1, requests.size)
        assertNull(requests.single().url.queryParameter("page"))
        assertNull(requests.single().url.queryParameter("sort"))
        requests.clear()
        compose.runOnIdle { state.value = model.library.copy(ratings = mapOf(songs.last().key to 5)) }
        var played: List<Track> = emptyList()
        var selected = -1
        compose.setContent {
            MusicTheme {
                LibraryContent(model.library, PlaybackState(connected = true), onPlay = {
                    played = model.library.orderedTracks
                    selected = it
                }, onPage = model::page, onSort = model::sortLibrary, onReorder = model::reorder) { _, _ -> }
            }
        }
        fun choose(label: String) {
            compose.onNodeWithContentDescription("Sort tracks").performClick()
            compose.onNodeWithText(label).performClick()
        }
        for ((label, expected) in listOf(
            "Name (A–Z)" to songs.reversed(),
            "Rating (highest first)" to songs.sortedByDescending { model.library.rating(it) },
            "Order number" to songs)) {
            choose(label)
            for (page in 1..3) {
                val visible = expected.drop((page - 1) * 50).take(50)
                compose.onNodeWithText(visible.first().title).performClick()
                compose.runOnIdle {
                    assertEquals(visible, played)
                    assertEquals(0, selected)
                    assertEquals(page, model.library.page)
                    assertEquals(3, model.library.totalPages)
                    assertEquals(songs, model.library.tracks.files)
                    assertTrue(requests.isEmpty())
                }
                if (page < 3) compose.onNodeWithContentDescription("Next page").performClick()
            }
            compose.onNodeWithContentDescription("Next page").assertIsNotEnabled()
        }
    }

    @Test fun fullRefreshKeepsLocalSortAndPageChangesMadeWhilePolling() {
        val songs = (0 until 60).map { Track(job.id, "$it.mp3", title = it.toString(), playlistId = entry.id) }
        val release = CountDownLatch(1)
        val started = AtomicBoolean(false)
        val updated = songs.map { it.copy(rating = 5) }
        startModel { request ->
            if (request.url.queryParameter("entryId") == entry.id) {
                started.set(true)
                check(release.await(10, TimeUnit.SECONDS))
                200 to ApiJson.encodeToString(TrackPage(files = updated))
            } else null
        }
        var finished = false
        try {
            compose.runOnUiThread {
                state.value = model.library.copy(selectedId = entry.id).withAllTracks(TrackPage(files = songs))
                model.viewModelScope.launch { model.pollTranscriptions(); finished = true }
            }
            waitFor { started.get() }
            compose.runOnUiThread { model.sortLibrary(TrackSort.RATING); model.page(2) }
        } finally { release.countDown() }
        waitFor { finished }
        assertEquals(TrackSort.RATING, model.library.sort)
        assertEquals(2, model.library.page)
        assertEquals(updated.drop(50), model.library.orderedTracks)
        assertEquals(updated, model.library.tracks.files)
        assertTrue(model.library.allPagesLoaded)
        assertEquals(1, requests.size)
    }

    @Test fun changingSelectionCancelsAnInFlightFullPlaylistLoad() {
        val release = CountDownLatch(1)
        val started = AtomicBoolean(false)
        val old = Track(job.id, "old.mp3")
        val current = old.copy(name = "current.mp3")
        startModel { request ->
            when (request.url.queryParameter("entryId")) {
                entry.id -> {
                    started.set(true)
                    check(release.await(10, TimeUnit.SECONDS))
                    200 to ApiJson.encodeToString(TrackPage(files = listOf(old)))
                }
                "parent" -> 200 to ApiJson.encodeToString(TrackPage(files = listOf(current)))
                else -> null
            }
        }
        try {
            compose.runOnUiThread { model.selectLibrary(entry.id) }
            waitFor { started.get() }
            assertFalse(model.library.allPagesLoaded)
            compose.runOnUiThread { model.selectLibrary("parent") }
            waitFor { model.library.allPagesLoaded && !model.library.loading }
        } finally { release.countDown() }
        compose.waitForIdle()
        assertEquals("parent", model.library.selectedId)
        assertEquals(listOf(current), model.library.orderedTracks)
        assertFalse(model.library.tracks.files.contains(old))
    }

    @Test fun failedRemovalRestoresTheCompleteCollectionAfterLocalPageNavigation() {
        val songs = (0 until 101).map { Track(job.id, "$it.mp3", playlistId = entry.id) }
        val release = CountDownLatch(1)
        val started = AtomicBoolean(false)
        startModel { request ->
            if (request.url.encodedPath == "/api/library/songs/remove") {
                started.set(true)
                check(release.await(10, TimeUnit.SECONDS))
                503 to """{"error":"Remove failed"}"""
            } else null
        }
        try {
            compose.runOnUiThread {
                state.value = model.library.copy(selectedId = entry.id).withAllTracks(TrackPage(files = songs))
                model.remove(songs.first())
                model.page(2)
                assertEquals(songs.drop(1).drop(50), model.library.orderedTracks)
                assertEquals(2, model.library.totalPages)
            }
            waitFor { started.get() }
        } finally { release.countDown() }
        waitFor { model.pendingSongs.isEmpty() }
        assertEquals(songs, model.library.tracks.files)
        assertEquals(songs.subList(50, 100), model.library.orderedTracks)
        assertEquals(3, model.library.totalPages)
        assertEquals(2, model.library.currentPage)
    }

    @Test fun menuAllowsPersonalLocationEditsButNotFoldersSharedUsersOrActiveJobs() {
        startModel()
        compose.runOnIdle { model.viewModelScope.cancel() }
        showMenu()
        for (user in listOf(owner, User("contributor"), User("admin", role = "admin"), User("other"),
            owner.copy(role = "shared"), null)) {
            compose.runOnIdle { account.value = user?.let(::testAccount) }
            if (user != null && !user.isShared) compose.onNodeWithText("Edit playlist").assertIsEnabled()
            else compose.onNodeWithText("Edit playlist").assertDoesNotExist()
        }
        compose.runOnIdle { account.value = testAccount(owner) }
        for (status in listOf("queued", "running")) {
            compose.runOnIdle {
                state.value = model.library.withLibrary(catalog.get().copy(playlists = listOf(playlist.copy(status = status))))
            }
            compose.onNodeWithText("Edit playlist").assertIsNotEnabled()
        }
        compose.runOnIdle {
            state.value = model.library.withLibrary(catalog.get().copy(entries = listOf(entry.copy(type = "folder"))))
        }
        compose.onNodeWithText("Edit playlist").assertDoesNotExist()
        compose.onNodeWithText("Rename").assertExists()
        assertTrue(requests.isEmpty())
    }

    // Robolectric #8460: text fields in dialogs loop at widths above the default 320dp.
    @Config(qualifiers = "w320dp-h800dp")
    @Test fun dialogRestrictsEachFieldAndKeepsProtectedNamesFixed() {
        startModel()
        compose.runOnIdle { model.viewModelScope.cancel() }
        for (user in listOf(owner, User("admin", role = "admin"), User("contributor"), User("other"))) {
            compose.runOnIdle { account.value = testAccount(user) }
            openEdit()
            val name = compose.onNodeWithText("Playlist name")
            if (user == owner || user.role == "admin") name.assertIsEnabled() else name.assertIsNotEnabled()
            val privacy = compose.onNodeWithTag("playlist-private")
            if (user == owner) privacy.assertIsEnabled() else privacy.assertIsNotEnabled()
            compose.onNodeWithText("Library").assertIsEnabled()
            compose.onNodeWithText("Cancel").performClick()
        }
        compose.runOnIdle {
            account.value = testAccount(owner)
            state.value = model.library.withLibrary(catalog.get().copy(
                entries = listOf(entry.copy(protected = true)) + folders,
                playlists = listOf(playlist.copy(jobId = null))))
        }
        openEdit()
        compose.onNodeWithText("Playlist name").assertIsNotEnabled()
        compose.onNodeWithTag("playlist-private").assertIsEnabled()
        compose.onNodeWithText("Open job details").assertDoesNotExist()
        assertTrue(requests.isEmpty())
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun editsAreLocalUntilSaveAndInvalidNamesOrDirtyFieldsDisableActions() {
        startModel()
        openEdit()
        compose.onNodeWithText("Playlist name").assertTextContains("Playlist")
        compose.onNodeWithTag("playlist-private").assertIsOff()
        compose.onNodeWithText("Share Playlist").assertIsEnabled()
        compose.onNodeWithText("Playlist name").performTextReplacement("   ")
        compose.onNodeWithText("Save changes").assertIsNotEnabled()
        compose.onNodeWithText("Share Playlist").assertIsNotEnabled()
        compose.onNodeWithText("Playlist name").performTextReplacement("Renamed")
        compose.onNodeWithTag("playlist-private").performClick()
        chooseFolder()
        compose.onNodeWithText("Save changes").assertIsEnabled()
        compose.onNodeWithText("Share Playlist").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertTrue(requests.isEmpty())
        assertEquals(playlist, model.library.library.playlists.single())
        openEdit()
        compose.onNodeWithText("Playlist name").assertTextContains("Playlist")
        compose.onNodeWithTag("playlist-private").assertIsOff()
        compose.onNodeWithText("Library").assertExists()
        compose.runOnIdle {
            ReflectionHelpers.getField<MutableState<Boolean>>(model, "busy\$delegate").value = true
        }
        compose.onNodeWithText("Playlist name").assertIsNotEnabled()
        compose.onNodeWithTag("playlist-private").assertIsNotEnabled()
        for (label in listOf("Library", "Share Playlist", "Save changes", "Cancel")) {
            compose.onNodeWithText(label).assertIsNotEnabled()
        }
        assertTrue(requests.isEmpty())
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun saveEncodesIdsUsesFreshVersionAndMergesMoveStateWithoutLosingCatalog() {
        startModel()
        compose.runOnIdle { state.value = model.library.copy(selectedId = entry.id, search = "song") }
        openEdit()
        compose.onNodeWithText("Playlist name").performTextReplacement("  New playlist  ")
        compose.onNodeWithTag("playlist-private").performClick()
        chooseFolder()
        save()
        compose.onNode(isDialog()).assertDoesNotExist()
        val sent = requests.toList()
        assertEquals(listOf(titlePath, privacyPath, filesPath, "/api/library", "/api/library/entries",
            "/api/library/tracks"), sent.map { it.url.encodedPath })
        assertEquals("PATCH", sent[0].method)
        assertEquals(json("playlistTitle" to "New playlist"), body(sent[0]))
        assertEquals("PATCH", sent[1].method)
        assertEquals(json("private" to true), body(sent[1]))
        assertEquals("POST", sent[4].method)
        assertEquals(json("version" to 9, "action" to "move", "id" to entry.id,
            "parentId" to "child", "targetId" to null, "after" to false), body(sent[4]))
        assertEquals(10L, model.library.library.version)
        assertEquals("New playlist", model.library.library.playlists.single().playlistTitle)
        assertTrue(model.library.library.playlists.single().isPrivate)
        assertEquals("child", model.library.library.entries.first().parentId)
        assertEquals(2, model.library.library.songCount)
        assertEquals(entry.id, model.library.selectedId)
        assertEquals(entry.id, sent.last().url.queryParameter("entryId"))
        assertEquals("song", sent.last().url.queryParameter("search"))
        assertTrue(model.library.privacyJobs.getValue(job.id).isPrivate)
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun partialFailureReloadsCatalogKeepsEditsAndRetriesOnlyRemainingChanges() {
        val failPrivacy = AtomicBoolean(true)
        startModel { request ->
            if (request.url.encodedPath == privacyPath && failPrivacy.get())
                403 to """{"error":"Privacy denied"}""" else null
        }
        openEdit()
        compose.onNodeWithText("Playlist name").performTextReplacement("Renamed")
        compose.onNodeWithTag("playlist-private").performClick()
        chooseFolder()
        save()
        compose.onNodeWithText("Unable to save all playlist changes: Privacy denied").assertExists()
        compose.onNodeWithText("Playlist name").assertTextContains("Renamed")
        compose.onNodeWithTag("playlist-private").assertIsOn()
        compose.onNodeWithText("Collection / Favorites").assertExists()
        assertEquals("Renamed", model.library.library.playlists.single().playlistTitle)
        assertFalse(model.library.library.playlists.single().isPrivate)
        assertNull(model.library.library.entries.first().parentId)
        assertEquals(listOf(titlePath, privacyPath, "/api/library", "/api/library/tracks"),
            requests.map { it.url.encodedPath })
        requests.clear()
        failPrivacy.set(false)
        save()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertFalse(requests.any { it.url.encodedPath == titlePath })
        assertEquals("child", model.library.library.entries.first().parentId)
        assertTrue(model.library.library.playlists.single().isPrivate)
    }

    @Test fun contributorMovesToRootWithoutSendingDisallowedTitleOrPrivacyChanges() {
        catalog.set(catalog.get().copy(entries = listOf(entry.copy(parentId = "child")) + folders))
        startModel(User("contributor"))
        var completed = false
        compose.runOnUiThread {
            model.savePlaylist(entry.id, "Not permitted", true, null, { completed = true }, { fail(it) }, move = true)
        }
        waitFor { !model.busy && !model.library.loading }
        assertTrue(completed)
        assertEquals(listOf("/api/library", "/api/library/entries", "/api/library/tracks"),
            requests.map { it.url.encodedPath })
        assertEquals(JsonNull, body(requests[1])["parentId"])
        assertEquals(7, body(requests[1]).getValue("version").jsonPrimitive.int)
        assertEquals(playlist, model.library.library.playlists.single())
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun staleMoveVersionShowsErrorAndRetryUsesReloadedVersion() {
        val conflict = AtomicBoolean(true)
        startModel { request ->
            if (request.method == "POST" && request.url.encodedPath == "/api/library/entries" && conflict.get()) {
                catalog.set(catalog.get().copy(version = 20))
                409 to """{"error":"Your library changed in another tab. Refresh and try again."}"""
            } else null
        }
        openEdit()
        chooseFolder()
        save()
        compose.onNodeWithText("Unable to save all playlist changes:", substring = true).assertExists()
        assertEquals(20L, model.library.library.version)
        conflict.set(false)
        requests.clear()
        save()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(20, body(requests.single { it.method == "POST" }).getValue("version").jsonPrimitive.int)
    }

    @Test fun directSaveRejectsInvalidNamesWithoutMutation() {
        startModel()
        for (name in listOf("", " ", "a".repeat(201), "a\u0001b", "a\u007fb")) {
            var error: String? = null
            compose.runOnUiThread {
                model.savePlaylist(entry.id, name, false, null, { fail("Invalid title saved") }, { error = it })
            }
            waitFor { !model.busy && !model.library.loading }
            assertTrue(error.orEmpty().contains("between 1 and 200 characters without control characters"))
            assertTrue(requests.all { it.method == "GET" })
        }
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun draftAndSaveErrorsSurviveStateRestoration() {
        startModel { request ->
            if (request.url.encodedPath == titlePath) 409 to """{"error":"Playlist busy"}""" else null
        }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MusicTheme {
            EntryMenu(model, model.library.library.entries.first())
            PlaylistEditor(model)
        } }
        contentSet = true
        openEdit()
        compose.onNodeWithText("Playlist name").performTextReplacement("Unsaved title")
        chooseFolder()
        save()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Playlist name").assertTextContains("Unsaved title")
        compose.onNodeWithText("Collection / Favorites").assertExists()
        compose.onNodeWithText("Unable to save all playlist changes: Playlist busy").assertExists()
        compose.onNodeWithText("Save changes").assertIsEnabled()
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun editorSurvivesSwitchingBetweenModalAndInlineLibraryBrowsers() {
        startModel()
        val landscape = mutableStateOf(false)
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                orientation = if (landscape.value) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                MusicTheme {
                    // Keep dialogs at 320dp for Robolectric #8460, but give the inline panes landscape width.
                    Box(Modifier.requiredWidth(if (landscape.value) 800.dp else 320.dp)) {
                        LibraryScreen(model, PlaybackState(), {}) { _, _ -> }
                    }
                    if (!landscape.value && model.playlistEditTarget == null) LibraryBrowser(model) {}
                    PlaylistEditor(model)
                }
            }
        }
        contentSet = true
        openEdit()
        compose.onNodeWithText("Playlist name").performTextReplacement("Unsaved title")
        compose.onNodeWithTag("playlist-private").performClick()
        chooseFolder()
        compose.onNodeWithTag("library-playlists-pane").assertDoesNotExist()
        compose.runOnIdle { landscape.value = true }
        compose.onNodeWithTag("library-playlists-pane").assertWidthIsEqualTo(280.dp)
        compose.onNodeWithText("Playlist name").assertTextContains("Unsaved title")
        compose.onNodeWithTag("playlist-private").assertIsOn()
        compose.onNodeWithText("Collection / Favorites").assertExists()
        compose.runOnIdle { landscape.value = false }
        compose.onNodeWithTag("library-playlists-pane").assertDoesNotExist()
        compose.onNodeWithText("Playlist name").assertTextContains("Unsaved title")
        compose.onNodeWithTag("playlist-private").assertIsOn()
        compose.onNodeWithText("Collection / Favorites").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(model.playlistEditTarget)
        assertTrue(requests.isEmpty())
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun savingNameOnlyDoesNotUndoAnotherClientsMove() {
        startModel()
        openEdit()
        compose.onNodeWithText("Playlist name").performTextReplacement("Renamed")
        catalog.set(catalog.get().copy(version = 11,
            entries = listOf(entry.copy(parentId = "child")) + folders))
        save()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertFalse(requests.any { it.url.encodedPath == "/api/library/entries" })
        assertEquals("child", model.library.library.entries.first().parentId)
        assertEquals("Renamed", model.library.library.playlists.single().playlistTitle)
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun retryCanExplicitlyMoveBackToOriginalLocationAfterLostResponse() {
        val loseResponse = AtomicBoolean(true)
        startModel { request ->
            if (request.method == "POST" && request.url.encodedPath == "/api/library/entries" &&
                loseResponse.getAndSet(false)) {
                catalog.set(catalog.get().copy(version = 8,
                    entries = listOf(entry.copy(parentId = "child")) + folders))
                500 to """{"error":"Response lost after moving"}"""
            } else null
        }
        openEdit()
        chooseFolder()
        save()
        assertEquals("child", model.library.library.entries.first().parentId)
        compose.onNodeWithText("Collection / Favorites").performScrollTo().performClick()
        compose.onNodeWithText("Library").performScrollTo().performClick()
        save()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertNull(model.library.library.entries.first().parentId)
        assertEquals(JsonNull, body(requests.last { it.method == "POST" })["parentId"])
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun failedRecoveryRequiresFreshCatalogBeforeRetryingPrivacy() {
        catalog.set(catalog.get().copy(playlists = listOf(playlist.copy(isPrivate = true)),
            jobs = listOf(job.copy(isPrivate = true))))
        val failRecovery = AtomicBoolean(false)
        startModel { request ->
            when {
                request.url.encodedPath == privacyPath && !body(request).getValue("private").jsonPrimitive.boolean -> {
                    catalog.set(catalog.get().copy(playlists = listOf(playlist), jobs = listOf(job)))
                    failRecovery.set(true)
                    500 to """{"error":"Response lost after saving"}"""
                }
                request.url.encodedPath == "/api/library" && failRecovery.get() ->
                    503 to """{"error":"Library unavailable"}"""
                else -> null
            }
        }
        openEdit()
        compose.onNodeWithTag("playlist-private").performClick()
        save()
        compose.onNodeWithText("Unable to save all playlist changes:", substring = true).assertExists()
        compose.onNodeWithTag("playlist-private").performScrollTo().performClick()
        failRecovery.set(false)
        requests.clear()
        save()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals("/api/library", requests.first().url.encodedPath)
        assertEquals(json("private" to true), body(requests.single { it.method == "PATCH" }))
        assertTrue(model.library.library.playlists.single().isPrivate)
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun sharingClosesEditorWithoutGeneratingLinkAndAccountChangesDiscardEdits() {
        startModel()
        openEdit()
        compose.onNodeWithText("Share Playlist").performScrollTo().performClick()
        compose.onNodeWithText("Save changes").assertDoesNotExist()
        compose.onNodeWithText("Generate public link").assertExists()
        assertTrue(requests.isEmpty())
        compose.onNodeWithText("Cancel").performClick()
        openEdit()
        compose.onNodeWithText("Playlist name").performTextReplacement("Unsaved")
        compose.runOnIdle {
            model.viewModelScope.cancel()
            account.value = testAccount(User("admin", role = "admin"))
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        openEdit()
        compose.onNodeWithText("Playlist name").assertTextContains("Playlist")
        assertTrue(requests.isEmpty())
    }

    @Test fun locationsUseFullPathsAndTolerateMissingParentsAndCycles() {
        val locations = playlistLocations(folders + listOf(
            LibraryEntry("orphan", "folder", "Orphan", parentId = "missing"),
            LibraryEntry("cycle", "folder", "Cycle", parentId = "cycle"), entry))
        assertEquals(null to "Library", locations.first())
        assertTrue(locations.contains("child" to "Collection / Favorites"))
        assertTrue(locations.contains("orphan" to "Orphan"))
        assertTrue(locations.contains("cycle" to "Cycle"))
        assertFalse(locations.any { it.first == entry.id })
    }

    @Test fun songReorderSendsMembershipTargetAndVersionAndRefreshesAfterConflicts() {
        val conflict = AtomicBoolean(false)
        val source = Track(job.id, "folder/first.mp3", playlistId = entry.id)
        val target = Track("another job", "last.mp3", playlistId = entry.id)
        val songs = listOf(source, target)
        startModel { request ->
            when (request.url.encodedPath) {
                "/api/library/tracks" -> 200 to ApiJson.encodeToString(TrackPage(files = songs))
                "/api/library/songs/reorder" -> if (conflict.get()) {
                        catalog.set(catalog.get().copy(version = 20))
                        409 to """{"error":"Library changed. Refresh and try again."}"""
                    } else {
                        catalog.set(catalog.get().copy(version = catalog.get().version + 1))
                        200 to json("version" to catalog.get().version).toString()
                    }
                else -> null
            }
        }
        showSongs(songs)
        compose.runOnUiThread { model.reorder(source, target, true) }
        waitFor { model.library.library.version == 8L }
        val sent = body(requests.single { it.method == "POST" })
        assertEquals(source.jobId, sent.getValue("jobId").jsonPrimitive.content)
        assertEquals(source.name, sent.getValue("name").jsonPrimitive.content)
        assertEquals(entry.id, sent.getValue("playlistId").jsonPrimitive.content)
        assertEquals(target.key, sent.getValue("target").jsonPrimitive.content)
        assertTrue(sent.getValue("after").jsonPrimitive.boolean)
        assertEquals(7, sent.getValue("version").jsonPrimitive.int)
        assertEquals(listOf("/api/library/songs/reorder"), requests.map { it.url.encodedPath })
        assertEquals(listOf(target, source), model.library.tracks.files)

        requests.clear()
        conflict.set(true)
        compose.runOnUiThread { model.reorder(target, source, true) }
        waitFor { model.notice != null && !model.recoveringSongOrder }
        assertEquals(20L, model.library.library.version)
        assertTrue(model.notice.orEmpty().contains("Library changed"))
        assertFalse(model.library.loading)
        assertFalse(model.busy)
        assertEquals(songs, model.library.tracks.files)
        assertEquals(listOf("/api/library/songs/reorder", "/api/library", "/api/library/tracks"),
            requests.map { it.url.encodedPath })
        requests.clear()
        conflict.set(false)
        compose.runOnUiThread { model.reorder(target, source, false) }
        waitFor { model.library.library.version == 21L }
        val retried = body(requests.single { it.method == "POST" })
        assertEquals(20, retried.getValue("version").jsonPrimitive.int)
        assertFalse(retried.getValue("after").jsonPrimitive.boolean)
    }

    @Test fun songReordersUpdateLocallyWhileRequestsAreSerializedWithoutReloading() {
        val release = CountDownLatch(1)
        val songs = reorderSongs()
        val saves = AtomicInteger()
        startModel { request ->
            if (request.url.encodedPath == "/api/library/songs/reorder") {
                val number = saves.incrementAndGet()
                if (number == 1) check(release.await(10, TimeUnit.SECONDS))
                200 to json("version" to 7 + number).toString()
            } else null
        }
        showSongs(songs)
        try {
            compose.runOnUiThread {
                model.reorder(songs[0], songs[2], true)
                assertEquals(listOf(songs[1], songs[2], songs[0]), model.library.tracks.files)
                model.reorder(songs[1], songs[0], true)
                assertEquals(listOf(songs[2], songs[0], songs[1]), model.library.tracks.files)
                assertFalse(model.busy)
                assertFalse(model.library.loading)
            }
            waitFor { saves.get() == 1 }
            var played: Track? = null
            compose.setContent { MusicTheme {
                LibraryContent(model.library, PlaybackState(connected = true),
                    onPlay = { played = model.library.tracks.files[it] }, onPage = {},
                    onReorder = model::reorder) { _, _ -> }
            } }
            compose.onNodeWithContentDescription("Drag to reorder Song c").assertIsEnabled()
            compose.onNodeWithText("Song c").performClick()
            assertEquals(songs[2], played)
        } finally { release.countDown() }
        waitFor { model.library.library.version == 9L }
        assertEquals(listOf(songs[2], songs[0], songs[1]), model.library.tracks.files)
        assertEquals(listOf(7L, 8L), requests.map { body(it).getValue("version").jsonPrimitive.long })
        assertTrue(requests.all { it.url.encodedPath == "/api/library/songs/reorder" })
        assertEquals(3, model.library.page)
        assertEquals(5, model.library.tracks.totalPages)
        assertEquals(entry.id, model.library.selectedId)
    }

    @Test fun failedQueuedSongMoveRollsBackUnsavedMovesWithoutReplacingMetadata() {
        val release = CountDownLatch(1)
        val songs = reorderSongs()
        val confirmed = listOf(songs[1], songs[2], songs[0])
        val saves = AtomicInteger()
        startModel { request ->
            when (request.url.encodedPath) {
                "/api/library/songs/reorder" -> if (saves.incrementAndGet() == 1) {
                    200 to """{"version":8}"""
                } else {
                    check(release.await(10, TimeUnit.SECONDS))
                    503 to """{"error":"Save failed"}"""
                }
                "/api/library" -> if (saves.get() > 1) 503 to "{}" else null
                else -> null
            }
        }
        showSongs(songs)
        compose.runOnUiThread { model.reorder(songs[0], songs[2], true) }
        waitFor { model.library.library.version == 8L }
        try {
            compose.runOnUiThread {
                model.reorder(songs[1], songs[0], true)
                model.reorder(songs[2], songs[1], true)
                state.value = model.library.copy(ratings = mapOf(songs[0].key to 5))
            }
            waitFor { saves.get() == 2 }
        } finally { release.countDown() }
        waitFor { model.notice != null && !model.recoveringSongOrder }
        assertEquals(confirmed, model.library.tracks.files)
        assertEquals(5, model.library.rating(songs[0]))
        assertEquals(2, saves.get())
        assertTrue(model.notice.orEmpty().contains("Save failed"))
        assertFalse(model.library.loading)
        assertFalse(model.busy)
    }

    @Test fun emptyReorderResponseRefreshesVersionWithoutReloadingSongs() {
        val songs = reorderSongs()
        startModel { request ->
            if (request.url.encodedPath == "/api/library/songs/reorder") {
                catalog.set(catalog.get().copy(version = 8))
                200 to "{}"
            } else null
        }
        showSongs(songs)
        compose.runOnUiThread { model.reorder(songs[0], songs[2], true) }
        waitFor { model.library.library.version == 8L }
        assertEquals(listOf(songs[1], songs[2], songs[0]), model.library.tracks.files)
        assertEquals(listOf("/api/library/songs/reorder", "/api/library"), requests.map { it.url.encodedPath })
        assertFalse(model.library.loading)
        assertFalse(model.busy)
    }

    @Test fun movingAndLinkingSongsSaveWithoutBlockingAndReconcilePageMembership() {
        val release = AtomicReference(CountDownLatch(1))
        val songs = reorderSongs()
        val serverFiles = AtomicReference(songs)
        startModel { request ->
            when (request.url.encodedPath) {
                "/api/library/songs/transfer" -> {
                    check(release.get().await(10, TimeUnit.SECONDS))
                    if (body(request).getValue("action").jsonPrimitive.content == "move")
                        serverFiles.set(songs.drop(1))
                    catalog.set(catalog.get().copy(version = catalog.get().version + 1))
                    200 to "{}"
                }
                "/api/library/tracks" -> 200 to ApiJson.encodeToString(
                    TrackPage(files = serverFiles.get(), total = serverFiles.get().size))
                else -> null
            }
        }
        for (link in listOf(false, true)) {
            serverFiles.set(songs)
            showSongs(songs)
            requests.clear()
            release.set(CountDownLatch(1))
            val version = model.library.library.version
            try {
                compose.runOnUiThread {
                    model.transfer(songs.first(), "destination", link)
                    assertEquals(if (link) songs else songs.drop(1), model.library.tracks.files)
                    assertTrue(model.songBusy(songs.first()))
                    assertFalse(model.songBusy(songs.last()))
                    assertFalse(model.busy)
                    assertFalse(model.library.loading)
                }
                waitFor { requests.any { it.method == "POST" } }
            } finally { release.get().countDown() }
            waitFor { model.pendingSongs.isEmpty() &&
                ReflectionHelpers.getField<kotlinx.coroutines.Job?>(model, "trackRequest")?.isActive != true }
            val sent = requests.single { it.method == "POST" }
            assertEquals(json("action" to if (link) "link" else "move",
                "sourcePlaylistId" to entry.id, "playlistId" to "destination",
                "version" to version) + ("keys" to buildJsonArray { add(songs.first().key) }), body(sent))
            assertEquals(serverFiles.get(), model.library.tracks.files)
            assertEquals(version + 1, model.library.library.version)
            assertEquals(1, model.library.page)
            assertFalse(model.library.loading)
        }
    }

    @Test fun otherLibraryMutationsWaitForTheSavedSongOrderVersion() {
        val release = CountDownLatch(1)
        val started = AtomicBoolean(false)
        val songs = reorderSongs()
        startModel { request ->
            if (request.url.encodedPath == "/api/library/songs/reorder") {
                started.set(true)
                check(release.await(10, TimeUnit.SECONDS))
                catalog.set(catalog.get().copy(version = 8))
                200 to """{"version":8}"""
            } else null
        }
        showSongs(songs)
        try {
            compose.runOnUiThread {
                model.reorder(songs[0], songs[2], true)
                model.createFolder("New folder", null)
            }
            waitFor { started.get() }
            assertEquals(1, requests.size)
        } finally { release.countDown() }
        waitFor { !model.busy && !model.library.loading }
        val mutation = requests.single { it.url.encodedPath == "/api/library/entries" }
        assertEquals(8, body(mutation).getValue("version").jsonPrimitive.int)
    }

    @Test fun staleTranscriptionPollCannotUndoSavedSongOrder() {
        val release = CountDownLatch(1)
        val polling = AtomicBoolean(false)
        val started = AtomicBoolean(false)
        val songs = reorderSongs()
        startModel { request ->
            when {
                request.url.encodedPath == "/api/library/tracks" && polling.get() -> {
                    started.set(true)
                    check(release.await(10, TimeUnit.SECONDS))
                    200 to ApiJson.encodeToString(TrackPage(files = songs, page = 3))
                }
                request.url.encodedPath == "/api/library/songs/reorder" -> 200 to """{"version":8}"""
                else -> null
            }
        }
        showSongs(songs)
        var finished = false
        try {
            polling.set(true)
            compose.runOnUiThread {
                model.viewModelScope.launch { model.pollTranscriptions(); finished = true }
            }
            waitFor { started.get() }
            compose.runOnUiThread { model.reorder(songs[0], songs[2], true) }
            waitFor { model.library.library.version == 8L }
        } finally { release.countDown() }
        waitFor { finished }
        assertEquals(listOf(songs[1], songs[2], songs[0]), model.library.tracks.files)
        assertFalse(model.library.loading)
    }

    @Test fun navigatingDuringSongSaveUsesTheCompleteLocalCollectionWithoutReloading() {
        val release = CountDownLatch(1)
        val started = AtomicBoolean(false)
        val songs = (0 until 201).map { Track(job.id, "$it.mp3", playlistId = entry.id) }
        startModel { request ->
            when {
                request.url.encodedPath == "/api/library/songs/reorder" -> {
                    started.set(true)
                    check(release.await(10, TimeUnit.SECONDS))
                    200 to """{"version":8}"""
                }
                else -> null
            }
        }
        compose.runOnUiThread {
            state.value = model.library.copy(selectedId = entry.id).withAllTracks(TrackPage(files = songs))
        }
        try {
            compose.runOnUiThread { model.reorder(songs[0], songs[2], true); model.page(4) }
            waitFor { started.get() }
            assertFalse(model.library.loading)
            assertEquals(songs.subList(150, 200), model.library.orderedTracks)
            assertEquals(1, requests.size)
        } finally { release.countDown() }
        waitFor { model.library.library.version == 8L }
        assertEquals(4, model.library.page)
        assertEquals(songs.subList(150, 200), model.library.orderedTracks)
        assertEquals(listOf("/api/library/songs/reorder"),
            requests.map { it.url.encodedPath })
    }

    @Test fun quietRefreshWaitsForAReorderThatStartedAfterItsFirstRead() {
        val readRelease = CountDownLatch(1)
        val saveRelease = CountDownLatch(1)
        val reads = AtomicInteger()
        val reading = AtomicBoolean(false)
        val saving = AtomicBoolean(false)
        val songs = reorderSongs()
        val order = AtomicReference(songs)
        startModel { request ->
            when {
                request.url.encodedPath == "/api/library/tracks" && reading.get() -> {
                    val files = order.get()
                    reads.incrementAndGet()
                    check(readRelease.await(10, TimeUnit.SECONDS))
                    200 to ApiJson.encodeToString(TrackPage(files = files, page = 3))
                }
                request.url.encodedPath == "/api/library/songs/reorder" -> {
                    saving.set(true)
                    check(saveRelease.await(10, TimeUnit.SECONDS))
                    order.set(listOf(songs[1], songs[2], songs[0]))
                    200 to """{"version":8}"""
                }
                else -> null
            }
        }
        showSongs(songs)
        try {
            reading.set(true)
            compose.runOnUiThread { model.refreshTracks(background = true) }
            waitFor { reads.get() == 1 }
            compose.runOnUiThread { model.reorder(songs[0], songs[2], true) }
            waitFor { saving.get() }
            readRelease.countDown()
            val settled = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200)
            waitFor { System.nanoTime() >= settled }
            compose.runOnIdle {
                assertEquals(1, reads.get())
                assertEquals(listOf(songs[1], songs[2], songs[0]), model.library.tracks.files)
                assertFalse(model.library.loading)
            }
        } finally { readRelease.countDown(); saveRelease.countDown() }
        waitFor { model.library.library.version == 8L &&
            ReflectionHelpers.getField<kotlinx.coroutines.Job?>(model, "trackRequest")?.isActive != true }
        assertEquals(order.get(), model.library.tracks.files)
        assertEquals(2, reads.get())
        assertFalse(model.library.loading)
    }

    @Test fun signingOutDiscardsQueuedReordersAndTheirLateResponses() {
        val release = CountDownLatch(1)
        val started = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val songs = reorderSongs()
        startModel { request ->
            if (request.url.encodedPath == "/api/library/songs/reorder") {
                started.set(true)
                check(release.await(10, TimeUnit.SECONDS))
                finished.set(true)
                200 to """{"version":8}"""
            } else null
        }
        showSongs(songs)
        try {
            compose.runOnUiThread {
                model.reorder(songs[0], songs[2], true)
                model.reorder(songs[1], songs[0], true)
            }
            waitFor { started.get() }
            compose.runOnUiThread { account.value = null }
            waitFor { model.library.tracks.files.isEmpty() }
        } finally { release.countDown() }
        waitFor { finished.get() }
        compose.runOnIdle { assertEquals(LibraryState(), model.library) }
        assertEquals(1, requests.size)
        assertNull(model.notice)
    }

    @Test fun invalidOrReadOnlyReordersDoNotChangeLocalStateOrSendRequests() {
        startModel()
        val songs = reorderSongs()
        showSongs(songs)
        compose.runOnUiThread {
            model.reorder(songs[0], songs[0], true)
            model.reorder(songs[0], songs[1], false)
            model.reorder(songs[0], songs[1].copy(playlistId = "other"), true)
            model.reorder(songs[0], songs[1].copy(name = "[NoVocals]/b.mp3"), true)
            model.reorder(songs[0].copy(name = "missing.mp3"), songs[1], true)
            model.reorder(songs[0], songs[1].copy(name = "missing.mp3"), true)
            state.value = model.library.copy(search = "song")
            model.reorder(songs[0], songs[2], true)
            state.value = model.library.copy(search = "", loading = true)
            model.reorder(songs[0], songs[2], true)
            state.value = model.library.copy(loading = false)
            account.value = testAccount(owner.copy(role = "shared"))
            model.reorder(songs[0], songs[2], true)
        }
        assertEquals(songs, model.library.tracks.files)
        assertTrue(requests.isEmpty())
    }

    private fun reorderSongs() = listOf("a", "b", "c").map {
        Track(job.id, "$it.mp3", title = "Song $it", playlistId = entry.id)
    }

    private fun showSongs(songs: List<Track>) {
        compose.runOnUiThread {
            state.value = model.library.copy(selectedId = entry.id, page = 3, allPagesLoaded = false,
                tracks = TrackPage(files = songs, page = 3, totalPages = 5))
        }
    }

    private fun startModel(user: User = owner, response: (Request) -> Pair<Int, String>? = { null }) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val (status, text) = response(request) ?: respond(request, user)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("Test response").body(text.toResponseBody()).build()
        }.build()
        compose.runOnUiThread {
            account.value = testAccount(user)
            ReflectionHelpers.setField(application, "api", ServerApi({ account.value }, {}, client))
            model = MusicViewModel(application, connectPlayback = false)
            models.put("editing", model)
        }
        waitFor { (user.isShared || model.health != null) && model.library.library.entries.isNotEmpty() &&
            !model.busy && !model.library.loading }
        assertNull(model.notice)
        requests.clear()
    }

    private fun respond(request: Request, user: User): Pair<Int, String> {
        val current = catalog.get()
        val path = request.url.encodedPath
        if (request.method == "GET") return when (path) {
            "/api/auth/me" -> 200 to ApiJson.encodeToString(UserResponse(user))
            "/api/library" -> 200 to ApiJson.encodeToString(current)
            "/api/library/tracks", filesPath -> 200 to ApiJson.encodeToString(TrackPage())
            "/api/preferences", "/api/health" -> 200 to "{}"
            else -> 404 to "{}"
        }
        val body = body(request)
        return when (path) {
            "/api/library/playlists" -> {
                val title = body.getValue("playlistTitle").jsonPrimitive.content
                val created = Job("created-playlist", playlistTitle = title, source = "manual",
                    status = "completed", initiatedBy = user)
                catalog.set(current.copy(version = current.version + 1,
                    entries = current.entries + LibraryEntry(created.id, "playlist", title),
                    playlists = current.playlists + LibraryPlaylist(created.id, title, jobId = created.id,
                        initiatedBy = user, status = "completed"),
                    jobs = current.jobs + created))
                201 to buildJsonObject { put("job", ApiJson.encodeToJsonElement(created)) }.toString()
            }
            "/api/library/links" -> {
                val updated = current.copy(version = current.version + 1)
                catalog.set(updated)
                200 to ApiJson.encodeToString(updated)
            }
            "/api/library/playlists/created-playlist/queue" -> {
                val parent = body.getValue("parentId").jsonPrimitive.contentOrNull
                val count = body.getValue("keys").jsonArray.size
                val updated = current.copy(version = current.version + 1,
                    entries = current.entries.map { if (it.id == "created-playlist") it.copy(parentId = parent) else it },
                    playlists = current.playlists.map { if (it.id == "created-playlist") it.copy(songCount = count) else it })
                catalog.set(updated)
                200 to ApiJson.encodeToString(updated)
            }
            titlePath -> {
                val title = body.getValue("playlistTitle").jsonPrimitive.content
                val updated = current.jobs.single().copy(playlistTitle = title)
                catalog.set(current.copy(version = current.version + 1, jobs = listOf(updated),
                    playlists = listOf(current.playlists.single().copy(playlistTitle = title))))
                200 to ApiJson.encodeToString(updated)
            }
            privacyPath -> {
                val value = body.getValue("private").jsonPrimitive.boolean
                val updated = current.copy(version = current.version + 1,
                    playlists = listOf(current.playlists.single().copy(isPrivate = value)),
                    jobs = current.jobs.map { it.copy(isPrivate = value) })
                catalog.set(updated)
                200 to ApiJson.encodeToString(updated)
            }
            "/api/library/entries" -> {
                val parent = body.getValue("parentId").jsonPrimitive.contentOrNull
                val updated = current.copy(version = current.version + 1,
                    entries = current.entries.map { if (it.id == entry.id) it.copy(parentId = parent) else it })
                catalog.set(updated)
                200 to buildJsonObject {
                    put("version", updated.version)
                    put("entries", ApiJson.encodeToJsonElement(updated.entries))
                }.toString()
            }
            else -> 404 to "{}"
        }
    }

    private fun showMenu() {
        if (!contentSet) {
            compose.setContent { MusicTheme {
                model.library.library.entries.find { it.id == entry.id }?.let { EntryMenu(model, it) }
                PlaylistEditor(model)
            } }
            contentSet = true
        }
        compose.onNodeWithContentDescription("Options for Playlist").performClick()
    }

    private fun openEdit() {
        showMenu()
        compose.onNodeWithText("Edit playlist").performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.onNodeWithText("Save changes").assertExists()
    }

    private fun chooseFolder() {
        compose.onNode(hasText("Library") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("Collection / Favorites").performScrollTo().performClick()
    }

    private fun save() {
        compose.onNodeWithText("Save changes").performClick()
        waitFor { !model.busy && !model.library.loading }
    }

    private fun waitFor(condition: () -> Boolean) {
        compose.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private fun testAccount(user: User) =
        Account("https://music.example", user, Session("test", "2099-01-01T00:00:00Z"))

    private fun body(request: Request): JsonObject =
        ApiJson.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
}
