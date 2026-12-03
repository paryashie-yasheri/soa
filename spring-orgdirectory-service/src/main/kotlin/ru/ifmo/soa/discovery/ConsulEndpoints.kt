package ru.ifmo.soa.discovery

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

internal class ConsulEndpoints(
    private val fallback: URI,
    consulUrl: String,
    service: String,
    private val json: ObjectMapper,
) : AutoCloseable {
    private val lookups = consulUrl.split(',').map(String::trim).filter { it.isNotEmpty() && service.isNotBlank() }.map {
        URI(it.trimEnd('/') + "/v1/health/service")
            .let { base -> URI(base.scheme, null, base.host, base.port, "${base.path}/$service", null, null) }
    }
    private val http by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build() }
    // null means no successful lookup yet. An empty list is a valid Consul result.
    @Volatile
    private var endpoints: List<URI>? = null
    private val worker = lookups.takeIf { it.isNotEmpty() }?.let {
        Thread({ watch() }, "consul-$service").apply { isDaemon = true }
    }

    fun start() {
        worker?.start()
    }

    fun current(): List<URI> = endpoints ?: listOf(fallback)

    override fun close() {
        worker?.interrupt()
    }

    private fun watch() {
        var agent = 0
        var index = 0L
        try {
            while (!Thread.currentThread().isInterrupted) {
                val started = System.nanoTime()
                val nextIndex = try {
                    refresh(lookups[agent], index)
                } catch (_: IOException) {
                    null
                }

                if (nextIndex == null) {
                    // Preserve the last successful snapshot during an outage.
                    agent = (agent + 1) % lookups.size
                    if (lookups.size > 1) index = 0
                    Thread.sleep(1000)
                } else {
                    index = if (nextIndex < index) 0 else nextIndex.coerceAtLeast(1)
                    // Bound the poll rate if a server answers blocking queries immediately.
                    val elapsed = Duration.ofNanos(System.nanoTime() - started).toMillis()
                    if (elapsed < 250) Thread.sleep(250 - elapsed)
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun refresh(uri: URI, index: Long): Long? {
        val request = HttpRequest.newBuilder(URI.create("$uri?passing=true&index=$index&wait=30s"))
            .timeout(Duration.ofSeconds(35))
            .GET()
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) return null
        if (response.headers().firstValue("X-Consul-Results-Filtered-By-ACLs").orElse("") == "true") return null
        val entries = json.readTree(response.body()) ?: return null
        if (!entries.isArray) return null
        val addresses = entries.map { parseEndpoint(it) ?: return null }
        endpoints = addresses.distinct()
        return response.headers().firstValue("X-Consul-Index").orElse("").toLongOrNull() ?: 1L
    }

    private fun parseEndpoint(entry: JsonNode): URI? {
        val service = entry.path("Service")
        val host = service.path("Address").asText().ifBlank { entry.path("Node").path("Address").asText() }
        val port = service.path("Port").asInt()
        if (host.isBlank() || port !in 1..65535) return null
        return try {
            URI(fallback.scheme, null, host, port, fallback.path, null, null).takeIf { it.host != null }
        } catch (_: URISyntaxException) {
            null
        }
    }
}
