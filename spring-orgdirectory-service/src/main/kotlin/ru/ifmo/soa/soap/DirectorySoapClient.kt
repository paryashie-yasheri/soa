package ru.ifmo.soa.soap

import jakarta.xml.ws.Service
import jakarta.xml.ws.soap.SOAPFaultException
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import ru.ifmo.soa.core.DirectoryFault
import java.net.URL
import javax.xml.namespace.QName

@Component
class DirectorySoapClient(
    @Value("\${ORGDIR_SOAP_URL:http://localhost:8080/services/OrgDirectory}") private val endpoint: String
) {
    private val contract: DirectorySoapContract by lazy {
        val service = Service.create(
            URL("$endpoint?wsdl"),
            QName(DirectorySoapContract.NAMESPACE, "OrgDirectoryService")
        )
        service.getPort(QName(DirectorySoapContract.NAMESPACE, "OrgDirectoryPort"), DirectorySoapContract::class.java)
    }

    fun filter(minimum: Int, maximum: Int): String = call {
        contract.filterByEmployeeCount(minimum, maximum)
    }

    fun order(field: String, descending: String): String = call {
        contract.order(field, descending)
    }

    private inline fun call(block: () -> String): String = try {
        block()
    } catch (fault: SOAPFaultException) {
        val status = fault.fault.detail?.firstChild?.textContent?.toIntOrNull() ?: 502
        throw DirectoryFault(status, fault.fault.faultString ?: "SOAP request failed")
    }
}
