package com.ssytdlp.app

import android.app.Application
import android.graphics.Bitmap
import android.media.AudioManager
import android.view.TextureView
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.down
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.up
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.LinkedVideo
import com.ssytdlp.app.core.Session
import com.ssytdlp.app.core.SongMetadata
import com.ssytdlp.app.core.SongVideo
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.User
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp")
class SongVideoPlayerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val account = Account("https://music.example", User("owner"),
        Session("test", "2099-01-01T00:00:00Z"))
    private val stream = "/api/jobs/source/video/song.mp3?v=2"
    private fun original() = """{"status":"original","streamUrl":"$stream"}""".toResponseBody("application/json".toMediaType())
    private val api = ServerApi({ account }, {}, OkHttpClient.Builder().addInterceptor { chain ->
        val probe = chain.request().url.queryParameter("format") == "hls"
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (probe) 200 else 404)
            .message("Test response").body(if (probe) original() else "Video unavailable".toResponseBody()).build()
    }.build())
    private val track = Track("source", "song.mp3", streamUrl = "/api/jobs/source/stream/song.mp3")
    private lateinit var cache: AudioCache
    private val leases = mutableListOf<AudioCache.Handle>()

    @Before fun setup() {
        cache = AudioCache(compose.activity).apply { setAccount(account) }
    }

    @After fun cleanup() {
        leases.forEach { it.close() }
        cache.setAccount(null)
    }

    private fun lease() = cache.acquire(account, api.playbackCalls(account)).also { leases.add(it) }

    private fun png(): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    @Test fun videoDetailsFollowQualitySourceAndTrackChangesInEmbeddedAndFullscreenViews() {
        val video = track.copy(name = "movie.MP4", mediaType = "video")
        val state = mutableStateOf(PlaybackState(track = video,
            videoInfo = VideoPlaybackInfo("mp4", 480, false)))
        compose.setContent {
            MaterialTheme { PlayerMediaSurface(null, state.value, Modifier.size(300.dp)) }
        }
        compose.onNodeWithText("MP4 | 480p | Streaming from server").assertIsDisplayed()
        compose.onNodeWithContentDescription("Expand video to full screen").performClick()
        compose.onNodeWithText("MP4 | 480p | Streaming from server").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(videoInfo = VideoPlaybackInfo("mp4", 1080, true)) }
        compose.onNodeWithText("MP4 | 1080p | Playing from local cache").assertIsDisplayed()
        compose.runOnIdle {
            state.value = PlaybackState(track = video.copy(name = "next.webm"))
        }
        compose.onNodeWithText("WEBM | Unknown quality | Checking playback source...").assertIsDisplayed()
        compose.onNodeWithText("MP4 | 1080p | Playing from local cache").assertDoesNotExist()
        compose.onNodeWithContentDescription("Exit full screen video").performClick()
        compose.onNodeWithText("WEBM | Unknown quality | Checking playback source...").assertIsDisplayed()
        compose.runOnIdle { state.value = PlaybackState(track = track) }
        compose.onNodeWithTag("video-playback-info").assertDoesNotExist()
    }

    @Test fun videoQualityUsesTheDecodedShortDimensionAndExtrasRejectOtherMedia() {
        assertEquals(480, androidx.media3.common.VideoSize(854, 480).qualityHeight)
        assertEquals(1080, androidx.media3.common.VideoSize(1080, 1920).qualityHeight)
        assertNull(androidx.media3.common.VideoSize.UNKNOWN.qualityHeight)
        val info = VideoPlaybackInfo("m3u8", 480, true)
        val bundle = info.toBundle("current")
        assertEquals(info, VideoPlaybackInfo.fromBundle(bundle, "current"))
        assertNull(VideoPlaybackInfo.fromBundle(bundle, "next"))
        val unknown = VideoPlaybackInfo()
        assertEquals(unknown, VideoPlaybackInfo.fromBundle(unknown.toBundle("current"), "current"))
    }

    @Test fun linkedVideoFailureLogsHttpStatusAndUnderlyingCauseWithoutStreamDetails() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        DebugLog.initialize(compose.activity)
        val writer = ReflectionHelpers.getField<ThreadPoolExecutor>(DebugLog, "writer")
        try {
            assertTrue(DebugLog.setEnabled(true, DebugLogMode.FULL))
            writer.submit {}.get(5, TimeUnit.SECONDS)
            assertTrue(DebugLog.clear())
            compose.setContent {
                MaterialTheme {
                    PlayerMediaSurface(null, PlaybackState(track = track), Modifier.size(300.dp),
                        linkedStream = stream, api = api, account = account, cache = cache)
                }
            }
            compose.waitUntil(10_000) {
                compose.onAllNodes(androidx.compose.ui.test.hasText("Retry video")).fetchSemanticsNodes().isNotEmpty()
            }
            writer.submit {}.get(5, TimeUnit.SECONDS)
            val text = DebugLog.read()
            assertTrue(text.contains("VIDEO_LINKED_STARTED"))
            assertTrue(text.contains("VIDEO_LOAD_FAILED status=404"))
            assertTrue(text.contains("VIDEO_PLAYBACK_FAILED status="))
            assertTrue(text.contains("VIDEO_FAILURE_CAUSE status=404"))
            listOf(stream, account.origin, "Video unavailable", track.name).forEach {
                assertFalse(it, text.contains(it))
            }
        } finally {
            DebugLog.setEnabled(false)
            writer.submit {}.get(5, TimeUnit.SECONDS)
            DebugLog.clear()
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test fun videoLoadingExplainsPreparationAndTranscodingInEmbeddedAndFullscreenPlayers() {
        val video = track.copy(name = "movie.avi", mediaType = "video")
        val state = mutableStateOf(PlaybackState(track = video, buffering = true,
            videoPreparation = VideoPreparation.CHECKING))
        compose.setContent {
            MaterialTheme { PlayerArtwork(state.value, null, Modifier.size(300.dp)) }
        }
        compose.onNodeWithText("Checking video availability...").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(videoPreparation = VideoPreparation.TRANSCODING) }
        compose.onNodeWithText("Waiting for the first video segments...").assertIsDisplayed()
        compose.onNodeWithContentDescription("Expand video to full screen").performClick()
        compose.onNodeWithText("Waiting for the first video segments...").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(videoPreparation = VideoPreparation.GROWING) }
        compose.onNodeWithText("Buffering video while the server transcodes...").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(videoPreparation = null) }
        compose.onNodeWithText("Buffering video while the server transcodes...").assertDoesNotExist()
        compose.onNodeWithText("Buffering video...").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(buffering = false) }
        compose.onNodeWithText("Buffering video...").assertDoesNotExist()
        compose.onNodeWithContentDescription("Exit full screen video").performClick()
        compose.onNodeWithText("Buffering video...").assertDoesNotExist()
    }

    @Test fun photosUseThePlayerSurfaceWithoutAudioDisplayOptionsAndCanExpandAndZoom() {
        val photo = track.copy(name = "holiday.jpg", title = "Holiday", mediaType = "image")
        val state = PlaybackState(track = photo, queue = listOf(photo))
        compose.setContent {
            MaterialTheme {
                PlayerArtwork(state, null, Modifier.size(300.dp), display = PlayerDisplay.AUDIO_VISUALIZER)
            }
        }
        compose.onNodeWithContentDescription("Photo for Holiday").assertIsDisplayed()
        compose.onNodeWithContentDescription("Audio visualizer").assertDoesNotExist()
        compose.onNodeWithContentDescription("Expand photo to full screen").performClick()
        compose.onNodeWithContentDescription("Zoom in photo").performClick()
        compose.onNodeWithTag("fullscreen-video").assert(
            androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Zoom 125%"))
        compose.onNodeWithContentDescription("Reset photo zoom").performClick()
        compose.onNodeWithContentDescription("Exit full screen photo").performClick()
        compose.onNodeWithContentDescription("Expand photo to full screen").assertIsDisplayed()
    }

    @Test fun fullscreenAlbumArtFollowsAMixedQueueInTheSameWindow() {
        val song = track.copy(title = "With cover")
        val photo = Track("source", "photo.png", mediaType = "image", streamUrl = "/api/stream/photo.png")
        val video = Track("source", "film.mp4", mediaType = "video", streamUrl = "/api/stream/film.mp4")
        val noCover = track.copy(name = "other.mp3", title = "No cover", streamUrl = "/api/stream/other.mp3")
        val queue = listOf(song, photo, video, noCover)
        val bytes = png()
        val metadata = SongMetadata(artwork = "data:image/png;base64,${java.util.Base64.getEncoder().encodeToString(bytes)}")
        val mediaApi = ServerApi({ account }, {}, OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Photo").body(bytes.toResponseBody()).build()
        }.build())
        var state by mutableStateOf(PlaybackState(connected = true, track = song, queue = queue))
        val player = compose.runOnIdle {
            ExoPlayer.Builder(compose.activity).build().apply {
                setMediaItems(queue.map { it.toMediaItem(mediaApi) })
                addListener(object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        state = state.copy(track = mediaItem?.asTrack(), index = currentMediaItemIndex)
                    }
                })
            }
        }
        try {
            compose.setContent {
                MaterialTheme {
                    PlayerArtwork(state, metadata.takeIf { state.track == song }, Modifier.size(300.dp),
                        controller = player, api = mediaApi, account = account, audioCache = cache)
                }
            }
            compose.onNodeWithContentDescription("Expand album art to full screen").performClick()
            val dialog = compose.runOnIdle { ShadowDialog.getLatestDialog() }
            fun assertFullscreen(description: String) {
                compose.onNodeWithTag("fullscreen-video").assertIsDisplayed().assert(hasContentDescription(description))
                compose.runOnIdle { assertSame(dialog, ShadowDialog.getLatestDialog()); assertTrue(dialog.isShowing) }
            }
            assertFullscreen("Album art for With cover")
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasContentDescription("Album artwork")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("Zoom in album art").performClick()
            compose.onNodeWithContentDescription("Next track").performClick()
            assertFullscreen("Photo for photo")
            compose.onNodeWithContentDescription("Zoom out photo").assertIsNotEnabled()
            compose.waitUntil(5_000) {
                compose.onAllNodes(androidx.compose.ui.test.hasTestTag("player-photo")).fetchSemanticsNodes().isNotEmpty()
            }
            // A transition from outside the fullscreen controls follows the same current item.
            compose.runOnIdle { player.seekToNextMediaItem() }
            assertFullscreen("Video for film")
            compose.runOnIdle { assertSame(player, fullscreenPlayerView().player) }
            compose.onNodeWithContentDescription("Next track").performClick()
            assertFullscreen("Album art for No cover")
            compose.onNodeWithContentDescription("Album artwork unavailable").assertIsDisplayed()
            compose.onNodeWithContentDescription("Previous track").performClick()
            assertFullscreen("Video for film")
            compose.runOnUiThread { dialog.onBackPressed() }
            compose.onNodeWithTag("fullscreen-video").assertDoesNotExist()
            compose.onNodeWithContentDescription("Expand video to full screen").assertIsDisplayed()
            compose.runOnIdle {
                assertTrue(player.matchesQueue(queue))
                assertEquals(video, player.currentMediaItem?.asTrack())
            }
        } finally { compose.runOnUiThread { player.release() } }
    }

    @Test fun photosLoadIntoThePhoneUiWithoutAnExoPlayerImageOutputAndClearOnTrackChanges() {
        val bytes = png()
        val api = ServerApi({ account }, {}, OkHttpClient.Builder().addInterceptor { chain ->
            val found = chain.request().url.encodedPath.endsWith("holiday.png")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (found) 200 else 404).message("Photo")
                .body((if (found) bytes else ByteArray(0)).toResponseBody()).build()
        }.build())
        val track = mutableStateOf(track.copy(name = "holiday.png", title = "Holiday",
            mediaType = "image", streamUrl = "/api/stream/holiday.png"))
        compose.setContent {
            MaterialTheme {
                PlayerArtwork(PlaybackState(track = track.value), null, Modifier.size(300.dp),
                    api = api, account = account, audioCache = cache)
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag("player-photo")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("player-photo").assertIsDisplayed()
        compose.onNodeWithContentDescription("Expand photo to full screen").performClick()
        compose.onNodeWithTag("player-photo").assertIsDisplayed()
        compose.onNodeWithContentDescription("Exit full screen photo").performClick()
        compose.runOnIdle {
            track.value = track.value.copy(name = "missing.png", streamUrl = "/api/stream/missing.png")
        }
        compose.onNodeWithTag("player-photo").assertDoesNotExist()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("Retry photo")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun videoIsMutedAndTracksPauseBufferingSpeedAndSeeksWithinTheDriftThreshold() {
        compose.runOnUiThread {
            val video = createSongVideoPlayer(compose.activity, lease(), api, account, stream)
            try {
                assertEquals(0f, video.volume)
                assertTrue(video.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
                val playing = PlaybackState(track = track, playing = true, position = 50_000, speed = 1.5f)
                synchronizeSongVideo(video, playing)
                assertEquals(50_000L, video.currentPosition)
                assertEquals(1.5f, video.playbackParameters.speed)
                assertTrue(video.playWhenReady)
                video.seekTo(49_800)
                synchronizeSongVideo(video, playing)
                assertEquals(49_800L, video.currentPosition)
                video.seekTo(49_799)
                synchronizeSongVideo(video, playing)
                assertEquals(50_000L, video.currentPosition)
                video.seekTo(49_950)
                synchronizeSongVideo(video, playing, forceSeek = true)
                assertEquals(50_000L, video.currentPosition)
                synchronizeSongVideo(video, playing.copy(buffering = true))
                assertFalse(video.playWhenReady)
                synchronizeSongVideo(video, playing.copy(playing = false, position = 12_345))
                assertEquals(12_345L, video.currentPosition)
                assertFalse(video.playWhenReady)
                synchronizeSongVideo(video, playing.copy(error = "Audio failed"))
                assertFalse(video.playWhenReady)
            } finally { video.release() }
        }
    }

    @Test fun synchronizationReadsTheLiveAudioClockAndNeverReplacesOrRestartsTheQueue() {
        compose.runOnUiThread {
            val audio = ExoPlayer.Builder(compose.activity).build()
            val video = createSongVideoPlayer(compose.activity, lease(), api, account, stream)
            val next = track.copy(name = "next.mp3", streamUrl = "/api/jobs/source/stream/next.mp3")
            try {
                audio.setMediaItems(listOf(track.toMediaItem(api), next.toMediaItem(api)))
                audio.seekTo(0, 42_000)
                audio.setPlaybackSpeed(1.25f)
                synchronizeSongVideo(video, PlaybackState(track = track, position = 1_000), audio)
                assertEquals(42_000L, video.currentPosition)
                assertEquals(1.25f, video.playbackParameters.speed)
                assertFalse(video.playWhenReady)
                assertEquals(42_000L, audio.currentPosition)
                assertEquals(0, audio.currentMediaItemIndex)
                assertEquals(listOf(track, next), (0 until audio.mediaItemCount).map { audio.getMediaItemAt(it).asTrack() })
                assertFalse(audio.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
                video.playWhenReady = true
                audio.seekTo(1, 3_000)
                synchronizeSongVideo(video, PlaybackState(track = track), audio)
                assertFalse(video.playWhenReady)
                assertEquals(42_000L, video.currentPosition)
                synchronizeSongVideo(video, PlaybackState(track = next), audio, forceSeek = true)
                assertEquals(3_000L, video.currentPosition)
                assertEquals(next, audio.currentMediaItem!!.asTrack())
                assertEquals(3_000L, audio.currentPosition)
            } finally { video.release(); audio.release() }
        }
    }

    @Test fun videoResourcesAreReleasedOnBackgroundDisplayChangesAndAccountChanges() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle = registry
        }
        var visible by mutableStateOf(true)
        var currentAccount by mutableStateOf(account)
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                MaterialTheme {
                    if (visible) PlayerMediaSurface(null, PlaybackState(track = track), Modifier.size(300.dp, 180.dp),
                        linkedStream = stream, api = api, account = currentAccount, cache = cache)
                }
            }
        }
        val first = compose.runOnIdle { playerView().player as ExoPlayer }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.runOnIdle { assertNull(playerView().player); assertTrue(first.isReleased) }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        val resumed = compose.runOnIdle { playerView().player as ExoPlayer }
        assertNotSame(first, resumed)
        compose.runOnIdle {
            currentAccount = account.copy(user = User("other"))
            cache.setAccount(currentAccount)
        }
        compose.runOnIdle { assertTrue(resumed.isReleased) }
        val replacement = compose.runOnIdle { playerView().player as ExoPlayer }
        compose.runOnIdle { visible = false }
        compose.onNodeWithTag("linked-song-video").assertDoesNotExist()
        compose.runOnIdle { assertTrue(replacement.isReleased) }
    }

    @Test fun linkedVideoFullscreenReusesPlayerAndStillReleasesResourcesInBackground() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle = registry
        }
        var currentAccount by mutableStateOf(account)
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                MaterialTheme {
                    PlayerMediaSurface(null, PlaybackState(track = track, position = 12_345), Modifier.size(300.dp, 180.dp),
                        linkedStream = stream, api = api, account = currentAccount, cache = cache)
                }
            }
        }
        val first = compose.runOnIdle { playerView().player as ExoPlayer }
        compose.onNodeWithContentDescription("Expand video to full screen").performClick()
        compose.onNodeWithTag("fullscreen-video").assertIsDisplayed()
        compose.runOnIdle {
            assertSame(first, fullscreenPlayerView().player)
            assertFalse(first.isReleased)
            assertEquals(12_345L, first.currentPosition)
            assertEquals(0f, first.volume)
            assertFalse(compose.activity.findViewById<ViewGroup>(android.R.id.content)
                .descendants.filterIsInstance<PlayerView>().any())
        }
        compose.onNodeWithContentDescription("Exit full screen video").performClick()
        compose.onNodeWithTag("fullscreen-video").assertDoesNotExist()
        compose.runOnIdle { assertSame(first, playerView().player); assertFalse(first.isReleased) }
        compose.onNodeWithContentDescription("Expand video to full screen").performClick()
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.runOnIdle { assertTrue(first.isReleased); assertNull(fullscreenPlayerView().player) }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        val resumed = compose.runOnIdle { fullscreenPlayerView().player as ExoPlayer }
        assertNotSame(first, resumed)
        compose.runOnIdle {
            currentAccount = account.copy(user = User("other"))
            cache.setAccount(currentAccount)
        }
        compose.onNodeWithTag("fullscreen-video").assertDoesNotExist()
        compose.runOnIdle { assertTrue(resumed.isReleased) }
        compose.onNodeWithContentDescription("Expand video to full screen").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [26, 34], qualifiers = "w800dp-h360dp-land")
    fun standaloneVideoFullscreenFillsWindowAndBackRestoresTheSameQueueAndPosition() {
        lateinit var video: ExoPlayer
        val videoTrack = track.copy(mediaType = "video")
        compose.runOnUiThread {
            video = ExoPlayer.Builder(compose.activity).build()
            video.setMediaItem(videoTrack.toMediaItem(api))
            video.seekTo(23_456)
        }
        try {
            compose.setContent {
                MaterialTheme {
                    PlayerArtwork(PlaybackState(track = videoTrack), null, Modifier.size(300.dp, 180.dp),
                        controller = video)
                }
            }
            compose.onNodeWithContentDescription("Expand video to full screen").performClick()
            compose.onNodeWithContentDescription("Exit full screen video").assertIsDisplayed()
            val fullscreenBounds = compose.onNodeWithTag("fullscreen-video").fetchSemanticsNode().boundsInRoot
            compose.runOnIdle {
                val window = ShadowDialog.getLatestDialog().window!!
                assertSame(video, fullscreenPlayerView().player)
                assertEquals(window.decorView.width.toFloat(), fullscreenBounds.width, 1f)
                assertEquals(window.decorView.height.toFloat(), fullscreenBounds.height, 1f)
                assertTrue(fullscreenBounds.width > 300 * compose.activity.resources.displayMetrics.density)
            }
            compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
            compose.onNodeWithTag("fullscreen-video").assertDoesNotExist()
            compose.onNodeWithContentDescription("Expand video to full screen").assertIsDisplayed()
            compose.runOnIdle {
                assertSame(video, playerView().player)
                assertFalse(video.isReleased)
                assertEquals(23_456L, video.currentPosition)
                assertEquals(1, video.mediaItemCount)
                assertEquals(videoTrack, video.currentMediaItem!!.asTrack())
            }
        } finally {
            compose.runOnUiThread { video.release() }
        }
    }

    @Test fun videoSourcesCannotSendAccountCredentialsOutsideTheSelectedServer() {
        compose.runOnUiThread {
            listOf("https://other.example/api/video", "http://music.example/api/video", "/app-login").forEach {
                assertThrows(IllegalArgumentException::class.java) {
                    createSongVideoPlayer(compose.activity, lease(), api, account, it)
                }
            }
        }
    }

    @Test
    @Config(sdk = [26, 34], qualifiers = "w800dp-h360dp-land")
    fun fullscreenControlsPlayPauseSeekAndNavigateTheExistingVideoQueueWithoutZooming() {
        lateinit var video: ExoPlayer
        val first = track.copy(mediaType = "video")
        val second = first.copy(name = "next.mp4", streamUrl = "/api/stream/next.mp4")
        val state = mutableStateOf(PlaybackState(connected = true, track = first,
            queue = listOf(first, second), position = 23_456, duration = 120_000))
        compose.runOnUiThread {
            video = ExoPlayer.Builder(compose.activity).build()
            video.setMediaItems(state.value.queue.map { it.toMediaItem(api) })
            video.seekTo(23_456)
        }
        try {
            compose.setContent {
                MaterialTheme { PlayerArtwork(state.value, null, Modifier.size(300.dp, 180.dp), controller = video) }
            }
            compose.onNodeWithTag("fullscreen-video-controls").assertDoesNotExist()
            compose.onNodeWithContentDescription("Expand video to full screen").performClick()
            compose.onNodeWithTag("fullscreen-video-controls").assertIsDisplayed()
            val bounds = compose.onNodeWithTag("fullscreen-video-controls").fetchSemanticsNode().boundsInRoot
            compose.onNodeWithContentDescription("Zoom in video").performClick()
            assertEquals(bounds, compose.onNodeWithTag("fullscreen-video-controls").fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithContentDescription("Play").performClick()
            compose.runOnIdle {
                assertTrue(video.playWhenReady)
                state.value = state.value.copy(playing = true)
            }
            compose.onNodeWithContentDescription("Pause").performClick()
            compose.runOnIdle { assertFalse(video.playWhenReady) }
            compose.onNodeWithContentDescription("Playback position").performTouchInput {
                click(Offset(width * 0.75f, centerY))
            }
            compose.runOnIdle { assertTrue(video.currentPosition in 80_000..100_000) }
            compose.onNodeWithContentDescription("Shuffle").performClick()
            compose.runOnIdle { assertTrue(video.shuffleModeEnabled) }
            compose.onNodeWithContentDescription("Repeat: off").performClick()
            compose.runOnIdle {
                assertEquals(Player.REPEAT_MODE_ONE, video.repeatMode)
                video.shuffleModeEnabled = false
                video.repeatMode = Player.REPEAT_MODE_OFF
            }
            compose.onNodeWithContentDescription("Next track").performClick()
            compose.runOnIdle {
                assertEquals(1, video.currentMediaItemIndex)
                state.value = state.value.copy(track = video.currentMediaItem!!.asTrack(), index = video.currentMediaItemIndex)
            }
            compose.onNodeWithContentDescription("Zoom out video").assertIsNotEnabled()
            compose.onNodeWithTag("fullscreen-video").assert(hasContentDescription("Video for next"))
            compose.onNodeWithContentDescription("Previous track").performClick()
            compose.runOnIdle {
                assertEquals(0, video.currentMediaItemIndex)
                assertEquals(listOf(first, second), (0 until video.mediaItemCount).map { video.getMediaItemAt(it).asTrack() })
                assertSame(video, fullscreenPlayerView().player)
            }
            compose.onNodeWithContentDescription("Exit full screen video").performClick()
            compose.onNodeWithTag("fullscreen-video-controls").assertDoesNotExist()
            compose.runOnIdle { assertSame(video, playerView().player); assertFalse(video.isReleased) }
        } finally { compose.runOnUiThread { video.release() } }
    }

    @Test fun videoTenSecondButtonsBoundSeeksAndStayBesidePlayWithoutChangingAudioControls() {
        val video = track.copy(mediaType = "video")
        val state = mutableStateOf(PlaybackState(track = video, queue = listOf(video),
            position = 5_000, duration = 60_000, sourceDurationMs = 180_000))
        var target = -1L
        compose.setContent {
            MaterialTheme { PlayerTransport(state.value, { target = it }, {}, {}, {}, {}, {}) }
        }
        val back = compose.onNodeWithContentDescription("Seek back 10 seconds")
        val forward = compose.onNodeWithContentDescription("Seek forward 10 seconds")
        val play = compose.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot
        assertTrue(back.fetchSemanticsNode().boundsInRoot.right <= play.left)
        assertTrue(forward.fetchSemanticsNode().boundsInRoot.left >= play.right)
        back.performClick()
        compose.runOnIdle { assertEquals(0L, target); state.value = state.value.copy(position = 55_000) }
        forward.performClick()
        compose.runOnIdle { assertEquals(60_000L, target); state.value = state.value.copy(isSeekable = false) }
        back.assertIsNotEnabled()
        forward.assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(track = track) }
        back.assertDoesNotExist()
        forward.assertDoesNotExist()
    }

    @Test fun fullscreenSeekingUpdatesThePlayerBeforeTheFingerIsLifted() {
        lateinit var video: ExoPlayer
        val videoTrack = track.copy(mediaType = "video")
        compose.runOnUiThread {
            video = ExoPlayer.Builder(compose.activity).build()
            video.setMediaItem(videoTrack.toMediaItem(api))
            video.seekTo(20_000)
        }
        try {
            compose.setContent {
                MaterialTheme {
                    PlayerMediaSurface(video, PlaybackState(track = videoTrack, position = 20_000,
                        duration = 60_000, sourceDurationMs = 120_000), Modifier.size(300.dp, 180.dp))
                }
            }
            compose.onNodeWithContentDescription("Expand video to full screen").performClick()
            val surface = compose.onNodeWithTag("video-zoom-surface")
            surface.performTouchInput {
                down(Offset(width * 0.3f, height * 0.5f))
                moveTo(Offset(width * 0.5f, height * 0.5f), delayMillis = 300)
            }
            compose.runOnIdle { assertTrue(video.currentPosition in 35_000..50_000) }
            surface.performTouchInput { moveTo(Offset(width * 0.8f, height * 0.5f), delayMillis = 300) }
            compose.runOnIdle { assertEquals(60_000L, video.currentPosition) }
            surface.performTouchInput { up() }

            val slider = compose.onNodeWithContentDescription("Playback position")
            slider.performTouchInput {
                down(Offset(width * 0.1f, centerY))
                moveTo(Offset(width * 0.3f, centerY), delayMillis = 300)
            }
            compose.runOnIdle { assertTrue(video.currentPosition in 25_000..45_000) }
            slider.performTouchInput { moveTo(Offset(width * 0.8f, centerY), delayMillis = 300) }
            compose.runOnIdle { assertEquals(60_000L, video.currentPosition) }
            slider.performTouchInput { up() }
        } finally { compose.runOnUiThread { video.release() } }
    }

    @Test fun fullscreenVideoSwipesAdjustWindowBrightnessMediaVolumeAndBoundedPosition() {
        lateinit var video: ExoPlayer
        val videoTrack = track.copy(mediaType = "video")
        val audio = compose.activity.getSystemService(AudioManager::class.java)
        val initialVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        compose.runOnUiThread {
            video = ExoPlayer.Builder(compose.activity).build()
            video.setMediaItem(videoTrack.toMediaItem(api))
            video.seekTo(20_000)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0)
        }
        try {
            compose.setContent {
                MaterialTheme {
                    PlayerMediaSurface(video, PlaybackState(track = videoTrack, position = 20_000,
                        duration = 60_000, sourceDurationMs = 180_000), Modifier.size(300.dp, 180.dp))
                }
            }
            compose.onNodeWithContentDescription("Expand video to full screen").performClick()
            compose.onNodeWithTag("fullscreen-video").assertIsDisplayed()
            val window = ShadowDialog.getLatestDialog().window!!
            compose.runOnIdle { window.attributes = window.attributes.apply { screenBrightness = 0.4f } }
            compose.onNodeWithTag("video-zoom-surface").performTouchInput {
                swipe(Offset(width * 0.25f, height * 0.6f), Offset(width * 0.25f, height * 0.3f))
            }
            compose.runOnIdle {
                assertTrue(window.attributes.screenBrightness > 0.6f)
                assertEquals(20_000L, video.currentPosition)
            }
            compose.onNodeWithTag("video-zoom-surface").performTouchInput {
                swipe(Offset(width * 0.25f, height * 0.3f), Offset(width * 0.25f, height * 0.6f))
            }
            compose.runOnIdle { assertTrue(window.attributes.screenBrightness < 0.5f) }
            compose.onNodeWithTag("video-zoom-surface").performTouchInput {
                swipe(Offset(width * 0.75f, height * 0.6f), Offset(width * 0.75f, height * 0.3f))
            }
            val raisedVolume = compose.runOnIdle {
                audio.getStreamVolume(AudioManager.STREAM_MUSIC).also { assertTrue(it > 1) }
            }
            compose.onNodeWithTag("video-zoom-surface").performTouchInput {
                swipe(Offset(width * 0.75f, height * 0.3f), Offset(width * 0.75f, height * 0.6f))
            }
            compose.runOnIdle { assertTrue(audio.getStreamVolume(AudioManager.STREAM_MUSIC) < raisedVolume) }
            compose.onNodeWithTag("video-zoom-surface").performTouchInput {
                swipe(Offset(width * 0.2f, height * 0.5f), Offset(width * 0.8f, height * 0.5f))
            }
            compose.runOnIdle { assertEquals(60_000L, video.currentPosition) }
            compose.onNodeWithTag("video-zoom-surface").performTouchInput {
                swipe(Offset(width * 0.8f, height * 0.5f), Offset(width * 0.2f, height * 0.5f))
            }
            compose.runOnIdle {
                assertEquals(0L, video.currentPosition)
                assertEquals(1f, fullscreenPlayerView().scaleX, 0f)
            }
            compose.onNodeWithContentDescription("Exit full screen video").performClick()
            compose.runOnIdle { assertEquals(-1f, window.attributes.screenBrightness, 0f) }
        } finally {
            compose.runOnUiThread {
                video.release()
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, initialVolume, 0)
            }
        }
    }

    @Test fun linkedPictureReportsItsPublishedRangeOnTheSongSeekBarInBothViews() {
        val segment = ZipInputStream(requireNotNull(javaClass.getResourceAsStream("/hls/black-event.zip"))).use {
            checkNotNull(it.nextEntry)
            it.readBytes()
        }
        val videoApi = ServerApi({ account }, {}, OkHttpClient.Builder().addInterceptor { chain ->
            val body = if (chain.request().url.queryParameter("asset") == null)
                ("#EXTM3U\n#EXT-X-PLAYLIST-TYPE:EVENT\n#EXT-X-START:TIME-OFFSET=0\n#EXT-X-TARGETDURATION:4\n" +
                    "#EXTINF:4,\n$stream&format=hls&asset=${"a".repeat(64)}%2F480p%2Fsegment-000000.ts\n")
                    .toResponseBody("application/vnd.apple.mpegurl".toMediaType())
            else segment.toResponseBody("video/mp2t".toMediaType())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build())
        val song = track.copy(videoUrl = "source", linkedVideo = LinkedVideo("source", "completed", streamUrl = stream))
        val state = PlaybackState(track = song, queue = listOf(song), duration = 120_000L)
        val ready = mutableStateOf<Long?>(null)
        val audio = compose.runOnIdle { ExoPlayer.Builder(compose.activity).build().apply { setMediaItem(song.toMediaItem(videoApi)) } }
        try {
            compose.setContent {
                MaterialTheme {
                    Column {
                        PlayerArtwork(state, null, Modifier.size(300.dp, 200.dp), controller = audio, display = PlayerDisplay.VIDEO,
                            api = videoApi, account = account, audioCache = cache, linkedVideoEnd = ready)
                        PlayerTransport(state, audio::seekTo, {}, {}, {}, {}, {}, videoReadyEndMs = ready.value)
                    }
                }
            }
            compose.waitUntil(10_000) { compose.runOnIdle { ready.value == 4_000L } }
            val position = hasContentDescription("Playback position")
            val range = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                "0:00. Seekable: 0:00 to 2:00. Video ready through 0:04")
            compose.onNode(position).assert(range)
            compose.onNodeWithContentDescription("Expand video to full screen").performClick()
            compose.onNode(position and hasAnyAncestor(hasTestTag("fullscreen-video-controls"))).assert(range)
                .performTouchInput { click(Offset(width * 0.75f, centerY)) }
            compose.runOnIdle { assertTrue(audio.currentPosition in 80_000L..100_000L) }
        } finally { compose.runOnUiThread { audio.release() } }
    }

    @Test fun linkedFullscreenControlsOperateTheAudioInsteadOfTheMutedVideo() {
        lateinit var audio: ExoPlayer
        val next = track.copy(name = "next.mp3", streamUrl = "/api/stream/next.mp3")
        val state = mutableStateOf(PlaybackState(connected = true, track = track,
            queue = listOf(track, next), position = 12_345, duration = 120_000))
        compose.runOnUiThread {
            audio = ExoPlayer.Builder(compose.activity).build()
            audio.setMediaItems(state.value.queue.map { it.toMediaItem(api) })
            audio.seekTo(12_345)
        }
        try {
            compose.setContent {
                MaterialTheme {
                    PlayerArtwork(state.value, null, Modifier.size(300.dp, 180.dp), controller = audio,
                        display = PlayerDisplay.VIDEO, songVideo = if (state.value.track == track)
                            SongVideo("source", LinkedVideo("source", "completed", streamUrl = stream))
                        else SongVideo(null, null), api = api, account = account, audioCache = cache)
                }
            }
            val video = compose.runOnIdle { playerView().player as ExoPlayer }
            compose.onNodeWithContentDescription("Expand video to full screen").performClick()
            val dialog = compose.runOnIdle { ShadowDialog.getLatestDialog() }
            compose.onNodeWithTag("fullscreen-video-controls").assertIsDisplayed()
            compose.onNodeWithContentDescription("Play").performClick()
            compose.runOnIdle {
                assertTrue(audio.playWhenReady)
                state.value = state.value.copy(playing = true)
            }
            compose.onNodeWithContentDescription("Pause").performClick()
            compose.runOnIdle { assertFalse(audio.playWhenReady) }
            compose.onNodeWithContentDescription("Playback position").performTouchInput {
                click(Offset(width * 0.75f, centerY))
            }
            compose.runOnIdle {
                assertTrue(audio.currentPosition in 80_000..100_000)
                assertEquals(audio.currentPosition, video.currentPosition)
                assertEquals(0f, video.volume)
                assertTrue(video.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
            }
            compose.onNodeWithContentDescription("Next track").performClick()
            compose.runOnIdle {
                assertEquals(1, audio.currentMediaItemIndex)
                assertEquals(2, audio.mediaItemCount)
                assertEquals(1, video.mediaItemCount)
                state.value = state.value.copy(track = audio.currentMediaItem!!.asTrack(), index = audio.currentMediaItemIndex)
            }
            compose.onNodeWithTag("fullscreen-video").assert(hasContentDescription("Album art for next"))
            compose.runOnIdle { assertSame(dialog, ShadowDialog.getLatestDialog()); assertTrue(video.isReleased) }
            compose.onNodeWithContentDescription("Exit full screen album art").performClick()
            compose.onNodeWithContentDescription("Expand album art to full screen").assertIsDisplayed()
        } finally { compose.runOnUiThread { audio.release() } }
    }

    @Test
    @Config(sdk = [26, 34], qualifiers = "w800dp-h360dp-land")
    fun fullscreenVideoPinchesPansAndResetsWithoutChangingPlayback() {
        lateinit var video: ExoPlayer
        val videoTrack = track.copy(mediaType = "video")
        compose.runOnUiThread {
            video = ExoPlayer.Builder(compose.activity).build()
            video.setMediaItem(videoTrack.toMediaItem(api))
            video.seekTo(23_456)
        }
        try {
            compose.setContent {
                MaterialTheme {
                    PlayerMediaSurface(video, PlaybackState(track = videoTrack), Modifier.size(300.dp, 180.dp))
                }
            }
            compose.onNodeWithContentDescription("Expand video to full screen").performClick()
            compose.onNodeWithTag("video-zoom-surface").performTouchInput {
                val near = Offset(width * 0.1f, 0f)
                val far = Offset(width * 0.3f, 0f)
                pinch(center - near, center - far, center + near, center + far, durationMillis = 600)
            }
            compose.runOnIdle {
                val view = fullscreenPlayerView()
                assertTrue(view.videoSurfaceView is TextureView)
                assertTrue(view.scaleX > 1f)
                assertEquals(view.scaleX, view.scaleY, 0f)
                assertSame(video, view.player)
            }
            compose.onNodeWithTag("video-zoom-surface").performTouchInput {
                swipe(center, center + Offset(width * 0.35f, height * 0.2f), durationMillis = 600)
            }
            compose.runOnIdle {
                val view = fullscreenPlayerView()
                assertTrue(view.translationX > 0f)
                assertTrue(view.translationY > 0f)
                assertTrue(view.translationX <= view.width * (view.scaleX - 1f) / 2f)
                assertTrue(view.translationY <= view.height * (view.scaleY - 1f) / 2f)
            }
            repeat(8) { compose.onNodeWithContentDescription("Zoom in video").performClick() }
            compose.onNodeWithContentDescription("Zoom in video").assertIsNotEnabled()
            assertEquals("Zoom 500%", compose.onNodeWithTag("fullscreen-video")
                .fetchSemanticsNode().config[SemanticsProperties.StateDescription])
            compose.runOnIdle { assertEquals(5f, fullscreenPlayerView().scaleX, 0f) }
            compose.onNodeWithContentDescription("Reset video zoom").performClick()
            compose.onNodeWithContentDescription("Zoom out video").assertIsNotEnabled()
            compose.runOnIdle {
                val view = fullscreenPlayerView()
                assertEquals(1f, view.scaleX, 0f)
                assertEquals(0f, view.translationX, 0f)
                assertEquals(0f, view.translationY, 0f)
            }
            compose.onNodeWithContentDescription("Zoom in video").performClick()
            compose.onNodeWithContentDescription("Zoom out video").performClick()
            compose.runOnIdle { assertEquals(1f, fullscreenPlayerView().scaleX, 0f) }
            compose.onNodeWithContentDescription("Zoom in video").performClick()
            compose.onNodeWithContentDescription("Exit full screen video").performClick()
            compose.runOnIdle { assertEquals(1f, playerView().scaleX, 0f) }
            compose.onNodeWithContentDescription("Expand video to full screen").performClick()
            compose.runOnIdle {
                assertEquals(1f, fullscreenPlayerView().scaleX, 0f)
                assertSame(video, fullscreenPlayerView().player)
                assertEquals(23_456L, video.currentPosition)
                assertEquals(1, video.mediaItemCount)
                assertEquals(videoTrack, video.currentMediaItem!!.asTrack())
            }
        } finally {
            compose.runOnUiThread { video.release() }
        }
    }

    @Test fun videoZoomKeepsThePinchFocusAndClampsPanningAtBothScaleLimits() {
        val size = IntSize(800, 400)
        val zoom = VideoZoomState().transform(2f, Offset.Zero, Offset(600f, 200f), size)
        assertEquals(2f, zoom.scale, 0f)
        assertEquals(Offset(-200f, 0f), zoom.offset)
        val upper = zoom.transform(10f, Offset(10_000f, -10_000f), Offset(400f, 200f), size)
        assertEquals(5f, upper.scale, 0f)
        assertEquals(Offset(1_600f, -800f), upper.offset)
        val lower = upper.transform(0.01f, Offset(100f, 100f), Offset(200f, 100f), size)
        assertEquals(1f, lower.scale, 0f)
        assertEquals(Offset.Zero, lower.offset)
    }

    @Test fun linkedVideoFillsTheSharedCacheAndReopensWithoutNetworkRequests() {
        val samples = 8_000
        val bytes = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(samples * 2)
        }.array()
        val requests = AtomicInteger()
        val videoApi = ServerApi({ account }, {}, OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            if (chain.request().url.queryParameter("format") == "hls")
                return@addInterceptor Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("Original available").body(original()).build()
            val start = chain.request().header("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (start == 0) 200 else 206).message("Video")
                .header("Content-Type", "audio/wav")
                .apply { if (start > 0) header("Content-Range", "bytes $start-${bytes.lastIndex}/${bytes.size}") }
                .body(bytes.copyOfRange(start, bytes.size).toResponseBody()).build()
        }.build())
        var visible by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (visible) PlayerMediaSurface(null, PlaybackState(track = track, playing = true), Modifier.size(300.dp, 180.dp),
                    linkedStream = stream, api = videoApi, account = account, cache = cache)
            }
        }
        compose.waitUntil(10_000) {
            compose.runOnIdle { assertNull(playerView().player?.playerError) }
            runBlocking { cache.usedBytes() } == bytes.size.toLong()
        }
        compose.runOnIdle { visible = false }
        compose.onNodeWithTag("linked-song-video").assertDoesNotExist()
        compose.waitUntil(5_000) {
            File(compose.activity.noBackupFilesDir, "audio").listFiles().orEmpty()
                .all { !SimpleCache.isCacheFolderLocked(it) }
        }
        val downloads = requests.get()
        assertTrue(downloads > 0)
        cache = AudioCache(compose.activity).apply { setAccount(account) }
        val shared = lease()
        val source = shared.factory.createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(account.origin + stream).build())
            val cached = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) break
                cached.write(buffer, 0, count)
            }
            assertArrayEquals(bytes, cached.toByteArray())
        } finally {
            source.close()
            shared.close()
        }
        compose.runOnIdle { visible = true }
        compose.waitUntil(10_000) {
            compose.runOnIdle {
                val video = playerView().player
                video?.playbackState == Player.STATE_READY || video?.playbackState == Player.STATE_ENDED
            }
        }
        compose.runOnIdle { assertNull(playerView().player!!.playerError) }
        assertEquals(downloads, requests.get())
    }

    private fun playerView(): PlayerView =
        compose.activity.findViewById<ViewGroup>(android.R.id.content).descendants.filterIsInstance<PlayerView>().single()

    private fun fullscreenPlayerView(): PlayerView =
        (ShadowDialog.getLatestDialog().window!!.decorView as ViewGroup)
            .descendants.filterIsInstance<PlayerView>().single()
}
