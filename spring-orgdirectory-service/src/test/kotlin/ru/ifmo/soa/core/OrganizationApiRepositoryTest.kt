package ru.ifmo.soa.core

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class OrganizationApiRepositoryTest {
    private var server: HttpServer? = null

    @AfterEach
    fun stopServer() {
        server?.stop(0)
    }

    @Test
    fun `employee count filtering uses bounded bulk requests instead of one call per organization`() {
        val requests = AtomicInteger()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/organizations/internal/lab3/employee-counts") { exchange ->
                requests.incrementAndGet()
                assertEquals("shared-service-token", exchange.requestHeaders.getFirst("X-Internal-Token"))
                val query = exchange.requestURI.rawQuery.split('&').associate {
                    val parts = it.split('=', limit = 2)
                    parts[0] to parts[1]
                }
                val page = query.getValue("page").toInt()
                val start = (page - 1) * 100
                val end = minOf(start + 100, 101)
                val records = (start until end).joinToString("") { id -> "<organization id=\"$id\"><name>Org $id</name></organization>" }
                val body = "<organizations><total>101</total><page>$page</page><size>100</size>$records</organizations>"
                exchange.responseHeaders.add("Content-Type", "application/xml")
                exchange.sendResponseHeaders(200, body.toByteArray().size.toLong())
                exchange.responseBody.use { it.write(body.toByteArray()) }
            }
            start()
        }
        val repository = repository()

        val matches = repository.filterByEmployeeCount(0, 4)

        assertEquals(101, matches.size)
        assertEquals(2, requests.get())
        assertEquals("Org 100", matches.last().xml.let { it.substringAfter("<name>").substringBefore("</name>") })
    }

    @Test
    fun `payroll summary is fetched with the service token and parsed`() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/organizations/internal/lab3/payroll-snapshot") { exchange ->
                assertEquals("shared-service-token", exchange.requestHeaders.getFirst("X-Internal-Token"))
                val body = """<payrollSnapshot><revision>9</revision><organizationCount>2</organizationCount><employeeCount>5</employeeCount><employeesWithSalary>4</employeesWithSalary><employeesWithoutSalary>1</employeesWithoutSalary><employeesWithInvalidSalary>0</employeesWithInvalidSalary><monthlyPayrollRub>725000.5</monthlyPayrollRub></payrollSnapshot>"""
                exchange.sendResponseHeaders(200, body.toByteArray().size.toLong())
                exchange.responseBody.use { it.write(body.toByteArray()) }
            }
            start()
        }
        val snapshot = repository().payrollSnapshot()
        assertEquals(9, snapshot.revision)
        assertEquals(5, snapshot.employeeCount)
        assertEquals(725000.5, snapshot.monthlyPayrollRub)
    }

    @Test
    fun `missing internal token fails before any upstream request`() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() }
        val repository = OrganizationApiRepository(baseUrl(), "", "", jacksonObjectMapper())
        val error = assertThrows(DirectoryFault::class.java) { repository.payrollSnapshot() }
        assertEquals(503, error.status)
    }

    private fun repository() = OrganizationApiRepository(baseUrl(), "", "shared-service-token", jacksonObjectMapper())

    private fun baseUrl(): String = "http://127.0.0.1:${requireNotNull(server).address.port}"
}
