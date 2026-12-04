package com.ssytdlp.app

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.image.ImageDecoder
import androidx.media3.exoplayer.image.ImageOutput
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.test.core.app.ApplicationProvider
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.Session
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.User
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ServerMediaSourceTest {
    private lateinit var account: Account
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before fun setup() {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server = MockWebServer().apply { useHttps(serverTls.sslSocketFactory(), false); start() }
        account = Account(server.url("/").newBuilder().host("localhost").build().toString().removeSuffix("/"),
            User("listener"), Session("test", "2099-01-01T00:00:00Z"))
        client = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
    }

    @After fun cleanup() { server.shutdown() }

    private fun api(respond: (Request) -> Pair<Int, ResponseBody>): ServerApi {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val value = Request.Builder().url(account.origin + request.path).headers(request.headers).build()
                val (code, body) = respond(value)
                return body.use {
                    MockResponse().setResponseCode(code).setHeader("Content-Type", body.contentType().toString())
                        .setBody(Buffer().write(body.bytes()))
                }
            }
        }
        return ServerApi({ account }, {}, client)
    }

    private fun json(body: String) = body.toResponseBody("application/json".toMediaType())
    private fun manifest() = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-ENDLIST\n"
        .toResponseBody("application/vnd.apple.mpegurl".toMediaType())

    @Test fun allServerVideoExtensionsUseAuthenticatedAdaptivePlaybackAndKeepOwnerAndRevision(): Unit = runBlocking {
        val seen = Collections.synchronizedList(mutableListOf<Request>())
        val api = api { request -> seen += request; 200 to manifest() }
        listOf("mp4", "m4v", "webm", "mov", "ogv", "mkv", "avi", "mpg", "mpeg").forEach { extension ->
            val playback = api.resolveVideoPlayback(account, "/api/jobs/job/stream/clip.$extension?userId=owner&v=7")
            assertEquals(MimeTypes.APPLICATION_M3U8, playback.mimeType)
            assertTrue(playback.url.contains("format=hls"))
        }
        assertEquals(9, seen.size)
        seen.forEach {
            assertEquals("Bearer test", it.header("Authorization"))
            assertEquals("owner", it.url.queryParameter("userId"))
            assertEquals("7", it.url.queryParameter("v"))
        }
    }

    @Test fun videosRequiringConversionWaitFor202AndOriginalResponsesBeforeUsingHls(): Unit = runBlocking {
        val calls = AtomicInteger()
        val phases = mutableListOf<VideoPreparation?>()
        val api = api {
            when (calls.incrementAndGet()) {
                1 -> 202 to json("""{"status":"preparing"}""")
                2 -> 200 to json("""{"status":"original","streamUrl":"/api/stream/movie.ogv"}""")
                else -> 200 to manifest()
            }
        }
        val playback = api.resolveVideoPlayback(account, "/api/stream/movie.ogv") { phases += it }
        assertEquals(3, calls.get())
        assertEquals(MimeTypes.APPLICATION_M3U8, playback.mimeType)
        assertEquals(listOf(VideoPreparation.CHECKING, VideoPreparation.TRANSCODING, null), phases)
    }

    @Test fun streamableOriginalVideosStartAfterOnePreparationRequestWithoutWaitingForTranscoding(): Unit = runBlocking {
        val seen = Collections.synchronizedList(mutableListOf<Request>())
        val api = api { request ->
            seen += request
            assertEquals("hls", request.url.queryParameter("format"))
            val path = request.url.newBuilder().removeAllQueryParameters("format").build().toString()
            200 to json("""{"status":"original","streamUrl":"$path"}""")
        }
        listOf("mp4", "M4V", "webm", "mov").forEachIndexed { index, extension ->
            val path = "/api/jobs/job/stream/clip.$extension?userId=owner&v=7"
            val phases = mutableListOf<VideoPreparation?>()
            val playback = api.resolveVideoPlayback(account, path) { phases += it }
            assertEquals(VideoPlayback(account.origin + path, null), playback)
            assertEquals(listOf(VideoPreparation.CHECKING, null), phases)
            assertEquals("Playback must not poll for a completed transcode or download media", index + 1, seen.size)
        }
        seen.forEach {
            assertEquals("Bearer test", it.header("Authorization"))
            assertEquals("owner", it.url.queryParameter("userId"))
            assertEquals("7", it.url.queryParameter("v"))
        }
    }

    @Test fun fullVideoDiagnosticsRecordPreparationHttpFailuresWithoutPrivateData() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        DebugLog.initialize(ApplicationProvider.getApplicationContext())
        val writer = ReflectionHelpers.getField<ThreadPoolExecutor>(DebugLog, "writer")
        try {
            assertTrue(DebugLog.setEnabled(true, DebugLogMode.FULL))
            writer.submit {}.get(5, TimeUnit.SECONDS)
            assertTrue(DebugLog.clear())
            val api = api { 404 to json("""{"error":"Song not found: private-title private-token"}""") }
            assertThrows(ApiException::class.java) {
                runBlocking { api.resolveVideoPlayback(account, "/api/stream/private-title.mp4?userId=private-owner&v=7") }
            }
            writer.submit {}.get(5, TimeUnit.SECONDS)
            val text = DebugLog.read()
            assertTrue(text.contains("VIDEO_PREPARATION_STARTED"))
            assertTrue(text.contains("VIDEO_PREPARATION_RESPONSE status=404"))
            assertTrue(text.contains("VIDEO_PREPARATION_FAILED status=404 exception=com.ssytdlp.app.ApiException"))
            listOf("private-title", "private-token", "private-owner", account.origin, "Song not found")
                .forEach { assertFalse(it, text.contains(it)) }

            assertTrue(DebugLog.setEnabled(true, DebugLogMode.REACTIVE))
            writer.submit {}.get(5, TimeUnit.SECONDS)
            assertTrue(DebugLog.clear())
            assertThrows(ApiException::class.java) {
                runBlocking { api.resolveVideoPlayback(account, "/api/stream/private-title.mp4") }
            }
            writer.submit {}.get(5, TimeUnit.SECONDS)
            assertFalse(DebugLog.read().contains("VIDEO_"))
        } finally {
            DebugLog.setEnabled(false)
            writer.submit {}.get(5, TimeUnit.SECONDS)
            DebugLog.clear()
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test fun originalStreamResponsesMustContainAValidSameServerUrl(): Unit = runBlocking {
        for (detail in listOf(
            """{"status":"original"}""",
            """{"status":"original","streamUrl":""}"""
        )) {
            val api = api { 200 to json(detail) }
            assertThrows(IOException::class.java) {
                runBlocking { api.resolveVideoPlayback(account, "/api/stream/movie.mp4") }
            }
        }
        val foreign = api { 200 to json("""{"status":"original","streamUrl":"https://other.example/movie.mp4"}""") }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { foreign.resolveVideoPlayback(account, "/api/stream/movie.mp4") }
        }
    }

    @Test fun disabledCachingAndPreparationFailuresAreNotPassedToTheMediaExtractor(): Unit = runBlocking {
        val disabled = api { 200 to json("""{"status":"disabled","streamUrl":"/api/stream/movie.mp4"}""") }
        assertEquals(VideoPlayback("${account.origin}/api/stream/movie.mp4", null),
            disabled.resolveVideoPlayback(account, "/api/stream/movie.mp4"))
        listOf("avi", "mkv", "mpg", "mpeg", "ogv").forEach {
            val error = assertThrows(IOException::class.java) {
                runBlocking { disabled.resolveVideoPlayback(account, "/api/stream/movie.$it") }
            }
            assertTrue(error.message.orEmpty().contains("requires video caching"))
        }
        val broken = api { 503 to json("""{"error":"FFmpeg is unavailable"}""") }
        val failure = assertThrows(ApiException::class.java) {
            runBlocking { broken.resolveVideoPlayback(account, "/api/stream/movie.avi") }
        }
        assertEquals("FFmpeg is unavailable", failure.message)
        val foreign = api { 200 to json("""{"status":"disabled","streamUrl":"https://other.example/movie.mp4"}""") }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { foreign.resolveVideoPlayback(account, "/api/stream/movie.mp4") }
        }
    }

    @Test fun cancellingVideoPreparationStopsPollingAndRejectsAnotherOwner(): Unit = runBlocking {
        val calls = AtomicInteger()
        val api = api { calls.incrementAndGet(); 202 to json("""{"status":"preparing"}""") }
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            api.resolveVideoPlayback(account, "/api/stream/movie.avi")
        }
        while (calls.get() == 0) delay(10)
        pending.cancelAndJoin()
        val count = calls.get()
        delay(2_100)
        assertEquals(count, calls.get())
        val nextOwner = account.copy(user = User("someone-else"))
        assertThrows(IOException::class.java) {
            runBlocking { api.resolveVideoPlayback(nextOwner, "/api/stream/movie.avi") }
        }
    }

    @Test fun videoSourceReadsFreshHlsManifestsWithoutLosingTheOriginalQueueIdentity() {
        val calls = AtomicInteger()
        val api = api { calls.incrementAndGet(); 200 to manifest() }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = DataSource.Factory { throw AssertionError("HLS manifests must not use the persistent cache.") }
        val track = Track("job", "movie.AVI", mediaType = "video", streamUrl = "/api/stream/movie.AVI")
        val phases = mutableListOf<VideoPreparation?>()
        val player = ExoPlayer.Builder(context).setMediaSourceFactory(ServerMediaSourceFactory(source, api, account,
            onVideoPreparation = { item, phase ->
                assertEquals(Looper.getMainLooper(), Looper.myLooper())
                assertEquals(track, item.asTrack())
                phases += phase
            })).build()
        try {
            player.setMediaItem(track.toMediaItem(api))
            player.prepare()
            waitUntil {
                player.playerError != null || player.currentManifest is HlsManifest
            }
            assertNull(player.playerError)
            assertTrue(calls.get() >= 2)
            assertEquals(track, player.currentMediaItem?.asTrack())
            assertEquals(listOf(VideoPreparation.CHECKING, null), phases)
        } finally { player.release() }
    }

    @Test fun photoBytesReachTheImageRendererAndRetainTheMixedQueueAndDuration() {
        val images = listOf(
            "photo.jpg" to image(Bitmap.CompressFormat.JPEG),
            "photo.jpeg" to image(Bitmap.CompressFormat.JPEG),
            "photo.png" to image(Bitmap.CompressFormat.PNG),
            "photo.webp" to image(Bitmap.CompressFormat.WEBP_LOSSLESS),
            "photo.gif" to Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"),
            "photo.bmp" to bmp()
        )
        val bytes = images.toMap()
        val api = api { request ->
            200 to requireNotNull(bytes[request.url.pathSegments.last()]).toResponseBody()
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = OkHttpDataSource.Factory(api.playbackCalls(account))
        val renderers = object : DefaultRenderersFactory(context) {
            override fun getImageDecoderFactory(): ImageDecoder.Factory = playerImageDecoderFactory()
        }
        val player = ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(ServerMediaSourceFactory(source, api, account)).build()
        val output = AtomicReference<Bitmap?>()
        player.setImageOutput(object : ImageOutput {
            override fun onImageAvailable(presentationTimeUs: Long, bitmap: Bitmap) { output.set(bitmap) }
            override fun onDisabled() {}
        })
        val tracks = images.map { (name, _) ->
            Track("job", name, mediaType = "image", streamUrl = "/api/stream/$name")
        }
        try {
            assertTrue(player.setPlaybackQueue(tracks, 0, api))
            tracks.forEachIndexed { index, track ->
                output.set(null)
                player.seekToDefaultPosition(index)
                player.prepare()
                waitUntil {
                    player.playerError != null ||
                        output.get() != null && player.playbackState == Player.STATE_READY
                }
                assertNull("Failed to render ${track.name}", player.playerError)
                assertNotNull("No photo output for ${track.name}", output.get())
                assertEquals(10_000L, player.duration)
                assertEquals(track, player.currentMediaItem?.asTrack())
            }
            assertTrue(player.matchesQueue(tracks))
        } finally { player.release() }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000L
        while (!condition() && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
        assertTrue("Player did not finish loading", condition())
    }

    private fun image(format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        return try {
            ByteArrayOutputStream().also { bitmap.compress(format, 100, it) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun bmp(): ByteArray {
        // A 1x1 24-bit BMP with one padded red pixel.
        return java.nio.ByteBuffer.allocate(58).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put('B'.code.toByte()); put('M'.code.toByte()); putInt(58); putInt(0); putInt(54)
            putInt(40); putInt(1); putInt(1); putShort(1); putShort(24)
            putInt(0); putInt(4); putInt(0); putInt(0); putInt(0); putInt(0)
            put(0); put(0); put(255.toByte()); put(0)
        }.array()
    }
}
