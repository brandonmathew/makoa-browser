package com.makoa.browser.downloads

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Tor is not connected; the download must not go direct. */
class TorNotReadyException : IOException("Tor is not connected")

/** HTTP failure. Messages never contain the URL (redaction rule). */
class HttpStatusException(val status: Int) : IOException(
    when (status) {
        403 -> "Server returned HTTP 403 — the site refused the " +
            "download request (hotlink protection, cookie-gated, " +
            "or an IP-bound link). Play it in the page, then " +
            "download from the media badge so the request carries " +
            "the page session."
        404, 410 -> "Server returned HTTP $status — the file is " +
            "gone or the link expired. Reload the page and " +
            "download the fresh detection."
        429 -> "Server returned HTTP 429 — rate limited. " +
            "Wait, then Retry."
        else -> "Server returned HTTP $status"
    },
)

/**
 * Minimal HTTP/1.1 client that can ONLY speak through the loopback
 * Tor SOCKS5 proxy. There is deliberately no direct-connection
 * code path: every socket is opened to 127.0.0.1:[socksPort] and
 * the target is always sent to Tor as a domain name (SOCKS5
 * address type 0x03), so DNS resolution — including .onion names —
 * happens inside Tor, never on-device. Fail-closed: [isTorReady]
 * is checked before every request (including each redirect).
 *
 * Pure JVM (no Android APIs) so the SOCKS handshake and HTTP
 * parsing are unit-tested against a fake SOCKS/HTTP server.
 */
