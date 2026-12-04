package com.ssytdlp.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.ssytdlp.app.core.Account
import com.ssytdlp.app.core.Session
import com.ssytdlp.app.core.User
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LanPlaybackTest {
    private lateinit var primary: MockWebServer
    private lateinit var lan: MockWebServer
    private lateinit var api: ServerApi
    private var account: Account? = null
    private var config: LanPlaybackConfig? = null
    private var network: Long? = 1L
    private var time = 0L
    private val clearedPrimary = mutableListOf<String>()
    private val clearedLan = mutableListOf<String>()
    private val path = "/api/jobs/job/stream/folder%2Fsong.mp3?userId=owner&v=2"
    private val primaryToken = "P".repeat(43)
    private val lanToken = "L".repeat(43)

    @Before fun setup() {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val loopback = InetAddress.getByName("127.0.0.1")
        fun server() = MockWebServer().apply {
            useHttps(serverTls.sslSocketFactory(), false)
            start(loopback, 0)
        }
        primary = server()
        lan = server()
        account = Account(origin(primary), User("primary-user"), Session(primaryToken, "2099-01-01T00:00:00Z"))
        config = LanPlaybackConfig(account!!.origin, account!!.user.id, origin(lan),
            Account(origin(lan), account!!.user, Session(lanToken, "2099-01-01T00:00:00Z")))
        val client = OkHttpClient.Builder()
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    if (hostname == "localhost") listOf(loopback) else okhttp3.Dns.SYSTEM.lookup(hostname)
            })
            .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
        api = ServerApi({ account }, { clearedPrimary.add(it); account = null }, client,
            lanPlaybackRouter = LanPlaybackRouter({ account }, { config }, { network }, {
                clearedLan.add(it)
                if (config?.account?.session?.token == it) config = config?.copy(account = null)
            }, { time }))
    }

    @After fun teardown() {
        primary.shutdown()
        lan.shutdown()
    }

    private fun origin(server: MockWebServer) = server.url("/").newBuilder().host("localhost").build().toString().trimEnd('/')

    private fun call(path: String = this.path, range: String? = null): okhttp3.Call =
        api.playbackCalls(account!!).newCall(Request.Builder().url(api.url(path))
            .apply { range?.let { header("Range", it) } }.build())

    private fun primaryResponse() { primary.enqueue(MockResponse().setBody("primary audio")) }

    @Test fun `LAN selection logs only transitions while API statuses remain per request`() {
        DebugLog.initialize(ApplicationProvider.getApplicationContext())
        DebugLog.setEnabled(true, DebugLogMode.FULL)
        val writer = ReflectionHelpers.getField<ThreadPoolExecutor>(DebugLog, "writer")
        try {
            writer.submit {}.get(5, TimeUnit.SECONDS)
            DebugLog.clear()
            fun lanRequest() {
                lan.enqueue(MockResponse().setBody("LAN"))
                call().execute().use { assertEquals("LAN", it.body!!.string()) }
            }
            repeat(2) { lanRequest() }
            primary.enqueue(MockResponse().setBody("{}"))
            call("/api/auth/me").execute().close()
            account = account!!.copy(user = account!!.user.copy(name = "Updated"))
            lanRequest()
            writer.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, DebugLog.read().lineSequence().count { it.contains("LAN_PLAYBACK_SELECTED") })
            assertEquals(4, DebugLog.read().lineSequence().count { it.contains("API_STATUS") })

            network = null
            primaryResponse()
            call().execute().close()
            network = 1L
            lanRequest()
            network = 2L
            lanRequest()
            lan.enqueue(MockResponse().setResponseCode(503))
            primaryResponse()
            call().execute().close()
            time = TimeUnit.SECONDS.toNanos(30)
            repeat(2) { lanRequest() }
            writer.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(4, DebugLog.read().lineSequence().count { it.contains("LAN_PLAYBACK_SELECTED") })
            assertEquals(10, DebugLog.read().lineSequence().count { it.contains("API_STATUS") })
            assertEquals(8, DebugLog.read().lineSequence().count { it.contains("PLAYBACK_REQUEST_LAN status=") })
            assertEquals(2, DebugLog.read().lineSequence().count { it.contains("PLAYBACK_REQUEST_PRIMARY status=200") })
            assertTrue(DebugLog.read().contains("PLAYBACK_REQUEST_LAN status=503"))
            listOf(primaryToken, lanToken, account!!.origin, path).forEach {
                assertFalse(it, DebugLog.read().contains(it))
            }
        } finally {
            DebugLog.setEnabled(false)
            writer.submit {}.get(5, TimeUnit.SECONDS)
            DebugLog.clear()
        }
    }

    @Test fun `wifi playback uses separate LAN token while retaining canonical URI ranges and query`() {
        lan.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-7/8").setBody("LAN"))
        call(range = "bytes=5-").execute().use {
            assertEquals(api.url(path), it.request.url.toString())
            assertEquals("LAN", it.body!!.string())
        }
        val request = lan.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals(path, request.path)
        assertEquals("bytes=5-", request.getHeader("Range"))
        assertEquals(listOf("Bearer", lanToken).joinToString(" "), request.getHeader("Authorization"))
        assertFalse(request.toString().contains(primaryToken))
        assertEquals(0, primary.requestCount)
    }

    @Test fun `cellular missing sign-in and mismatched primary owner never contact LAN`() {
        val original = config!!
        for (case in 0..3) {
            network = if (case == 0) null else 1L
            config = when (case) {
                1 -> original.copy(account = null)
                2 -> original.copy(primaryUserId = "someone-else")
                3 -> original.copy(account = original.account!!.copy(user = User("someone-else")))
                else -> original
            }
            primaryResponse()
            call().execute().use { assertEquals("primary audio", it.body!!.string()) }
            assertEquals(listOf("Bearer", primaryToken).joinToString(" "),
                primary.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Authorization"))
        }
        assertEquals(0, lan.requestCount)
    }

    @Test fun `LAN refusal falls back and backs off for 30 seconds but a new network is reconsidered`() {
        lan.enqueue(MockResponse().setResponseCode(503))
        repeat(2) {
            primaryResponse()
            call().execute().use { assertEquals("primary audio", it.body!!.string()) }
        }
        assertEquals(1, lan.requestCount)
        network = 2L
        lan.enqueue(MockResponse().setResponseCode(503))
        primaryResponse()
        call().execute().use { assertEquals("primary audio", it.body!!.string()) }
        assertEquals(2, lan.requestCount)
        time = TimeUnit.SECONDS.toNanos(30)
        lan.enqueue(MockResponse().setBody("retried LAN"))
        call().execute().use { assertEquals("retried LAN", it.body!!.string()) }
        assertTrue(clearedPrimary.isEmpty())
    }

    @Test fun `LAN authentication rejection clears only LAN credentials then uses primary`() {
        lan.enqueue(MockResponse().setResponseCode(401))
        primaryResponse()
        call().execute().use { assertEquals("primary audio", it.body!!.string()) }
        assertEquals(listOf(lanToken), clearedLan)
        assertTrue(clearedPrimary.isEmpty())
        assertNotNull(account)
        assertNull(config!!.account)
    }

    @Test fun `expired LAN session is discarded without contacting LAN or clearing primary`() {
        config = config!!.copy(account = config!!.account!!.let {
            it.copy(session = it.session.copy(expiresAt = "2000-01-01T00:00:00Z"))
        })
        primaryResponse()
        call().execute().use { assertEquals("primary audio", it.body!!.string()) }
        assertEquals(0, lan.requestCount)
        assertEquals(listOf(lanToken), clearedLan)
        assertNotNull(account)
    }

    @Test fun `redirects cannot receive either token and rejected LAN paths fall back`() {
        MockWebServer().use { other ->
            other.start()
            lan.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/api/stream/stolen")))
            primaryResponse()
            call().execute().use { assertEquals("primary audio", it.body!!.string()) }
            assertEquals(0, other.requestCount)
        }
        assertTrue(clearedLan.isEmpty())
    }

    @Test fun `untrusted LAN certificates cannot receive a token and fall back to primary`() {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        MockWebServer().use { untrusted ->
            untrusted.useHttps(tls.sslSocketFactory(), false)
            untrusted.start()
            val origin = origin(untrusted)
            config = config!!.copy(origin = origin, account = config!!.account!!.copy(origin = origin))
            primaryResponse()
            call().execute().use { assertEquals("primary audio", it.body!!.string()) }
            assertEquals(0, untrusted.requestCount)
        }
    }

    @Test fun `unreachable LAN uses primary within short connection timeout`() {
        lan.shutdown()
        primaryResponse()
        val started = System.nanoTime()
        call().execute().use { assertEquals("primary audio", it.body!!.string()) }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 4000)
    }

    @Test fun `stalled LAN headers use primary within short read timeout`() {
        lan.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        primaryResponse()
        val started = System.nanoTime()
        call().execute().use { assertEquals("primary audio", it.body!!.string()) }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5000)
    }

    @Test fun `truncated LAN body routes resumed range request to primary`() {
        lan.enqueue(MockResponse().setBody("a".repeat(32768))
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertThrows(IOException::class.java) { call().execute().use { it.body!!.bytes() } }
        primary.enqueue(MockResponse().setResponseCode(206).setBody("remaining"))
        call(range = "bytes=16384-").execute().use { assertEquals("remaining", it.body!!.string()) }
        assertEquals("bytes=16384-", primary.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Range"))
        assertEquals(1, lan.requestCount)
    }

    @Test fun `wifi loss during body routes next load to primary`() {
        lan.enqueue(MockResponse().setBody("LAN"))
        call().execute().use { response ->
            network = null
            assertThrows(IOException::class.java) { response.body!!.string() }
        }
        primaryResponse()
        call().execute().use { assertEquals("primary audio", it.body!!.string()) }
        assertEquals(1, lan.requestCount)
    }

    @Test fun `cancellation never starts primary fallback`() {
        lan.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val call = call()
        val result = CompletableFuture.supplyAsync { runCatching { call.execute().close() }.exceptionOrNull() }
        assertNotNull(lan.takeRequest(3, TimeUnit.SECONDS))
        call.cancel()
        assertTrue(result.get(3, TimeUnit.SECONDS) is IOException)
        assertEquals(0, primary.requestCount)
    }

    @Test fun `account changes cannot replay LAN failures under another primary session`() {
        lan.enqueue(MockResponse().setHeadersDelay(250, TimeUnit.MILLISECONDS).setResponseCode(503))
        val call = call()
        val result = CompletableFuture.supplyAsync { runCatching { call.execute().close() }.exceptionOrNull() }
        assertNotNull(lan.takeRequest(3, TimeUnit.SECONDS))
        account = account!!.copy(user = User("other-user"))
        assertTrue(result.get(3, TimeUnit.SECONDS) is IOException)
        assertEquals(0, primary.requestCount)
    }

    @Test fun `library artwork lyrics downloads and mutations all prefer the valid LAN session`() = runBlocking<Unit> {
        for ((path, method) in listOf(
            "/api/library" to "GET", "/api/library/tracks?entryId=tertiary&page=1" to "GET",
            "/api/jobs/job/lyrics/song.mp3" to "GET", "/api/jobs/job/artwork/song.mp3" to "GET",
            "/api/library/playlists/mix/privacy" to "PATCH", "/api/library/entries" to "POST",
            "/api/library/folders/private/unlock" to "DELETE"
        )) {
            lan.enqueue(MockResponse().setBody("{}"))
            api.request(path, method, if (method == "GET") null else json("private" to true))
            val request = lan.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals(path, request.path)
            assertEquals(method, request.method)
            assertEquals("Bearer $lanToken", request.getHeader("Authorization"))
        }
        lan.enqueue(MockResponse().setBody("artwork"))
        assertEquals("artwork", api.artwork("/api/jobs/job/artwork/song.mp3").decodeToString())
        lan.takeRequest()
        lan.enqueue(MockResponse().setBody("download"))
        var saved = ""
        api.download("/api/jobs/job/download/song.mp3") { saved = it.readBytes().decodeToString() }
        assertEquals("download", saved)
        lan.takeRequest()
        lan.enqueue(MockResponse().setBody("{}"))
        api.upload("upload".toRequestBody())
        assertEquals("/api/jobs/import", lan.takeRequest().path)
        assertEquals(0, primary.requestCount)
        assertThrows(IOException::class.java) {
            api.playbackCalls(account!!).newCall(Request.Builder().url("https://other.example/api/stream/song").build()).execute()
        }
    }

    @Test fun `primary account refresh logout and token exchange never use the LAN session`() = runBlocking {
        for ((path, method) in listOf("/api/auth/me" to "GET", "/api/auth/logout" to "POST")) {
            primary.enqueue(MockResponse().setBody("{}"))
            api.request(path, method)
            assertEquals("Bearer $primaryToken", primary.takeRequest().getHeader("Authorization"))
        }
        lan.enqueue(MockResponse().setBody("{}"))
        api.exchange(config!!.origin, json("code" to "code"))
        assertNull(lan.takeRequest().getHeader("Authorization"))
        assertEquals(2, primary.requestCount)
        assertEquals(1, lan.requestCount)
    }

    @Test fun `LAN folder PIN grants stay with their own origin and bearer during fallback`() = runBlocking {
        network = null
        primary.enqueue(MockResponse().addHeader("Set-Cookie",
            "ssmusic_folder_access=primary-grant; Path=/; Secure; HttpOnly").setBody("{}"))
        api.request("/api/library/folders/private/unlock", "POST", json("pin" to "123456"))
        primary.takeRequest()
        network = 1L
        lan.enqueue(MockResponse().addHeader("Set-Cookie",
            "ssmusic_folder_access=lan-grant; Path=/; Secure; HttpOnly").setBody("{}"))
        api.request("/api/library/folders/private/unlock", "POST", json("pin" to "654321"))
        assertNull(lan.takeRequest().getHeader("Cookie"))
        for (path in listOf("/api/library", "/api/library/tracks?entryId=private", this@LanPlaybackTest.path)) {
            lan.enqueue(MockResponse().setBody("{}"))
            api.request(path)
            val request = lan.takeRequest()
            assertEquals("ssmusic_folder_access=lan-grant", request.getHeader("Cookie"))
            assertEquals("Bearer $lanToken", request.getHeader("Authorization"))
        }
        lan.enqueue(MockResponse().setResponseCode(503))
        primary.enqueue(MockResponse().setBody("{}"))
        api.request("/api/library")
        lan.takeRequest()
        val fallback = primary.takeRequest()
        assertEquals("ssmusic_folder_access=primary-grant", fallback.getHeader("Cookie"))
        assertEquals("Bearer $primaryToken", fallback.getHeader("Authorization"))
        config = config!!.copy(account = config!!.account!!.copy(session = config!!.account!!.session.copy(token = "renewed")))
        lan.enqueue(MockResponse().setBody("{}"))
        api.request("/api/library")
        assertNull(lan.takeRequest().getHeader("Cookie"))
    }

    @Test fun `LAN permission PIN and lock errors are authoritative and do not fall back`() = runBlocking {
        for (status in listOf(403, 404, 423, 429)) {
            lan.enqueue(MockResponse().setResponseCode(status).setBody("""{"error":"LAN access denied","folderId":"private"}"""))
            val failure = runCatching { api.request("/api/library/tracks?entryId=private") }.exceptionOrNull() as ApiException
            assertEquals(status, failure.status)
            assertEquals("private", failure.payload!!.getValue("folderId").jsonPrimitive.content)
        }
        assertEquals(0, primary.requestCount)
    }

    @Test fun `LAN mutations are never replayed after lost responses or server errors`() = runBlocking {
        lan.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val error = runCatching {
            api.request("/api/library/folders/private/unlock", "POST", json("pin" to "123456"))
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(error?.message.orEmpty().contains("refresh before retrying"))
        assertEquals(0, primary.requestCount)
        assertEquals(1, lan.requestCount)
        network = 2L
        lan.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":"Not saved"}"""))
        val rejected = runCatching { api.request("/api/library/entries", "POST", json("name" to "New")) }
            .exceptionOrNull() as ApiException
        assertEquals(503, rejected.status)
        assertEquals(0, primary.requestCount)
    }

    @Test fun `mutation LAN authentication failure never clears or retries the primary session`() = runBlocking {
        lan.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"LAN sign-in expired"}"""))
        val error = runCatching { api.request("/api/library/entries", "POST") }.exceptionOrNull() as ApiException
        assertEquals(401, error.status)
        assertEquals(listOf(lanToken), clearedLan)
        assertTrue(clearedPrimary.isEmpty())
        assertNotNull(account)
        assertEquals(0, primary.requestCount)
    }
}
