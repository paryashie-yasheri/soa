package ru.ifmo.soa.core

import org.springframework.stereotype.Component
import org.springframework.beans.factory.annotation.Value
import com.fasterxml.jackson.databind.ObjectMapper
import org.w3c.dom.Element
import java.io.StringReader
import java.io.StringWriter
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.xml.sax.InputSource

data class OrganizationDocument(val id: Int, val xml: String)

data class DirectoryPayrollSnapshot(
    val revision: Long,
    val organizationCount: Long,
    val employeeCount: Long,
    val employeesWithSalary: Long,
    val employeesWithoutSalary: Long,
    val employeesWithInvalidSalary: Long,
    val monthlyPayrollRub: Double,
)

interface OrganizationGateway {
    fun allOrganizations(sortBy: String? = null, descending: Boolean = false): List<OrganizationDocument>
    fun filterByEmployeeCount(minimum: Int, maximum: Int): List<OrganizationDocument>
    fun payrollSnapshot(): DirectoryPayrollSnapshot
}

@Component
class OrganizationApiRepository(
    @Value("\${organization.service.url:https://localhost:61811}") private val fallbackBase: String,
    @Value("\${organization.consul.url:http://localhost:8500}") private val consulUrl: String,
    @Value("\${organization.internal.token:}") private val internalToken: String,
    private val json: ObjectMapper,
) : OrganizationGateway {
    @Volatile private var discoveredEndpoint: CachedEndpoint? = null

    private val client: HttpClient by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build()
    }

    override fun allOrganizations(sortBy: String?, descending: Boolean): List<OrganizationDocument> {
        var page = 1
        var total = Int.MAX_VALUE
        val result = mutableListOf<OrganizationDocument>()
        while (result.size < total) {
            val sort = sortBy?.let {
                "&sortBy=${encode(it)}&sortOrder=${if (descending) "desc" else "asc"}"
            } ?: ""
            val root = parse(get("/organizations?page=$page&size=100$sort")).documentElement
            total = root.child("total")?.textContent?.toInt()
                ?: error("Organization Service вернул XML без total")
            check(root.tagName == "organizations" && total >= 0) { "Некорректная страница Organization Service" }
            val items = children(root)
                .filter { it.tagName == "organization" }
                .map { element -> OrganizationDocument(element.getAttribute("id").toInt(), serialize(element)) }
            check(items.isNotEmpty() || result.size >= total) { "Organization Service вернул пустую страницу до конца результата" }
            result += items
            page++
            if (page > 10000 && result.size < total) error("Слишком много страниц от Organization Service")
        }
        return result
    }

    override fun filterByEmployeeCount(minimum: Int, maximum: Int): List<OrganizationDocument> {
        var page = 1
        var total = Int.MAX_VALUE
        val result = mutableListOf<OrganizationDocument>()
        while (result.size < total) {
            val query = "minimum=$minimum&maximum=$maximum&page=$page&size=100"
            val root = parse(get("/organizations/internal/lab3/employee-counts?$query", internal = true)).documentElement
            total = root.child("total")?.textContent?.toIntOrNull()
                ?: error("Organization Service вернул XML без total")
            check(root.tagName == "organizations" && total >= 0) { "Некорректная страница Organization Service" }
            val items = children(root).filter { it.tagName == "organization" }
                .map { OrganizationDocument(it.getAttribute("id").toInt(), serialize(it)) }
            check(items.isNotEmpty() || result.size >= total) {
                "Organization Service вернул пустую страницу до конца результата"
            }
            result += items
            page++
            if (page > 10000 && result.size < total) error("Слишком много страниц от Organization Service")
        }
        return result
    }

    override fun payrollSnapshot(): DirectoryPayrollSnapshot {
        val root = parse(get("/organizations/internal/lab3/payroll-snapshot", internal = true)).documentElement
        check(root.tagName == "payrollSnapshot") { "Некорректный payroll snapshot" }
        fun number(name: String): Long = root.child(name)?.textContent?.toLongOrNull()
            ?: error("Organization Service вернул некорректный $name")
        val monthlyPayroll = root.child("monthlyPayrollRub")?.textContent?.toDoubleOrNull()
            ?: error("Organization Service вернул некорректный monthlyPayrollRub")
        check(monthlyPayroll.isFinite() && monthlyPayroll >= 0) { "Некорректный размер фонда оплаты труда" }
        return DirectoryPayrollSnapshot(
            revision = number("revision"),
            organizationCount = number("organizationCount"),
            employeeCount = number("employeeCount"),
            employeesWithSalary = number("employeesWithSalary"),
            employeesWithoutSalary = number("employeesWithoutSalary"),
            employeesWithInvalidSalary = number("employeesWithInvalidSalary"),
            monthlyPayrollRub = monthlyPayroll,
        )
    }

    private fun get(path: String, internal: Boolean = false): String {
        if (internal && internalToken.isBlank()) throw DirectoryFault(503, "Не настроен внутренний доступ к Organization Service")
        val builder = HttpRequest.newBuilder(URI.create(resolveOrganizationService().trimEnd('/') + path))
            .timeout(Duration.ofSeconds(12))
            .header("Accept", "application/xml")
            .GET()
        if (internal) builder.header("X-Internal-Token", internalToken)
        val request = builder.build()
        val response = try {
            client.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: java.net.http.HttpTimeoutException) {
            throw DirectoryTimeout()
        }
        if (response.statusCode() !in 200..299) {
            error("Organization Service вернул HTTP ${response.statusCode()}")
        }
        return response.body()
    }

    private fun parse(xml: String) = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
    }.newDocumentBuilder().parse(InputSource(StringReader(xml)))

    private fun children(element: Element): List<Element> =
        (0 until element.childNodes.length).mapNotNull { element.childNodes.item(it) as? Element }

    private fun Element.child(name: String): Element? =
        children(this).firstOrNull { it.tagName == name }

    private fun serialize(element: Element): String = StringWriter().also { writer ->
        TransformerFactory.newInstance().newTransformer()
            .apply { setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes") }
            .transform(DOMSource(element), StreamResult(writer))
    }.toString()

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, Charsets.UTF_8)

    private fun resolveOrganizationService(): String {
        discoveredEndpoint?.takeIf { it.expiresAtMillis > System.currentTimeMillis() }?.let { return it.url }
        if (consulUrl.isBlank()) return fallbackBase
        val entries = try {
            val request = HttpRequest.newBuilder(
                URI.create(consulUrl.trimEnd('/') + "/v1/health/service/soa-organizations?passing=true")
            ).timeout(Duration.ofSeconds(2)).GET().build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() !in 200..299) return useFallbackBriefly()
            json.readTree(response.body())
        } catch (_: Exception) {
            return useFallbackBriefly()
        }
        if (!entries.isArray) throw DirectoryFault(503, "Некорректный ответ Consul")
        val endpoints = entries.mapNotNull { entry ->
            val service = entry.path("Service")
            val address = service.path("Address").asText()
                .ifBlank { entry.path("Node").path("Address").asText() }
            val port = service.path("Port").asInt()
            if (address.isBlank() || port !in 1..65535) null
            else "https://$address:$port"
        }
        val endpoint = endpoints.randomOrNull()
            ?: throw DirectoryFault(503, "Нет доступных экземпляров Organization Service")
        discoveredEndpoint = CachedEndpoint(endpoint, System.currentTimeMillis() + 5_000)
        return endpoint
    }

    private fun useFallbackBriefly(): String {
        discoveredEndpoint = CachedEndpoint(fallbackBase, System.currentTimeMillis() + 5_000)
        return fallbackBase
    }

}

class DirectoryTimeout : RuntimeException()

private data class CachedEndpoint(val url: String, val expiresAtMillis: Long)
