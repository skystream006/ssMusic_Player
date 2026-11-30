package com.ssytdlp.app

import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.AuthProtocol
import com.ssytdlp.app.core.ApiJson
import com.ssytdlp.app.core.Job
import com.ssytdlp.app.core.Library
import com.ssytdlp.app.core.Session
import com.ssytdlp.app.core.SongVideo
import com.ssytdlp.app.core.Track
import com.ssytdlp.app.core.TrackPage
import com.ssytdlp.app.core.TrackSort
import com.ssytdlp.app.core.User
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ServerApiTest {
    @Test fun `song video status encodes nested songs and shared owners and retains scoped streams`() = runBlocking {
        val track = Track("job /?#", "[NoVocals]/a & b.mp3", libraryOwnerId = "owner /?&")
        server.enqueue(MockResponse().setBody("""{"videoUrl":"https://www.youtube.com/watch?v=abcdefghijk",
            "linkedVideo":{"sourceUrl":"https://www.youtube.com/watch?v=abcdefghijk","status":"completed",
            "streamUrl":"/api/jobs/job/video/song.mp3?v=2&userId=owner"}}"""))
        val result = ApiJson.decodeFromJsonElement<SongVideo>(api.request(songVideoPath(track)))
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals(listOf("api", "jobs", track.jobId, "files", track.name, "video"), request.requestUrl!!.pathSegments)
        assertEquals(track.libraryOwnerId, request.requestUrl!!.queryParameter("userId"))
        assertEquals(listOf("Bearer", token).joinToString(" "), request.getHeader("Authorization"))
        assertTrue(result.available)
        assertEquals("/api/jobs/job/video/song.mp3?v=2&userId=owner", result.linkedVideo!!.streamUrl)
        val owner = account!!
        val calls = api.playbackCalls(owner)
        account = owner.copy(user = User("other"))
        assertThrows(IOException::class.java) {
            calls.newCall(Request.Builder().url(api.url(result.linkedVideo!!.streamUrl!!)).build()).execute()
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun `playlist links encode the media identity and optional shared library owner`() = runBlocking {
        val track = com.ssytdlp.app.core.Track("job /?#", "[NoVocals]/a & b.mp3", libraryOwnerId = "owner /?&")
        for (file in listOf(track, track.copy(libraryOwnerId = null))) {
            server.enqueue(MockResponse().setBody("""{"playlists":[{"id":"mix","title":"My mix"}],"ownerId":"owner"}"""))
            val result = api.playlistLinks(file)
            assertEquals("owner", result.ownerId)
            assertEquals(listOf(com.ssytdlp.app.core.PlaylistLink("mix", "My mix")), result.playlists)
            val request = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("GET", request.method)
            assertEquals("/api/library/playlist-links", request.requestUrl!!.encodedPath)
            assertEquals(file.jobId, request.requestUrl!!.queryParameter("jobId"))
            assertEquals(file.name, request.requestUrl!!.queryParameter("name"))
            assertEquals(file.libraryOwnerId, request.requestUrl!!.queryParameter("userId"))
            assertEquals(listOf("Bearer", token).joinToString(" "), request.getHeader("Authorization"))
        }
    }

    @Test fun `playlist links distinguish empty membership from errors and malformed responses`() = runBlocking {
        val track = com.ssytdlp.app.core.Track("job", "song.mp3")
        server.enqueue(MockResponse().setBody("""{"playlists":[],"ownerId":"owner"}"""))
        assertTrue(api.playlistLinks(track).playlists.isEmpty())
        for (status in listOf(403, 404, 500)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("""{"error":"Unavailable $status"}"""))
            val error = runCatching { api.playlistLinks(track) }.exceptionOrNull() as ApiException
            assertEquals(status, error.status)
            assertEquals("Unavailable $status", error.message)
        }
        server.enqueue(MockResponse().setBody("{}"))
        assertTrue(runCatching { api.playlistLinks(track) }.isFailure)
    }

    private lateinit var server: MockWebServer
    private lateinit var api: ServerApi
    private var account: Account? = null
    private val cleared = mutableListOf<String>()
    private val token = "T".repeat(43)
    private val origin = "https://primary.example"

    @Before fun setup() {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server = MockWebServer().apply { useHttps(serverTls.sslSocketFactory(), false); start() }
        account = Account(server.url("/").newBuilder().host("localhost").build().toString().removeSuffix("/"),
            User("user", "Listener"), Session(token, Instant.now().plusSeconds(3600).toString()))
        api = ServerApi({ account }, { expected -> cleared.add(expected); if (account?.session?.token == expected) account = null },
            OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build())
    }

    @After fun teardown() { server.shutdown() }

    @Test fun `folder grant supplements bearer on library artwork and playback reads`() = runBlocking {
        server.enqueue(MockResponse().addHeader("Set-Cookie",
            "ssmusic_folder_access=folder-grant; Path=/; Secure; HttpOnly; SameSite=Strict").setBody("{}"))
        api.request("/api/library/folders/private/unlock", "POST", json("pin" to "123456"))
        assertNull(server.takeRequest().getHeader("Cookie"))
        for (path in listOf("/api/library", "/api/jobs/job/artwork/song", "/api/jobs/job/stream/song")) {
            server.enqueue(MockResponse().setBody("{}"))
            if (path.contains("/stream/")) api.playbackCalls(account!!).newCall(
                Request.Builder().url(api.url(path)).build()).execute().close()
            else api.request(path)
            val request = server.takeRequest()
            assertEquals("ssmusic_folder_access=folder-grant", request.getHeader("Cookie"))
            assertEquals("Bearer $token", request.getHeader("Authorization"))
        }
        server.enqueue(MockResponse().setBody("{}"))
        api.exchange(account!!.origin, json("code" to "code"))
        assertNull(server.takeRequest().getHeader("Cookie"))
    }

    @Test fun `folder cookies are isolated from token changes and explicit clearing`() = runBlocking {
        val original = account!!
        for (change in listOf<() -> Unit>(
            { account = original.copy(session = original.session.copy(token = "new-session")) },
            { api.clearFolderAccess() }
        )) {
            account = original
            server.enqueue(MockResponse().addHeader("Set-Cookie",
                "ssmusic_folder_access=grant; Path=/; Secure; HttpOnly").setBody("{}"))
            api.request("/api/library/folders/private/unlock", "POST", json("pin" to "123456"))
            server.takeRequest()
            change()
            server.enqueue(MockResponse().setBody("{}"))
            api.request("/api/library")
            assertNull(server.takeRequest().getHeader("Cookie"))
        }
    }

    @Test fun `folder grants reject domain cookies and never retain other server cookies`() = runBlocking {
        for (cookie in listOf("other_session=secret; Path=/; Secure; HttpOnly",
            "ssmusic_folder_access=grant; Domain=localhost; Path=/; Secure; HttpOnly",
            "ssmusic_folder_access=grant; Path=/; HttpOnly")) {
            server.enqueue(MockResponse().addHeader("Set-Cookie", cookie).setBody("{}"))
            api.request("/api/library/folders/private/unlock", "POST", json("pin" to "123456"))
            server.takeRequest()
            server.enqueue(MockResponse().setBody("{}"))
            api.request("/api/library")
            assertNull(server.takeRequest().getHeader("Cookie"))
        }
    }

    @Test fun `shared users do not log health or jobs statuses`() {
        val shared = account!!.copy(user = account!!.user.copy(role = "Shared"))
        assertFalse(shouldLogApiStatus(shared, "/api/health"))
        assertFalse(shouldLogApiStatus(shared, "/api/jobs"))
        assertTrue(shouldLogApiStatus(shared, "/api/library"))
        assertTrue(shouldLogApiStatus(account, "/api/health"))
    }

    @Test fun `app login targets the configured server hostname`() {
        val pending = AppServer.beginLogin(origin)
        val login = URI(AuthProtocol.loginUrl(pending))
        assertEquals(URI(origin).host, login.host)
        assertEquals("https", login.scheme)
        assertEquals("/app-login", login.path)
        assertEquals(origin, pending.origin)
    }

    @Test fun `callbacks retain the configured token exchange origin`() {
        val pending = AppServer.beginLogin(origin)
        val callback = "${AuthProtocol.REDIRECT_URI}?code=${"C".repeat(43)}&state=${pending.state}"
        assertEquals(origin, AppServer.acceptCallback(callback, pending, origin).origin)
    }

    @Test fun `stored login requests for a different server cannot be exchanged`() {
        val pending = AuthProtocol.begin("https://secondary.example:4123")
        val callback = "${AuthProtocol.REDIRECT_URI}?code=${"C".repeat(43)}&state=${pending.state}"
        assertThrows(IllegalArgumentException::class.java) { AppServer.acceptCallback(callback, pending, origin) }
    }

    @Test fun `authenticated requests send bearer only in the header`() = runBlocking {
        server.enqueue(MockResponse().setBody("{}"))
        api.request("/api/library/tracks?page=1&pageSize=50")
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("Bearer $token", request.getHeader("Authorization"))
        assertNull(request.getHeader("Cookie"))
        assertFalse(request.path!!.contains(token))
        assertEquals("/api/library/tracks?page=1&pageSize=50", request.path)
    }

    @Test fun `no vocals only posts its standalone option and reads saved result mode`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"id":"source","transcriptions":{
            "folder/song.mp3":{"status":"transcribed","options":{"NoVocalsOnly":true}}}}"""))
        val options = TranscriptionOptions(language = "vi", multilingual = true, noVocals = true,
            vietLyricsFallback = true, addLyrics = true, lyrics = "Ignored lyrics", noVocalsOnly = true)
        val result = ApiJson.decodeFromJsonElement<Job>(api.request(
            "/api/jobs/source/files/folder%2Fsong.mp3/transcribe", "POST", options.toRequestBody()))
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals(listOf("api", "jobs", "source", "files", "folder/song.mp3", "transcribe"),
            request.requestUrl!!.pathSegments)
        assertEquals(listOf("Bearer", token).joinToString(" "), request.getHeader("Authorization"))
        assertEquals(ApiJson.parseToJsonElement("""{"NoVocalsOnly":true}"""),
            ApiJson.parseToJsonElement(request.body.readUtf8()))
        val record = result.transcriptions.getValue("folder/song.mp3")
        assertEquals(true, record.options!!.noVocalsOnly)
        assertEquals("No-vocals version generated", record.label)
        assertFalse(record.lyricsIncluded)
    }

    @Test fun `replacement uploads one file to the fully encoded song path`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"file":{"name":"[NoVocals]/a & b.mp3","streamUrl":"/api/stream/song.mp3?v=2"},"metadata":{"rating":0}}"""))
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "new.MP3", "replacement audio".toRequestBody()).build()
        val result = api.upload(body, "/api/jobs/${encode("job/id")}/files/${encode("[NoVocals]/a & b.mp3")}/replace")
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals(listOf("api", "jobs", "job/id", "files", "[NoVocals]/a & b.mp3", "replace"),
            request.requestUrl!!.pathSegments)
        assertEquals(listOf("Bearer", token).joinToString(" "), request.getHeader("Authorization"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/form-data;"))
        val text = request.body.readUtf8()
        assertEquals(1, Regex("Content-Disposition: form-data;").findAll(text).count())
        assertTrue(text.contains("name=\"file\"; filename=\"new.MP3\""))
        assertTrue(text.contains("replacement audio"))
        assertTrue(result.toString().contains("?v=2"))
    }

    @Test fun `replacement surfaces server validation permission and conflict failures`() = runBlocking {
        for (status in listOf(400, 403, 409, 413)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("""{"error":"Replacement rejected $status"}"""))
            val error = runCatching {
                api.upload("audio".toRequestBody(), "/api/jobs/job/files/song.mp3/replace")
            }.exceptionOrNull() as ApiException
            assertEquals(status, error.status)
            assertEquals("Replacement rejected $status", error.message)
            assertNotNull(account)
        }
        assertEquals(4, server.requestCount)
    }

    @Test fun `app exchange uses unauthenticated transport even with an existing session`() = runBlocking {
        server.enqueue(MockResponse().setBody("{}"))
        val origin = account!!.origin
        api.exchange(origin, buildJsonObject {
            put("code", "C".repeat(43)); put("codeVerifier", "V".repeat(43)); put("redirectUri", AuthProtocol.REDIRECT_URI)
        })
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/api/auth/app/token", request.path)
        assertEquals("POST", request.method)
        assertNull(request.getHeader("Authorization"))
        assertNull(request.getHeader("Cookie"))
        assertTrue(request.body.readUtf8().contains("codeVerifier"))
    }

    @Test fun `redirects are not followed and cannot receive the bearer token`() = runBlocking {
        MockWebServer().use { other ->
            other.start()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/api/stolen")))
            val failure = runCatching { api.request("/api/library") }.exceptionOrNull()
            assertTrue(failure is ApiException)
            assertEquals(302, (failure as ApiException).status)
            assertEquals(0, other.requestCount)
        }
    }

    @Test fun `401 clears precisely the session used by the request`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"Sign in again"}"""))
        val failure = runCatching { api.request("/api/library") }.exceptionOrNull() as ApiException
        assertEquals(401, failure.status)
        assertEquals("Sign in again", failure.message)
        assertEquals(listOf(token), cleared)
        assertNull(account)
    }

    @Test fun `expired sessions are cleared without making a request`() = runBlocking {
        account = account!!.copy(session = account!!.session.copy(expiresAt = Instant.now().minusSeconds(60).toString()))
        val failure = runCatching { api.request("/api/library") }.exceptionOrNull()
        assertTrue(failure is ApiException)
        assertEquals(0, server.requestCount)
        assertEquals(listOf(token), cleared)
    }

    @Test fun `stream transport blocks foreign origins before connecting`() {
        val failure = runCatching {
            api.authenticatedClient.newCall(Request.Builder().url("https://other.example/api/audio").build()).execute()
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(0, server.requestCount)
    }

    @Test fun `logout handles the server no-content response`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        assertEquals(JsonNull, api.request("/api/auth/logout", "POST"))
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("Bearer $token", request.getHeader("Authorization"))
    }

    @Test fun `artwork preserves binary data and versioned nested paths for shared accounts`() = runBlocking {
        account = account!!.copy(user = account!!.user.copy(role = "shared"))
        val bytes = byteArrayOf(0, 1, 2, 3, -1)
        val path = "/api/jobs/source/artwork/%5BNoVocals%5D%2Fa%20%26%20b.mp3?v=123.45"
        server.enqueue(MockResponse().setHeader("Content-Type", "image/avif")
            .setHeader("Cache-Control", "private, no-cache").setBody(okio.Buffer().write(bytes)))
        assertArrayEquals(bytes, api.artwork(path))
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals(path, request.path)
        assertEquals(listOf("Bearer", token).joinToString(" "), request.getHeader("Authorization"))
        assertNull(request.getHeader("Cookie"))
        assertFalse(request.path!!.contains(token))
    }

    @Test fun `artwork rejects oversized responses including chunked bodies`() = runBlocking {
        val path = "/api/jobs/source/artwork/song.mp3"
        val maximum = ByteArray(64 * 1024)
        server.enqueue(MockResponse().setBody(okio.Buffer().write(maximum)))
        assertArrayEquals(maximum, api.artwork(path))
        listOf(MockResponse().setBody(okio.Buffer().write(ByteArray(maximum.size + 1))),
            MockResponse().setChunkedBody(okio.Buffer().write(ByteArray(maximum.size + 1)), 1024)).forEach { response ->
            server.enqueue(response)
            assertTrue(runCatching { api.artwork(path) }.exceptionOrNull() is IOException)
        }
    }

    @Test fun `artwork refuses foreign URLs and redirects and expires unauthorized sessions`() = runBlocking {
        assertTrue(runCatching { api.artwork("https://other.example/api/artwork") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, server.requestCount)
        MockWebServer().use { other ->
            other.start()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/api/stolen")))
            val error = runCatching { api.artwork("/api/jobs/source/artwork/song.mp3") }.exceptionOrNull() as ApiException
            assertEquals(302, error.status)
            assertEquals(0, other.requestCount)
        }
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(404, (runCatching { api.artwork("/api/jobs/source/artwork/missing.mp3") }.exceptionOrNull() as ApiException).status)
        assertNotNull(account)
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(401, (runCatching { api.artwork("/api/jobs/source/artwork/song.mp3") }.exceptionOrNull() as ApiException).status)
        assertNull(account)
        assertEquals(listOf(token), cleared)
    }

    @Test fun `downloads use the same authenticated transport and preserve binary data`() = runBlocking {
        val bytes = byteArrayOf(0, 1, 2, 3, -1)
        server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
        val output = ByteArrayOutputStream()
        api.download("/api/jobs/123/download/song.mp3") { it.copyTo(output) }
        assertArrayEquals(bytes, output.toByteArray())
        assertEquals("Bearer $token", server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Authorization"))
    }

    @Test fun `library conflicts preserve their response payload for the UI`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"error":"Library changed","code":"CONFLICT"}"""))
        val failure = runCatching { api.request("/api/library/entries", "POST", buildJsonObject { put("version", 1) }) }.exceptionOrNull() as ApiException
        assertEquals(409, failure.status)
        assertEquals(JsonPrimitive("CONFLICT"), failure.payload?.get("code"))
        assertNotNull(account)
    }

    @Test fun `track status refresh reads inline records and preserves the selected page query`() = runBlocking {
        var state = LibraryState(library = Library(version = 7, jobs = listOf(Job(id = "source"))),
            selectedId = "folder/playlist", search = "a & b", page = 2)
        server.enqueue(MockResponse().setBody("""{"files":[{"jobId":"source","name":"song.mp3",
            "transcription":{"status":"sent"}}],"page":2,"version":9}"""))
        state = state.withTrackPage(api.trackPage(state))
        val queued = state.tracks.files.single()
        assertEquals("sent", state.transcription(queued)?.status)
        server.enqueue(MockResponse().setBody("""{"files":[{"jobId":"source","name":"song.mp3",
            "transcription":{"status":"transcribed","lyricsIncluded":true}}],"page":2,"version":9}"""))
        state = state.withTrackPage(api.trackPage(state))
        assertEquals("transcribed", state.transcription(queued)?.status)
        assertEquals(true, state.transcription(queued)?.lyricsIncluded)
        repeat(2) {
            assertEquals("/api/library/tracks?page=2&pageSize=50&search=a%20%26%20b&entryId=folder%2Fplaylist",
                server.takeRequest(2, TimeUnit.SECONDS)!!.path)
        }
        assertTrue(state.library.jobs.single().transcriptions.isEmpty())
        assertEquals(7L, state.library.version)
    }

    @Test fun `selected playlists load without pagination or a server sort parameter`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"files":[{"name":"z.mp3"},{"name":"a.mp3"}],
            "page":1,"pageSize":null,"total":2,"totalPages":1}"""))
        val result = api.allTracks(LibraryState(selectedId = "folder/playlist", search = "a & b",
            page = 8, sort = TrackSort.RATING))
        assertEquals(listOf("z.mp3", "a.mp3"), result.files.map { it.name })
        assertEquals("/api/library/tracks?search=a%20%26%20b&entryId=folder%2Fplaylist",
            server.takeRequest(2, TimeUnit.SECONDS)!!.path)
        assertEquals(1, server.requestCount)
    }

    @Test fun `paginated selections load every page in saved order before local sorting`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"files":[{"name":"z.mp3"},{"name":"y.mp3"}],
            "page":1,"pageSize":2,"total":3,"totalPages":2,"version":7}"""))
        server.enqueue(MockResponse().setBody("""{"files":[{"name":"a.mp3","rating":5}],
            "page":2,"pageSize":2,"total":3,"totalPages":2,"version":7}"""))
        val result = api.allTracks(LibraryState(search = "song", page = 3, sort = TrackSort.NAME))
        assertEquals(listOf("z.mp3", "y.mp3", "a.mp3"), result.files.map { it.name })
        assertEquals(7L, result.version)
        assertEquals(listOf("a.mp3", "y.mp3", "z.mp3"),
            LibraryState(sort = TrackSort.NAME).withAllTracks(result).orderedTracks.map { it.name })
        assertEquals("/api/library/tracks?page=1&pageSize=1000&search=song", server.takeRequest().path)
        assertEquals("/api/library/tracks?page=2&pageSize=2&search=song", server.takeRequest().path)
    }

    @Test fun `500 song queue reuses loaded metadata across library pages and sorting`() = runBlocking {
        val tracks = List(500) { Track("job", "$it.mp3", title = it.toString().padStart(3, '0'),
            streamUrl = "/api/stream/$it.mp3") }
        server.enqueue(MockResponse().setBody(ApiJson.encodeToString(
            TrackPage(files = tracks, pageSize = 1000, total = 500))))
        val loaded = LibraryState().withAllTracks(api.allTracks(LibraryState()))
        assertEquals(1, server.requestCount)
        assertEquals("1000", server.takeRequest().requestUrl!!.queryParameter("pageSize"))
        for (sort in TrackSort.entries) {
            for (page in 1..10) {
                val selection = loaded.copy(page = page, sort = sort)
                val queue = selection.orderedSelection
                assertEquals(500, queue.size)
                assertEquals(selection.orderedTracks.first(), queue[selection.pageOffset])
            }
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun `changed pagination is retried as a whole rather than combining inconsistent pages`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"files":[{"name":"old.mp3"}],
            "page":1,"pageSize":1,"total":2,"totalPages":2,"version":1}"""))
        server.enqueue(MockResponse().setBody("""{"files":[{"name":"moved.mp3"}],
            "page":2,"pageSize":1,"total":2,"totalPages":2,"version":2}"""))
        server.enqueue(MockResponse().setBody("""{"files":[{"name":"new.mp3"}],
            "page":1,"pageSize":1,"total":2,"totalPages":2,"version":2}"""))
        server.enqueue(MockResponse().setBody("""{"files":[{"name":"last.mp3"}],
            "page":2,"pageSize":1,"total":2,"totalPages":2,"version":2}"""))
        assertEquals(listOf("new.mp3", "last.mp3"), api.allTracks(LibraryState()).files.map { it.name })
        assertEquals(listOf("1", "2", "1", "2"), (1..4).map { server.takeRequest().requestUrl!!.queryParameter("page") })
    }

    @Test fun `failed or repeatedly changing later pages never return a partial collection`() = runBlocking {
        val first = """{"files":[{"name":"first.mp3"}],"page":1,"pageSize":1,"total":2,"totalPages":2,"version":1}"""
        val changed = """{"files":[],"page":1,"pageSize":1,"total":0,"totalPages":1,"version":2}"""
        repeat(2) {
            server.enqueue(MockResponse().setBody(first))
            server.enqueue(MockResponse().setBody(changed))
        }
        assertTrue(runCatching { api.allTracks(LibraryState()) }.exceptionOrNull() is IllegalStateException)
        server.enqueue(MockResponse().setBody(first))
        server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))
        assertTrue(runCatching { api.allTracks(LibraryState()) }.exceptionOrNull() is ApiException)
        assertEquals(6, server.requestCount)
    }
}