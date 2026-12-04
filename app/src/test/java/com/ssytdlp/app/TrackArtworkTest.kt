package com.ssytdlp.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.Session
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.TrackPage
import com.ssytdlp.app.core.User
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrackArtworkTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val photos = TemporaryFolder()
    private val account = mutableStateOf<Account?>(Account("https://music.example", User("listener", role = "shared"),
        Session("test", "2099-01-01T00:00:00Z")))
    private val track = Track("source", "song.mp3", title = "Song", rating = 3,
        artworkUrl = "/api/jobs/source/artwork/song.mp3?v=1")
    private val paths = Collections.synchronizedList(mutableListOf<String>())
    private val gate = UiActivityGate()
    private val activity = Any()

    private fun api(onRequest: () -> Unit = {}): ServerApi {
        val image = imageBytes()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath + "?" + request.url.encodedQuery
            paths.add(path)
            onRequest()
            val missing = request.url.queryParameter("v") == "missing"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (missing) 404 else 200).message("Test artwork")
                .body((if (missing) ByteArray(0) else image).toResponseBody()).build()
        }.build()
        return ServerApi({ account.value }, {}, client, gate)
    }

    @Test fun thumbnailDecoderAcceptsWebpAndRejectsInvalidOrUnboundedImages() {
        val bitmap = decodeTrackArtwork(imageBytes())
        assertNotNull(bitmap)
        assertEquals(192, bitmap!!.width)
        assertEquals(192, bitmap.height)
        assertNotNull(decodeTrackArtwork(imageBytes(96)))
        assertNull(decodeTrackArtwork(ByteArray(0)))
        assertNull(decodeTrackArtwork("invalid image".toByteArray()))
        assertNull(decodeTrackArtwork(ByteArray(64 * 1024 + 1)))
        assertNull(decodeTrackArtwork(imageBytes(193, 192)))
        assertNull(decodeTrackArtwork(imageBytes(192, 193)))
    }

    @Test fun artworkDecoderPreservesLegacyFormatsAndAlbumDownsampling() {
        listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.WEBP_LOSSLESS).forEach { format ->
            assertNotNull(decodeTrackArtwork(imageBytes(format = format)))
            val album = decodeArtworkBitmap(imageBytes(2048, 1024, format))
            assertNotNull(album)
            assertEquals(1024, album!!.width)
            assertEquals(512, album.height)
            album.recycle()
        }
        assertNull(decodeArtworkBitmap(ByteArray(2 * 1024 * 1024 + 1)))
    }

    @Test fun photosKeepTheAuthoredCameraOrientationWithoutFittingRotation() {
        val source = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
        for (y in 0 until source.height) for (x in 0 until source.width) {
            source.setPixel(x, y, colors[(if (y < 16) 0 else 2) + if (x < 24) 0 else 1])
        }
        val file = photos.newFile("camera.jpg")
        try {
            file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            val expected = listOf(
                listOf(0, 1, 2, 3), listOf(1, 0, 3, 2), listOf(3, 2, 1, 0), listOf(2, 3, 0, 1),
                listOf(0, 2, 1, 3), listOf(2, 0, 3, 1), listOf(3, 1, 2, 0), listOf(1, 3, 0, 2))
            for (orientation in 1..8) {
                ExifInterface(file).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                    saveAttributes()
                }
                val bitmap = requireNotNull(decodePhotoBitmap(file.readBytes()))
                try {
                    assertEquals(if (orientation >= 5) 32 else 48, bitmap.width)
                    assertEquals(if (orientation >= 5) 48 else 32, bitmap.height)
                    val actual = listOf(bitmap.getPixel(4, 4), bitmap.getPixel(bitmap.width - 5, 4),
                        bitmap.getPixel(4, bitmap.height - 5), bitmap.getPixel(bitmap.width - 5, bitmap.height - 5))
                    actual.zip(expected[orientation - 1]).forEach { (pixel, index) ->
                        val color = colors[index]
                        assertTrue("Wrong photo orientation $orientation",
                            kotlin.math.abs(Color.red(pixel) - Color.red(color)) < 20 &&
                                kotlin.math.abs(Color.green(pixel) - Color.green(color)) < 20 &&
                                kotlin.math.abs(Color.blue(pixel) - Color.blue(color)) < 20)
                    }
                } finally { bitmap.recycle() }
            }
        } finally { source.recycle() }
        val plain = requireNotNull(decodePhotoBitmap(imageBytes(48, 32, Bitmap.CompressFormat.PNG)))
        assertEquals(48, plain.width)
        assertEquals(32, plain.height)
        plain.recycle()
    }

    @Test fun nativeAvifSourceBudgetAccountsForHighBitDepthAndAlphaPlanes() {
        assertTrue(avifSourceFitsMemoryBudget(4096, 2048, 8))
        assertFalse(avifSourceFitsMemoryBudget(4096, 2049, 8))
        listOf(10, 12).forEach { depth ->
            assertTrue(avifSourceFitsMemoryBudget(2048, 2048, depth))
            assertFalse(avifSourceFitsMemoryBudget(2048, 2049, depth))
        }
        assertFalse(avifSourceFitsMemoryBudget(Int.MAX_VALUE, Int.MAX_VALUE, 12))
        assertFalse(avifSourceFitsMemoryBudget(0, 192, 8))
        assertFalse(avifSourceFitsMemoryBudget(192, 192, 16))
    }

    @Test fun albumDecoderUsesDisplayPixelsWithoutReducingFullPlayerQuality() {
        val bytes = imageBytes(2048, 1024, Bitmap.CompressFormat.JPEG)
        val mini = decodeArtworkBitmap(bytes, targetPixels = 128)!!
        assertEquals(128, mini.width)
        assertEquals(64, mini.height)
        val player = decodeArtworkBitmap(bytes, targetPixels = 700)!!
        assertEquals(1024, player.width)
        assertEquals(512, player.height)
        assertNull(decodeArtworkBitmap(ByteArray(2 * 1024 * 1024 + 1), targetPixels = 64))
        mini.recycle()
        player.recycle()
    }

    @Test fun libraryLoadsArtworkWithoutMetadataReadsAndKeepsPlaybackRatingAndHiddenGroups() {
        val api = api()
        val missing = track.copy(name = "missing.mp3", title = "Missing",
            artworkUrl = "/api/jobs/source/artwork/missing.mp3?v=missing")
        val video = track.copy(name = "video.mp4", title = "Video", mediaType = "video",
            artworkUrl = "/api/jobs/source/artwork/video.mp4?v=1")
        val legacy = track.copy(name = "legacy.mp3", title = "Legacy", artworkUrl = null)
        val instrumental = track.copy(name = "[NoVocals]/song.mp3", title = "Instrumental",
            artworkUrl = "/api/jobs/source/artwork/%5BNoVocals%5D%2Fsong.mp3?v=1")
        val tracks = listOf(track, missing, video, legacy, instrumental)
        var played = -1
        var rated: Track? = null
        gate.activityResumed(activity)
        compose.setContent {
            MusicTheme {
                LibraryContent(LibraryState(tracks = TrackPage(files = tracks)),
                    PlaybackState(connected = true, track = track), { played = it }, {},
                    onRating = { rated = it }, artwork = { rememberTrackArtwork(it, api, account.value) }) { _, _ -> }
            }
        }
        waitForArtwork("Song")
        compose.onNodeWithContentDescription("Album artwork for Song", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Song").performClick()
        assertEquals(0, played)
        compose.onAllNodesWithContentDescription("Rating: 3 out of 5")[0].performClick()
        assertEquals(track, rated)
        waitForArtwork("Video")
        compose.waitUntil(5_000) { paths.size == 3 }
        assertTrue(paths.all { it.contains("/artwork/") })
        compose.onNodeWithContentDescription("Album artwork for Missing", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Album artwork for Video", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Expand NoVocals").performClick()
        waitForArtwork("Instrumental")
        compose.onNodeWithText("Instrumental").performClick()
        assertEquals(4, played)
        assertTrue(paths.contains(instrumental.artworkUrl))
    }

    @Test fun changingRevisionOrAccountClearsOldArtworkWhileTheNewReadWaits() {
        val api = api()
        val current = mutableStateOf(track)
        gate.activityResumed(activity)
        compose.setContent {
            MusicTheme {
                TrackRow(current.value, artwork = { rememberTrackArtwork(current.value, api, account.value) }, onClick = {})
            }
        }
        waitForArtwork("Song")
        compose.runOnIdle {
            gate.activityPaused(activity)
            current.value = track.copy(artworkUrl = "/api/jobs/source/artwork/song.mp3?v=missing")
        }
        compose.onNodeWithContentDescription("Album artwork for Song", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { gate.activityResumed(activity) }
        compose.waitUntil(5_000) { paths.size == 2 }
        compose.onNodeWithContentDescription("Album artwork for Song", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { current.value = track.copy(artworkUrl = "/api/jobs/source/artwork/song.mp3?v=2") }
        waitForArtwork("Song")
        compose.runOnIdle {
            gate.activityPaused(activity)
            account.value = account.value!!.copy(user = User("different"))
        }
        compose.onNodeWithContentDescription("Album artwork for Song", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { gate.activityResumed(activity) }
        waitForArtwork("Song")
        compose.runOnIdle { account.value = null }
        compose.onNodeWithContentDescription("Album artwork for Song", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun compactRowsDoNotFetchInvisibleArtwork() {
        val api = api()
        gate.activityResumed(activity)
        compose.setContent {
            MusicTheme {
                Box(Modifier.width(220.dp)) {
                    TrackRow(track, artwork = { rememberTrackArtwork(track, api, account.value) }, onClick = {})
                }
            }
        }
        compose.onNodeWithText("Song").assertIsDisplayed()
        compose.runOnIdle { assertTrue(paths.isEmpty()) }
    }

    @Test fun libraryAndQueueRemountsHaveArtworkOnTheirFirstCompositionWithoutAnotherRead() {
        val api = api()
        val screen = mutableStateOf(0)
        val observed = mutableListOf<ImageBitmap?>()
        gate.activityResumed(activity)
        compose.setContent {
            MusicTheme {
                key(screen.value) {
                    if (screen.value % 2 == 0) {
                        LibraryContent(LibraryState(tracks = TrackPage(files = listOf(track))), PlaybackState(),
                            {}, {}, artwork = {
                                val bitmap = rememberTrackArtwork(it, api, account.value)
                                SideEffect { observed.add(bitmap) }
                                bitmap
                            }) { _, _ -> }
                    } else {
                        TrackRow(track, artwork = {
                            val bitmap = rememberTrackArtwork(track, api, account.value)
                            SideEffect { observed.add(bitmap) }
                            bitmap
                        }, onClick = {})
                    }
                }
            }
        }
        waitForArtwork("Song")
        val first = api.trackArtworkCache.peek(account.value, track.artworkUrl)!!
        compose.runOnIdle { gate.activityPaused(activity) }
        repeat(4) { index ->
            compose.runOnIdle {
                observed.clear()
                screen.value = index + 1
            }
            compose.onNodeWithContentDescription("Album artwork for Song", useUnmergedTree = true).assertIsDisplayed()
            compose.runOnIdle {
                assertTrue(observed.isNotEmpty())
                assertTrue(observed.all { it === first })
                assertEquals(1, paths.size)
            }
        }
    }

    @Test fun libraryAndQueueRowsShareAnInFlightThumbnailRequest() {
        val release = CountDownLatch(1)
        val api = api { check(release.await(5, TimeUnit.SECONDS)) }
        gate.activityResumed(activity)
        try {
            compose.setContent {
                MusicTheme {
                    Column {
                        TrackRow(track, artwork = { rememberTrackArtwork(track, api, account.value) }, onClick = {})
                        val queued = track.copy(title = "Queued")
                        TrackRow(queued, artwork = { rememberTrackArtwork(queued, api, account.value) }, onClick = {})
                    }
                }
            }
            compose.waitUntil(5_000) { paths.isNotEmpty() }
            compose.runOnIdle { assertEquals(1, paths.size) }
            release.countDown()
            waitForArtwork("Song")
            waitForArtwork("Queued")
            assertEquals(1, paths.size)
        } finally { release.countDown() }
    }

    @Test fun recreatedActivityUsesTheApplicationApiCacheOnItsFirstComposition() {
        val api = api()
        gate.activityResumed(activity)
        compose.setContent {
            MusicTheme {
                TrackRow(track, artwork = { rememberTrackArtwork(track, api, account.value) }, onClick = {})
            }
        }
        waitForArtwork("Song")
        val first = api.trackArtworkCache.peek(account.value, track.artworkUrl)!!
        val observed = mutableListOf<ImageBitmap?>()
        compose.runOnIdle { gate.activityPaused(activity) }
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity { recreated ->
            recreated.setContent {
                MusicTheme {
                    TrackRow(track, artwork = {
                        val bitmap = rememberTrackArtwork(track, api, account.value)
                        SideEffect { observed.add(bitmap) }
                        bitmap
                    }, onClick = {})
                }
            }
        }
        compose.onNodeWithContentDescription("Album artwork for Song", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(observed.isNotEmpty())
            assertTrue(observed.all { it === first })
            assertEquals(1, paths.size)
        }
    }

    @Test fun coldCacheWaitsForForegroundAndUnsupportedMediaNeverLoads() {
        val api = api()
        val current = mutableStateOf(track.copy(mediaType = "other"))
        compose.setContent {
            MusicTheme {
                TrackRow(current.value, artwork = { rememberTrackArtwork(current.value, api, account.value) }, onClick = {})
            }
        }
        compose.runOnIdle {
            assertTrue(paths.isEmpty())
            current.value = track
        }
        compose.runOnIdle { assertTrue(paths.isEmpty()) }
        compose.onNodeWithContentDescription("Album artwork for Song", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { gate.activityResumed(activity) }
        waitForArtwork("Song")
        assertEquals(1, paths.size)
    }

    private fun waitForArtwork(title: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Album artwork for $title", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun imageBytes(width: Int = 192, height: Int = width,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.WEBP_LOSSLESS): ByteArray = ByteArrayOutputStream().use { output ->
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(android.graphics.Color.BLUE)
            image.compress(format, 100, output)
            output.toByteArray()
        } finally { image.recycle() }
    }
}
