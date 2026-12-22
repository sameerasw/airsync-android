package com.sameerasw.airsync.utils

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Read-only WebDAV (OPTIONS, PROPFIND, GET, HEAD) over plain blocking sockets: one thread per
 * connection, asleep in read() while the Mac is idle, and nothing that polls.
 *
 * It replaces Ktor CIO. Ktor's socket poller yields and polls again on every pass; when a closed
 * socket stays registered with it, Android's poll() returns at once every time and the poller
 * spins across all coroutine workers. On 2026-12-22 that held three to four cores, mostly in the
 * kernel, for hours, and stopped only when the server was stopped.
 *
 * No Android classes, so it runs in plain JVM tests.
 */
class DavHttpServer(
    private val root: File,
    private val port: Int,
    private val isAllowed: (remoteAddress: String) -> Boolean,
    private val log: (warn: Boolean, message: String) -> Unit = { _, _ -> },
) {
    private var server: ServerSocket? = null
    private var pool: ThreadPoolExecutor? = null
    private var acceptThread: Thread? = null
    private val connections = ConcurrentHashMap.newKeySet<Socket>()
    @Volatile private var stopped = false

    /** Binds and starts accepting; false when the port cannot be bound. */
    @Synchronized
    fun start(): Boolean {
        if (server != null) return true
        stopped = false
        val socket = try {
            ServerSocket().apply {
                reuseAddress = true
                // IPv4 only, as before: the Mac connects over the local IPv4 network
                bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))
            }
        } catch (e: IOException) {
            log(true, "cannot listen on port $port: ${e.message}")
            return false
        }
        val workers = ThreadPoolExecutor(
            0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, SynchronousQueue()
        ) { r -> Thread(r, "WebDAV connection").apply { isDaemon = true } }
        server = socket
        pool = workers
        acceptThread = Thread({ acceptLoop(socket, workers) }, "WebDAV accept").apply {
            isDaemon = true
            start()
        }
        return true
    }

    @Synchronized
    fun stop() {
        stopped = true
        server?.let { closeQuietly(it) }
        server = null
        connections.forEach { closeQuietly(it) }
        connections.clear()
        pool?.shutdownNow()
        pool = null
        acceptThread?.let {
            it.interrupt()
            try { it.join(1000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        acceptThread = null
    }

    fun isRunning(): Boolean = server?.isClosed == false

    /** The bound port (useful with port 0). */
    fun localPort(): Int = server?.localPort ?: -1

    private fun acceptLoop(socket: ServerSocket, workers: ThreadPoolExecutor) {
        var failures = 0
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                if (socket.isClosed) break
                failures++
                log(true, "accept failed: ${e.message}")
                // A lasting accept error must not become a loop without a pause
                try { Thread.sleep(minOf(5000L, 100L * failures)) } catch (_: InterruptedException) { break }
                continue
            }
            failures = 0
            // Anyone but the connected Mac is closed at once and never holds a connection thread
            val remote = client.inetAddress?.hostAddress ?: ""
            val allowed = try { isAllowed(remote) } catch (e: Exception) { false }
            if (!allowed) {
                closeQuietly(client) // not logged: any host on the network could flood the log
                continue
            }
            connections.add(client)
            if (stopped) { // stop() ran while this one was being accepted
                connections.remove(client)
                closeQuietly(client)
                break
            }
            try {
                workers.execute { serve(client) }
            } catch (_: Throwable) { // all 16 busy, or no memory for another thread
                connections.remove(client)
                closeQuietly(client)
            }
        }
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = IDLE_TIMEOUT_MS
            socket.tcpNoDelay = true
            val remote = socket.inetAddress?.hostAddress ?: ""
            val input = BufferedInputStream(socket.getInputStream(), 16 * 1024)
            val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
            while (!socket.isClosed) {
                val request = try {
                    readRequest(input) ?: break
                } catch (_: BadRequest) {
                    respond(output, 400, keepAlive = false)
                    output.flush()
                    break
                }
                val keepAlive = handle(request, remote, input, output)
                output.flush()
                if (!keepAlive) break
            }
        } catch (_: SocketTimeoutException) {
            // idle keep-alive connection
        } catch (_: IOException) {
            // the Mac went away
        } catch (e: Throwable) {
            // Also an OutOfMemoryError: one connection must not take the app (and its sync) down
            log(true, "connection failed: ${e.javaClass.simpleName}")
        } finally {
            connections.remove(socket)
            closeQuietly(socket)
        }
    }

    // --- HTTP ---------------------------------------------------------------------------------

    private class BadRequest : Exception()

    private class Request(
        val method: String,
        val target: String,
        val version: String,
        val headers: Map<String, String>,
    ) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
    }

    private fun readRequest(input: InputStream): Request? {
        var line: String
        do {
            line = readLine(input) ?: return null
        } while (line.isEmpty()) // tolerate blank lines between requests
        val parts = line.split(' ')
        if (parts.size != 3) throw BadRequest()
        val headers = HashMap<String, String>()
        var total = line.length
        while (true) {
            val h = readLine(input) ?: throw BadRequest()
            if (h.isEmpty()) break
            total += h.length
            if (total > MAX_HEADER_BYTES) throw BadRequest()
            val colon = h.indexOf(':')
            if (colon <= 0) throw BadRequest()
            headers[h.substring(0, colon).trim().lowercase(Locale.ROOT)] = h.substring(colon + 1).trim()
        }
        return Request(parts[0].uppercase(Locale.ROOT), parts[1], parts[2], headers)
    }

    /** One line without CR LF, as ISO-8859-1 (one char per byte); null at end of stream. */
    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) {
                if (sb.isEmpty()) return null
                throw BadRequest()
            }
            if (b == '\n'.code) break
            if (sb.length >= MAX_HEADER_BYTES) throw BadRequest()
            sb.append(b.toChar())
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
        return sb.toString()
    }

    /** Reads and drops a request body; false when it is too large or malformed to keep the connection. */
    private fun discardBody(request: Request, input: InputStream): Boolean {
        if (request.header("transfer-encoding")?.contains("chunked", ignoreCase = true) == true) {
            var total = 0L
            while (true) {
                val sizeText = readLine(input)?.substringBefore(';')?.trim() ?: return false
                if (sizeText.isEmpty() || sizeText.length > 15 || !sizeText.all { Character.digit(it, 16) >= 0 }) return false
                val size = sizeText.toLong(16)
                if (size == 0L) {
                    repeat(64) { if ((readLine(input) ?: return false).isEmpty()) return true } // trailers
                    return false
                }
                total += size
                if (total > MAX_BODY_BYTES || !skip(input, size)) return false
                readLine(input) ?: return false // CR LF after the chunk
            }
        }
        val length = request.header("content-length")?.toLongOrNull() ?: 0L
        if (length < 0 || length > MAX_BODY_BYTES) return false
        return skip(input, length)
    }

    private fun skip(input: InputStream, count: Long): Boolean {
        var left = count
        val buf = ByteArray(8192)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n == -1) return false
            left -= n
        }
        return true
    }

    /** Serves one request; returns whether the connection stays open. */
    private fun handle(request: Request, remote: String, input: InputStream, out: OutputStream): Boolean {
        val bodyRead = discardBody(request, input)
        val connection = request.header("connection")?.lowercase(Locale.ROOT).orEmpty()
        val keepAlive = bodyRead && if (request.version == "HTTP/1.0") {
            connection.contains("keep-alive")
        } else {
            !connection.contains("close")
        }

        if (stopped || !isAllowed(remote)) {
            log(true, "Rejected WebDAV request from $remote")
            respond(out, 403, keepAlive = keepAlive)
            return keepAlive
        }

        val path = request.target.substringBefore('?').substringBefore('#')
        val relative = percentDecode(path)?.trim('/') ?: run {
            respond(out, 400, keepAlive = false)
            return false
        }
        val file = resolve(relative) ?: run {
            respond(out, 403, keepAlive = keepAlive)
            return keepAlive
        }

        when (request.method) {
            "OPTIONS" -> respond(out, 200, OPTIONS_HEADERS, keepAlive = keepAlive)
            "PROPFIND" -> {
                if (!file.exists()) {
                    log(true, "PROPFIND 404: ${printable(file.absolutePath)}")
                    respond(out, 404, keepAlive = keepAlive)
                } else {
                    val depth0 = request.header("depth") == "0"
                    val xml = propfindXml(file, relative, depth0).toByteArray(Charsets.UTF_8)
                    respond(
                        out, 207, listOf("Content-Type" to "text/xml; charset=utf-8"),
                        body = xml, keepAlive = keepAlive
                    )
                }
            }
            "GET", "HEAD" -> return sendFile(request, file, out, keepAlive)
            else -> respond(out, 405, OPTIONS_HEADERS.filter { it.first == "Allow" }, keepAlive = keepAlive)
        }
        return keepAlive
    }

    private fun sendFile(request: Request, file: File, out: OutputStream, keepAlive: Boolean): Boolean {
        val head = request.method == "HEAD"
        if (!file.exists()) {
            respond(out, 404, keepAlive = keepAlive)
            return keepAlive
        }
        val modified = "Last-Modified" to httpDate(file.lastModified())
        if (file.isDirectory) {
            if (head) respond(out, 200, listOf(modified), keepAlive = keepAlive)
            else respond(out, 405, body = "Cannot GET a directory".toByteArray(), keepAlive = keepAlive)
            return keepAlive
        }
        val length = file.length()
        val type = "Content-Type" to contentType(file.name)
        val headers = mutableListOf(type, modified, "Accept-Ranges" to "bytes")
        val range = request.header("range")?.let { parseRange(it, length) }
        if (range == UNSATISFIABLE) {
            headers += "Content-Range" to "bytes */$length"
            respond(out, 416, headers, keepAlive = keepAlive)
            return keepAlive
        }
        val (start, end) = range ?: (0L to length - 1)
        val count = if (length == 0L) 0L else end - start + 1
        if (range != null) headers += "Content-Range" to "bytes $start-$end/$length"
        // Opened before the headers go out: a file that exists but cannot be read gets a 403
        // instead of a promised body that never comes
        val body = if (!head && count > 0) {
            try {
                FileInputStream(file).also { s ->
                    // seek; reading up to the offset could mean gigabytes
                    try { if (start > 0) s.channel.position(start) } catch (e: IOException) { s.close(); throw e }
                }
            } catch (e: IOException) {
                respond(out, 403, keepAlive = keepAlive)
                return keepAlive
            }
        } else null
        respond(out, if (range != null) 206 else 200, headers, contentLength = count, keepAlive = keepAlive)
        body?.let {
            it.use { stream ->
                val buf = ByteArray(64 * 1024)
                var left = count
                while (left > 0) {
                    val n = stream.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n == -1) throw IOException("file shrank") // Content-Length was promised
                    out.write(buf, 0, n)
                    left -= n
                }
            }
        }
        return keepAlive
    }

    private fun respond(
        out: OutputStream,
        status: Int,
        headers: List<Pair<String, String>> = emptyList(),
        body: ByteArray? = null,
        contentLength: Long = body?.size?.toLong() ?: 0L,
        keepAlive: Boolean,
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(REASONS[status] ?: "Status").append("\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("Content-Length: ").append(contentLength).append("\r\n")
        sb.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        body?.let { out.write(it) }
    }

    // --- Files ---------------------------------------------------------------------------------

    private fun resolve(relative: String): File? = try {
        val base = root.canonicalFile
        val file = File(base, relative).canonicalFile
        if (file == base || file.path.startsWith(base.path + File.separator)) file else null
    } catch (_: IOException) {
        null
    }

    private fun propfindXml(file: File, relative: String, depth0: Boolean): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n")
        sb.append("<d:multistatus xmlns:d=\"DAV:\">\n")
        appendEntry(sb, file, relative)
        if (file.isDirectory && !depth0) {
            file.listFiles()
                ?.filter { !it.name.startsWith(".") }
                ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                ?.forEach { child ->
                    appendEntry(sb, child, if (relative.isEmpty()) child.name else "$relative/${child.name}")
                }
        }
        sb.append("</d:multistatus>")
        return sb.toString()
    }

    private fun appendEntry(sb: StringBuilder, file: File, relative: String) {
        val name = if (relative.isEmpty()) "Android" else file.name
        val href = if (relative.isEmpty()) "/" else {
            val encoded = relative.split("/").joinToString("/") { percentEncode(it) }
            // Directories need a trailing slash for WebDAV clients to recognise them
            if (file.isDirectory) "/$encoded/" else "/$encoded"
        }
        sb.append("  <d:response>\n")
        sb.append("    <d:href>").append(href).append("</d:href>\n")
        sb.append("    <d:propstat>\n")
        sb.append("      <d:prop>\n")
        sb.append("        <d:displayname>").append(xmlEscape(name)).append("</d:displayname>\n")
        if (file.isDirectory) {
            sb.append("        <d:resourcetype><d:collection/></d:resourcetype>\n")
        } else {
            sb.append("        <d:resourcetype/>\n")
            sb.append("        <d:getcontentlength>").append(file.length()).append("</d:getcontentlength>\n")
            sb.append("        <d:getcontenttype>").append(xmlEscape(contentType(file.name))).append("</d:getcontenttype>\n")
        }
        sb.append("        <d:getlastmodified>").append(httpDate(file.lastModified())).append("</d:getlastmodified>\n")
        sb.append("      </d:prop>\n")
        sb.append("      <d:status>HTTP/1.1 200 OK</d:status>\n")
        sb.append("    </d:propstat>\n")
        sb.append("  </d:response>\n")
    }

    companion object {
        private const val IDLE_TIMEOUT_MS = 60_000      // a keep-alive connection idle this long is closed
        private const val MAX_CONNECTIONS = 16          // Finder opens about six
        private const val MAX_HEADER_BYTES = 32 * 1024
        private const val MAX_BODY_BYTES = 1L shl 20    // PROPFIND bodies are small; larger: close
        private val UNSATISFIABLE = -1L to -1L

        private val OPTIONS_HEADERS = listOf(
            "Allow" to "GET, HEAD, OPTIONS, PROPFIND",
            "DAV" to "1, 2",
        )

        private val REASONS = mapOf(
            200 to "OK", 206 to "Partial Content", 207 to "Multi-Status", 400 to "Bad Request",
            403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed",
            416 to "Range Not Satisfiable",
        )

        fun httpDate(millis: Long): String =
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("GMT") }
                .format(Date(millis))

        fun contentType(name: String): String =
            java.net.URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"

        /** XML text; characters XML cannot hold (a file name may have them) become U+FFFD. */
        fun xmlEscape(s: String): String = buildString(s.length) {
            s.forEach { c ->
                when {
                    (c < ' ' && c != '\t' && c != '\n' && c != '\r') || c == '\uFFFE' || c == '\uFFFF' ->
                        append('\uFFFD')
                    c == '&' -> append("&amp;")
                    c == '<' -> append("&lt;")
                    c == '>' -> append("&gt;")
                    c == '"' -> append("&quot;")
                    c == '\'' -> append("&apos;")
                    else -> append(c)
                }
            }
        }

        /** For log lines: control characters (a %0A in a path) cannot start a forged line. */
        fun printable(s: String): String = s.map { if (it < ' ') '?' else it }.joinToString("")

        /** Percent-encodes a path segment: everything but unreserved characters, as UTF-8. */
        fun percentEncode(segment: String): String = buildString {
            segment.toByteArray(Charsets.UTF_8).forEach { byte ->
                val b = byte.toInt() and 0xFF
                val c = b.toChar()
                if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~') {
                    append(c)
                } else {
                    append('%').append("0123456789ABCDEF"[b shr 4]).append("0123456789ABCDEF"[b and 0xF])
                }
            }
        }

        /** Decodes %XX as UTF-8; '+' stays '+'. The input holds one char per byte. Null when malformed. */
        fun percentDecode(s: String): String? {
            val out = ByteArrayOutputStream(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%') {
                    if (i + 2 >= s.length) return null
                    val hi = Character.digit(s[i + 1], 16)
                    val lo = Character.digit(s[i + 2], 16)
                    if (hi < 0 || lo < 0) return null // also refuses signed forms like %-1 and %+F
                    val hex = hi * 16 + lo
                    out.write(hex)
                    i += 3
                } else {
                    if (c.code > 0xFF) return null
                    out.write(c.code)
                    i++
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }

        /**
         * One byte range of a file: start to end inclusive; null to send the whole file (no or
         * unsupported range); [UNSATISFIABLE] when it lies past the end.
         */
        fun parseRange(header: String, length: Long): Pair<Long, Long>? {
            val spec = header.trim()
            if (!spec.startsWith("bytes=", ignoreCase = true)) return null
            val value = spec.substring(6).trim()
            if (value.contains(',')) return null // several ranges: the whole file is allowed
            val dash = value.indexOf('-')
            if (dash < 0) return null
            val first = value.substring(0, dash).trim()
            val last = value.substring(dash + 1).trim()
            if (first.isEmpty()) {
                val suffix = last.toLongOrNull() ?: return null
                if (suffix <= 0L) return UNSATISFIABLE
                if (length == 0L) return UNSATISFIABLE
                return maxOf(0L, length - suffix) to length - 1
            }
            val start = first.toLongOrNull() ?: return null
            val end = if (last.isEmpty()) length - 1 else (last.toLongOrNull() ?: return null)
            if (start >= length || start > end) return UNSATISFIABLE
            return start to minOf(end, length - 1)
        }

        private fun closeQuietly(c: java.io.Closeable) {
            try { c.close() } catch (_: IOException) { }
        }
    }
}
