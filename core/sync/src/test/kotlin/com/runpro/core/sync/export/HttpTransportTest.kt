package com.runpro.core.sync.export

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HttpTransportTest {
    @Test
    fun `shared transport applies its read timeout`() {
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/slow") { exchange ->
            release.await(5, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()
        try {
            assertFailsWith<SocketTimeoutException> {
                HttpUrlConnectionTransport(readTimeoutMillis = 50)
                    .get("http://127.0.0.1:${server.address.port}/slow", emptyMap())
            }
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    @Test
    fun `shared transport refuses redirects and bounds success and error responses`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/large")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        listOf("/large" to 200, "/error" to 400).forEach { (path, code) ->
            server.createContext(path) { exchange ->
                val bytes = ByteArray(1024 * 1024 + 128) { 'x'.code.toByte() }
                exchange.sendResponseHeaders(code, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        try {
            val transport: HttpTransport = HttpUrlConnectionTransport()
            val base = "http://127.0.0.1:${server.address.port}"
            assertEquals(302, transport.get("$base/redirect", emptyMap()).statusCode)
            assertEquals(1024 * 1024, transport.get("$base/large", emptyMap()).body.length)
            assertEquals(1024 * 1024, transport.get("$base/error", emptyMap()).body.length)
        } finally {
            server.stop(0)
        }
    }
}
