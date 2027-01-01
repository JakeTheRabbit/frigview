package io.frigview.app

import kotlinx.coroutines.runBlocking
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class NetworkTest {
    private val server = MockWebServer()
    private val seen = LinkedBlockingQueue<RecordedRequest>()
    private val socketIn = LinkedBlockingQueue<String>()
    private var reply: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) }
    private lateinit var site: SiteConfig

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/ws") return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, null)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        socketIn.add(text)
                        if ("onConnect" in text) {
                            webSocket.send("""{"topic":"camera_activity","payload":"{\"Gate\":{\"config\":{\"detect\":true,\"record\":false,\"snapshots\":true},\"objects\":[{\"id\":\"1\",\"label\":\"person\",\"stationary\":false}]}}"}""")
                            webSocket.send("""{"topic":"events","payload":"{\"type\":\"end\",\"before\":{},\"after\":{\"id\":\"1\",\"camera\":\"Gate\",\"label\":\"person\",\"stationary\":false}}"}""")
                            webSocket.send("""{"topic":"Gate/detect/state","payload":"OFF"}""")
                        }
                    }
                })
                seen.add(request)
                return reply(request)
            }
        }
        server.start()
        site = SiteConfig("t${System.nanoTime()}", "Test", baseUrl = server.url("/").toString().trimEnd('/'))
    }

    @After fun stop() = server.shutdown()

    /** Frigate up to 0.15 sends every picture along otherwise, which adds up over a long search. */
    @Test fun aSearchDoesNotFetchThePicturesToo(): Unit = runBlocking {
        reply = { MockResponse().setBody(if (it.path!!.startsWith("/api/events")) "[]" else "{}") }
        assertEquals(emptyList<FrigateEvent>(), FrigateApi.searchEventsOrNull(site, limit = 100))
        assertTrue(seen.any { "limit=100&include_thumbnails=0" in it.path.orEmpty() })
    }

    @Test fun wrongPasswordIsNamedAndNotRepeated(): Unit = runBlocking {
        reply = { MockResponse().setResponseCode(401) }
        val wrong = site.copy(username = "admin", password = "nope")
        repeat(5) { assertTrue(FrigateApi.fetchCameras(wrong).isEmpty()) }
        assertEquals(FrigateApi.SiteProblem.LOGIN, FrigateApi.problemWith(site.id))
        assertEquals(1, seen.count { it.path == "/api/login" })
        FrigateApi.testConnection(wrong)
        assertEquals(2, seen.count { it.path == "/api/login" })
    }

    @Test fun toggleUsesFrigatesRoute(): Unit = runBlocking {
        reply = { MockResponse().setBody("{}") }
        assertEquals(true, FrigateApi.setCameraToggle(site, "Gate", "recordings", false))
        val r = seen.poll(2, TimeUnit.SECONDS)!!
        assertEquals("PUT /api/camera/Gate/set/recordings", "${r.method} ${r.path}")
        assertEquals("""{"value":"OFF"}""", r.body.readUtf8())
    }

    @Test fun refusedToggleIsAFailure(): Unit = runBlocking {
        reply = { MockResponse().setResponseCode(403) }
        assertEquals(false, FrigateApi.setCameraToggle(site, "Gate", "detect", true))
        reply = { MockResponse().setResponseCode(404) } // old Frigate, and no socket open
        assertEquals(false, FrigateApi.setCameraToggle(site, "Gate", "detect", true))
    }

    @Test fun liveSocketReportsAndCarriesCommands(): Unit = runBlocking {
        val features = LinkedBlockingQueue<String>()
        val activity = LinkedBlockingQueue<Map<String, List<String>>>()
        val closed = CountDownLatch(1)
        val ws = FrigateApi.openLiveSocket(site, { activity.add(it) }, { c, f, on -> features.add("$c $f $on") }, { closed.countDown() })
        assertTrue("onConnect" in socketIn.poll(5, TimeUnit.SECONDS)!!)
        assertEquals(mapOf("Gate" to listOf("person")), activity.poll(5, TimeUnit.SECONDS))
        assertEquals(emptyMap<String, List<String>>(), activity.poll(5, TimeUnit.SECONDS))
        assertEquals(
            listOf("Gate detect true", "Gate recordings false", "Gate snapshots true", "Gate detect false"),
            List(4) { features.poll(5, TimeUnit.SECONDS) },
        )
        assertTrue(FrigateApi.sendPtz(site, "Gate", "MOVE_LEFT"))
        assertEquals("""{"topic":"Gate/ptz","payload":"MOVE_LEFT","retain":false}""", socketIn.poll(5, TimeUnit.SECONDS))
        // Older Frigate: no web route, so it goes over the socket and waits for the state to come back.
        assertNull(FrigateApi.setCameraToggle(site, "Gate", "detect", true))
        assertEquals("""{"topic":"Gate/detect/set","payload":"ON","retain":false}""", socketIn.poll(5, TimeUnit.SECONDS))
        ws!!.close(1000, null)
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertFalse(FrigateApi.sendPtz(site, "Gate", "STOP"))
    }

    @Test fun homeAssistantNeverSeesFrigateHeaders(): Unit = runBlocking {
        reply = { MockResponse().setBody("""{"state":"locked"}""") }
        val s = site.copy(
            haUrl = site.baseUrl, haToken = "ha-token", proxyBasicUser = "p", proxyBasicPass = "p",
            customHeaders = listOf(CustomHeader("Authorization", "Bearer frigate"), CustomHeader("X-Proxy", "secret")),
        )
        assertEquals("locked", HomeAssistantApi.getState(s, "lock.front"))
        val r = generateSequence { seen.poll(1, TimeUnit.SECONDS) }.first { it.path!!.startsWith("/api/states") }
        assertEquals(listOf("Bearer ha-token"), r.headers.values("Authorization"))
        assertNull(r.getHeader("X-Proxy"))
    }

    @Test fun camerasGetTheirRealMainStream(): Unit = runBlocking {
        reply = {
            MockResponse().setBody(
                """{"go2rtc":{"streams":{"Ivy_main":[],"Ivy_sub":[]}},"cameras":{"Ivy_Cam":{"enabled":true,"detect":{"enabled":true},"record":{"enabled":false},"live":{"streams":{"Ivy_sub":"Ivy_sub"}}}}}""",
            )
        }
        val cam = FrigateApi.fetchCameras(site).single()
        assertEquals("Ivy_sub" to "Ivy_main", cam.subStream to cam.mainStream)
        assertEquals(mapOf("detect" to true, "recordings" to false), cam.features)
    }

    @Test fun downloadFallsBackToTheOutsideAddress(): Unit = runBlocking {
        reply = { MockResponse().setBody("clip") }
        val s = site.copy(baseUrl = "http://127.0.0.1:1", externalUrl = site.baseUrl)
        val f = File.createTempFile("fvclip", ".mp4")
        assertTrue(FrigateApi.download(s, "/api/x/clip.mp4", f))
        assertEquals("clip", f.readText())
        // A full address on the dead side is retried on the live side too.
        assertEquals("clip", FrigateApi.fetchBytes(s, "http://127.0.0.1:1/api/events/1/thumbnail.jpg")!!.decodeToString())
        f.delete()
    }

    @Test fun missingFileIsNotRetriedElsewhere(): Unit = runBlocking {
        reply = { MockResponse().setResponseCode(404) }
        assertNull(FrigateApi.fetchBytes(site.copy(externalUrl = "http://127.0.0.1:1"), "/api/nope"))
        assertEquals(1, seen.count { it.path == "/api/nope" })
    }
}
