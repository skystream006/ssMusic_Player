package com.ssytdlp.app

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.ApiJson
import com.ssytdlp.app.core.Preferences
import com.ssytdlp.app.core.Session
import com.ssytdlp.app.core.User
import com.ssytdlp.app.core.UserResponse
import java.security.Provider
import java.security.Security
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
@Config(sdk = [34], application = Application::class)
class SettingsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    @Before fun setup() {
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
    }

    @Test fun settingsRefreshesOnResumePollsPermissionsEveryMinuteAndOnlyPollsRunningBackups() {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val running = AtomicBoolean(false)
        withSettingsModel(response = { request ->
            val path = request.url.encodedPath
            requests.add(path)
            if (path == "/api/library/backup") """{"running":${running.get()}}""" else null
        }) { model ->
            showSettings(model)
            resume()
            compose.waitUntil(5_000) { requests.size == 3 && model.health != null }
            compose.waitForIdle()
            assertEquals(listOf("/api/auth/me", "/api/library/backup", "/api/health"), requests.toList())

            compose.mainClock.advanceTimeBy(59_000)
            compose.waitForIdle()
            assertEquals(3, requests.size)
            compose.mainClock.advanceTimeBy(1_500)
            compose.waitUntil(5_000) { requests.size == 4 }
            assertEquals("/api/auth/me", requests.last())

            compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED }
            compose.mainClock.advanceTimeBy(65_000)
            assertEquals(4, requests.size)
            running.set(true)
            resume()
            compose.waitUntil(5_000) { requests.size == 7 && model.backup?.get("running").toString() == "true" }
            compose.waitForIdle()
            running.set(false)
            compose.mainClock.advanceTimeBy(5_000)
            compose.waitUntil(5_000) { requests.size == 8 && model.backup?.get("running").toString() == "false" }
            assertEquals("/api/library/backup", requests.last())
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(10_000)
            compose.waitForIdle()
            assertEquals(8, requests.size)
            compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun lanPlaybackSettingsValidateRestoreAndExposeSeparateSignIn() {
        val origin = mutableStateOf<String?>(null)
        var saved: String? = null
        var signIns = 0
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MusicTheme {
                LanPlaybackSetting(origin.value, null, false, {
                    saved = it
                    origin.value = it.takeIf(String::isNotBlank)
                    true
                }, { signIns++ }, {}, false, {})
            }
        }
        compose.onNodeWithText("LAN-first playback").performClick()
        compose.onNodeWithText("LAN HTTPS hostname").performTextInput("http://music.home.example")
        compose.onNodeWithText("Save").performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.runOnIdle { assertEquals(null, saved) }
        compose.onNodeWithText("LAN HTTPS hostname").performTextReplacement("https://music.home.example")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("https://music.home.example").assertExists()
        compose.onNodeWithText("Save").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Sign in to LAN").performClick()
        compose.runOnIdle {
            assertEquals("https://music.home.example", saved)
            assertEquals(1, signIns)
        }
        compose.onNodeWithText("LAN-first playback").performClick()
        compose.onNodeWithText("LAN HTTPS hostname").performTextClearance()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Not configured").assertIsDisplayed()
        compose.onNodeWithText("Sign in to LAN").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun itemsPerPagePickerShowsAllChoicesAndRestoresWithLargeText() {
        val size = mutableStateOf(LibraryPageSize.DEFAULT)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                MusicTheme { ItemsPerPageSetting(size.value) { size.value = it } }
            }
        }
        compose.onNodeWithText("50 items per page").assertIsDisplayed()
        compose.onNodeWithText("Items per page").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.onNodeWithText("50 (default)").assertIsSelected()
        compose.onNodeWithText("Close").performClick()
        compose.runOnIdle { assertEquals(LibraryPageSize.DEFAULT, size.value) }
        LibraryPageSize.entries.forEach { option ->
            compose.onNodeWithText("Items per page").performClick()
            LibraryPageSize.entries.forEach {
                val row = compose.onNodeWithText("${it.items}" + if (it == LibraryPageSize.DEFAULT) " (default)" else "")
                if (it == size.value) row.assertIsSelected() else row.assertIsNotSelected()
            }
            val row = compose.onNodeWithText("${option.items}" + if (option == LibraryPageSize.DEFAULT) " (default)" else "")
                .performScrollTo().assertIsDisplayed()
            val bounds = row.getUnclippedBoundsInRoot()
            assertTrue(bounds.left >= 0.dp && bounds.right <= 320.dp)
            assertTrue(bounds.height >= 48.dp)
            row.performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText("${option.items} items per page").assertIsDisplayed()
            compose.runOnIdle { assertEquals(option, size.value) }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun offlineCachePickerIsSingleChoiceScrollableAndRestorableWithLargeText() {
        val size = mutableStateOf(OfflineCacheSize.DEFAULT)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                MusicTheme { OfflineCacheSetting(size.value, 0L) { size.value = it } }
            }
        }
        compose.onNodeWithText("0 B of 32 MiB used").assertIsDisplayed()
        compose.onNodeWithText("Offline cache size").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.onNodeWithText("Stored on this device.", substring = true).assertExists()
        compose.onNodeWithText("32 MiB (default)").assertIsSelected()
        compose.onNodeWithText("Close").performClick()
        compose.runOnIdle { assertEquals(OfflineCacheSize.DEFAULT, size.value) }
        assertEquals(listOf("32 MiB", "64 MiB", "128 MiB", "256 MiB", "512 MiB", "1 GiB", "5 GiB", "20 GiB", "100 GiB"),
            OfflineCacheSize.entries.map { it.label })
        OfflineCacheSize.entries.forEach { option ->
            compose.onNodeWithText("Offline cache size").performClick()
            cacheSizeOption(size.value).assertIsSelected()
            OfflineCacheSize.entries.filter { it != size.value }.forEach {
                cacheSizeOption(it).assertIsNotSelected()
            }
            val row = cacheSizeOption(option).performScrollTo().assertIsDisplayed()
            val bounds = row.getUnclippedBoundsInRoot()
            assertTrue(bounds.left >= 0.dp && bounds.right <= 320.dp)
            assertTrue(bounds.height >= 48.dp)
            row.performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText("0 B of ${option.label} used").assertIsDisplayed()
            compose.runOnIdle { assertEquals(option, size.value) }
        }
    }

    private fun cacheSizeOption(size: OfflineCacheSize) =
        compose.onNode(hasText(size.label + if (size == OfflineCacheSize.DEFAULT) " (default)" else "") and
            hasAnyAncestor(isDialog()))

    @Test fun offlineCacheSummaryShowsUsedSpaceInBinaryUnitsAndUnavailableUsage() {
        val size = mutableStateOf(OfflineCacheSize.DEFAULT)
        val used = mutableStateOf<Long?>(0L)
        compose.setContent { MusicTheme { OfflineCacheSetting(size.value, used.value) { size.value = it } } }
        compose.onNodeWithText("0 B of 32 MiB used").assertIsDisplayed()
        for ((bytes, label) in listOf(512L to "512 B", 2560L to "2.5 KiB",
            12L * 1024 * 1024 to "12 MiB", 1280L * 1024 * 1024 to "1.2 GiB")) {
            compose.runOnIdle { used.value = bytes; size.value = OfflineCacheSize.GIB_100 }
            compose.onNodeWithText("$label of 100 GiB used").assertIsDisplayed()
        }
        compose.runOnIdle { used.value = null }
        compose.onNodeWithText("Usage unavailable (100 GiB selected)").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w800dp-h1600dp")
    fun offlineCacheUsageUpdatesAsCurrentAudioIsCachedAndCleared() {
        withSettingsModel(role = "shared") { model ->
            val account = model.sessions.account.value!!
            val cache = model.sessions.audioCache
            cache.setAccount(account)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("x".repeat(2048).toResponseBody()).build()
            }.build()
            val handle = cache.acquire(account, client)
            val limit = model.sessions.offlineCacheSize.value.label
            try {
                showSettings(model)
                compose.onNodeWithText("Server").performScrollTo().performClick()
                compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
                fun waitForUsage(used: String) = compose.waitUntil(5_000) {
                    compose.onAllNodesWithText("$used of $limit used").fetchSemanticsNodes().isNotEmpty()
                }
                waitForUsage("0 B")
                runBlocking {
                    withTimeout(5_000) { requireNotNull(handle.cacheCurrent(Uri.parse("${account.origin}/api/stream/setting"))).join() }
                }
                waitForUsage("2 KiB")
                handle.close()
                cache.setAccount(null)
                waitForUsage("0 B")
            } finally {
                compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED }
                handle.close()
                cache.setAccount(null)
            }
        }
    }

    @Test fun offlineCachePreferencePersistsAndInvalidValuesFallBackTo32MiB() {
        assertEquals(OfflineCacheSize.MIB_32, OfflineCacheSize.DEFAULT)
        assertEquals(32L * 1024 * 1024, OfflineCacheSize.DEFAULT.bytes)
        val context = ApplicationProvider.getApplicationContext<Application>()
        val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        preferences.edit().remove("offline_cache_bytes").commit()
        try {
            withSettingsModel { model ->
                assertEquals(OfflineCacheSize.DEFAULT, model.sessions.offlineCacheSize.value)
                assertEquals(OfflineCacheSize.DEFAULT.bytes,
                    ReflectionHelpers.getField<Long>(model.sessions.audioCache, "maxBytes"))
                assertFalse(preferences.contains("offline_cache_bytes"))
                val theme = model.preferences
                OfflineCacheSize.entries.forEach { option ->
                    model.sessions.chooseOfflineCacheSize(option)
                    assertEquals(option.bytes, preferences.getLong("offline_cache_bytes", -1))
                    assertEquals(option, model.sessions.offlineCacheSize.value)
                    assertEquals(option.bytes, ReflectionHelpers.getField<Long>(model.sessions.audioCache, "maxBytes"))
                    val restored = SessionStore(context)
                    assertEquals(option, restored.offlineCacheSize.value)
                    assertEquals(option.bytes, ReflectionHelpers.getField<Long>(restored.audioCache, "maxBytes"))
                }
                assertEquals(theme, model.preferences)
                model.sessions.clear()
                assertEquals(OfflineCacheSize.GIB_100, SessionStore(context).offlineCacheSize.value)
                preferences.edit().putLong("offline_cache_bytes", 2L * OfflineCacheSize.GIB_1.bytes).commit()
                val migrated = SessionStore(context)
                assertEquals(OfflineCacheSize.GIB_1, migrated.offlineCacheSize.value)
                assertEquals(OfflineCacheSize.GIB_1.bytes,
                    ReflectionHelpers.getField<Long>(migrated.audioCache, "maxBytes"))
                listOf(0L, -1L, 123L, Long.MAX_VALUE).forEach { invalid ->
                    preferences.edit().putLong("offline_cache_bytes", invalid).commit()
                    val restored = SessionStore(context)
                    assertEquals(OfflineCacheSize.DEFAULT, restored.offlineCacheSize.value)
                    assertEquals(OfflineCacheSize.DEFAULT.bytes,
                        ReflectionHelpers.getField<Long>(restored.audioCache, "maxBytes"))
                }
                preferences.edit().putString("offline_cache_bytes", "invalid").commit()
                assertEquals(OfflineCacheSize.DEFAULT, SessionStore(context).offlineCacheSize.value)
            }
        } finally {
            preferences.edit().remove("offline_cache_bytes").commit()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h1600dp")
    fun serverContainsOfflineCacheAndItemsPerPageAndSavesSelectionsForSharedUsers() {
        val preferences = ApplicationProvider.getApplicationContext<Application>()
            .getSharedPreferences("settings", Context.MODE_PRIVATE)
        preferences.edit().remove("offline_cache_bytes").remove("cache_videos").commit()
        preferences.edit().remove("items_per_page").commit()
        try {
            withSettingsModel(role = "shared") { model ->
                showSettings(model)
                assertFalse(model.sessions.cacheVideos.value)
                assertFalse(model.sessions.audioCache.cacheVideos)
                compose.onNodeWithText("Offline cache size").assertDoesNotExist()
                compose.onNodeWithText("Cache videos").assertDoesNotExist()
                compose.onNodeWithText("Items per page").assertDoesNotExist()
                compose.onNodeWithText("Server").performScrollTo().performClick()
                compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText("0 B of 32 MiB used").fetchSemanticsNodes().isNotEmpty()
                }
                compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED }
                val server = compose.onNodeWithText("Server").getUnclippedBoundsInRoot()
                val items = compose.onNodeWithText("Items per page").assertIsDisplayed().getUnclippedBoundsInRoot()
                val cache = compose.onNodeWithText("Offline cache size").assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(server.bottom < items.top && items.bottom < cache.top)
                compose.onNodeWithText("Items per page").performClick()
                compose.onNodeWithText("200").performScrollTo().performClick()
                compose.onNodeWithText("200 items per page").assertIsDisplayed()
                assertEquals(LibraryPageSize.ITEMS_200, model.library.pageSize)
                assertEquals(200, preferences.getInt("items_per_page", -1))
                compose.onNodeWithText("0 B of 32 MiB used").assertIsDisplayed()
                compose.onNodeWithText("Offline cache size").performClick()
                cacheSizeOption(OfflineCacheSize.GIB_1).performScrollTo().performClick()
                compose.onNodeWithText("0 B of 1 GiB used").assertIsDisplayed()
                assertEquals(OfflineCacheSize.GIB_1, model.sessions.offlineCacheSize.value)
                assertEquals(OfflineCacheSize.GIB_1.bytes, preferences.getLong("offline_cache_bytes", -1))
                assertEquals(OfflineCacheSize.GIB_1.bytes,
                    ReflectionHelpers.getField<Long>(model.sessions.audioCache, "maxBytes"))
                compose.onNodeWithText("Cache videos").performScrollTo().assertIsOff().performClick().assertIsOn()
                assertTrue(model.sessions.cacheVideos.value)
                assertTrue(model.sessions.audioCache.cacheVideos)
                assertTrue(preferences.getBoolean("cache_videos", false))
                val restored = SessionStore(compose.activity)
                assertTrue(restored.cacheVideos.value)
                assertTrue(restored.audioCache.cacheVideos)
                compose.onNodeWithText("Cache videos").performClick().assertIsOff()
                assertFalse(model.sessions.audioCache.cacheVideos)
                assertFalse(SessionStore(compose.activity).cacheVideos.value)
            }
        } finally {
            preferences.edit().remove("offline_cache_bytes").remove("items_per_page").remove("cache_videos").commit()
        }
    }

    @Test fun skinCatalogKeepsOriginalChoicesAndAddsTenDistinctIllustrations() {
        val originalNames = listOf("CHERRY_BLOSSOM", "STARRY_CITY", "OCEAN_WAVE", "OCEAN_MOONLIGHT",
            "GALAXY", "TROPICAL", "MECHANICS")
        val newNames = listOf("AURORA_BOREALIS", "DESERT_DUNES", "BAMBOO_GROVE", "AUTUMN_RIVER",
            "ALPINE_DAWN", "RAINY_WINDOW", "VOLCANIC_EMBER", "CRYSTAL_CAVERN", "PAPER_LANTERNS", "SYNTHWAVE_GRID")
        assertEquals(originalNames + newNames, AppSkin.entries.map { it.name })
        assertEquals(AppSkin.entries.size, AppSkin.entries.map { it.label }.toSet().size)
        assertEquals(AppSkin.entries.size, AppSkin.entries.map { it.description }.toSet().size)
        assertEquals(AppSkin.entries.size, AppSkin.entries.map { it.drawable }.toSet().size)
        AppSkin.entries.forEach {
            assertTrue(it.label.isNotBlank())
            assertTrue(it.description.isNotBlank())
            assertEquals(it, AppSkin.fromPreference(it.name))
        }
    }

    @Test fun skinsShowSelectedNameAndKeepChoicesInADialogWhenEnabled() {
        val enabled = mutableStateOf(false)
        val skin = mutableStateOf(AppSkin.CHERRY_BLOSSOM)
        compose.setContent {
            MusicTheme { SkinSetting(enabled.value, skin.value, { skin.value = it }, { enabled.value = it }) }
        }
        compose.onNodeWithContentDescription("Skins").assertIsOff()
        compose.onNodeWithText(skin.value.label).assertIsDisplayed().assertIsNotEnabled().performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText(AppSkin.STARRY_CITY.label).assertDoesNotExist()
        AppSkin.entries.forEach { compose.onNodeWithText(it.description).assertDoesNotExist() }
        compose.onNodeWithContentDescription("Skins").performClick().assertIsOn()
        compose.onNode(isDialog()).assertDoesNotExist()
        AppSkin.entries.forEach { option ->
            compose.onNodeWithText(skin.value.label).assertIsEnabled().performClick()
            compose.onNode(isDialog()).assertIsDisplayed()
            compose.onNodeWithText("Cars").assertDoesNotExist()
            skinOption(skin.value).assertIsSelected()
            AppSkin.entries.filter { it != skin.value }.forEach { skinOption(it).assertIsNotSelected() }
            skinOption(option).performScrollTo().assertIsDisplayed().performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText(option.label).assertIsDisplayed()
            compose.onNodeWithContentDescription("Skins").assertIsOn()
            compose.runOnIdle { assertEquals(option, skin.value) }
            AppSkin.entries.forEach { compose.onNodeWithText(it.description).assertDoesNotExist() }
        }
        val selected = AppSkin.entries.last()
        compose.onNodeWithContentDescription("Skins").performClick().assertIsOff()
        compose.onNodeWithText(selected.label).assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Skins").performClick().assertIsOn()
        compose.onNodeWithText(selected.label).performClick()
        skinOption(selected).assertIsSelected()
        skinOption(AppSkin.CHERRY_BLOSSOM).assertIsNotSelected()
        compose.onNodeWithText("Close").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText(selected.label).assertIsDisplayed()
        compose.runOnIdle { assertEquals(selected, skin.value) }
    }

    @Test fun skinPickerSurvivesStateRestorationAndClosesWhenSkinsAreDisabled() {
        val enabled = mutableStateOf(true)
        val skin = mutableStateOf(AppSkin.STARRY_CITY)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MusicTheme { SkinSetting(enabled.value, skin.value, { skin.value = it }, { enabled.value = it }) }
        }
        compose.onNodeWithText(AppSkin.STARRY_CITY.label).performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(isDialog()).assertIsDisplayed()
        skinOption(AppSkin.STARRY_CITY).assertIsSelected()
        compose.runOnIdle { enabled.value = false }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText(AppSkin.STARRY_CITY.label).assertIsDisplayed()
        compose.onNodeWithContentDescription("Skins").performClick().assertIsOn()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText(AppSkin.STARRY_CITY.label).performClick()
        skinOption(AppSkin.STARRY_CITY).assertIsSelected()
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun skinChoicesRemainSelectableWithLargeTextOnNarrowScreens() {
        val skin = mutableStateOf(AppSkin.CHERRY_BLOSSOM)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                MusicTheme { SkinSetting(true, skin.value, { skin.value = it }, {}) }
            }
        }
        AppSkin.entries.forEach {
            compose.onNodeWithText(skin.value.label).assertIsDisplayed().performClick()
            val option = skinOption(it).performScrollTo().assertIsDisplayed()
            val bounds = option.getUnclippedBoundsInRoot()
            assertTrue(bounds.left >= 0.dp && bounds.right <= 320.dp)
            option.performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText(it.label).assertIsDisplayed()
            compose.runOnIdle { assertEquals(it, skin.value) }
        }
    }

    private fun skinOption(skin: AppSkin) =
        compose.onNode(hasText(skin.label) and hasAnyAncestor(isDialog()))

    @Test fun skinPreferencesPersistIndependentlyOfColorThemesAndHandleUnknownValues() {
        val preferences = ApplicationProvider.getApplicationContext<Application>()
            .getSharedPreferences("settings", Context.MODE_PRIVATE)
        preferences.edit().remove("skins_enabled").remove("skin").commit()
        val models = ViewModelStore()
        try {
            withSettingsModel { initial ->
                assertTrue(initial.skinsEnabled)
                assertEquals(AppSkin.OCEAN_MOONLIGHT, initial.skin)
                assertFalse(preferences.contains("skins_enabled"))
                assertFalse(preferences.contains("skin"))
                compose.runOnUiThread {
                    val theme = initial.preferences
                    val wave = initial.waveAppearance
                    initial.chooseSkins(true)
                    AppSkin.entries.forEach { option ->
                        initial.chooseSkin(option)
                        assertEquals(option.name, preferences.getString("skin", null))
                        assertEquals(option, AppSkin.fromPreference(option.name))
                    }
                    val restored = MusicViewModel(initial.getApplication(), connectPlayback = false)
                    models.put("restored", restored)
                    restored.viewModelScope.cancel()
                    assertTrue(restored.skinsEnabled)
                    assertEquals(AppSkin.entries.last(), restored.skin)
                    restored.chooseSkins(false)
                    val disabled = MusicViewModel(initial.getApplication(), connectPlayback = false)
                    models.put("disabled", disabled)
                    disabled.viewModelScope.cancel()
                    assertFalse(disabled.skinsEnabled)
                    assertEquals(AppSkin.entries.last(), disabled.skin)
                    disabled.chooseSkins(true)
                    assertEquals(AppSkin.entries.last(), disabled.skin)
                    assertTrue(preferences.getBoolean("skins_enabled", false))
                    assertEquals(theme, initial.preferences)
                    assertEquals(wave, initial.waveAppearance)
                    assertEquals(wave, disabled.waveAppearance)
                    listOf("unknown-skin", "CARS").forEach { unavailableSkin ->
                        preferences.edit().putString("skin", unavailableSkin).commit()
                        val unknown = MusicViewModel(initial.getApplication(), connectPlayback = false)
                        models.put(unavailableSkin, unknown)
                        unknown.viewModelScope.cancel()
                        assertTrue(unknown.skinsEnabled)
                        assertEquals(AppSkin.OCEAN_MOONLIGHT, unknown.skin)
                    }
                    assertEquals(AppSkin.OCEAN_MOONLIGHT, AppSkin.fromPreference(null))
                }
            }
        } finally {
            compose.runOnUiThread { models.clear() }
            preferences.edit().remove("skins_enabled").remove("skin").commit()
        }
    }

    @Test fun edgeLightingSwitchReflectsPreferenceAndReportsBothChanges() {
        val enabled = mutableStateOf(true)
        compose.setContent {
            MaterialTheme { EdgeLightingSetting(enabled.value) { enabled.value = it } }
        }
        compose.onNodeWithText("Circulating Waveform").assertIsSelected()
        compose.onNodeWithContentDescription("Edge lighting").assertIsOn().performClick()
        compose.runOnIdle { assertFalse(enabled.value) }
        compose.onNodeWithContentDescription("Edge lighting").assertIsOff().performClick()
        compose.runOnIdle { assertTrue(enabled.value) }
        compose.onNodeWithContentDescription("Edge lighting").assertIsOn()
    }

    @Test fun edgeLightingSwitchHonorsDisabledPreferenceInitially() {
        compose.setContent { MaterialTheme { EdgeLightingSetting(false) {} } }
        compose.onNodeWithContentDescription("Edge lighting").assertIsOff()
        EdgeLightingStyle.entries.forEach { compose.onNodeWithText(it.label).assertDoesNotExist() }
    }

    @Test fun edgeLightingChoicesExpandSelectAndRetainSelectionWhenToggled() {
        val enabled = mutableStateOf(false)
        val style = mutableStateOf(EdgeLightingStyle.OSCILLATION)
        compose.setContent {
            MaterialTheme {
                EdgeLightingSetting(enabled.value, style.value, { style.value = it }) { enabled.value = it }
            }
        }
        compose.onNodeWithContentDescription("Edge lighting").performClick()
        compose.onNodeWithText("Oscillation").assertIsSelected()
        EdgeLightingStyle.entries.forEach {
            compose.onNodeWithText(it.label).assertIsDisplayed().performClick().assertIsSelected()
            compose.runOnIdle { assertEquals(it, style.value) }
        }
        compose.onNodeWithContentDescription("Edge lighting").performClick()
        EdgeLightingStyle.entries.forEach { compose.onNodeWithText(it.label).assertDoesNotExist() }
        compose.onNodeWithContentDescription("Edge lighting").performClick()
        compose.onNodeWithText("Circulating Waveform").assertIsSelected()
    }

    @Test
    @Config(qualifiers = "w800dp-h1100dp")
    fun edgeLightingChoicesAreHorizontalAndAlphabetized() {
        compose.setContent { MaterialTheme { EdgeLightingSetting(true) {} } }
        val choices = listOf("Audio waveform", "Circulating", "Circulating Waveform", "Oscillation", "Vibration").map {
            compose.onNodeWithText(it).assertIsDisplayed().getUnclippedBoundsInRoot()
        }
        choices.zipWithNext().forEach { (first, second) ->
            assertEquals(first.top, second.top)
            assertTrue(first.right < second.left)
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h780dp")
    fun edgeLightingChoicesWrapAndRemainSelectableWithLargeText() {
        val style = mutableStateOf(EdgeLightingStyle.OSCILLATION)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                MaterialTheme { EdgeLightingSetting(true, style.value, { style.value = it }) {} }
            }
        }
        listOf("Audio waveform", "Circulating", "Circulating Waveform", "Oscillation", "Vibration").forEach {
            val option = compose.onNodeWithText(it).assertIsDisplayed()
            val bounds = option.getUnclippedBoundsInRoot()
            assertTrue(bounds.left >= 0.dp && bounds.right <= 320.dp)
            option.performClick().assertIsSelected()
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h780dp")
    fun updateCheckStaysBesideInfoAndDownloadActionsStayHorizontalWithLargeText() {
        val models = ViewModelStore()
        lateinit var updater: AppUpdater
        compose.runOnUiThread {
            updater = AppUpdater(ApplicationProvider.getApplicationContext())
            models.put("updates", updater)
        }
        val state = ReflectionHelpers.getField<MutableStateFlow<UpdateState>>(updater, "mutableState")
        state.value = UpdateState(availableVersion = "1.0.999", busy = true, downloading = true, total = 1024)
        try {
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    MaterialTheme { Box(Modifier.width(320.dp)) { UpdateSettings(updater) } }
                }
            }
            val check = compose.onNodeWithText("Check for updates").assertIsNotEnabled()
            val download = compose.onNodeWithText("Download and install").assertIsNotEnabled()
            val cancel = compose.onNodeWithText("Cancel").assertIsEnabled()
            val checkBounds = check.assertIsDisplayed().getUnclippedBoundsInRoot()
            val title = compose.onNodeWithText("App updates").assertIsDisplayed().getUnclippedBoundsInRoot()
            val available = compose.onNodeWithText("Available: 1.0.999").assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(title.right < checkBounds.left && available.right < checkBounds.left)
            assertTrue(checkBounds.bottom > title.top)
            val buttons = listOf(download, cancel).map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
            buttons.zipWithNext().forEach { (first, second) ->
                assertTrue(first.right < second.left)
                assertEquals(((first.top + first.bottom) / 2).value, ((second.top + second.bottom) / 2).value, 1f)
            }
            (buttons + checkBounds).forEach { assertTrue(it.left >= 0.dp && it.right <= 320.dp) }
            assertTrue(checkBounds.bottom < buttons.first().top)
            compose.onNodeWithText("0 / 1 KB").assertIsDisplayed()
            compose.runOnIdle { state.value = state.value.copy(busy = false, downloading = false) }
            cancel.assertDoesNotExist()
            check.assertIsEnabled()
            download.assertIsEnabled().performClick()
            compose.onNodeWithText("Download and install 1.0.999?").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
        } finally {
            compose.runOnUiThread { models.clear() }
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h1600dp")
    fun serverThemeChoicesExcludePorcelainAndSelectGreenForLegacyPreferences() {
        withSettingsModel { model ->
            compose.runOnUiThread {
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                model.chooseWaveAppearance(false)
                ReflectionHelpers.getField<MutableState<Preferences>>(model, "preferences\$delegate").value =
                    Preferences(theme = "light", mode = "light")
            }
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    MusicTheme { SettingsScreen(model, { _, _ -> }) {} }
                }
            }
            compose.onNodeWithText("Appearance").performClick()
            compose.onNodeWithContentDescription("light theme").assertDoesNotExist()
            listOf("midnight", "royal-purple", "gold", "green", "pink", "black").forEach { theme ->
                compose.onNodeWithContentDescription("$theme theme").assertIsDisplayed().assertHasClickAction()
            }
            compose.onNodeWithContentDescription("green theme").assertIsSelected()
            compose.onNodeWithText("Dark appearance").assertIsDisplayed()
            compose.onNodeWithContentDescription("Skins").assertIsDisplayed().assertIsOn()
            compose.onNodeWithText(AppSkin.OCEAN_MOONLIGHT.label).assertIsDisplayed()
            compose.onNodeWithText(model.skin.label).performClick()
            skinOption(AppSkin.STARRY_CITY).performScrollTo().performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText(AppSkin.STARRY_CITY.label).assertIsDisplayed()
            compose.onNodeWithContentDescription("Skins").performScrollTo().performClick()
            compose.onNodeWithText("Blue Wave").performClick().assertIsSelected()
            compose.onNodeWithContentDescription("Skins").assertIsDisplayed().performClick()
            compose.onNodeWithText(AppSkin.STARRY_CITY.label).performScrollTo().performClick()
            skinOption(AppSkin.STARRY_CITY).assertIsSelected()
            compose.onNodeWithText("Close").performClick()
            compose.onNodeWithContentDescription("Skins").performScrollTo().performClick()
            compose.onNodeWithContentDescription("green theme").assertDoesNotExist()
            compose.onNodeWithText("Server theme").performClick().assertIsSelected()
            compose.onNodeWithContentDescription("green theme").assertIsSelected()
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h600dp-land")
    fun landscapeSettingsUseEqualWidthPanesAndKeepSectionsInTheirGroups() {
        withSettingsModel { model ->
            setPermissions(notifications = true, unrestrictedBattery = true)
            showSettings(model)
            val root = compose.onRoot().getUnclippedBoundsInRoot()
            val left = compose.onNodeWithTag("settings-left-pane").getUnclippedBoundsInRoot()
            val right = compose.onNodeWithTag("settings-right-pane").getUnclippedBoundsInRoot()
            assertEquals(root.width.value / 2, left.width.value, 1f)
            assertEquals(root.width.value / 2, right.width.value, 1f)
            assertEquals(root.left, left.left)
            assertEquals(left.right, right.left)
            assertEquals(root.right, right.right)
            assertEquals(left.top, right.top)
            assertEquals(left.bottom, right.bottom)
            compose.onAllNodes(hasScrollAction()).assertCountEquals(2)
            compose.onNodeWithTag("settings-portrait-pane").assertDoesNotExist()

            val inLeft = hasAnyAncestor(hasTestTag("settings-left-pane"))
            val inRight = hasAnyAncestor(hasTestTag("settings-right-pane"))
            listOf("Settings", "App updates", "Preview", "https://music.example.com",
                "Session expires 2099-01-01", "Appearance").forEach {
                compose.onNode(hasText(it) and inLeft).assertExists()
            }
            assertCompactInformation("settings-left-pane")
            compose.onNodeWithText("Blue Wave").assertDoesNotExist()
            compose.onNodeWithText("Appearance").performClick()
            listOf("Blue Wave", "Server theme").forEach {
                compose.onNode(hasText(it) and inLeft).assertExists()
            }
            listOf("Skins", "Edge lighting").forEach {
                compose.onNode(hasContentDescription(it) and inLeft).assertExists()
            }
            listOf("Library backup", "Device Permissions", "Server", "Debug logging",
                "ssMusic Player ${BuildConfig.VERSION_NAME}").forEach {
                compose.onNode(hasText(it) and inRight).assertExists()
            }
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            compose.onNodeWithText("Offline cache size").assertDoesNotExist()
            compose.onNodeWithText("Items per page").assertDoesNotExist()
            compose.onNodeWithText("Server").performScrollTo().performClick()
            compose.onNodeWithText("Private library access").assertDoesNotExist()
            listOf("Offline cache size", "Items per page").forEach {
                compose.onNode(hasText(it) and inRight).performScrollTo().assertIsDisplayed()
            }
            compose.onNode(hasText("Jobs") and inRight).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Server").performScrollTo().performClick()
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            compose.onNodeWithText("Offline cache size").assertDoesNotExist()
            compose.onNodeWithText("Items per page").assertDoesNotExist()
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land")
    fun shortLandscapePanesScrollIndependentlyWithLargeText() {
        withSettingsModel { model ->
            compose.runOnUiThread {
                model.chooseWaveAppearance(false)
                model.chooseSkins(false)
                model.chooseEdgeLighting(true)
            }
            setPermissions(notifications = false, unrestrictedBattery = false)
            showSettings(model, fontScale = 1.5f)
            val left = compose.onNodeWithTag("settings-left-pane")
            val right = compose.onNodeWithTag("settings-right-pane")
            assertEquals(0f, scrollPosition(left), 0f)
            assertEquals(0f, scrollPosition(right), 0f)

            compose.onNodeWithText("Appearance").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Skins").performScrollTo().assertIsDisplayed()
                .performClick().assertIsOn()
            compose.onNodeWithText("Vibration").performScrollTo().assertIsDisplayed()
                .performClick().assertIsSelected()
            val leftPosition = scrollPosition(left)
            assertTrue(leftPosition > 0)
            assertEquals(0f, scrollPosition(right), 0f)

            compose.onNodeWithText("Server").performScrollTo().performClick()
            compose.onNodeWithText("Sign out").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Debug logging").performScrollTo().assertIsDisplayed()
            val rightPosition = scrollPosition(right)
            assertTrue(rightPosition > 0)
            assertEquals(leftPosition, scrollPosition(left), 0f)

            compose.onNodeWithText("App updates").performScrollTo().assertIsDisplayed()
            assertTrue(scrollPosition(left) < leftPosition)
            assertEquals(rightPosition, scrollPosition(right), 0f)
        }
    }

    @Test
    @Config(qualifiers = "w480dp-h320dp-land")
    fun narrowLandscapeBackupActionsWrapAndRemainReachable() {
        withSettingsModel { model ->
            setPermissions(notifications = true, unrestrictedBattery = true)
            showSettings(model, fontScale = 1.5f)
            val right = compose.onNodeWithTag("settings-right-pane").getUnclippedBoundsInRoot()
            compose.onNodeWithText("Library backup").performScrollTo().performClick()
            compose.onNodeWithText("iTunes").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithText("iTunes extraction folder").performScrollTo().assertIsDisplayed()
            listOf(
                compose.onNodeWithText("Back up"),
                compose.onNodeWithContentDescription("Save latest backup"),
                compose.onNodeWithContentDescription("Backup schedule")
            ).forEach { action ->
                val bounds = action.performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(bounds.left >= right.left && bounds.right <= right.right)
                action.assertHasClickAction()
            }
        }
    }

    @Test
    // Robolectric #8460: text fields in dialogs loop at widths above the default 320dp.
    @Config(qualifiers = "w320dp-h800dp")
    fun backupScheduleCanBeOpenedAndCancelledWithoutChangingBackupFormat() {
        withSettingsModel { model ->
            setPermissions(notifications = true, unrestrictedBattery = true)
            showSettings(model, fontScale = 1.5f)
            compose.onNodeWithText("Library backup").performScrollTo().performClick()
            compose.onNodeWithText("iTunes").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithContentDescription("Backup schedule").performScrollTo().assertIsDisplayed()
                .assertIsEnabled().performClick()
            compose.onNodeWithText("Backup schedule").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("iTunes").performScrollTo().assertIsSelected()
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land")
    fun landscapeSharedSettingsKeepRoleRestrictionsAndDevicePermissionActions() {
        withSettingsModel(role = "shared") { model ->
            setPermissions(notifications = false, unrestrictedBattery = false)
            showSettings(model)
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            compose.onNodeWithText("Library backup").assertDoesNotExist()
            compose.onNodeWithText("Device Permissions").performScrollTo().performClick()
            compose.onNodeWithText("Notifications").performScrollTo().assertIsDisplayed().performClick()
            val notificationIntent = shadowOf(compose.activity).nextStartedActivity
            assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, notificationIntent.action)
            assertEquals(compose.activity.packageName, notificationIntent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
            compose.onNodeWithText("Battery and background activity").performScrollTo().assertIsDisplayed().performClick()
            val batteryIntent = shadowOf(compose.activity).nextStartedActivity
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, batteryIntent.action)
            assertEquals("package:${compose.activity.packageName}", batteryIntent.dataString)
            compose.onNodeWithText("Server").performScrollTo().performClick()
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            compose.onNodeWithText("Passkeys and account").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Sign out").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h1600dp")
    fun settingsPlaceJobsInsideServerAndCollapseSectionsByDefault() {
        withSettingsModel { model ->
            compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.CREATED }
            setPermissions(notifications = true, unrestrictedBattery = true)
            var jobsOpened = false
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    MusicTheme { SettingsScreen(model, { _, _ -> }) { jobsOpened = true } }
                }
            }
            compose.onNodeWithTag("settings-left-pane").assertDoesNotExist()
            compose.onNodeWithTag("settings-right-pane").assertDoesNotExist()
            compose.onAllNodes(hasScrollAction()).assertCountEquals(1)
            val pane = compose.onNodeWithTag("settings-portrait-pane").getUnclippedBoundsInRoot()
            assertEquals(compose.onRoot().getUnclippedBoundsInRoot().width, pane.width)
            val collapsed = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed")
            val expanded = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded")
            compose.onNodeWithText("Appearance").assert(collapsed)
            listOf("Blue Wave", "Server theme", "Dark appearance").forEach {
                compose.onNodeWithText(it).assertDoesNotExist()
            }
            listOf("Skins", "Edge lighting").forEach {
                compose.onNodeWithContentDescription(it).assertDoesNotExist()
            }
            compose.onNodeWithText("Library backup").assert(collapsed)
            compose.onNodeWithText("Device Permissions").assert(collapsed)
            compose.onNodeWithText("Device").assertDoesNotExist()
            compose.onNodeWithText("Notifications").assertDoesNotExist()
            compose.onNodeWithText("Server").assert(collapsed)
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            compose.onNodeWithText("Back up").assertDoesNotExist()
            compose.onNodeWithText("Sign out").assertDoesNotExist()
            val updates = compose.onNodeWithText("App updates").getUnclippedBoundsInRoot()
            val info = compose.onNodeWithText("Preview").getUnclippedBoundsInRoot()
            val appearance = compose.onNodeWithText("Appearance").getUnclippedBoundsInRoot()
            val backup = compose.onNodeWithText("Library backup").getUnclippedBoundsInRoot()
            assertTrue(updates.bottom < info.top && info.bottom < appearance.top)
            assertTrue(appearance.bottom < backup.top)
            assertCompactInformation("settings-portrait-pane")
            compose.onNodeWithText("Server").performClick().assert(expanded)
            val server = compose.onNodeWithText("Server").getUnclippedBoundsInRoot()
            val jobs = compose.onNodeWithText("Jobs").assertIsDisplayed().getUnclippedBoundsInRoot()
            val media = compose.onNodeWithText("Media files: Unavailable").getUnclippedBoundsInRoot()
            assertTrue(server.bottom < jobs.top && jobs.bottom < media.top)
            compose.onNodeWithText("Jobs").performClick()
            compose.runOnIdle { assertTrue(jobsOpened) }
            compose.onNodeWithText("Server").performClick().assert(collapsed)
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("Server").assert(collapsed)
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            compose.onNodeWithText("Appearance").assert(collapsed).performClick().assert(expanded)
            compose.onNodeWithText("Blue Wave").assertIsDisplayed().performClick().assertIsSelected()
            compose.onNodeWithContentDescription("Skins").assertIsDisplayed()
            compose.onNodeWithContentDescription("Edge lighting").assertIsDisplayed()
            val edge = compose.onNodeWithContentDescription("Edge lighting").getUnclippedBoundsInRoot()
            assertTrue(compose.onNodeWithText("Appearance").getUnclippedBoundsInRoot().bottom < edge.top)
            assertTrue(edge.bottom < compose.onNodeWithText("Library backup").getUnclippedBoundsInRoot().top)
            compose.onNodeWithText("Appearance").performClick().assert(collapsed)
            compose.onNodeWithText("Blue Wave").assertDoesNotExist()
            compose.onNodeWithText("Appearance").performClick()
            compose.onNodeWithText("Blue Wave").assertIsSelected()
            compose.onNodeWithText("Library backup").performClick()
            compose.onNodeWithText("Back up").assertIsDisplayed()
            compose.onNodeWithText("iTunes").performClick().assertIsSelected()
            compose.onNodeWithText("Library backup").performClick()
            compose.onNodeWithText("Back up").assertDoesNotExist()
            compose.onNodeWithText("Library backup").performClick()
            compose.onNodeWithText("iTunes").assertIsSelected()
            compose.onNodeWithText("Server").performScrollTo().performClick()
            compose.onNodeWithText("Jobs").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Sign out").performScrollTo().assertIsDisplayed()
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("Appearance").performScrollTo().assert(expanded)
            compose.onNodeWithText("Blue Wave").performScrollTo().assertIsSelected()
            compose.onNodeWithText("iTunes").performScrollTo().assertIsSelected()
            compose.onNodeWithText("Jobs").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Sign out").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h780dp")
    fun compactSettingsKeepInformationWithinNarrowScreensWithLargeText() {
        withSettingsModel { model ->
            showSettings(model, fontScale = 1.5f)
            assertCompactInformation("settings-portrait-pane")
            compose.onNodeWithText("Appearance").performScrollTo()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        }
    }

    @Test
    fun sharedRoleHidesJobsAndLibraryBackupSettings() {
        withSettingsModel(role = "shared") { model ->
            compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.CREATED }
            setPermissions(notifications = true, unrestrictedBattery = true)
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    MusicTheme { SettingsScreen(model, { _, _ -> }) {} }
                }
            }
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            compose.onNodeWithText("Library backup").assertDoesNotExist()
            compose.onNodeWithText("Device Permissions").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Server").performScrollTo().performClick()
            compose.onNodeWithText("Jobs").assertDoesNotExist()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h1600dp")
    fun settingsRespondToRoleChangesWithoutReopeningTheScreen() {
        withSettingsModel(role = "admin") { model ->
            compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED }
            setPermissions(notifications = true, unrestrictedBattery = true)
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    MusicTheme { SettingsScreen(model, { _, _ -> }) {} }
                }
            }
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            compose.onNodeWithText("Server").performClick()
            compose.onNodeWithText("Jobs").assertIsDisplayed()
            compose.onNodeWithText("Library backup").assertIsDisplayed()
            val account = ReflectionHelpers.getField<MutableStateFlow<Account?>>(model.sessions, "mutableAccount")
            compose.runOnIdle { account.value = account.value!!.let { it.copy(user = it.user.copy(role = "shared")) } }
            compose.onNodeWithText("Jobs").assertDoesNotExist()
            compose.onNodeWithText("Library backup").assertDoesNotExist()
            compose.onNodeWithText("Device Permissions").assertIsDisplayed()
            compose.runOnIdle { account.value = account.value!!.let { it.copy(user = it.user.copy(role = "user")) } }
            compose.onNodeWithText("Jobs").assertIsDisplayed()
            compose.onNodeWithText("Library backup").assertIsDisplayed()
        }
    }

    @Test fun edgeLightingPreferenceDefaultsOnAndPersistsAcrossViewModels() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        preferences.edit().remove("edge_lighting").remove("edge_lighting_style").commit()
        // No session is saved here; an empty JVM keystore permits application initialization.
        val provider = object : Provider("SettingsTestKeyStore", 1.0, "Empty test session keystore") {}
        provider.put("KeyStore.AndroidKeyStore", Security.getProvider("SUN").getService("KeyStore", "JKS").className)
        Security.addProvider(provider)
        val models = ViewModelStore()
        try {
            val application = MusicApplication()
            ReflectionHelpers.callInstanceMethod<Unit>(application, "attach", ClassParameter.from(Context::class.java, context))
            application.onCreate()
            lateinit var initial: MusicViewModel
            compose.runOnUiThread {
                initial = MusicViewModel(application)
                models.put("initial", initial)
            }
            assertTrue(initial.edgeLightingEnabled)
            assertEquals(EdgeLightingStyle.CIRCULATING_WAVEFORM, initial.edgeLightingStyle)
            compose.setContent {
                MaterialTheme {
                    EdgeLightingSetting(initial.edgeLightingEnabled, initial.edgeLightingStyle,
                        initial::chooseEdgeLightingStyle, initial::chooseEdgeLighting)
                }
            }
            compose.onNodeWithContentDescription("Edge lighting").assertIsOn()
            compose.onNodeWithText("Circulating Waveform").assertIsSelected()
            compose.onNodeWithText("Vibration").performClick()
            assertEquals(EdgeLightingStyle.VIBRATION, initial.edgeLightingStyle)
            compose.onNodeWithText("Circulating Waveform").performClick().assertIsSelected()
            assertEquals(EdgeLightingStyle.CIRCULATING_WAVEFORM, initial.edgeLightingStyle)
            assertEquals("CIRCULATING_WAVEFORM", preferences.getString("edge_lighting_style", null))
            compose.onNodeWithContentDescription("Edge lighting").assertIsOn().performClick()
            compose.onNodeWithContentDescription("Edge lighting").assertIsOff()
            assertFalse(initial.edgeLightingEnabled)
            assertFalse(preferences.getBoolean("edge_lighting", true))
            compose.runOnUiThread {
                val recreated = MusicViewModel(application)
                models.put("recreated", recreated)
                assertFalse(recreated.edgeLightingEnabled)
                assertEquals(EdgeLightingStyle.CIRCULATING_WAVEFORM, recreated.edgeLightingStyle)
                recreated.chooseEdgeLighting(true)
                assertTrue(preferences.getBoolean("edge_lighting", false))
                recreated.chooseEdgeLightingStyle(EdgeLightingStyle.AUDIO_WAVEFORM)
                val enabledAgain = MusicViewModel(application)
                models.put("enabledAgain", enabledAgain)
                assertTrue(enabledAgain.edgeLightingEnabled)
                assertEquals(EdgeLightingStyle.AUDIO_WAVEFORM, enabledAgain.edgeLightingStyle)
                preferences.edit().putString("edge_lighting_style", "unknown-style").commit()
                val unknownStyle = MusicViewModel(application)
                models.put("unknownStyle", unknownStyle)
                assertEquals(EdgeLightingStyle.CIRCULATING_WAVEFORM, unknownStyle.edgeLightingStyle)
            }
        } finally {
            compose.runOnUiThread { models.clear() }
            Security.removeProvider(provider.name)
            preferences.edit().remove("edge_lighting").remove("edge_lighting_style").commit()
        }
    }

    @Test fun devicePermissionsStartCollapsedWhenBothRequirementsAreSatisfied() {
        setPermissions(notifications = true, unrestrictedBattery = true)
        showDeviceSettings()
        compose.onNodeWithText("Device Permissions").assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithText("Notifications").assertDoesNotExist()
        compose.onNodeWithText("Device Permissions").performClick()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
        compose.onNodeWithText("Battery and background activity").assertIsDisplayed()
        compose.onNodeWithText("Device Permissions").performClick()
        compose.onNodeWithText("Notifications").assertDoesNotExist()
    }

    @Test fun devicePermissionsStartCollapsedWhenNotificationsAreDisabled() {
        setPermissions(notifications = false, unrestrictedBattery = true)
        showDeviceSettings()
        compose.onNodeWithText("Device Permissions")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithText("Notifications").assertDoesNotExist()
        compose.onNodeWithText("Battery and background activity").assertDoesNotExist()
    }

    @Test fun devicePermissionsStartCollapsedWhenBatteryIsRestricted() {
        setPermissions(notifications = true, unrestrictedBattery = false)
        showDeviceSettings()
        compose.onNodeWithText("Device Permissions")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithText("Notifications").assertDoesNotExist()
        compose.onNodeWithText("Battery and background activity").assertDoesNotExist()
    }

    @Test fun devicePermissionsStartCollapsedWhenNeitherRequirementIsSatisfied() {
        setPermissions(notifications = false, unrestrictedBattery = false)
        showDeviceSettings()
        compose.onNodeWithText("Device Permissions")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithText("Notifications").assertDoesNotExist()
        compose.onNodeWithText("Battery and background activity").assertDoesNotExist()
        setPermissions(notifications = true, unrestrictedBattery = true)
        resume()
        setPermissions(notifications = false, unrestrictedBattery = false)
        resume()
        compose.onNodeWithText("Notifications").assertDoesNotExist()
        compose.onNodeWithText("Battery and background activity").assertDoesNotExist()
    }

    @Test fun devicePermissionsStayExpandedWhenReturningFromOsSettings() {
        setPermissions(notifications = false, unrestrictedBattery = false)
        showDeviceSettings()
        compose.onNodeWithText("Device Permissions").performClick()
        compose.onNodeWithText("Notifications").performClick()
        val notificationIntent = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, notificationIntent.action)
        assertEquals(compose.activity.packageName, notificationIntent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        setPermissions(notifications = true, unrestrictedBattery = false)
        resume()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
        compose.onNodeWithText("Battery and background activity").performClick()
        val batteryIntent = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, batteryIntent.action)
        assertEquals("package:${compose.activity.packageName}", batteryIntent.dataString)
        setPermissions(notifications = true, unrestrictedBattery = true)
        resume()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
        setPermissions(notifications = false, unrestrictedBattery = true)
        resume()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
    }

    @Test fun manualExpansionSurvivesResumeAndStateRestoration() {
        setPermissions(notifications = true, unrestrictedBattery = true)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                MaterialTheme { DeviceSettings() }
            }
        }
        compose.onNodeWithText("Device Permissions").performClick()
        resume()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
    }

    @Test fun manualCollapseIsNotOverriddenByPermissionChanges() {
        setPermissions(notifications = false, unrestrictedBattery = false)
        showDeviceSettings()
        compose.onNodeWithText("Device Permissions").performClick()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
        compose.onNodeWithText("Device Permissions").performClick()
        setPermissions(notifications = true, unrestrictedBattery = true)
        resume()
        setPermissions(notifications = false, unrestrictedBattery = true)
        resume()
        compose.onNodeWithText("Notifications").assertDoesNotExist()
        compose.onNodeWithText("Device Permissions").performClick()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
    }

    private fun setPermissions(notifications: Boolean, unrestrictedBattery: Boolean) {
        shadowOf(compose.activity.getSystemService(NotificationManager::class.java))
            .setNotificationsEnabled(notifications)
        shadowOf(compose.activity.getSystemService(PowerManager::class.java))
            .setIgnoringBatteryOptimizations(compose.activity.packageName, unrestrictedBattery)
    }

    private fun showSettings(model: MusicViewModel, fontScale: Float = 1f) {
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        compose.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides owner,
                LocalDensity provides Density(LocalDensity.current.density, fontScale)
            ) {
                MusicTheme { SettingsScreen(model, { _, _ -> }) {} }
            }
        }
    }

    private fun scrollPosition(pane: SemanticsNodeInteraction): Float =
        pane.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun assertCompactInformation(paneTag: String) {
        val pane = compose.onNodeWithTag(paneTag).getUnclippedBoundsInRoot()
        val updates = compose.onNodeWithText("App updates").assertIsDisplayed().getUnclippedBoundsInRoot()
        val installed = compose.onNodeWithText("Installed:", substring = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        val check = compose.onNodeWithText("Check for updates").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(updates.right < check.left && installed.right < check.left)
        assertTrue(check.bottom > updates.top && check.top < installed.bottom)
        val name = compose.onNodeWithText("Preview").assertIsDisplayed().getUnclippedBoundsInRoot()
        val origin = compose.onNodeWithText("https://music.example.com").assertIsDisplayed().getUnclippedBoundsInRoot()
        val session = compose.onNodeWithText("Session expires 2099-01-01").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(name.right < session.left && origin.right < session.left)
        assertTrue(session.bottom > name.top && session.top < origin.bottom)
        listOf(updates, installed, check, name, origin, session).forEach {
            assertTrue(it.left >= pane.left && it.right <= pane.right)
        }
    }

    private fun withSettingsModel(
        role: String = "user",
        response: (Request) -> String? = { null },
        test: (MusicViewModel) -> Unit
    ) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val provider = object : Provider("SettingsLayoutTestKeyStore", 1.0, "Empty test session keystore") {}
        provider.put("KeyStore.AndroidKeyStore", Security.getProvider("SUN").getService("KeyStore", "JKS").className)
        Security.addProvider(provider)
        val models = ViewModelStore()
        try {
            val application = MusicApplication()
            ReflectionHelpers.callInstanceMethod<Unit>(application, "attach", ClassParameter.from(Context::class.java, context))
            application.onCreate()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val body = response(chain.request()) ?: if (chain.request().url.encodedPath == "/api/auth/me")
                    ApiJson.encodeToString(UserResponse(application.sessions.account.value!!.user)) else "{}"
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(body.toResponseBody()).build()
            }.build()
            ReflectionHelpers.setField(application, "api", ServerApi({ application.sessions.account.value }, {}, client))
            lateinit var model: MusicViewModel
            compose.runOnUiThread {
                model = MusicViewModel(application)
                models.put("settings", model)
                model.viewModelScope.cancel()
                ReflectionHelpers.getField<MutableStateFlow<Account?>>(model.sessions, "mutableAccount").value =
                    Account("https://music.example.com", User(name = "Preview", role = role), Session("test-session", "2099-01-01T00:00:00Z"))
            }
            test(model)
        } finally {
            compose.runOnUiThread { models.clear() }
            Security.removeProvider(provider.name)
        }
    }

    private fun resume() {
        compose.runOnUiThread {
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        compose.waitForIdle()
    }

    private fun showDeviceSettings() {
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                MaterialTheme { DeviceSettings() }
            }
        }
    }
}