class TorHttpClient(
    private val socksHost: String = "127.0.0.1",
    private val socksPort: Int = 9150,
    private val isTorReady: () -> Boolean,
    private val connectTimeoutMs: Int = 30_000,
    private val readTimeoutMs: Int = 60_000,
    private val userAgent: String = DEFAULT_USER_AGENT,
) {

    class Response(
        val status: Int,
        val headers: Map<String, List<String>>,
        val body: InputStream,
        val finalUrl: String,
        private val socket: Socket,
        val statusText: String = "",
    ) : Closeable {
        fun header(name: String): String? =
            headers[name.lowercase()]?.firstOrNull()

        val contentLength: Long
            get() = header("content-length")?.toLongOrNull() ?: -1L
        val contentType: String? get() = header("content-type")
        val contentDisposition: String? get() = header("content-disposition")

        override fun close() {
            runCatching { body.close() }
            runCatching { socket.close() }
        }
    }

    /**
     * GET [url] through Tor, following up to [maxRedirects]
     * redirects (each re-checked against [isTorReady]).
     * [rangeStart]/[rangeEnd] send a Range header when set.
     * Caller must close the response.
     */
    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        rangeStart: Long? = null,
        rangeEnd: Long? = null,
        maxRedirects: Int = 5,
    ): Response {
        var current = url
        var currentHeaders = headers
        var redirects = 0
        while (true) {
            val response = getOnce(
                current, currentHeaders, rangeStart, rangeEnd,
            )
            val location = response.header("location")
            if (response.status in REDIRECT_STATUSES && location != null) {
                response.close()
                if (++redirects > maxRedirects) {
                    throw IOException("Too many redirects")
                }
                val next = URI(current).resolve(location).toString()
                currentHeaders = redirectHeaders(
                    current, next, currentHeaders,
                )
                current = next
                continue
            }
            return response
        }
    }

    /**
     * Generic request through Tor (GM_xmlhttpRequest). Same
     * fail-closed SOCKS-only path as [get]; redirects follow
     * HTTP rules (301/302/303 become GET without a body,
     * 307/308 preserve method and body).
     */
    fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        maxRedirects: Int = 5,
    ): Response {
        var currentMethod = method.uppercase()
        require(currentMethod in ALLOWED_METHODS) {
            "Unsupported HTTP method"
        }
        var current = url
        var currentBody = body
        var currentHeaders = headers
        var redirects = 0
        while (true) {
            val response = requestOnce(
                currentMethod, current, currentHeaders, currentBody,
            )
            val location = response.header("location")
            if (response.status in REDIRECT_STATUSES &&
                location != null
            ) {
                response.close()
                if (++redirects > maxRedirects) {
                    throw IOException("Too many redirects")
                }
                if (response.status in setOf(301, 302, 303) &&
                    currentMethod != "HEAD"
                ) {
                    currentMethod = "GET"
                    currentBody = null
                }
                val next = URI(current).resolve(location).toString()
                currentHeaders = redirectHeaders(
                    current, next, currentHeaders,
                )
                current = next
                continue
            }
            return response
        }
    }

    /**
     * Credential headers never cross an origin boundary or an
     * https->http downgrade on redirect (Phase 5 audit). Still
     * via Tor either way; this is a trust-boundary leak, not an
     * IP leak. GM @connect authorization of redirect targets
     * remains a documented limitation (docs/LEAK_AUDIT.md).
     */
    internal fun redirectHeaders(
        from: String,
        to: String,
        headers: Map<String, String>,
    ): Map<String, String> {
        val a = runCatching { URI(from) }.getOrNull()
        val b = runCatching { URI(to) }.getOrNull()
        val sameOrigin = a != null && b != null &&
            a.scheme.equals(b.scheme, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            effectivePort(a) == effectivePort(b)
        if (sameOrigin) return headers
        return headers.filterKeys { key ->
            !key.equals("Authorization", ignoreCase = true) &&
                !key.equals("Cookie", ignoreCase = true) &&
                !key.equals("Proxy-Authorization", ignoreCase = true)
        }
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port > 0 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }

    /** GET and read the whole body, capped at [maxBytes]. */
    fun getBytes(
        url: String,
        maxBytes: Int = 8 * 1024 * 1024,
        headers: Map<String, String> = emptyMap(),
    ): Pair<Response, ByteArray> {
        val response = get(url, headers)
        try {
            if (response.status !in 200..299) {
                throw HttpStatusException(response.status)
            }
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = response.body.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > maxBytes) {
                    throw IOException("Response larger than $maxBytes bytes")
                }
            }
            return response to out.toByteArray()
        } catch (e: Exception) {
            response.close()
            throw e
        }
    }

    private fun getOnce(
        url: String,
        headers: Map<String, String>,
        rangeStart: Long?,
        rangeEnd: Long?,
    ): Response = requestOnce("GET", url, headers, null, rangeStart, rangeEnd)

    private fun requestOnce(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        rangeStart: Long? = null,
        rangeEnd: Long? = null,
    ): Response {
        if (!isTorReady()) throw TorNotReadyException()
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            throw IOException("Malformed URL")
        }
        val scheme = uri.scheme?.lowercase()
            ?: throw IOException("URL has no scheme")
        if (scheme != "http" && scheme != "https") {
            throw IOException("Unsupported URL scheme")
        }
        val host = uri.host ?: throw IOException("URL has no host")
        val port = when {
            uri.port > 0 -> uri.port
            scheme == "https" -> 443
            else -> 80
        }
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            if (!uri.rawQuery.isNullOrEmpty()) append('?').append(uri.rawQuery)
        }

        val socket = openSocksConnection(host, port)
        try {
            val streamSocket = if (scheme == "https") {
                layerTls(socket, host, port)
            } else {
                socket
            }
            streamSocket.soTimeout = readTimeoutMs
            val out = streamSocket.getOutputStream()
            val request = buildString {
                append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(hostHeader(host, port, scheme)).append("\r\n")
                append("User-Agent: ").append(userAgent).append("\r\n")
                append("Accept: */*\r\n")
                append("Accept-Encoding: identity\r\n")
                append("Connection: close\r\n")
                if (rangeStart != null) {
                    append("Range: bytes=").append(rangeStart).append('-')
                    if (rangeEnd != null) append(rangeEnd)
                    append("\r\n")
                }
                for ((name, value) in headers) {
                    // Caller headers (Referer/Cookie from the page
                    // session) pass through; CR/LF injection does not.
                    if (name.any { it == '\r' || it == '\n' || it == ':' }) continue
                    if (value.any { it == '\r' || it == '\n' }) continue
                    append(name).append(": ").append(value).append("\r\n")
                }
                if (body != null) {
                    append("Content-Length: ").append(body.size)
                        .append("\r\n")
                }
                append("\r\n")
            }
            out.write(request.toByteArray(Charsets.US_ASCII))
            if (body != null) out.write(body)
            out.flush()

            val input = BufferedInputStream(streamSocket.getInputStream())
            val statusLine = readLine(input)
                ?: throw IOException("Empty response from server")
            val statusParts = statusLine.split(' ', limit = 3)
            val status = statusParts.getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Malformed HTTP response")
            val statusText = statusParts.getOrNull(2).orEmpty()
            val responseHeaders = mutableMapOf<String, MutableList<String>>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val name = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    responseHeaders.getOrPut(name) { mutableListOf() } += value
                }
            }
            val responseBody: InputStream = when {
                method == "HEAD" || status in NO_BODY_STATUSES ->
                    EmptyInputStream
                responseHeaders["transfer-encoding"]
                    ?.any { it.contains("chunked", ignoreCase = true) } == true ->
                    ChunkedInputStream(input)
                else -> {
                    val length = responseHeaders["content-length"]
                        ?.firstOrNull()?.toLongOrNull()
                    if (length != null && length >= 0) {
                        BoundedInputStream(input, length)
                    } else {
                        input
                    }
                }
            }
            return Response(
                status, responseHeaders, responseBody, url,
                streamSocket, statusText,
            )
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    /**
     * SOCKS5 CONNECT with the target always as a domain name, so
     * Tor resolves it (clearnet DNS and .onion alike). The only
     * direct socket in the app is to the loopback Tor proxy.
     */
    internal fun openSocksConnection(host: String, port: Int): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress(socksHost, socksPort), connectTimeoutMs)
        socket.soTimeout = connectTimeoutMs
        try {
            val out = socket.getOutputStream()
            val input = socket.getInputStream()
            // Greeting: version 5, one method, no-auth.
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val greeting = readFully(input, 2)
            if (greeting[0].toInt() != 0x05 || greeting[1].toInt() != 0x00) {
                throw IOException("Tor SOCKS proxy rejected the connection")
            }
            val hostBytes = host.toByteArray(Charsets.US_ASCII)
            require(hostBytes.size in 1..255) { "Host name too long" }
            val request = ByteArrayOutputStream()
            request.write(0x05) // version
            request.write(0x01) // CONNECT
            request.write(0x00) // reserved
            request.write(0x03) // address type: domain name
            request.write(hostBytes.size)
            request.write(hostBytes)
            request.write((port ushr 8) and 0xFF)
            request.write(port and 0xFF)
            out.write(request.toByteArray())
            out.flush()

            val replyHead = readFully(input, 4)
            if (replyHead[0].toInt() != 0x05) {
                throw IOException("Malformed SOCKS reply from Tor")
            }
            val replyCode = replyHead[1].toInt() and 0xFF
            if (replyCode != 0x00) {
                throw IOException("Tor could not connect (SOCKS error $replyCode)")
            }
            // Skip bound address + port.
            when (replyHead[3].toInt() and 0xFF) {
                0x01 -> readFully(input, 4 + 2)
                0x03 -> {
                    val length = readFully(input, 1)[0].toInt() and 0xFF
                    readFully(input, length + 2)
                }
                0x04 -> readFully(input, 16 + 2)
                else -> throw IOException("Malformed SOCKS reply from Tor")
            }
            return socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun layerTls(socket: Socket, host: String, port: Int): Socket {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val tls = factory.createSocket(socket, host, port, true) as SSLSocket
        val params = tls.sslParameters
        params.endpointIdentificationAlgorithm = "HTTPS"
        // SNI only for clearnet names; .onion names are not sent.
        if (!host.endsWith(".onion", ignoreCase = true)) {
            params.serverNames = listOf(SNIHostName(host))
        }
        tls.sslParameters = params
        tls.startHandshake()
        return tls
    }

    private fun hostHeader(host: String, port: Int, scheme: String): String {
        val defaultPort = if (scheme == "https") 443 else 80
        val printable = if (host.contains(':')) "[$host]" else host
        return if (port == defaultPort) printable else "$printable:$port"
    }

    companion object {
        // Matches the standardized UA posture (docs/HARDENING.md);
        // downloads must not present a unique agent string.
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Android 10; Mobile; rv:162.0) Gecko/162.0 Firefox/162.0"
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private val ALLOWED_METHODS = setOf(
            "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS",
        )
        private val NO_BODY_STATUSES = setOf(204, 304)
    }
}

