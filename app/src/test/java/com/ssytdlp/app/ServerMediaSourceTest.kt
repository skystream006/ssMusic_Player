package com.ssytdlp.app

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.HttpDataSource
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor
import java.util.zip.ZipInputStream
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

    private fun api(headers: MockResponse.(Request, Int) -> Unit = { _, _ -> },
        respond: (Request) -> Pair<Int, ResponseBody>): ServerApi {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val value = Request.Builder().url(account.origin + request.path).headers(request.headers).build()
                val (code, body) = respond(value)
                return body.use {
                    MockResponse().setResponseCode(code).setHeader("Content-Type", body.contentType().toString())
                        .setBody(Buffer().write(body.bytes())).apply { headers(value, code) }
                }
            }
        }
        return ServerApi({ account }, {}, client)
    }

    private fun json(body: String) = body.toResponseBody("application/json".toMediaType())
    private fun manifest(text: String = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-ENDLIST\n") =
        text.toResponseBody("application/vnd.apple.mpegurl".toMediaType())

    @Test fun cachedStandaloneOriginalPreparesAndSeeksBeforeAnyServerRequest() {
        val bytes = java.nio.ByteBuffer.allocate(44 + 16_000).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity() - 8); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(16_000)
        }.array()
        val api = api { 200 to bytes.toResponseBody("audio/wav".toMediaType()) }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = AudioCache(context, cacheVideos = true).apply { setAccount(account) }
        val handle = cache.acquire(account, api.playbackCalls(account))
        val track = Track("job", "movie.mp4", mediaType = "video",
            streamUrl = "/api/jobs/job/stream/movie.mp4?userId=owner&v=7")
        val item = track.toMediaItem(api)
        runBlocking { requireNotNull(handle.cacheCurrent(item.localConfiguration!!.uri, video = true)).join() }
        assertEquals(1, server.requestCount)
        cache.setVideoCachingEnabled(false)
        val phases = mutableListOf<VideoPreparation?>()
        val sources = mutableListOf<Pair<String?, Boolean>>()
        val player = ExoPlayer.Builder(context).setMediaSourceFactory(ServerMediaSourceFactory(
            handle.factory, api, account, videoSource = handle.standaloneVideoFactory, cachedOriginal = handle,
            onVideoPreparation = { _, phase, _ -> phases += phase },
            onVideoSource = { item, extension, cached ->
                assertEquals(Looper.getMainLooper(), Looper.myLooper())
                assertEquals(track, item.asTrack())
                sources += extension to cached
            })).build()
        try {
            player.setMediaItem(item)
            player.prepare()
            waitUntil { player.playerError != null || player.playbackState == Player.STATE_READY }
            assertNull(player.playerError)
            assertTrue(phases.isEmpty())
            assertEquals(1, server.requestCount)
            assertEquals(listOf("mp4" to true), sources)
            player.seekTo(500)
            assertTrue(player.createMessage { _, _ -> }.send().blockUntilDelivered(5_000))
            shadowOf(Looper.getMainLooper()).idle()
            waitUntil { player.playerError != null || player.playbackState == Player.STATE_READY }
            assertNull(player.playerError)
            assertEquals(500L, player.currentPosition)
            assertEquals(1, server.requestCount)
            assertEquals(track, player.currentMediaItem?.asTrack())
        } finally { player.release(); handle.close(); cache.setAccount(null) }
    }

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
        val updates = mutableListOf<Pair<VideoPreparation?, Long?>>()
        val api = api(headers = { _, status ->
            if (status == 202) setHeader("Retry-After", "1")
            if (calls.get() == 2) setHeader("X-Media-Duration", "125.75")
        }) {
            when (calls.incrementAndGet()) {
                1, 2 -> 202 to json("""{"status":"preparing"}""")
                3 -> 200 to json("""{"status":"original","streamUrl":"/api/stream/movie.ogv"}""")
                else -> 200 to manifest()
            }
        }
        val playback = api.resolveVideoPlayback(account, "/api/stream/movie.ogv") { phase, duration -> updates += phase to duration }
        assertEquals(4, calls.get())
        assertEquals(MimeTypes.APPLICATION_M3U8, playback.mimeType)
        assertEquals(125_750L, playback.sourceDurationMs)
        assertEquals(listOf(VideoPreparation.CHECKING to null, VideoPreparation.TRANSCODING to null,
            VideoPreparation.TRANSCODING to 125_750L, null to 125_750L), updates)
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
            val playback = api.resolveVideoPlayback(account, path) { phase, _ -> phases += phase }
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
        val source = PlaceholderDataSource.FACTORY // This playlist has no segments; no cache reader should be opened.
        val track = Track("job", "movie.AVI", mediaType = "video", streamUrl = "/api/stream/movie.AVI")
        val phases = mutableListOf<VideoPreparation?>()
        val player = ExoPlayer.Builder(context).setMediaSourceFactory(ServerMediaSourceFactory(source, api, account,
            onVideoPreparation = { item, phase, _ ->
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

    @Test fun standaloneVideoPlaysAndSeeksWhileTheEventPlaylistGrows() = checkGrowingVideo(linked = false)

    @Test fun linkedVideoUsesTheScopedGrowingStreamInsteadOfDownloadingTheOriginal() = checkGrowingVideo(linked = true)

    @Test fun permanentLibraryHlsBypassesCachedOriginalWithPhoneVideoCachingDisabled() = checkLibraryHls(linked = false)

    @Test fun permanentLinkedVideoPlaysByteRangesAndReusesPhoneCache() = checkLibraryHls(linked = true)

    private fun checkLibraryHls(linked: Boolean) {
        val files = ZipInputStream(requireNotNull(javaClass.getResourceAsStream("/hls/black-vod.zip"))).use { zip ->
            buildMap { while (true) { val entry = zip.nextEntry ?: break; put(entry.name, zip.readBytes()) } }
        }
        val bytes = files.getValue("video.mp4")
        val path = if (linked) "/api/jobs/job/video/song.mp3" else "/api/jobs/job/stream/movie.mkv"
        val stream = "$path?userId=owner&v=7"
        val revision = "b".repeat(64)
        fun assetUrl(name: String) = "$stream&format=hls&asset=$revision%2F480p%2F$name"
        val videoUrl = assetUrl("video.mp4")
        val playlist = files.getValue("index.m3u8").decodeToString()
            .replace("video.mp4", videoUrl)
        val seen = CopyOnWriteArrayList<Request>()
        val api = api(headers = { request, code ->
            if (request.url.queryParameter("format") == "hls" && request.url.queryParameter("asset") == null)
                setHeader("X-Media-Duration", "12")
            if (code == 206) {
                val range = requireNotNull(request.header("Range")).removePrefix("bytes=")
                setHeader("Content-Range", "bytes $range/${bytes.size}")
                setHeader("Accept-Ranges", "bytes")
            }
        }) { request ->
            seen += request
            when {
                request.url.queryParameter("format") == null -> 200 to bytes.toResponseBody("video/mp4".toMediaType())
                request.url.queryParameter("asset") == null ->
                    200 to manifest("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000,RESOLUTION=32x32\n${assetUrl("index.m3u8")}\n")
                request.url.queryParameter("asset") == "$revision/480p/index.m3u8" -> 200 to manifest(playlist)
                request.url.queryParameter("asset") == "$revision/480p/video.mp4" -> {
                    val range = requireNotNull(request.header("Range")).removePrefix("bytes=").split("-")
                    val start = range[0].toInt()
                    val end = range[1].toInt()
                    206 to bytes.copyOfRange(start, end + 1).toResponseBody("video/mp4".toMediaType())
                }
                else -> 409 to json("""{"error":"Video changed"}""")
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = AudioCache(context, cacheVideos = true).apply { setAccount(account) }
        val handle = cache.acquire(account, api.playbackCalls(account))
        val track = Track("job", "movie.mkv", mediaType = "video", streamUrl = stream, libraryHls = true)
        val item = track.toMediaItem(api)
        if (!linked) {
            runBlocking { requireNotNull(handle.cacheCurrent(item.localConfiguration!!.uri, video = true)).join() }
            assertTrue(runBlocking { handle.isFullyCached(item.localConfiguration!!.uri) })
            cache.setVideoCachingEnabled(false)
        }
        val phases = mutableListOf<VideoPreparation?>()
        val sources = mutableListOf<Pair<String?, Boolean>>()
        fun player(): ExoPlayer = if (linked)
            createSongVideoPlayer(context, handle, api, account, stream, phases::add,
                onVideoSource = { extension, cached -> sources += extension to cached })
        else ExoPlayer.Builder(context).setMediaSourceFactory(ServerMediaSourceFactory(handle.factory, api, account,
            videoSource = handle.standaloneVideoFactory, cachedOriginal = handle,
            onVideoPreparation = { _, phase, _ -> phases += phase },
            onVideoSource = { _, extension, cached -> sources += extension to cached })).build()
            .apply { setMediaItem(item) }
        val player = player()
        try {
            player.prepare()
            waitUntil { player.playerError != null || player.playbackState == Player.STATE_READY }
            assertNull(player.playerError)
            assertTrue(player.currentManifest is HlsManifest)
            assertFalse(player.hasGrowingVideoPlaylist)
            assertEquals(12_000L, player.duration)
            assertEquals(12_000L, player.currentMediaItem?.mediaMetadata?.durationMs)
            assertEquals(listOf(VideoPreparation.CHECKING, null), phases)
            assertTrue(sources.contains("m3u8" to false))
            if (!linked) assertEquals(track, player.currentMediaItem?.asTrack())
            player.seekTo(9_000)
            assertTrue(player.createMessage { _, _ -> }.send().blockUntilDelivered(5_000))
            shadowOf(Looper.getMainLooper()).idle()
            waitUntil { player.playerError != null || player.playbackState == Player.STATE_READY }
            assertNull(player.playerError)
            assertEquals(9_000L, player.currentPosition)
            player.release()
            val requests = seen.count { it.url.queryParameter("asset").orEmpty().endsWith("video.mp4") }
            assertTrue(requests >= 2)
            assertTrue(seen.any { it.header("Range") == "bytes=0-823" })
            val playlists = seen.count { it.url.queryParameter("asset").orEmpty().endsWith("index.m3u8") }
            sources.clear()
            val reopened = player()
            try {
                reopened.prepare()
                waitUntil { reopened.playerError != null || reopened.playbackState == Player.STATE_READY }
                assertNull(reopened.playerError)
                assertTrue(sources.contains("m3u8" to linked))
                if (linked) assertEquals(requests, seen.count { it.url.queryParameter("asset").orEmpty().endsWith("video.mp4") })
                else assertTrue(seen.count { it.url.queryParameter("asset").orEmpty().endsWith("video.mp4") } > requests)
                assertTrue(seen.count { it.url.queryParameter("asset").orEmpty().endsWith("index.m3u8") } > playlists)
                assertEquals(if (linked) 0 else 1, seen.count { it.url.queryParameter("format") == null })
                assertTrue(seen.all { it.url.encodedPath == path && it.url.queryParameter("userId") == "owner" &&
                    it.url.queryParameter("v") == "7" && it.header("Authorization") == "Bearer test" })
            } finally { reopened.release() }
        } finally { player.release(); handle.close(); cache.setAccount(null) }
    }

    @Test fun absentOrInvalidDurationHintsLeaveTheHlsTimelineOpenEnded(): Unit = runBlocking {
        val hint = AtomicReference<String?>()
        val api = api(headers = { _, _ -> hint.get()?.let { setHeader("X-Media-Duration", it) } }) { 200 to manifest() }
        for (value in listOf(null, "unknown", "-10", "NaN", "1e25")) {
            hint.set(value)
            val playback = api.resolveVideoPlayback(account, "/api/stream/movie.mkv")
            assertEquals(MimeTypes.APPLICATION_M3U8, playback.mimeType)
            assertNull(playback.sourceDurationMs)
        }
    }

    @Test fun rejectedSegmentIsAPlaybackErrorNotAnOriginalFileFallback() {
        val seen = CopyOnWriteArrayList<Request>()
        val path = "/api/stream/movie.mkv?userId=owner&v=7"
        val asset = "$path&format=hls&asset=${"a".repeat(64)}%2F480p%2F"
        val api = api { request ->
            seen += request
            when {
                request.url.queryParameter("asset") == null ->
                    200 to manifest("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\n${asset}index.m3u8\n")
                request.url.queryParameter("asset")!!.endsWith(".m3u8") ->
                    200 to manifest("#EXTM3U\n#EXT-X-PLAYLIST-TYPE:EVENT\n#EXT-X-START:TIME-OFFSET=0\n" +
                        "#EXT-X-TARGETDURATION:4\n#EXTINF:4,\n${asset}segment-000000.ts\n")
                else -> 403 to json("""{"error":"Access no longer granted"}""")
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val player = ExoPlayer.Builder(context).setMediaSourceFactory(ServerMediaSourceFactory(
            OkHttpDataSource.Factory(api.playbackCalls(account)), api, account)).build()
        try {
            player.setMediaItem(Track("job", "movie.mkv", mediaType = "video", streamUrl = path).toMediaItem(api))
            player.prepare()
            waitUntil { player.playerError != null }
            val http = generateSequence<Throwable>(requireNotNull(player.playerError)) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().first()
            assertEquals(403, http.responseCode)
            assertTrue(seen.all { it.url.queryParameter("format") == "hls" })
        } finally { player.release() }
    }

    private fun checkGrowingVideo(linked: Boolean) {
        val path = if (linked) "/api/jobs/job/video/song.mp3" else "/api/jobs/job/stream/movie.mkv"
        val stream = "$path?userId=owner&v=7"
        val revision = "a".repeat(64)
        val renditions = listOf("480p", "original")
        val published = AtomicInteger(4)
        val completed = AtomicBoolean(false)
        val probes = AtomicInteger()
        val seen = CopyOnWriteArrayList<Request>()
        // Five four-second, independently decodable H.264 segments of a synthetic 32x32 black frame.
        val segments = ZipInputStream(requireNotNull(javaClass.getResourceAsStream("/hls/black-event.zip"))).use { zip ->
            buildMap { while (true) { val entry = zip.nextEntry ?: break; put(entry.name, zip.readBytes()) } }
        }
        fun assetUrl(asset: String) = "$stream&format=hls&asset=$revision%2F${asset.replace("/", "%2F")}"
        val api = api(headers = { request, code ->
            if (request.url.queryParameter("asset") == null && code == (if (linked) 202 else 200))
                setHeader("X-Media-Duration", "20.125")
        }) { request ->
            seen += request
            val asset = request.url.queryParameter("asset")
            when {
                request.url.encodedPath != path || request.url.queryParameter("format") != "hls" -> 404 to json("{}")
                asset == null && probes.incrementAndGet() == 1 -> 202 to json("""{"status":"preparing"}""")
                asset == null -> 200 to manifest(buildString {
                    appendLine("#EXTM3U")
                    renditions.forEachIndexed { index, name ->
                        appendLine("#EXT-X-STREAM-INF:BANDWIDTH=${100000 * (index + 1)},RESOLUTION=32x32")
                        appendLine(assetUrl("$name/index.m3u8"))
                    }
                })
                !asset.startsWith("$revision/") -> 409 to json("""{"error":"Video changed"}""")
                asset.endsWith("/index.m3u8") -> 200 to manifest(buildString {
                    val final = completed.get()
                    val rendition = asset.split('/')[1]
                    appendLine("#EXTM3U")
                    if (!final) appendLine("#EXT-X-START:TIME-OFFSET=0")
                    appendLine("#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0")
                    appendLine("#EXT-X-PLAYLIST-TYPE:EVENT\n#EXT-X-INDEPENDENT-SEGMENTS")
                    segments.keys.sorted().take(published.get()).forEach {
                        appendLine("#EXTINF:4.000,")
                        appendLine(assetUrl("$rendition/$it"))
                    }
                    if (final) appendLine("#EXT-X-ENDLIST")
                })
                else -> 200 to segments.getValue(asset.substringAfterLast('/')).toResponseBody("video/mp2t".toMediaType())
            }
        }
        val track = Track("job", "movie.mkv", mediaType = "video", streamUrl = stream)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = AudioCache(context, cacheVideos = true).apply { setAccount(account) }
        val handle = cache.acquire(account, api.playbackCalls(account))
        val phases = mutableListOf<VideoPreparation?>()
        val sources = mutableListOf<Pair<String?, Boolean>>()
        val recordSource: (String?, Boolean) -> Unit = { extension, cached -> sources += extension to cached }
        val player = if (linked) createSongVideoPlayer(context, handle, api, account, stream, phases::add, recordSource)
        else ExoPlayer.Builder(context).setMediaSourceFactory(ServerMediaSourceFactory(handle.factory, api, account,
            onVideoPreparation = { _, phase, _ -> phases += phase },
            videoSource = handle.standaloneVideoFactory, cachedOriginal = handle,
            onVideoSource = { _, extension, cached -> recordSource(extension, cached) })).build().apply { setMediaItem(track.toMediaItem(api)) }
        try {
            player.prepare()
            waitUntil { player.playerError != null || player.playbackState == Player.STATE_READY }
            assertNull(player.playerError)
            assertTrue(sources.contains((if (linked) "m3u8" else "mkv") to false))
            assertEquals(listOf(VideoPreparation.CHECKING, VideoPreparation.TRANSCODING, null), phases)
            assertTrue(player.hasGrowingVideoPlaylist)
            assertEquals(16_000L, player.duration)
            assertEquals(20_125L, player.currentMediaItem?.mediaMetadata?.durationMs)
            assertEquals(0L, player.currentPosition)
            assertEquals(0L, player.currentTimeline.getWindow(0, Timeline.Window()).defaultPositionMs)
            assertTrue(player.isCurrentMediaItemSeekable)
            assertTrue(seen.first { it.url.queryParameter("asset").orEmpty().endsWith(".ts") }
                .url.queryParameter("asset")!!.endsWith("/segment-000000.ts"))
            player.play()
            waitUntil { player.playerError != null || player.isPlaying && player.currentPosition > 0 }
            assertNull(player.playerError)
            if (!linked) {
                player.seekTo(15_900)
                val reads = seen.count { it.url.queryParameter("asset").orEmpty().endsWith("index.m3u8") }
                // Encoding a segment can take longer than a live broadcast's stuck-playlist timeout.
                shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.SECONDS)
                waitUntil { player.playerError != null ||
                    seen.count { it.url.queryParameter("asset").orEmpty().endsWith("index.m3u8") } > reads }
                assertNull(player.playerError)
            }
            player.pause()
            player.seekTo(7_000)
            val audioAhead = PlaybackState(position = 17_000L, playing = true)
            if (linked) {
                synchronizeSongVideo(player, audioAhead, forceSeek = true)
                assertFalse(player.playWhenReady)
            }
            published.incrementAndGet()
            waitUntil { player.playerError != null || player.duration == 20_000L }
            assertNull(player.playerError)
            assertTrue(player.hasGrowingVideoPlaylist)
            assertEquals(7_000L, player.currentPosition)
            if (linked) {
                synchronizeSongVideo(player, audioAhead, forceSeek = true)
                assertTrue(player.playWhenReady)
            } else {
                player.seekTo(17_000)
                player.play()
            }
            waitUntil { player.playerError != null || seen.any { it.url.queryParameter("asset").orEmpty().endsWith("/segment-000004.ts") } }
            assertNull(player.playerError)
            player.pause()
            // Read the settled position, not the app thread's optimistic position before pause is processed.
            assertTrue(player.createMessage { _, _ -> }.send().blockUntilDelivered(5_000))
            shadowOf(Looper.getMainLooper()).idle()
            val position = player.currentPosition
            completed.set(true)
            waitUntil { player.playerError != null || !player.isCurrentMediaItemDynamic }
            assertNull(player.playerError)
            assertEquals(position, player.currentPosition)
            player.seekToDefaultPosition()
            assertEquals("Replay of a finished event must start at the beginning", 0L, player.currentPosition)
            assertEquals(1, player.mediaItemCount)
            if (linked) assertEquals(0f, player.volume, 0f) else assertEquals(track, player.currentMediaItem?.asTrack())
            assertTrue(seen.all { it.url.encodedPath == path && it.url.queryParameter("format") == "hls" &&
                it.url.queryParameter("userId") == "owner" && it.url.queryParameter("v") == "7" &&
                it.header("Authorization") == "Bearer test" })
            player.release()
            assertTrue(runBlocking { cache.usedBytes() } > 0)
            val requests = seen.count { it.url.queryParameter("asset").orEmpty().endsWith(".ts") }
            val playlists = seen.count { it.url.queryParameter("asset").orEmpty().endsWith(".m3u8") }
            sources.clear()
            val reopened = if (linked) createSongVideoPlayer(context, handle, api, account, stream, onVideoSource = recordSource)
            else ExoPlayer.Builder(context).setMediaSourceFactory(ServerMediaSourceFactory(handle.factory, api, account,
                videoSource = handle.standaloneVideoFactory, cachedOriginal = handle,
                onVideoSource = { _, extension, cached -> recordSource(extension, cached) })).build()
                .apply { setMediaItem(track.toMediaItem(api)) }
            try {
                reopened.prepare()
                waitUntil { reopened.playerError != null || reopened.playbackState == Player.STATE_READY }
                assertNull(reopened.playerError)
                assertTrue(sources.contains((if (linked) "m3u8" else "mkv") to true))
                assertFalse(sources.any { !it.second })
                reopened.seekTo(7_000)
                assertTrue(reopened.createMessage { _, _ -> }.send().blockUntilDelivered(5_000))
                shadowOf(Looper.getMainLooper()).idle()
                waitUntil { reopened.playerError != null || reopened.playbackState == Player.STATE_READY }
                assertNull(reopened.playerError)
                assertEquals(requests, seen.count { it.url.queryParameter("asset").orEmpty().endsWith(".ts") })
                assertTrue(seen.count { it.url.queryParameter("asset").orEmpty().endsWith(".m3u8") } > playlists)
            } finally { reopened.release() }
        } finally { player.release(); handle.close(); cache.setAccount(null) }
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
