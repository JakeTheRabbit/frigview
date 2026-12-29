package io.frigview.app

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Tests for Issue #1 ("take hostname alone"):
 * - Bare hostnames (e.g. `frigate.home`, `192.168.1.50`, `homeassistant.local`, `xyz.ui.nabu.casa`)
 *   automatically expand and probe usual protocol/port suspects in parallel.
 * - Explicit full URLs (`http://...`, `https://...`, `rtsp://...`) skip guessing completely.
 */
class HostnameResolutionTest {
    private val server = MockWebServer()

    @Before
    fun setUp() {
        FrigateApi.clearResolvedHosts()
        HomeAssistantApi.clearResolvedHosts()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun hostOfAcceptsBareHostnamesPortsPathsAndFullUrls() {
        assertEquals("frigate.home", hostOf("frigate.home"))
        assertEquals("frigate.home", hostOf("frigate.home:5000"))
        assertEquals("frigate.home", hostOf("frigate.home/frigate"))
        assertEquals("192.168.1.50", hostOf("192.168.1.50:8971"))
        assertEquals("frigate.example.com", hostOf("https://frigate.example.com/frigate"))
        assertNull(hostOf("   "))
    }

    @Test
    fun explicitFrigateUrlSkipsGuessing() {
        assertEquals(listOf("http://frigate.home:5000"), expandFrigateCandidates("http://frigate.home:5000/"))
        assertEquals(listOf("https://cam.example.com/frigate"), expandFrigateCandidates("https://cam.example.com/frigate/"))
    }

    @Test
    fun bareFrigateHostnameExpandsToUsualProtocolAndPortSuspects() {
        // LAN bare hostname (e.g. frigate.home)
        assertEquals(
            listOf(
                "https://frigate.home",
                "https://frigate.home:8971",
                "http://frigate.home:5000",
                "http://frigate.home",
            ),
            expandFrigateCandidates("frigate.home"),
        )

        // Bare hostname with explicit port
        assertEquals(
            listOf("http://frigate.home:5000", "https://frigate.home:5000"),
            expandFrigateCandidates("frigate.home:5000"),
        )
        assertEquals(
            listOf("https://frigate.home:8971", "http://frigate.home:8971"),
            expandFrigateCandidates("frigate.home:8971"),
        )

        // External bare hostname & subpath
        assertEquals(
            listOf(
                "https://frigate.example.com/frigate",
                "http://frigate.example.com/frigate",
                "https://frigate.example.com:8971/frigate",
                "http://frigate.example.com:5000/frigate",
            ),
            expandFrigateCandidates("frigate.example.com/frigate", isExternal = true),
        )
    }

    @Test
    fun homeAssistantCandidatesHandleLanNabuCasaAndExplicitUrls() {
        // Explicit URL skips guessing
        assertEquals(listOf("http://192.168.1.50:8123"), expandHomeAssistantCandidates("http://192.168.1.50:8123/"))

        // Bare LAN hostname tries :8123 first
        assertEquals(
            listOf(
                "http://homeassistant.local:8123",
                "https://homeassistant.local",
                "https://homeassistant.local:8123",
                "http://homeassistant.local",
            ),
            expandHomeAssistantCandidates("homeassistant.local"),
        )

        // Bare Nabu Casa cloud hostname tries https:// first
        assertEquals(
            "https://abc123.ui.nabu.casa",
            expandHomeAssistantCandidates("abc123.ui.nabu.casa").first(),
        )
    }

    @Test
    fun normalizeRtspAcceptsBareHostname() {
        assertEquals("rtsp://frigate.home:8554", normalizeRtspUrl("frigate.home"))
        assertEquals("rtsp://frigate.home:9554", normalizeRtspUrl("frigate.home:9554"))
        assertEquals("rtsp://192.168.1.50:8554", normalizeRtspUrl("rtsp://192.168.1.50:8554/"))
        assertEquals("", normalizeRtspUrl("  "))
    }

    @Test
    fun frigateApiAutoDiscoversHttpFromBareHostAndPort() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/version" -> MockResponse().setBody("0.15.0")
                "/api/config" -> MockResponse().setBody("""{"cameras":{"front_door":{"enabled":true}}}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()

        // Pass bare "127.0.0.1:<port>" with NO scheme!
        val bareHostPort = "${server.hostName}:${server.port}"
        val site = SiteConfig(id = "bare-${System.nanoTime()}", name = "Home", baseUrl = bareHostPort)

        val resolved = FrigateApi.resolveActiveBase(site, force = true)
        assertEquals("http://$bareHostPort", resolved)

        val testRes = FrigateApi.testConnection(site)
        assertTrue("Expected testConnection success, got $testRes", testRes.isSuccess)
        assertTrue(testRes.getOrThrow().contains("http://$bareHostPort"))

        val cams = FrigateApi.fetchCameras(site)
        assertEquals(listOf("front_door"), cams.map { it.id })
    }

    @Test
    fun homeAssistantApiAutoDiscoversHttpFromBareHostAndPort() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/" -> MockResponse().setBody("""{"message":"API running."}""")
                "/api/states/lock.front_door" -> MockResponse().setBody("""{"state":"locked"}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()

        val bareHostPort = "${server.hostName}:${server.port}"
        val site = SiteConfig(
            id = "bare-ha-${System.nanoTime()}",
            name = "Home",
            haUrl = bareHostPort,
            haToken = "test-token",
            lockEntity = "lock.front_door",
        )

        val resolved = HomeAssistantApi.resolveActiveHaBase(site, force = true)
        assertEquals("http://$bareHostPort", resolved)

        val testRes = HomeAssistantApi.testHaConnection(site)
        assertTrue("Expected HA testConnection success, got $testRes", testRes.isSuccess)
        assertEquals("locked", HomeAssistantApi.getState(site, "lock.front_door"))
    }
}