private fun readFully(input: InputStream, count: Int): ByteArray {
    val buffer = ByteArray(count)
    var offset = 0
    while (offset < count) {
        val read = input.read(buffer, offset, count - offset)
        if (read < 0) throw IOException("Connection closed by Tor proxy")
        offset += read
    }
    return buffer
}

private fun readLine(input: InputStream): String? {
    val out = ByteArrayOutputStream()
    var previous = -1
    while (true) {
        val byte = input.read()
        if (byte < 0) {
            return if (out.size() == 0) null else out.toString(Charsets.US_ASCII.name())
        }
        if (byte == '\n'.code) {
            val bytes = out.toByteArray()
            val length = if (previous == '\r'.code) bytes.size - 1 else bytes.size
            return String(bytes, 0, length, Charsets.US_ASCII)
        }
        out.write(byte)
        previous = byte
        if (out.size() > 64 * 1024) throw IOException("HTTP header line too long")
    }
}

private object EmptyInputStream : InputStream() {
    override fun read(): Int = -1
}

private class BoundedInputStream(
    private val input: InputStream,
    private var remaining: Long,
) : InputStream() {
    override fun read(): Int {
        if (remaining <= 0) return -1
        val value = input.read()
        if (value >= 0) remaining--
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (remaining <= 0) return -1
        val toRead = minOf(length.toLong(), remaining).toInt()
        val read = input.read(buffer, offset, toRead)
        if (read > 0) remaining -= read
        return read
    }

    override fun close() = input.close()
}

