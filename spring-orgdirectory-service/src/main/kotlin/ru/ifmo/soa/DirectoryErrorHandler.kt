package ru.ifmo.soa

import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.servlet.resource.NoResourceFoundException

@RestControllerAdvice
class DirectoryErrorHandler {
    @ExceptionHandler(NoResourceFoundException::class)
    fun endpointNotFound(): ResponseEntity<String> =
        ResponseEntity.status(404).contentType(MediaType.APPLICATION_XML)
            .body("<error><code>404</code><message>Запрошенная ручка не найдена</message></error>")
}
