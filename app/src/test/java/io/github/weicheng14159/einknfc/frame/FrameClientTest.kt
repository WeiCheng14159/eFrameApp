package io.github.weicheng14159.einknfc.frame

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.zip.GZIPInputStream

/** Talks to a tiny in-process HTTP server that follows docs/frame-api.md. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FrameClientTest {
    private lateinit var server: HttpServer
    private val requests = mutableListOf<Recorded>()
    private var reply: (HttpExchange) -> Pair<Int, String> = { 200 to STATUS }

    class Recorded(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray)

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }
            requests += Recorded(ex.requestMethod, ex.requestURI.path, headers, ex.requestBody.readBytes())
            val (code, body) = reply(ex)
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private val client get() = FrameClient("http://127.0.0.1:${server.address.port}/", "secret-token")

    @Test
    fun `status is parsed and the token is sent`() {
        val s = client.status()
        assertEquals(800, s.width)
        assertEquals(480, s.height)
        assertEquals("epd7in5_V2", s.panel)
        assertEquals(Playlist(listOf("a", "b"), 300, false), s.playlist)
        assertEquals("a", s.current)
        assertNull(s.lastError)
        assertEquals("Bearer secret-token", requests.single().headers["authorization"])
        assertEquals("/api/status", requests.single().path)
    }

    @Test
    fun `frames are uploaded gzipped with the right headers`() {
        reply = { 201 to """{"id":"abc"}""" }
        val frame = ByteArray(48_000) { (it % 7).toByte() }
        client.putFrame("abc", frame)
        val r = requests.single()
        assertEquals("PUT", r.method)
        assertEquals("/api/frames/abc", r.path)
        assertEquals("gzip", r.headers["content-encoding"])
        assertEquals("application/octet-stream", r.headers["content-type"])
        assertArrayEquals(frame, GZIPInputStream(r.body.inputStream()).readBytes())
    }

    @Test
    fun `playlist body follows the contract and the interval is clamped`() {
        client.setPlaylist(listOf("a", "b"), intervalS = 5, shuffle = true, prune = true)
        val body = JSONObject(String(requests.single().body))
        assertEquals(30, body.getInt("interval_s"))
        assertEquals(true, body.getBoolean("shuffle"))
        assertEquals(true, body.getBoolean("prune"))
        assertEquals(2, body.getJSONArray("frames").length())
    }

    @Test
    fun `frame list and next`() {
        reply = { ex -> if (ex.requestURI.path == "/api/frames") 200 to """{"frames":["x","y"]}""" else 200 to STATUS }
        assertEquals(setOf("x", "y"), client.frames())
        client.next()
        assertEquals("POST", requests.last().method)
    }

    @Test
    fun `bad token gives a friendly error with the status code`() {
        reply = { 401 to """{"error":"unauthorized"}""" }
        val e = expectFailure { client.status() }
        assertEquals(401, e.status)
        assertTrue(e.message!!.contains("token"))
    }

    @Test
    fun `server errors carry the server's message`() {
        reply = { 400 to """{"error":"unknown frames: zz"}""" }
        val e = expectFailure { client.setPlaylist(listOf("zz"), 60, false, false) }
        assertTrue(e.message!!, e.message!!.contains("unknown frames: zz"))
    }

    @Test
    fun `unreachable frame is a network error`() {
        val port = server.address.port
        server.stop(0)
        val e = expectFailure { FrameClient("http://127.0.0.1:$port", "t").status() }
        assertNull(e.status)
    }

    @Test
    fun `non-JSON reply is explained`() {
        reply = { 200 to "<html>login</html>" }
        assertTrue(expectFailure { client.status() }.message!!.contains("isn't JSON"))
    }

    @Test
    fun `address must be http or https`() {
        expectFailure { FrameClient("rpi0-epd0:8090", "t") }
        assertEquals("https://x.ts.net", FrameClient.normalize(" https://x.ts.net// "))
    }

    private fun expectFailure(block: () -> Unit): FrameException {
        try {
            block()
        } catch (e: FrameException) {
            return e
        }
        fail("expected a FrameException")
        throw AssertionError()
    }

    private companion object {
        const val STATUS = """{"version":"0.1.0","panel":"epd7in5_V2","backend":"file","width":800,"height":480,
            "frame_count":2,"playlist":{"frames":["a","b"],"interval_s":300,"shuffle":false},
            "current":"a","shown_at":"2026-11-30T10:00:00+00:00","last_error":null}"""
    }

    @Test
    fun `only network trouble and server errors are worth retrying`() {
        val port = server.address.port
        reply = { 503 to """{"error":"busy"}""" }
        assertTrue(expectFailure { client.status() }.transient)
        reply = { 401 to "{}" }
        assertFalse(expectFailure { client.status() }.transient)
        server.stop(0)
        assertTrue(expectFailure { FrameClient("http://127.0.0.1:$port", "t").status() }.transient)
        assertFalse(expectFailure { FrameClient("ftp://x", "t") }.transient)
    }
}
