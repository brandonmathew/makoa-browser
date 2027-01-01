package com.makoa.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Fake Tor SOCKS5 proxy + HTTP origin on loopback. Verifies the
 * client always CONNECTs by domain name (remote DNS / .onion),
 * parses chunked + ranged responses, follows redirects through
 * the proxy, and fails closed when Tor is not ready.
 */
class SocksHttpTest {

    private class FakeTor(
        private val handler: (request: String, socket: Socket) -> Unit,
    ) : AutoCloseable {
        val server = ServerSocket(0)
        val port: Int get() = server.localPort
        val connectHost = AtomicReference<String>()
        val connectAddressType = AtomicReference<Int>()
        @Volatile var running = true

        private val thread = thread(isDaemon = true) {
            while (running) {
                val socket = try {
                    server.accept()
                } catch (e: Exception) {
                    break
                }
                thread(isDaemon = true) { serve(socket) }
            }
        }

        private fun serve(socket: Socket) {
            socket.use {
                val input = it.getInputStream()
                val out = it.getOutputStream()
                // Greeting: VER, NMETHODS, methods...
                val greeting = readFully(input, 2)
                assertEquals(5, greeting[0].toInt())
                readFully(input, greeting[1].toInt())
                out.write(byteArrayOf(0x05, 0x00))
                out.flush()
                // CONNECT request.
                val head = readFully(input, 4)
                assertEquals(5, head[0].toInt())
                assertEquals(1, head[1].toInt()) // CONNECT
                val atyp = head[3].toInt() and 0xFF
                connectAddressType.set(atyp)
                val host = when (atyp) {
                    0x03 -> {
                        val length = readFully(input, 1)[0].toInt() and 0xFF
                        String(readFully(input, length), Charsets.US_ASCII)
                    }
                    0x01 -> readFully(input, 4).joinToString(".") {
                        (it.toInt() and 0xFF).toString()
                    }
                    else -> "?"
                }
                connectHost.set(host)
                readFully(input, 2) // port
                // Success reply, bound 127.0.0.1:0.
                out.write(
                    byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0),
                )
                out.flush()
                // Read HTTP request headers.
                val request = StringBuilder()
                var previous = ""
                while (!previous.endsWith("\r\n\r\n")) {
                    val byte = input.read()
                    if (byte < 0) break
                    request.append(byte.toChar())
                    previous = request.toString()
                }
                handler(request.toString(), it)
            }
        }

        override fun close() {
            running = false
            runCatching { server.close() }
            thread.interrupt()
        }

        private fun readFully(input: InputStream, count: Int): ByteArray {
            val buffer = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val read = input.read(buffer, offset, count - offset)
                if (read < 0) break
                offset += read
            }
            return buffer
        }
    }

    @Test
    fun onionConnectsByDomainNameAndReadsBody() {
        FakeTor { _, socket ->
            val body = "hello-onion"
            socket.getOutputStream().write(
                (
                    "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n" +
                        "Content-Length: ${body.length}\r\n\r\n$body"
                    ).toByteArray(),
            )
            socket.getOutputStream().flush()
        }.use { tor ->
            val client = TorHttpClient(
                socksPort = tor.port,
                isTorReady = { true },
                connectTimeoutMs = 5_000,
                readTimeoutMs = 5_000,
            )
            val (response, bytes) = client.getBytes(
                "http://exampleexampleexampleexampleexampleexampleexampleexample.onion/page/2",
            )
            response.close()
            assertEquals("hello-onion", bytes.toString(Charsets.UTF_8))
            // Address type 0x03 = domain name: Tor resolves it,
            // the device never does DNS for the onion name.
            assertEquals(0x03, tor.connectAddressType.get())
            assertTrue(tor.connectHost.get().endsWith(".onion"))
        }
    }

    @Test
    fun chunkedAndRangeResponsesParse() {
        FakeTor { request, socket ->
            val out = socket.getOutputStream()
            if (request.contains("Range: bytes=5-")) {
                out.write(
                    (
                        "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Range: bytes 5-9/10\r\n" +
                            "Content-Length: 5\r\n\r\nworld"
                        ).toByteArray(),
                )
            } else {
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\n" +
                            "Transfer-Encoding: chunked\r\n\r\n" +
                            "5\r\nhello\r\n5\r\n worl\r\n1\r\nd\r\n0\r\n\r\n"
                        ).toByteArray(),
                )
            }
            out.flush()
        }.use { tor ->
            val client = TorHttpClient(socksPort = tor.port, isTorReady = { true }, connectTimeoutMs = 5_000, readTimeoutMs = 5_000)
            val (r1, chunked) = client.getBytes("http://example.onion/a")
            r1.close()
            assertEquals("hello world", chunked.toString(Charsets.UTF_8))

            val response = client.get("http://example.onion/a", rangeStart = 5)
            val ranged = response.body.readBytes().toString(Charsets.UTF_8)
            assertEquals(206, response.status)
            assertEquals("world", ranged)
            response.close()
        }
    }

    @Test
    fun redirectsStayThroughProxy() {
        var calls = 0
        FakeTor { _, socket ->
            calls++
            val out = socket.getOutputStream()
            if (calls == 1) {
                out.write(
                    (
                        "HTTP/1.1 302 Found\r\n" +
                            "Location: http://other.onion/final\r\n" +
                            "Content-Length: 0\r\n\r\n"
                        ).toByteArray(),
                )
            } else {
                out.write(
                    "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"
                        .toByteArray(),
                )
            }
            out.flush()
        }.use { tor ->
            val client = TorHttpClient(socksPort = tor.port, isTorReady = { true }, connectTimeoutMs = 5_000, readTimeoutMs = 5_000)
            val (response, bytes) = client.getBytes("http://example.onion/start")
            assertEquals("http://other.onion/final", response.finalUrl)
            assertEquals("ok", bytes.toString(Charsets.UTF_8))
            response.close()
            assertEquals("other.onion", tor.connectHost.get())
        }
    }

    @Test
    fun failsClosedWhenTorNotReady() {
        val client = TorHttpClient(socksPort = 1, isTorReady = { false })
        try {
            client.get("http://example.onion/")
            fail("Must throw TorNotReadyException, never connect direct")
        } catch (expected: TorNotReadyException) {
            // expected
        }
    }

    @Test
    fun httpErrorStatusSurfacesWithoutUrl() {
        FakeTor { _, socket ->
            socket.getOutputStream().write(
                "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n"
                    .toByteArray(),
            )
            socket.getOutputStream().flush()
        }.use { tor ->
            val client = TorHttpClient(socksPort = tor.port, isTorReady = { true }, connectTimeoutMs = 5_000, readTimeoutMs = 5_000)
            try {
                client.getBytes("http://example.onion/missing")
                fail("404 must throw")
            } catch (e: HttpStatusException) {
                assertEquals(404, e.status)
                assertTrue(!e.message.orEmpty().contains("example.onion"))
            }
        }
    }
}
