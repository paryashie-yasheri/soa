package ru.ifmo.soa.resource

import jakarta.ejb.EJB
import jakarta.enterprise.context.ApplicationScoped
import jakarta.ws.rs.GET
import jakarta.ws.rs.HeaderParam
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.QueryParam
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import ru.ifmo.soa.service.OrganizationRemote
import java.security.MessageDigest

/** Private service-to-service aggregation endpoints; legacy public URLs remain unchanged. */
@ApplicationScoped
@Path("/organizations/internal/lab3")
@Produces(MediaType.APPLICATION_XML)
class InternalLab3Resource {
    @field:EJB
    private lateinit var service: OrganizationRemote

    @GET
    @Path("/employee-counts")
    fun employeeCounts(
        @HeaderParam("X-Internal-Token") token: String?,
        @QueryParam("minimum") minimum: Int?,
        @QueryParam("maximum") maximum: Int?,
        @QueryParam("page") page: Int?,
        @QueryParam("size") size: Int?,
    ): Response = api(token) {
        val minValue = minimum ?: throw IllegalArgumentException("minimum обязателен")
        val maxValue = maximum ?: throw IllegalArgumentException("maximum обязателен")
        Response.ok(XmlCodec.organizations(service.filterByEmployeeCount(minValue, maxValue, page ?: 1, size ?: 100))).build()
    }

    @GET
    @Path("/payroll-snapshot")
    fun payrollSnapshot(@HeaderParam("X-Internal-Token") token: String?): Response = api(token) {
        Response.ok(XmlCodec.payrollSnapshot(service.payrollSnapshot())).build()
    }

    private inline fun api(token: String?, block: () -> Response): Response {
        val expected = System.getProperty("soa.internal.api.token")
            ?: System.getenv("SOA_INTERNAL_API_TOKEN")
            ?: ""
        if (expected.isBlank()) return errorResponse(503, "Внутренний API не настроен")
        if (token.isNullOrBlank() || !MessageDigest.isEqual(expected.toByteArray(), token.toByteArray())) {
            return errorResponse(401, "Требуется сервисная авторизация")
        }
        return try {
            block()
        } catch (error: Exception) {
            organizationError(error)
        }
    }
}
