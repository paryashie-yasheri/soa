package ru.ifmo.soa

import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import org.w3c.dom.Element
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.sql.DriverManager
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WildFlyStackE2ETest {
    private val httpsPort = System.getenv("SOA_TEST_HTTPS_PORT") ?: "62811"
    private val api = "https://localhost:$httpsPort"
    private val gatewayPort = System.getenv("SOA_TEST_GATEWAY_PORT") ?: "62812"
    private val gateway = "https://localhost:$gatewayPort"
    private val directory = "$gateway/orgdirectory"
    private val internalToken = System.getenv("SOA_INTERNAL_API_TOKEN")
        ?: "local-only-internal-token-change-before-any-shared-use"
    private val swagger = "$api/ui/docs"
    private val jdbcUrl = "jdbc:postgresql://localhost:15432/soa"
    private val dbUser = "soa"
    private val dbPassword = "soa-local"
    private lateinit var https: HttpClient

    @BeforeAll
    fun awaitDeployment() {
        https = HttpClient.newBuilder().sslContext(trustAll()).connectTimeout(Duration.ofSeconds(3)).build()
        await("$api/organizations")
        await("$directory/order/name/false")
    }

    @BeforeEach
    fun clearDatabase() {
        DriverManager.getConnection(jdbcUrl, dbUser, dbPassword).use { connection ->
            connection.createStatement().use {
                it.execute("TRUNCATE s389491.employees, s389491.organizations RESTART IDENTITY CASCADE")
                it.execute("TRUNCATE orgdirectory.document_events, orgdirectory.documents, orgdirectory.report_request_keys, orgdirectory.payroll_reports, orgdirectory.report_cache RESTART IDENTITY CASCADE")
            }
        }
    }

    @Test
    fun `organization CRUD stores records in the shared schema and preserves generated fields`() {
        val created = request("POST", "$api/organizations", organization("Acme", 100), 201)
        val id = created.getAttribute("id")
        val date = created.text("creationDate")
        assertFalse(date.isBlank())
        assertEquals("Acme", request("GET", "$api/organizations/$id").text("name"))

        DriverManager.getConnection(jdbcUrl, dbUser, dbPassword).use { connection ->
            connection.prepareStatement("SELECT name FROM s389491.organizations WHERE id = ?").use { statement ->
                statement.setInt(1, id.toInt())
                statement.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertEquals("Acme", rows.getString(1))
                }
            }
        }

        val updated = request("PUT", "$api/organizations/$id", organization("Updated", 200))
        assertEquals("Updated", updated.text("name"))
        assertEquals(date, updated.text("creationDate"))
        request("DELETE", "$api/organizations/$id", expected = 204)
        assertEquals("404", request("GET", "$api/organizations/$id", expected = 404).text("code"))
    }

    @Test
    fun `collection supports filters sorting and paging`() {
        create("Alpha", 30)
        create("Beta", 10)
        create("Gamma", 20)

        val filtered = request("GET", "$api/organizations?name=Beta&type=COMMERCIAL")
        assertEquals("1", filtered.text("total"))
        assertEquals(listOf("Beta"), filtered.organizations().map { it.text("name") })

        val middle = request("GET", "$api/organizations?sortBy=annualTurnover&sortOrder=asc&page=2&size=1")
        assertEquals("3", middle.text("total"))
        assertEquals("2", middle.text("page"))
        assertEquals(listOf("Gamma"), middle.organizations().map { it.text("name") })

        val descending = request("GET", "$api/organizations?sortBy=name&sortOrder=desc")
        assertEquals(listOf("Gamma", "Beta", "Alpha"), descending.organizations().map { it.text("name") })
    }

    @Test
    fun `employees and aggregation endpoints use the database records`() {
        val first = create("Same", 100)
        val second = create("Same", 200)

        val employee = request("POST", "$api/organizations/$first/employees", employee("Ada"), 201)
        assertEquals(1, request("GET", "$api/organizations/$first/employees").getElementsByTagName("employee").length)
        request("DELETE", "$api/organizations/$first/employees/${employee.getAttribute("id")}", expected = 204)

        val groups = request("GET", "$api/organizations/stats/grouped-by-name")
        assertEquals("Same", groups.text("name"))
        assertEquals("2", groups.text("count"))
        assertEquals("1", request("GET", "$api/organizations/stats/annual-turnover/less-than/150").text("count"))
        val unique = request("GET", "$api/organizations/stats/annual-turnover/unique").getElementsByTagName("value")
        assertEquals(setOf("100", "200"), (0 until unique.length).map { unique.item(it).textContent }.toSet())
        assertTrue(second.toInt() > first.toInt())
    }

    @Test
    fun `directory service filters and sorts through the real upstream over TLS`() {
        val alpha = create("Alpha", 100)
        val beta = create("Beta", 200)
        request("POST", "$api/organizations/$alpha/employees", employee("Ada"), 201)
        request("POST", "$api/organizations/$beta/employees", employee("Grace"), 201)
        request("POST", "$api/organizations/$beta/employees", employee("Linus"), 201)

        val matches = request("GET", "$directory/filter/employees/1/1")
        assertEquals("1", matches.text("total"))
        assertEquals(listOf(alpha), matches.organizations().map { it.getAttribute("id") })

        val sorted = request("GET", "$directory/order/name/true")
        assertEquals(listOf("Beta", "Alpha"), sorted.organizations().map { it.text("name") })
    }

    @Test
    fun `payroll reports are bounded asynchronous cached and stored as private PDF and CSV`() {
        val organizationId = create("Payroll", 100)
        request("POST", "$api/organizations/$organizationId/employees", employee("Ada"), 201)
        val body = payrollRequest()
            .replace("<months>12", "<months>36")
            .replace("<simulations>1000", "<simulations>50000")
            .replace("<annualGrowthPercent>5", "<annualGrowthPercent>0")
            .replace("<annualVolatilityPercent>15", "<annualVolatilityPercent>0")
        val key = "payroll-${System.nanoTime()}"
        val submitted = send("POST", "$directory/reports/payroll-forecast", body, mapOf("Idempotency-Key" to key))
        assertEquals(202, submitted.statusCode(), submitted.body())
        val reportId = parse(submitted.body()).text("id")
        assertTrue(submitted.headers().firstValue("location").orElse("").endsWith("/reports/$reportId"))

        // A distinct key for the same in-flight source revision and parameters must join the
        // existing computation instead of starting another expensive Monte Carlo job.
        val joined = send("POST", "$directory/reports/payroll-forecast", body, mapOf("Idempotency-Key" to "$key-joined"))
        assertEquals(202, joined.statusCode(), joined.body())
        val joinedId = parse(joined.body()).text("id")

        val finished = awaitReport(reportId)
        assertEquals("COMPLETED", finished.text("state"))
        assertEquals("36", finished.text("months"))
        assertTrue(finished.text("disclaimer").contains("not a statistically trained forecast"))
        assertEquals(36, finished.getElementsByTagName("point").length)
        assertEquals("COMPLETED", request("GET", "$directory/reports/$joinedId").text("state"))
        assertEquals(1L, reportAttempts(reportId), "equivalent submissions must be calculated once")

        val repeatedKey = send("POST", "$directory/reports/payroll-forecast", body, mapOf("Idempotency-Key" to key))
        assertEquals(202, repeatedKey.statusCode())
        assertEquals(reportId, parse(repeatedKey.body()).text("id"))
        val mismatch = send("POST", "$directory/reports/payroll-forecast", body.replace("<months>36", "<months>35"), mapOf("Idempotency-Key" to key))
        assertEquals(409, mismatch.statusCode())

        val cached = send("POST", "$directory/reports/payroll-forecast", body, mapOf("Idempotency-Key" to "$key-cache"))
        assertEquals(202, cached.statusCode())
        val cachedStatus = request("GET", "$directory/reports/${parse(cached.body()).text("id")}")
        assertEquals("true", cachedStatus.text("cached"))

        val csv = https.send(
            HttpRequest.newBuilder(URI.create("$directory/reports/$reportId/file?format=csv")).GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(200, csv.statusCode())
        assertTrue(csv.body().startsWith("record_type,source_revision,salary_unit,interpretation,month,mean_rub"))
        assertEquals(38, csv.body().lines().filter(String::isNotBlank).size)
        val pdf = https.send(
            HttpRequest.newBuilder(URI.create("$directory/reports/$reportId/file?format=pdf")).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )
        assertEquals(200, pdf.statusCode())
        assertTrue(pdf.body().toString(Charsets.ISO_8859_1).startsWith("%PDF-"))

        val document = request("POST", "$directory/reports/$reportId/documents")
        assertEquals("SUBMITTED", document.text("state"))
        val approved = request(
            "POST", "$directory/reports/documents/${document.text("id")}/decision", "<decision>APPROVED</decision>",
        )
        assertEquals("APPROVED", approved.text("state"))
        request("POST", "$directory/reports/documents/${document.text("id")}/decision", "<decision>REJECTED</decision>", expected = 409)

        request("POST", "$api/organizations/$organizationId/employees", employee("Grace"), 201)
        val changedSource = send("POST", "$directory/reports/payroll-forecast", payrollRequest(), mapOf("Idempotency-Key" to "$key-new-revision"))
        assertEquals(202, changedSource.statusCode())
        val changedId = parse(changedSource.body()).text("id")
        val changedStatus = awaitReport(changedId)
        assertEquals("false", changedStatus.text("cached"))
        assertTrue(changedStatus.text("sourceRevision").toLong() > finished.text("sourceRevision").toLong())
    }

    @Test
    fun `payroll report validates missing salary and internal API token`() {
        create("No Salary", 10)
        val unavailable = send("POST", "$directory/reports/payroll-forecast", payrollRequest(), mapOf("Idempotency-Key" to "no-salary-${System.nanoTime()}"))
        assertEquals(422, unavailable.statusCode())
        assertEquals("422", parse(unavailable.body()).text("code"))

        val hidden = send("GET", "$api/organizations/internal/lab3/payroll-snapshot")
        assertEquals(401, hidden.statusCode())
        val allowed = send(
            "GET", "$api/organizations/internal/lab3/payroll-snapshot", headers = mapOf("X-Internal-Token" to internalToken),
        )
        assertEquals(200, allowed.statusCode())
        assertTrue(parse(allowed.body()).text("revision").toLong() >= 0)
    }

    @Test
    fun `validation errors from each service keep their status and message`() {
        val bad = request("POST", "$api/organizations", organization("", 100), 400)
        assertEquals("400", bad.text("code"))
        assertTrue(bad.text("message").contains("name"))
        request("GET", "$api/organizations?page=0", expected = 400)
        request("GET", "$api/organizations?creationDate=not-a-date", expected = 400)
        request("GET", "$api/organizations?sortBy=unknown", expected = 400)

        val range = request("GET", "$directory/filter/employees/2/1", expected = 400)
        assertEquals("400", range.text("code"))
        assertFalse(range.text("message").isBlank())
        request("GET", "$directory/order/unknown/false", expected = 400)
        request("GET", "$api/organizations/999999/employees", expected = 404)
    }

    @Test
    fun `Swagger UI and live OpenAPI documents are served and the API answers CORS requests`() {
        listOf("/", "/swagger-ui-bundle.js", "/swagger-ui.css").forEach { path ->
            val response = https.send(
                HttpRequest.newBuilder(URI.create("$swagger$path")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, response.statusCode(), path)
            assertFalse(response.body().isBlank())
        }
        val index = https.send(
            HttpRequest.newBuilder(URI.create("$swagger/")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertTrue(index.body().contains("SwaggerUIBundle"))

        for (service in listOf("organizations", "orgdirectory")) {
            val document = https.send(
                HttpRequest.newBuilder(URI.create("$api/openapi/$service?format=JSON")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, document.statusCode())
            assertTrue(document.body().contains("\"openapi\""))
            assertTrue(document.body().contains("\"paths\""))
        }

        val simple = https.send(
            HttpRequest.newBuilder(URI.create("$api/organizations")).header("Origin", "https://se.ifmo.ru").GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals("*", simple.headers().firstValue("access-control-allow-origin").orElse(null))

        val preflight = https.send(
            HttpRequest.newBuilder(URI.create("$api/organizations"))
                .header("Origin", "https://se.ifmo.ru")
                .header("Access-Control-Request-Method", "POST")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, preflight.statusCode())
        assertEquals(listOf("*"), preflight.headers().allValues("access-control-allow-origin"))
        assertEquals("*", preflight.headers().firstValue("access-control-allow-origin").orElse(null))
    }

    @Test
    fun `plaintext HTTP cannot reach the applications`() {
        val plain = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
        try {
            val response = plain.send(
                HttpRequest.newBuilder(URI.create("http://localhost:$httpsPort/organizations"))
                    .timeout(Duration.ofSeconds(3)).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertTrue(response.statusCode() >= 400, "plaintext request was served with ${response.statusCode()}")
        } catch (_: IOException) {
            // A TLS-only listener closes the connection when it receives plaintext.
        }
    }

    @Test
    fun `Organization Service SOAP contract and Mule REST facade are live`() {
        val wsdl = https.send(
            HttpRequest.newBuilder(URI.create("$api/OrganizationService?wsdl")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, wsdl.statusCode())
        assertTrue(wsdl.body().contains("listOrganizations"))

        val envelope = """
            <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
                           xmlns:org="http://soa.ifmo.ru/organization/soap">
              <soap:Header/><soap:Body><org:listOrganizations><page>1</page><size>10</size></org:listOrganizations></soap:Body>
            </soap:Envelope>
        """.trimIndent()
        val soap = https.send(
            HttpRequest.newBuilder(URI.create("$api/OrganizationService"))
                .header("Content-Type", "text/xml; charset=utf-8")
                .header("SOAPAction", "")
                .POST(HttpRequest.BodyPublishers.ofString(envelope)).build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, soap.statusCode(), soap.body())
        assertTrue(soap.body().contains("listOrganizationsResponse"))

        val facade = https.send(
            HttpRequest.newBuilder(URI.create("$gateway/organizations?page=1&size=10")).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )
        assertEquals(200, facade.statusCode(), facade.body())
        assertTrue(facade.body().contains("<organizations"))
    }

    @Test
    fun `nullable XML and unbounded strings round trip while nonfinite coordinates are rejected`() {
        val name = "A".repeat(300)
        val body = organization(name, 100)
            .replace("<organization>", """<organization xmlns:n="http://www.w3.org/2001/XMLSchema-instance">""")
            .replace("<annualTurnover>100</annualTurnover>", """<annualTurnover n:nil="true"/>""")
        val created = request("POST", "$api/organizations", body, 201)
        assertEquals(name, created.text("name"))
        assertEquals(0, created.getElementsByTagName("annualTurnover").length)
        val id = created.getAttribute("id")
        request("POST", "$api/organizations/$id/employees", employee(name), 201)
        for (value in listOf("NaN", "Infinity", "-Infinity")) {
            request("POST", "$api/organizations", organization("Bad", 100).replace("<x>1.5</x>", "<x>$value</x>"), 400)
            request("GET", "$api/organizations?coordinates.x=$value", expected = 400)
        }
        request("DELETE", "$api/organizations/$id", expected = 204)
    }

    @Test
    fun `directory collects multiple pages and enum sorting uses names`() {
        for (index in 0..100) create("Item%03d".format(index), index + 1)
        val result = request("GET", "$directory/order/name/false")
        assertEquals("101", result.text("total"))
        assertEquals(101, result.organizations().map { it.getAttribute("id") }.toSet().size)
        assertEquals("Item100", result.organizations().last().text("name"))

        request("POST", "$api/organizations", organization("Open", 1).replace("COMMERCIAL", "OPEN_JOINT_STOCK_COMPANY"), 201)
        request("POST", "$api/organizations", organization("Private", 1).replace("COMMERCIAL", "PRIVATE_LIMITED_COMPANY"), 201)
        request("POST", "$api/organizations", organization("Trust", 1).replace("COMMERCIAL", "TRUST"), 201)
        val sorted = request("GET", "$api/organizations?sortBy=type&sortOrder=desc&size=3")
        assertEquals(listOf("TRUST", "PRIVATE_LIMITED_COMPANY", "OPEN_JOINT_STOCK_COMPANY"), sorted.organizations().map { it.text("type") })
    }

    private fun create(name: String, turnover: Int): String =
        request("POST", "$api/organizations", organization(name, turnover), 201).getAttribute("id")

    private fun organization(name: String, turnover: Int) =
        "<organization><name>$name</name><coordinates><x>1.5</x><y>2</y></coordinates><annualTurnover>$turnover</annualTurnover><type>COMMERCIAL</type><postalAddress><street>Main street</street></postalAddress></organization>"

    private fun employee(name: String) = "<employee><name>$name</name><position>Engineer</position><salary>5000</salary></employee>"

    private fun request(method: String, url: String, body: String? = null, expected: Int = 200): Element {
        val response = send(method, url, body)
        assertEquals(expected, response.statusCode(), "$method $url: ${response.body()}")
        return parse(if (expected == 204) "<empty/>" else response.body())
    }

    private fun parse(xml: String): Element = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement

    private fun send(
        method: String,
        url: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(25)).header("Accept", "application/xml")
        if (body != null) builder.header("Content-Type", "application/xml")
        headers.forEach { (name, value) -> builder.header(name, value) }
        return https.send(
            builder.method(method, body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()).build(),
            HttpResponse.BodyHandlers.ofString()
        )
    }

    private fun payrollRequest() = """<payrollForecastRequest><months>12</months><simulations>1000</simulations><annualGrowthPercent>5</annualGrowthPercent><annualVolatilityPercent>15</annualVolatilityPercent><seed>67322</seed></payrollForecastRequest>"""

    private fun reportAttempts(reportId: String): Long = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword).use { connection ->
        connection.prepareStatement(
            """SELECT COALESCE(SUM(attempts),0) FROM orgdirectory.payroll_reports
               WHERE cache_key=(SELECT cache_key FROM orgdirectory.payroll_reports WHERE id=?)"""
        ).use { statement ->
            statement.setObject(1, java.util.UUID.fromString(reportId))
            statement.executeQuery().use { rows ->
                assertTrue(rows.next())
                rows.getLong(1)
            }
        }
    }

    private fun awaitReport(id: String): Element {
        repeat(120) {
            val response = send("GET", "$directory/reports/$id")
            assertEquals(200, response.statusCode(), response.body())
            val status = parse(response.body())
            val state = status.text("state")
            if (state == "COMPLETED") return status
            val failure = status.getElementsByTagName("error").item(0)?.textContent ?: "Report entered FAILED state"
            assertNotEquals("FAILED", state, failure)
            Thread.sleep(500)
        }
        throw AssertionError("Report $id did not finish in one minute")
        error("unreachable")
    }

    private fun await(url: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180)
        var lastFailure: String? = null
        while (System.nanoTime() < deadline) {
            try {
                val response = send("GET", url)
                if (response.statusCode() == 200) return
                lastFailure = "HTTP ${response.statusCode()}"
            } catch (e: Exception) {
                lastFailure = e.message
            }
            Thread.sleep(500)
        }
        error("$url did not become ready: $lastFailure")
    }

    private fun Element.text(tag: String): String = if (tagName == tag) textContent
        else getElementsByTagName(tag).item(0)?.textContent ?: error("Missing <$tag> in <$tagName>")

    private fun Element.organizations(): List<Element> = getElementsByTagName("organization").let { nodes ->
        (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun trustAll(): SSLContext {
        val manager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(manager), SecureRandom()) }
    }
}
