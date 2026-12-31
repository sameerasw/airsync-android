package com.sameerasw.airsync.utils

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.ConnectException
import java.net.Socket
import java.nio.file.Files
import javax.xml.parsers.DocumentBuilderFactory

class DavHttpServerTest {

    private lateinit var root: File
    private lateinit var server: DavHttpServer
    private var allowed = true
    private val content = ByteArray(200_000) { (it % 251).toByte() }

    private class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        fun text() = String(body, Charsets.UTF_8)
    }

    @Before
    fun setUp() {
        root = Files.createTempDirectory("dav").toFile()
        File(root, "Download").mkdir()
        File(root, "Download/big.bin").writeBytes(content)
        File(root, "Tom & Jerry <1>.txt").writeText("hi")
        File(root, "Ünïcode €.txt").writeText("x")
        File(root, ".hidden").writeText("no")
        server = DavHttpServer(root, 0, { allowed })
        assertTrue(server.start())
    }

    @After
    fun tearDown() {
        server.stop()
        root.deleteRecursively()
    }

    private fun connect() = Socket("127.0.0.1", server.localPort()).apply { soTimeout = 5000 }

    private fun send(socket: Socket, method: String, path: String, headers: String = "", body: String = "") {
        val length = if (body.isEmpty() && method != "PROPFIND") "" else "Content-Length: ${body.toByteArray().size}\r\n"
        socket.getOutputStream().write("$method $path HTTP/1.1\r\nHost: phone\r\n$headers$length\r\n$body".toByteArray())
    }

    private fun read(input: InputStream, head: Boolean = false): Response {
        fun line(): String {
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                require(b != -1) { "connection closed" }
                if (b == '\n'.code) break
                sb.append(b.toChar())
            }
            return sb.toString().trimEnd('\r')
        }
        val status = line().split(' ')[1].toInt()
        val headers = mutableMapOf<String, String>()
        while (true) {
            val h = line()
            if (h.isEmpty()) break
            headers[h.substringBefore(':').lowercase()] = h.substringAfter(':').trim()
        }
        val length = if (head) 0 else headers["content-length"]!!.toInt()
        val body = ByteArray(length)
        var off = 0
        while (off < length) {
            val n = input.read(body, off, length - off)
            require(n != -1) { "body cut short" }
            off += n
        }
        return Response(status, headers, body)
    }

    private fun request(method: String, path: String, headers: String = "", body: String = ""): Response =
        connect().use { s ->
            send(s, method, path, headers, body)
            read(BufferedInputStream(s.getInputStream()), head = method == "HEAD")
        }

    @Test
    fun optionsAdvertisesWebDav() {
        val r = request("OPTIONS", "/")
        assertEquals(200, r.status)
        assertEquals("1, 2", r.headers["dav"])
    }

    @Test
    fun propfindListsAValidDocumentWithEncodedNames() {
        val r = request("PROPFIND", "/", "Depth: 1\r\n", "<?xml version=\"1.0\"?><propfind xmlns=\"DAV:\"><allprop/></propfind>")
        assertEquals(207, r.status)
        // Must parse: names with & and < used to break the listing
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(ByteArrayInputStream(r.body))
        val hrefs = doc.getElementsByTagNameNS("DAV:", "href").let { l -> (0 until l.length).map { l.item(it).textContent } }
        val names = doc.getElementsByTagNameNS("DAV:", "displayname").let { l -> (0 until l.length).map { l.item(it).textContent } }
        assertTrue(hrefs.contains("/"))
        assertTrue(hrefs.contains("/Download/"))
        assertTrue(hrefs.contains("/Tom%20%26%20Jerry%20%3C1%3E.txt"))
        assertTrue(names.contains("Tom & Jerry <1>.txt"))
        assertTrue(names.contains("Ünïcode €.txt"))
        assertFalse(names.contains(".hidden"))
    }

    @Test
    fun encodedNamesComeBackToTheSameFile() {
        val r = request("GET", "/" + DavHttpServer.percentEncode("Ünïcode €.txt"))
        assertEquals(200, r.status)
        assertEquals("x", r.text())
        assertEquals(200, request("GET", "/Tom%20%26%20Jerry%20%3C1%3E.txt").status)
    }

    @Test
    fun getSendsTheWholeFileAndRanges() {
        val full = request("GET", "/Download/big.bin")
        assertEquals(200, full.status)
        assertArrayEquals(content, full.body)

        val part = request("GET", "/Download/big.bin", "Range: bytes=100-199\r\n")
        assertEquals(206, part.status)
        assertEquals("bytes 100-199/${content.size}", part.headers["content-range"])
        assertArrayEquals(content.copyOfRange(100, 200), part.body)

        val tail = request("GET", "/Download/big.bin", "Range: bytes=-10\r\n")
        assertArrayEquals(content.copyOfRange(content.size - 10, content.size), tail.body)

        assertEquals(416, request("GET", "/Download/big.bin", "Range: bytes=999999-\r\n").status)
    }

    @Test
    fun oneConnectionServesSeveralRequests() {
        connect().use { s ->
            val input = BufferedInputStream(s.getInputStream())
            send(s, "HEAD", "/Download/big.bin")
            val head = read(input, head = true)
            assertEquals(200, head.status)
            assertEquals(content.size.toString(), head.headers["content-length"])
            send(s, "PROPFIND", "/Download/", "Depth: 0\r\n")
            assertEquals(207, read(input).status)
            send(s, "GET", "/Download/big.bin", "Range: bytes=0-0\r\n")
            assertEquals(206, read(input).status)
        }
    }

    @Test
    fun refusesPathsOutsideTheRootAndOtherMacs() {
        assertEquals(403, request("GET", "/%2E%2E/%2E%2E/etc/hosts").status)
        assertEquals(404, request("PROPFIND", "/missing/", "Depth: 1\r\n").status)
        assertEquals(405, request("DELETE", "/Download/big.bin").status)
        // A Mac that disconnects during an open connection gets 403 on its next request
        connect().use { s ->
            val input = BufferedInputStream(s.getInputStream())
            send(s, "OPTIONS", "/")
            assertEquals(200, read(input).status)
            allowed = false
            send(s, "GET", "/Download/big.bin")
            assertEquals(403, read(input).status)
        }
        // Others are closed without a response
        connect().use { s ->
            send(s, "GET", "/Download/big.bin")
            val closed = try { s.getInputStream().read() == -1 } catch (_: java.net.SocketException) { true }
            assertTrue(closed)
        }
    }

    @Test
    fun stopClosesThePortAndOpenConnections() {
        val port = server.localPort()
        val idle = connect()
        val input = BufferedInputStream(idle.getInputStream())
        send(idle, "OPTIONS", "/")
        assertEquals(200, read(input).status) // accepted and now waiting for the next request
        server.stop()
        assertFalse(server.isRunning())
        assertEquals(-1, input.read()) // closed by the server
        idle.close()
        val refused = try { Socket("127.0.0.1", port).close(); false } catch (_: ConnectException) { true }
        assertTrue(refused)
    }

    @Test
    fun chunkedBodiesAreReadAndBadOnesEndTheConnection() {
        connect().use { s ->
            val input = BufferedInputStream(s.getInputStream())
            s.getOutputStream().write(("PROPFIND / HTTP/1.1\r\nHost: x\r\nDepth: 0\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n").toByteArray())
            assertEquals(207, read(input).status)
            send(s, "OPTIONS", "/") // the same connection still works
            assertEquals(200, read(input).status)
        }
        connect().use { s ->
            val input = BufferedInputStream(s.getInputStream())
            s.getOutputStream().write(("PROPFIND / HTTP/1.1\r\nHost: x\r\nDepth: 0\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n-1\r\n").toByteArray())
            val r = read(input)
            assertEquals("close", r.headers["connection"])
        }
    }

    @Test
    fun rangeNearTheEndOfAFile() {
        val r = request("GET", "/Download/big.bin", "Range: bytes=${content.size - 5}-\r\n")
        assertEquals(206, r.status)
        assertArrayEquals(content.copyOfRange(content.size - 5, content.size), r.body)
    }

    @Test
    fun namesWithControlCharactersKeepTheListingValid() {
        File(root, "bad\u0001name.txt").writeText("x")
        val r = request("PROPFIND", "/", "Depth: 1\r\n")
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(r.body))
    }

    @Test
    fun unreadableFileIsForbiddenBeforeAnyHeaders() {
        val f = File(root, "Download/locked.bin").apply { writeBytes(ByteArray(10)); setReadable(false) }
        try {
            assertEquals(403, request("GET", "/Download/locked.bin", "").status)
        } finally {
            f.setReadable(true)
        }
    }

    @Test
    fun helpers() {
        assertNull(DavHttpServer.percentDecode("%-1"))
        assertNull(DavHttpServer.percentDecode("%+F"))
        assertEquals("a\uFFFDb", DavHttpServer.xmlEscape("a\u0001b"))
        assertEquals("a?b", DavHttpServer.printable("a\nb"))
        assertEquals("€+ x", DavHttpServer.percentDecode("%E2%82%AC+%20x"))
        assertNull(DavHttpServer.percentDecode("%4"))
        assertNull(DavHttpServer.percentDecode("%G1"))
        assertEquals("a%20b%26%C3%BC", DavHttpServer.percentEncode("a b&ü"))
        assertEquals(0L to 9L, DavHttpServer.parseRange("bytes=0-9", 100))
        assertEquals(90L to 99L, DavHttpServer.parseRange("bytes=90-", 100))
        assertEquals(95L to 99L, DavHttpServer.parseRange("bytes=-5", 100))
        assertEquals(0L to 99L, DavHttpServer.parseRange("bytes=0-500", 100))
        assertNull(DavHttpServer.parseRange("bytes=0-1,5-6", 100))
        assertEquals(-1L to -1L, DavHttpServer.parseRange("bytes=100-", 100))
        assertEquals("a&amp;&lt;b&gt;", DavHttpServer.xmlEscape("a&<b>"))
    }
}
