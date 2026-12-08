package ru.ifmo.soa.soap

import jakarta.jws.WebService
import jakarta.xml.soap.SOAPFactory
import jakarta.xml.ws.soap.SOAPFaultException
import org.springframework.stereotype.Component
import ru.ifmo.soa.core.DirectoryFault
import ru.ifmo.soa.core.DirectoryService

@Component
@WebService(
    serviceName = "OrgDirectoryService",
    portName = "OrgDirectoryPort",
    targetNamespace = DirectorySoapContract.NAMESPACE,
    endpointInterface = "ru.ifmo.soa.soap.DirectorySoapContract"
)
class DirectorySoapEndpoint(private val directory: DirectoryService) : DirectorySoapContract {
    override fun filterByEmployeeCount(minimum: Int, maximum: Int): String = invoke {
        organizationList(directory.filterByEmployeeCount(minimum, maximum))
    }

    override fun order(field: String, descending: String): String = invoke {
        organizationList(directory.order(field, descending))
    }

    private inline fun invoke(block: () -> String): String = try {
        block()
    } catch (fault: DirectoryFault) {
        val soapFault = SOAPFactory.newInstance().createFault(
            fault.message,
            javax.xml.namespace.QName("http://schemas.xmlsoap.org/soap/envelope/", "Client", "soap")
        )
        soapFault.addDetail().addDetailEntry(javax.xml.namespace.QName(DirectorySoapContract.NAMESPACE, "status"))
            .textContent = fault.status.toString()
        throw SOAPFaultException(soapFault)
    }

    private fun organizationList(items: List<String>) = buildString {
        append("<organizations><total>").append(items.size).append("</total>")
        items.forEach(::append)
        append("</organizations>")
    }
}
