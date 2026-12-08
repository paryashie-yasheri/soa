package ru.ifmo.soa.soap

import org.apache.cxf.Bus
import org.apache.cxf.jaxws.EndpointImpl
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import jakarta.xml.ws.Endpoint

@Configuration
class SoapConfiguration {
    @Bean
    fun publishedSoapEndpoint(bus: Bus, implementation: DirectorySoapEndpoint): Endpoint =
        EndpointImpl(bus, implementation).also { it.publish("/OrgDirectory") }
}
