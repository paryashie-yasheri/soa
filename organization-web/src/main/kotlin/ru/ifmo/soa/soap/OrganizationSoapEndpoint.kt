package ru.ifmo.soa.soap

import jakarta.ejb.EJB
import jakarta.jws.WebMethod
import jakarta.jws.WebParam
import jakarta.jws.WebService
import jakarta.xml.soap.SOAPFactory
import jakarta.xml.ws.soap.SOAPFaultException
import ru.ifmo.soa.model.*
import ru.ifmo.soa.resource.XmlCodec
import ru.ifmo.soa.service.OrganizationRemote
import ru.ifmo.soa.service.ServiceFault
import java.time.DateTimeException
import javax.xml.namespace.QName

/** SOAP contract for Organization Service. XML documents use the Lab 1 schemas. */
@WebService(
    serviceName = "OrganizationService",
    portName = "OrganizationServicePort",
    targetNamespace = TARGET_NAMESPACE,
)
class OrganizationSoapEndpoint {
    @field:EJB
    private lateinit var service: OrganizationRemote

    @WebMethod
    fun listOrganizations(
        @WebParam(name = "page") page: Int,
        @WebParam(name = "size") size: Int,
        @WebParam(name = "sortBy") sortBy: String?,
        @WebParam(name = "sortOrder") sortOrder: String?,
        @WebParam(name = "id") id: Int?,
        @WebParam(name = "name") name: String?,
        @WebParam(name = "coordinateX") coordinateX: Float?,
        @WebParam(name = "coordinateY") coordinateY: Long?,
        @WebParam(name = "creationDate") creationDate: String?,
        @WebParam(name = "annualTurnover") annualTurnover: Int?,
        @WebParam(name = "fullName") fullName: String?,
        @WebParam(name = "type") type: String?,
        @WebParam(name = "postalAddressStreet") postalAddressStreet: String?,
    ): String = invoke {
        require(sortOrder == null || sortOrder == "asc" || sortOrder == "desc") { "sortOrder должен быть asc или desc" }
        val filter = OrganizationFilter(
            id, name, coordinateX, coordinateY, creationDate?.let(java.time.LocalDate::parse), annualTurnover,
            fullName, type?.let(OrganizationType::valueOf), postalAddressStreet,
        )
        XmlCodec.organizations(service.list(filter, sortBy?.split(',')?.filter(String::isNotBlank) ?: emptyList(), sortOrder == "desc", page, size))
    }

    @WebMethod fun getOrganization(@WebParam(name = "id") id: Int): String = invoke { XmlCodec.organization(service.get(id)) }
    @WebMethod fun createOrganization(@WebParam(name = "xml") xml: String): String = invoke { XmlCodec.organization(service.create(XmlCodec.organizationInput(xml))) }
    @WebMethod fun updateOrganization(@WebParam(name = "id") id: Int, @WebParam(name = "xml") xml: String): String = invoke { XmlCodec.organization(service.update(id, XmlCodec.organizationInput(xml))) }
    @WebMethod fun deleteOrganization(@WebParam(name = "id") id: Int): String = invoke { service.delete(id); "<deleted/>" }
    @WebMethod fun groupedByName(): String = invoke { XmlCodec.groups(service.groupedByName()) }
    @WebMethod fun countTurnoverBelow(@WebParam(name = "value") value: Int): String = invoke { XmlCodec.count(service.countTurnoverBelow(value)) }
    @WebMethod fun uniqueTurnovers(): String = invoke { XmlCodec.uniqueTurnovers(service.uniqueTurnovers()) }
    @WebMethod fun listEmployees(@WebParam(name = "organizationId") organizationId: Int): String = invoke { XmlCodec.employees(service.employees(organizationId)) }
    @WebMethod fun addEmployee(@WebParam(name = "organizationId") organizationId: Int, @WebParam(name = "xml") xml: String): String = invoke { XmlCodec.employee(service.addEmployee(organizationId, XmlCodec.employeeInput(xml))) }
    @WebMethod fun deleteEmployee(@WebParam(name = "organizationId") organizationId: Int, @WebParam(name = "employeeId") employeeId: Int): String = invoke { service.deleteEmployee(organizationId, employeeId); "<deleted/>" }
    @WebMethod fun filterByEmployeeCount(@WebParam(name = "minimum") minimum: Int, @WebParam(name = "maximum") maximum: Int, @WebParam(name = "page") page: Int, @WebParam(name = "size") size: Int): String =
        invoke { XmlCodec.organizations(service.filterByEmployeeCount(minimum, maximum, page, size)) }
    @WebMethod fun payrollSnapshot(): String = invoke { XmlCodec.payrollSnapshot(service.payrollSnapshot()) }

    private inline fun invoke(block: () -> String): String = try {
        block()
    } catch (error: Exception) {
        val status = when (error) {
            is ServiceFault -> error.status
            is IllegalArgumentException, is DateTimeException, is org.xml.sax.SAXException -> 400
            else -> 500
        }
        val fault = SOAPFactory.newInstance().createFault(
            error.message ?: "Ошибка Organization Service",
            QName("http://schemas.xmlsoap.org/soap/envelope/", if (status >= 500) "Server" else "Client", "soap"),
        )
        fault.addDetail().addDetailEntry(QName(TARGET_NAMESPACE, "status")).textContent = status.toString()
        throw SOAPFaultException(fault)
    }
}

private const val TARGET_NAMESPACE = "http://soa.ifmo.ru/organization/soap"
