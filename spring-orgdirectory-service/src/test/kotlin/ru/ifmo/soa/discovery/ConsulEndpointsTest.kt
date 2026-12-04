package ru.ifmo.soa.discovery

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class ConsulEndpointsTest {
    @Test
    fun `blocking watch preserves cached endpoints until a successful update`() {
        val requests = LinkedBlockingQueue<String>()
        val replies = LinkedBlockingQueue<Reply>()
        val consul = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        consul.createContext("/v1/health/service/example") { exchange ->
            exchange.use {
                requests.put(exchange.requestURI.rawQuery)
                val response = replies.poll(5, TimeUnit.SECONDS) ?: return@createContext
                exchange.responseHeaders.add("X-Consul-Index", response.index.toString())
                val bytes = response.json.toByteArray()
                exchange.sendResponseHeaders(response.status, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        consul.start()
        val fallback = URI("http://127.0.0.1:8000")
        try {
            ConsulEndpoints(fallback, "http://127.0.0.1:${consul.address.port}", "example", jacksonObjectMapper()).use { watch ->
                watch.start()
                assertEquals("passing=true&index=0&wait=30s", assertNotNull(requests.poll(5, TimeUnit.SECONDS)))
                assertEquals(listOf(fallback), watch.current())

                replies.put(Reply(200, 21, """[{"Service":{"Address":"127.0.0.1","Port":8123}}]"""))
                assertEquals("passing=true&index=21&wait=30s", assertNotNull(requests.poll(5, TimeUnit.SECONDS)))
                val discovered = listOf(URI("http://127.0.0.1:8123"))
                assertEquals(discovered, watch.current())

                replies.put(Reply(503, 0, "[]"))
                assertEquals("passing=true&index=21&wait=30s", assertNotNull(requests.poll(5, TimeUnit.SECONDS)))
                assertEquals(discovered, watch.current())

                replies.put(Reply(200, 4, "[]"))
                assertEquals("passing=true&index=0&wait=30s", assertNotNull(requests.poll(5, TimeUnit.SECONDS)))
                assertEquals(emptyList(), watch.current())
            }
        } finally {
            replies.offer(Reply(503, 0, "[]"))
            consul.stop(0)
        }
    }

    private data class Reply(val status: Int, val index: Long, val json: String)
}
