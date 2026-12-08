package ru.ifmo.soa.soap

import jakarta.jws.WebMethod
import jakarta.jws.WebParam
import jakarta.jws.WebService

@WebService(name = "OrgDirectoryPortType", targetNamespace = DirectorySoapContract.NAMESPACE)
interface DirectorySoapContract {
    @WebMethod
    fun filterByEmployeeCount(
        @WebParam(name = "minimum") minimum: Int,
        @WebParam(name = "maximum") maximum: Int
    ): String

    @WebMethod
    fun order(
        @WebParam(name = "field") field: String,
        @WebParam(name = "descending") descending: String
    ): String

    companion object {
        const val NAMESPACE = "http://soa.ifmo.ru/orgdirectory/soap"
    }
}
