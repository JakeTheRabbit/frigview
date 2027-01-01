package io.frigview.app

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.ConcurrentLinkedQueue
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** Logins only go to the server they were typed in for, and a door is only told something once. */
class LoginSafetyTest {
    private class Server(val seen: ConcurrentLinkedQueue<RecordedRequest>, val web: MockWebServer) {
        val port get() = web.port
        fun count(path: String) = seen.count { it.path == path }
    }

    private val servers = mutableListOf<MockWebServer>()

    private fun server(ssl: SSLContext? = null, reply: (RecordedRequest) -> MockResponse): Server {
        val seen = ConcurrentLinkedQueue<RecordedRequest>()
        val web = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seen += request
                    return reply(request)
                }
            }
            ssl?.let { useHttps(it.socketFactory, false) }
            start()
        }
        servers += web
        return Server(seen, web)
    }

    private fun id() = "s${System.nanoTime()}"

    /** Anything in a request that would let a listener log in. */
    private fun RecordedRequest.logins() =
        listOf("Authorization", "Cookie", "CF-Access-Client-Secret").mapNotNull(::getHeader)

    private val secretHeader = listOf(CustomHeader("CF-Access-Client-Secret", "SECRET"))

    @Before fun start() = NetworkClients.syncSiteConfigs(emptyList())

    @After fun stop() {
        servers.forEach { runCatching { it.shutdown() } }
        NetworkClients.syncSiteConfigs(emptyList())
    }

    // ---- finding out which address answers

    @Test fun lookingForHomeAssistantNeverShowsTheToken(): Unit = runBlocking {
        val s = server { MockResponse().setBody("{}") }
        val site = SiteConfig(id(), "x", haUrl = "localhost:${s.port}", haToken = "TOKEN", haCustomHeaders = secretHeader, allowHttp = true)
        assertEquals("http://localhost:${s.port}", HomeAssistantApi.resolveActiveHaBase(site, force = true))
        assertTrue(s.seen.isNotEmpty())
        s.seen.forEach { assertEquals(emptyList<String>(), it.logins()) }
    }

    @Test fun lookingForFrigateNeverShowsHeadersOrLogins(): Unit = runBlocking {
        val s = server { MockResponse().setBody("0.15") }
        val site = SiteConfig(
            id(), "x", baseUrl = "localhost:${s.port}", customHeaders = secretHeader, proxyBasicUser = "u", proxyBasicPass = "p", allowHttp = true,
        )
        assertEquals("http://localhost:${s.port}", FrigateApi.resolveActiveBase(site, force = true))
        assertTrue(s.seen.isNotEmpty())
        s.seen.forEach { assertEquals(emptyList<String>(), it.logins()) }
    }

    @Test fun plainHttpNeedsPermissionBeforeATokenGoesOut(): Unit = runBlocking {
        val s = server { MockResponse().setBody("""{"state":"on"}""") }
        val site = SiteConfig(id(), "x", haUrl = "localhost:${s.port}", haToken = "TOKEN")
        val problem = HomeAssistantApi.testHaConnection(site).exceptionOrNull()!!.message!!
        assertTrue(problem, problem.contains("unencrypted"))
        assertEquals(listOf("https://localhost:${s.port}"), HomeAssistantApi.candidates(site))
        s.seen.forEach { assertEquals(emptyList<String>(), it.logins()) }
        val allowed = site.copy(allowHttp = true)
        HomeAssistantApi.resolveActiveHaBase(allowed, force = true)
        assertEquals("on", HomeAssistantApi.getState(allowed, "switch.x"))
        // Typing http:// is permission too, for that address.
        assertEquals("on", HomeAssistantApi.getState(site.copy(haUrl = "http://localhost:${s.port}"), "switch.x"))
    }

    @Test fun outsideTheHomeLoginsAreNeverSentOverHttp() {
        val site = SiteConfig(id(), "x", baseUrl = "http://f.example.com", haUrl = "http://ha.example.com", username = "u", password = "p", haToken = "T", allowHttp = true)
        assertEquals(emptyList<String>(), FrigateApi.candidates(site))
        assertEquals(emptyList<String>(), HomeAssistantApi.candidates(site))
        val bare = site.copy(baseUrl = "f.example.com", haUrl = "abc.ui.nabu.casa")
        assertTrue((FrigateApi.candidates(bare) + HomeAssistantApi.candidates(bare)).let { it.isNotEmpty() && it.all { u -> u.startsWith("https://") } })
    }

    // ---- redirects and sites that share a host

    @Test fun aRedirectElsewhereIsNotFollowed() {
        val other = server { MockResponse().setBody("x") }
        val good = server { MockResponse().setResponseCode(302).setHeader("Location", "http://127.0.0.1:${other.port}/z") }
        val site = SiteConfig(id(), "x", baseUrl = "http://localhost:${good.port}", customHeaders = secretHeader, proxyBasicUser = "u", proxyBasicPass = "p")
        val code = NetworkClients.clientFor(site).newCall(Request.Builder().url("${site.baseUrl}/a").build()).execute().use { it.code }
        assertEquals(302, code)
        assertEquals(listOf("SECRET"), good.seen.mapNotNull { it.getHeader("CF-Access-Client-Secret") })
        assertTrue(other.seen.isEmpty())
    }

    @Test fun aRedirectOnTheSameServerIsFollowed(): Unit = runBlocking {
        val s = server { if (it.path == "/a") MockResponse().setResponseCode(302).setHeader("Location", "/b") else MockResponse().setBody("b") }
        val site = SiteConfig(id(), "x", baseUrl = "http://localhost:${s.port}", customHeaders = secretHeader)
        assertEquals("b", FrigateApi.fetchBytes(site, "/a")!!.decodeToString())
        assertEquals(2, s.seen.count { it.getHeader("CF-Access-Client-Secret") == "SECRET" })
    }

    @Test fun aSitesClientRefusesOtherAddresses() {
        val other = server { MockResponse() }
        val site = SiteConfig(id(), "x", baseUrl = "http://localhost:1", customHeaders = secretHeader)
        val result = runCatching { NetworkClients.clientFor(site).newCall(Request.Builder().url("http://localhost:${other.port}/").build()).execute().close() }
        assertTrue(result.exceptionOrNull() is IOException)
        assertTrue(other.seen.isEmpty())
    }

    @Test fun twoSitesOnOneHostKeepTheirOwnLogins(): Unit = runBlocking {
        fun frigate(token: String) = server {
            if (it.path == "/api/login") MockResponse().setHeader("Set-Cookie", "frigate_token=$token; Path=/") else MockResponse().setBody("ok")
        }
        val a = frigate("AAA")
        val b = frigate("BBB")
        val siteA = SiteConfig(id(), "a", baseUrl = "http://127.0.0.1:${a.port}", username = "a", password = "a", customHeaders = listOf(CustomHeader("X-K", "A")))
        val siteB = SiteConfig(id(), "b", baseUrl = "http://127.0.0.1:${b.port}", username = "b", password = "b", customHeaders = listOf(CustomHeader("X-K", "B")))
        NetworkClients.syncSiteConfigs(listOf(siteA, siteB))
        for (site in listOf(siteA, siteB, siteA)) assertNotNull(FrigateApi.fetchBytes(site, "/pic"))
        assertTrue(a.seen.all { it.getHeader("X-K") == "A" } && b.seen.all { it.getHeader("X-K") == "B" })
        assertTrue(a.seen.filter { it.path == "/pic" }.all { it.getHeader("Cookie") == "frigate_token=AAA" })
        assertTrue(b.seen.filter { it.path == "/pic" }.all { it.getHeader("Cookie") == "frigate_token=BBB" })
    }

    @Test fun picturesFromOneAddressUseTheirOwnSitesLogin() {
        val s = server { MockResponse().setBody("jpg") }
        val address = "http://127.0.0.1:${s.port}"
        val sites = listOf("A", "B").map { SiteConfig("site $it/\u00e9", it, baseUrl = address, customHeaders = listOf(CustomHeader("X-K", it))) }
        NetworkClients.syncSiteConfigs(sites)
        for (site in sites) {
            val url = NetworkClients.forImage("$address/pic-${site.name}.jpg", site)
            val request = Request.Builder().url(url).build()
            NetworkClients.clientForImage(request.url).newCall(request).execute().close()
        }
        assertEquals(listOf("/pic-A.jpg" to "A", "/pic-B.jpg" to "B"), s.seen.map { it.path to it.getHeader("X-K") })

        // A picture that names no known site gets no login at all.
        val stray = Request.Builder().url("$address/stray.jpg#gone").build()
        NetworkClients.clientForImage(stray.url).newCall(stray).execute().close()
        assertNull(s.seen.last().getHeader("X-K"))
    }

    @Test fun aNewPasswordOrARemovedSiteEndsTheSession(): Unit = runBlocking {
        val s = server {
            if (it.path == "/api/login") MockResponse().setHeader("Set-Cookie", "frigate_token=OLD; Path=/") else MockResponse().setBody("ok")
        }
        val site = SiteConfig(id(), "a", baseUrl = "http://127.0.0.1:${s.port}", username = "a", password = "a")
        NetworkClients.syncSiteConfigs(listOf(site))
        FrigateApi.fetchBytes(site, "/pic")
        val url = Request.Builder().url("${site.baseUrl}/").build().url
        assertEquals(1, NetworkClients.cookiesFor(site).loadForRequest(url).size)
        assertEquals(0, NetworkClients.cookiesFor(site.copy(password = "new")).loadForRequest(url).size)
        NetworkClients.syncSiteConfigs(emptyList())
        assertEquals(0, NetworkClients.cookiesFor(site).loadForRequest(url).size)
    }

    // ---- certificates

    /** The key every Android SDK already has, so nothing secret is needed here. It is made out to no host at all. */
    private fun strangerCertificate(): Pair<SSLContext, String> {
        val file = File(System.getProperty("user.home"), ".android/debug.keystore")
        assumeTrue("Needs Android's debug key store", file.exists())
        val password = "android".toCharArray()
        val store = KeyStore.getInstance(file, password)
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
        val cert = store.getCertificate(store.aliases().nextElement()) as java.security.cert.X509Certificate
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, SecureRandom()) } to certFingerprint(cert)
    }

    @Test fun anUnknownCertificateIsRefusedUntilExactlyItIsAccepted(): Unit = runBlocking {
        val (ssl, fingerprint) = strangerCertificate()
        val s = server(ssl) { MockResponse().setBody("""{"cameras":{"Gate":{}}}""") }
        val address = "localhost:${s.port}"
        val site = SiteConfig(id(), "x", baseUrl = "https://$address", customHeaders = secretHeader)

        assertTrue(FrigateApi.testConnection(site).exceptionOrNull() is CertificateNotTrusted)
        assertTrue(FrigateApi.fetchCameras(site).isEmpty())
        assertEquals(FrigateApi.SiteProblem.CERTIFICATE, FrigateApi.problemWith(site.id))
        assertTrue("Nothing may be sent before the certificate is accepted", s.seen.isEmpty())

        val shown = NetworkClients.serverCertificate(site.baseUrl).getOrThrow()
        assertEquals(address to fingerprint, shown.endpoint to shown.fingerprint)
        assertTrue(s.seen.isEmpty())

        val changed = site.copy(id = id(), trustedCerts = mapOf(address to fingerprint.reversed()))
        assertTrue(FrigateApi.testConnection(changed).isFailure)
        val acceptedElsewhere = site.copy(id = id(), trustedCerts = mapOf("localhost:1" to fingerprint))
        assertTrue(FrigateApi.testConnection(acceptedElsewhere).isFailure)
        assertTrue(s.seen.isEmpty())

        val accepted = site.copy(id = id(), trustedCerts = mapOf(address to fingerprint))
        assertTrue(FrigateApi.testConnection(accepted).isSuccess)
        assertEquals(listOf("Gate"), FrigateApi.fetchCameras(accepted).map { it.id })
    }

    @Test fun homeAssistantWorksAsSoonAsItsCertificateIsAccepted(): Unit = runBlocking {
        val (ssl, fingerprint) = strangerCertificate()
        val s = server(ssl) { MockResponse().setBody("""{"state":"on"}""") }
        val address = "localhost:${s.port}"
        val site = SiteConfig(id(), "x", haUrl = "https://$address", haToken = "T")
        // The Home screen has been asking in the meantime.
        assertNull(HomeAssistantApi.getState(site, "lock.x"))
        assertTrue(HomeAssistantApi.testHaConnection(site).exceptionOrNull() is CertificateNotTrusted)
        val accepted = site.copy(trustedCerts = mapOf(address to fingerprint))
        assertTrue(HomeAssistantApi.testHaConnection(accepted).isSuccess)
    }

    // ---- bad input

    @Test fun addressesThatCannotWorkNeverThrow(): Unit = runBlocking {
        for (u in listOf("http://192.168.1.50:99999", "ftp://frigate.home", "http://my server:5000", "my server", "http://", "[", "http://[::1", "a:b:c", "%%%")) {
            assertNotNull(u, addressProblem(u))
            val site = SiteConfig(id(), "x", baseUrl = u, haUrl = u, haToken = "T", username = "u", password = "p")
            FrigateApi.ensureLogin(site)
            FrigateApi.resolveActiveBase(site, force = true)
            assertNull(FrigateApi.openLiveSocket(site, {}, { _, _, _ -> }, {}))
            assertTrue(FrigateApi.fetchCameras(site).isEmpty())
            assertNull(FrigateApi.fetchSegmentsOrNull(site, "Gate", 0, 10))
            assertEquals(false, FrigateApi.setCameraToggle(site, "Gate", "detect", true))
            assertTrue(FrigateApi.testConnection(site).isFailure)
            assertNull(HomeAssistantApi.getState(site, "lock.x"))
            assertFalse(HomeAssistantApi.fetchSecuritySnapshot(site).connected)
            assertTrue(HomeAssistantApi.setLock(site, "lock.x", lock = true).isFailure)
            assertEquals(FrigateApi.SiteProblem.ADDRESS, FrigateApi.problemWith(site.id))
        }
        listOf("", "frigate.home", "192.168.1.5:5000", "https://f.example.com/frigate", "http://[fd00::1]:5000").forEach { assertNull(it, addressProblem(it)) }
    }

    @Test fun aHeaderThatCannotBeSentNeverCrashesTheApp(): Unit = runBlocking {
        val crashes = ConcurrentLinkedQueue<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        try {
            val s = server { MockResponse().setBody("{}") }
            for (h in listOf(CustomHeader("CF Access Client Id", "SECRET"), CustomHeader("X-Key", "SECR\u00c9T"), CustomHeader("X-Key", "SEC\nRET"))) {
                val url = "http://localhost:${s.port}"
                val site = SiteConfig(id(), "x", baseUrl = url, customHeaders = listOf(h), haUrl = url, haToken = "T", haCustomHeaders = listOf(h))
                val dropped = java.util.concurrent.CountDownLatch(1)
                FrigateApi.openLiveSocket(site, {}, { _, _, _ -> }, { dropped.countDown() })
                assertTrue(dropped.await(5, java.util.concurrent.TimeUnit.SECONDS))
                assertNull(FrigateApi.fetchBytes(site, "/a"))
                assertNull(HomeAssistantApi.getState(site, "lock.x"))
                for (said in listOf(FrigateApi.testConnection(site), HomeAssistantApi.testHaConnection(site))) {
                    val message = said.exceptionOrNull()!!.message!!
                    assertFalse(message, "SEC" in message)
                }
            }
            Thread.sleep(200)
            assertEquals(emptyList<Throwable>(), crashes.toList())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test fun oddAnswersFromFrigateNeverThrow(): Unit = runBlocking {
        val bodies = listOf(
            """{"cameras":null}""", """{"camera_groups":null,"cameras":{}}""", """{"cameras":{"a":null}}""", """{"cameras":[1]}""",
            """{"cameras":{"a":{"enabled":{},"onvif":[],"live":1,"zones":3}},"go2rtc":4}""", "[]", "[null,1,{}]", "null", "<html>", "",
            """[{"id":"1","camera":"a","label":"person","start_time":"x"}]""", """{"detectors":[],"service":{"storage":1},"cameras":{"a":1}}""",
        )
        for (body in bodies) {
            val s = server { MockResponse().setBody(body) }
            val site = SiteConfig(id(), "x", baseUrl = "http://localhost:${s.port}")
            assertTrue(body, FrigateApi.fetchCameras(site).all { it.id == "a" })
            assertTrue(body, FrigateApi.searchEvents(site).isEmpty())
            FrigateApi.fetchEventsInRange(site, "a", 0, 1)
            FrigateApi.fetchSegments(site, "a", 0, 1)
            FrigateApi.fetchStats(site)
            FrigateApi.fetchPtzPresets(site, "a")
        }
    }

    // ---- commands to doors and sirens

    private fun homeAssistant(first: Int, second: Int) =
        SiteConfig(id(), "x", haUrl = "http://127.0.0.1:$first", haExternalUrl = "http://localhost:$second", haToken = "T")

    @Test fun aCommandThatMayHaveArrivedIsNotSentAgain(): Unit = runBlocking {
        val home = server { if (it.method == "POST") MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) else MockResponse() }
        val away = server { MockResponse().setBody("[]") }
        val site = homeAssistant(home.port, away.port)
        val result = HomeAssistantApi.callService(site, "script", "open_garage", buildJsonObject {})
        assertTrue(result.exceptionOrNull() is OutcomeUnknown)
        assertEquals(1, home.count("/api/services/script/open_garage"))
        assertEquals(0, away.count("/api/services/script/open_garage"))
    }

    @Test fun aCommandThatNeverLeftUsesTheOtherAddress(): Unit = runBlocking {
        val away = server { MockResponse().setBody("[]") }
        // Port 1 refuses connections.
        assertTrue(HomeAssistantApi.callService(homeAssistant(1, away.port), "script", "open_garage", buildJsonObject {}).isSuccess)
        assertEquals(1, away.count("/api/services/script/open_garage"))
    }

    @Test fun aRefusedCommandStaysRefused(): Unit = runBlocking {
        val home = server { if (it.method == "POST") MockResponse().setResponseCode(500) else MockResponse() }
        val away = server { MockResponse().setBody("[]") }
        val result = HomeAssistantApi.callService(homeAssistant(home.port, away.port), "lock", "unlock", buildJsonObject {})
        assertTrue(result.isFailure && result.exceptionOrNull() !is OutcomeUnknown)
        assertEquals(0, away.count("/api/services/lock/unlock"))
    }

    @Test fun lostTouchIsNotOff(): Unit = runBlocking {
        var state = "unavailable"
        val s = server { MockResponse().setBody("""{"state":"$state"}""") }
        val site = SiteConfig(id(), "x", haUrl = "http://localhost:${s.port}", haToken = "T")
        assertNull(HomeAssistantApi.getBoolean(site, "switch.siren"))
        state = "off"
        assertEquals(false, HomeAssistantApi.getBoolean(site, "switch.siren"))
        state = "on"
        assertEquals(true, HomeAssistantApi.getBoolean(site, "switch.siren"))
    }
}