private class ChunkedInputStream(
    private val input: InputStream,
) : InputStream() {
    private var chunkRemaining = 0L
    private var finished = false

    private fun nextChunk(): Boolean {
        if (finished) return false
        val line = readLine(input) ?: run {
            finished = true
            return false
        }
        val size = line.substringBefore(';').trim().toLongOrNull(16) ?: run {
            finished = true
            return false
        }
        if (size == 0L) {
            // Trailer headers until blank line.
            while (true) {
                val trailer = readLine(input)
                if (trailer.isNullOrEmpty()) break
            }
            finished = true
            return false
        }
        chunkRemaining = size
        return true
    }

    override fun read(): Int {
        val single = ByteArray(1)
        val read = read(single, 0, 1)
        return if (read < 0) -1 else single[0].toInt() and 0xFF
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (chunkRemaining == 0L && !nextChunk()) return -1
        val toRead = minOf(length.toLong(), chunkRemaining).toInt()
        val read = input.read(buffer, offset, toRead)
        if (read < 0) {
            finished = true
            return -1
        }
        chunkRemaining -= read
        if (chunkRemaining == 0L) {
            // Consume trailing CRLF after the chunk.
            readLine(input)
        }
        return read
    }

    override fun close() = input.close()
}

/** OutputStream sink that counts bytes (progress accounting). */
class CountingOutputStream(private val out: OutputStream) : OutputStream() {
    var count: Long = 0
        private set

    override fun write(byte: Int) {
        out.write(byte)
        count++
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        out.write(buffer, offset, length)
        count += length
    }

    override fun flush() = out.flush()
    override fun close() = out.close()
}
