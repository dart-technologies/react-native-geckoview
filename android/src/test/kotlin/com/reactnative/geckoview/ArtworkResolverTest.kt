package com.reactnative.geckoview

import android.content.ContentResolver
import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.File
import java.net.ServerSocket
import java.net.URL
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for [ArtworkResolver] — the bounded, validated resolution of
 * host-trusted artwork input. The pins that matter most are the failure
 * directions: oversize, non-image, unreachable, scheme-rejected, and the
 * redirect policy — because every one of them must fail to NO artwork,
 * never to wrong or partial artwork.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ArtworkResolverTest {

    private val png1x1: ByteArray = java.util.Base64.getMimeDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
    )

    /**
     * The controlled validation probe for the seam: real PNG magic sniffing,
     * because Robolectric's BitmapFactory shadow fabricates dimensions for
     * any input (100x100 for garbage). The probe is honest — the magic bytes
     * ARE the first validation any real decoder performs. Reports facts in
     * the production shape so the policy layer (dimension cap, pixel
     * corruption) is pinned around controlled outcomes.
     */
    private val testProbe: (ByteArray) -> ArtworkResolver.ImageProbeResult = {
        val valid = it.size >= 8 && it[0] == 0x89.toByte() && it[1] == 0x50.toByte()
        ArtworkResolver.ImageProbeResult(decodable = valid, maxDimension = if (valid) 32 else 0)
    }

    private lateinit var tempDir: File
    private var serverSocket: ServerSocket? = null

    @Before
    fun setUp() {
        tempDir = java.nio.file.Files.createTempDirectory("artwork-test").toFile()
    }

    @After
    fun tearDown() {
        serverSocket?.close()
        tempDir.deleteRecursively()
    }

    /**
     * A minimal HTTP/1.0 test server on a raw socket — no test dependency
     * earns its supply-chain cost for speaking this little HTTP. Each
     * connection gets exactly one response computed by [respond], then the
     * connection closes. Loops until the socket is closed, so a redirect
     * chain can hit the server repeatedly.
     */
    private fun startServer(respond: (path: String) -> ByteArray): Int {
        val socket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                try {
                    val conn = socket.accept()
                    thread(isDaemon = true) {
                        try {
                            // One reader, one pass: the request line, then
                            // headers drained to the empty line — some clients
                            // wait for the read side to consume before
                            // accepting a response.
                            val reader = conn.getInputStream().bufferedReader()
                            val requestLine = reader.readLine() ?: ""
                            val path = requestLine.split(" ").getOrNull(1) ?: "/"
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            conn.getOutputStream().write(respond(path))
                            conn.getOutputStream().flush()
                        } catch (_: Exception) {
                            // A dead test client needs no recovery.
                        } finally {
                            try { conn.close() } catch (_: Exception) {}
                        }
                    }
                } catch (_: Exception) {
                    break // socket closed in teardown
                }
            }
        }
        return socket.localPort
    }

    /** Headers are ASCII; the body is raw bytes appended after the blank
     * line — never round-tripped through a unicode string, which would
     * corrupt binary payloads. */
    private fun httpResponse(status: Int, body: ByteArray = ByteArray(0), headers: Map<String, String> = emptyMap()): ByteArray {
        val reason = when (status) {
            200 -> "OK"; 302 -> "Found"; 404 -> "Not Found"; else -> "X"
        }
        val sb = StringBuilder("HTTP/1.0 $status $reason\r\n")
        headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("Content-Length: ${body.size}\r\n\r\n")
        return sb.toString().toByteArray(Charsets.US_ASCII) + body
    }

    // --- file:// ---

    @Test
    fun `file uri with a valid png resolves`() {
        val file = File(tempDir, "art.png").apply { writeBytes(png1x1) }
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "file://${file.absolutePath}", testProbe)
        assertTrue(result is ArtworkResolver.Result.Success)
        assertTrue((result as ArtworkResolver.Result.Success).bytes.contentEquals(png1x1))
    }

    @Test
    fun `file uri missing fails with ARTWORK_READ_FAILED`() {
        val result = ArtworkResolver.resolve(
            mockk(relaxed = true), "file://${tempDir.absolutePath}/does-not-exist.png", testProbe
        )
        assertTrue(result is ArtworkResolver.Result.Failure)
        assertEquals("ARTWORK_READ_FAILED", (result as ArtworkResolver.Result.Failure).code)
    }

    @Test
    fun `file uri with non-image bytes fails with ARTWORK_NOT_AN_IMAGE`() {
        val file = File(tempDir, "art.png").apply { writeBytes("this is not an image".toByteArray()) }
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "file://${file.absolutePath}", testProbe)
        assertTrue(result is ArtworkResolver.Result.Failure)
        assertEquals("ARTWORK_NOT_AN_IMAGE", (result as ArtworkResolver.Result.Failure).code)
    }

    @Test
    fun `file uri with empty input fails`() {
        val file = File(tempDir, "art.png").apply { writeBytes(ByteArray(0)) }
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "file://${file.absolutePath}", testProbe)
        assertTrue(result is ArtworkResolver.Result.Failure)
    }

    @Test
    fun `input exceeding the size cap fails with ARTWORK_TOO_LARGE even when decodable`() {
        // A valid png with trailing padding after IEND still bounds-decodes,
        // so this pins that the size cap wins over decodability — never a
        // cropped artifact, never an unbounded payload.
        val padded = png1x1 + ByteArray(ArtworkResolver.MAX_BYTES) { 0x42 }
        val file = File(tempDir, "big.png").apply { writeBytes(padded) }
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "file://${file.absolutePath}", testProbe)
        assertTrue(result is ArtworkResolver.Result.Failure)
        assertEquals("ARTWORK_TOO_LARGE", (result as ArtworkResolver.Result.Failure).code)
    }

    @Test
    fun `input just under the size cap succeeds`() {
        val padded = png1x1 + ByteArray(ArtworkResolver.MAX_BYTES - png1x1.size - 1) { 0x42 }
        val file = File(tempDir, "justunder.png").apply { writeBytes(padded) }
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "file://${file.absolutePath}", testProbe)
        assertTrue(result is ArtworkResolver.Result.Success)
    }

    // --- content:// ---

    @Test
    fun `content uri resolves through the content resolver`() {
        val context: Context = mockk(relaxed = true)
        val resolver: ContentResolver = mockk(relaxed = true)
        every { context.contentResolver } returns resolver
        every { resolver.openInputStream(any()) } returns ByteArrayInputStream(png1x1)
        val result = ArtworkResolver.resolve(context, "content://com.example.provider/art/1", testProbe)
        assertTrue(result is ArtworkResolver.Result.Success)
    }

    @Test
    fun `content uri the provider cannot open fails to none`() {
        val context: Context = mockk(relaxed = true)
        val resolver: ContentResolver = mockk(relaxed = true)
        every { context.contentResolver } returns resolver
        every { resolver.openInputStream(any()) } returns null
        val result = ArtworkResolver.resolve(context, "content://com.example.provider/art/1", testProbe)
        assertTrue(result is ArtworkResolver.Result.Failure)
    }

    // --- scheme policy ---

    @Test
    fun `dangerous and unknown schemes are rejected before any IO`() {
        for (uri in listOf(
            "javascript:alert(1)",
            "data:image/png;base64,AAAA",
            "blob:https://example.com/uuid",
            "ftp://example.com/art.png"
        )) {
            val result = ArtworkResolver.resolve(mockk(relaxed = true), uri)
            assertTrue(uri, result is ArtworkResolver.Result.Failure)
            assertEquals(uri, "ARTWORK_INVALID_URI", (result as ArtworkResolver.Result.Failure).code)
        }
    }

    // --- validation policy (scan round 1 pins) ---

    @Test
    fun `dimension oversize fails with ARTWORK_DIMENSION_EXCEEDED`() {
        // The probe reports a decodeable-header image whose dimensions blow
        // the cap — the decompression-bomb shape. The policy must reject it
        // distinctly rather than pixel-decoding it (the decode is the bomb).
        val bombProbe: (ByteArray) -> ArtworkResolver.ImageProbeResult = {
            ArtworkResolver.ImageProbeResult(decodable = true, maxDimension = 20000)
        }
        val file = File(tempDir, "big.png")
        file.writeBytes(png1x1)
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "file://${file.absolutePath}", bombProbe)
        assertTrue(result is ArtworkResolver.Result.Failure)
        assertEquals("ARTWORK_DIMENSION_EXCEEDED", (result as ArtworkResolver.Result.Failure).code)
    }

    @Test
    fun `dimension-valid but pixel-corrupt image fails as not-an-image`() {
        // Header parses inside the cap but the pixel bitstream is corrupt —
        // the scan round-1 hole: a bounds-only probe called this success.
        val corruptProbe: (ByteArray) -> ArtworkResolver.ImageProbeResult = {
            ArtworkResolver.ImageProbeResult(decodable = false, maxDimension = 640)
        }
        val file = File(tempDir, "corrupt.png")
        file.writeBytes(png1x1)
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "file://${file.absolutePath}", corruptProbe)
        assertTrue(result is ArtworkResolver.Result.Failure)
        assertEquals("ARTWORK_NOT_AN_IMAGE", (result as ArtworkResolver.Result.Failure).code)
        assertTrue((result as ArtworkResolver.Result.Failure).reason.contains("corrupt"))
    }

    @Test
    fun `dimension cap boundary accepts exactly MAX_DIMENSION`() {
        val edgeProbe: (ByteArray) -> ArtworkResolver.ImageProbeResult = {
            ArtworkResolver.ImageProbeResult(decodable = true, maxDimension = ArtworkResolver.MAX_DIMENSION)
        }
        val file = File(tempDir, "edge.png")
        file.writeBytes(png1x1)
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "file://${file.absolutePath}", edgeProbe)
        assertTrue(result is ArtworkResolver.Result.Success)
    }

    // --- http(s) ---

    @Test
    fun `http uri serving a valid png resolves`() {
        val port = startServer { httpResponse(200, png1x1) }
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "http://127.0.0.1:$port/art.png", testProbe)
        assertTrue(result is ArtworkResolver.Result.Success)
        assertTrue((result as ArtworkResolver.Result.Success).bytes.contentEquals(png1x1))
    }

    @Test
    fun `http 404 fails with ARTWORK_FETCH_FAILED`() {
        val port = startServer { httpResponse(404) }
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "http://127.0.0.1:$port/art.png", testProbe)
        assertTrue(result is ArtworkResolver.Result.Failure)
        assertEquals("ARTWORK_FETCH_FAILED", (result as ArtworkResolver.Result.Failure).code)
    }

    @Test
    fun `http unreachable host fails to none`() {
        // Port 1 is never listening; the failure mode is the pin, not the message.
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "http://127.0.0.1:1/art.png", testProbe)
        assertTrue(result is ArtworkResolver.Result.Failure)
    }

    @Test
    fun `same-scheme redirect is followed`() {
        val port = startServer { path ->
            if (path == "/final.png") httpResponse(200, png1x1)
            else httpResponse(302, headers = mapOf("Location" to "/final.png"))
        }
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "http://127.0.0.1:$port/art.png", testProbe)
        assertTrue(result is ArtworkResolver.Result.Success)
    }

    @Test
    fun `redirect loops are bounded`() {
        val port = startServer {
            httpResponse(302, headers = mapOf("Location" to "/loop.png"))
        }
        val result = ArtworkResolver.resolve(mockk(relaxed = true), "http://127.0.0.1:$port/loop.png", testProbe)
        assertTrue(result is ArtworkResolver.Result.Failure)
    }

    // --- redirect policy (pure — pinned without a TLS server) ---

    @Test
    fun `redirect policy refuses https to http downgrade`() {
        val reason = ArtworkResolver.redirectRefusalReason(
            URL("https://cdn.example.com/art.png"), URL("http://cdn.example.com/art.png")
        )
        assertTrue(reason != null)
    }

    @Test
    fun `redirect policy refuses non-http targets`() {
        val reason = ArtworkResolver.redirectRefusalReason(
            URL("https://cdn.example.com/art.png"), URL("ftp://cdn.example.com/art.png")
        )
        assertTrue(reason != null)
    }

    @Test
    fun `redirect policy permits same-scheme and upgrade hops`() {
        assertNull(ArtworkResolver.redirectRefusalReason(
            URL("http://cdn.example.com/a"), URL("http://cdn.example.com/b")))
        assertNull(ArtworkResolver.redirectRefusalReason(
            URL("https://cdn.example.com/a"), URL("https://cdn.example.com/b")))
        assertNull(ArtworkResolver.redirectRefusalReason(
            URL("http://cdn.example.com/a"), URL("https://cdn.example.com/b")))
    }
}
