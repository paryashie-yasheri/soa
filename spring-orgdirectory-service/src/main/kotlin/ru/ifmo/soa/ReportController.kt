package ru.ifmo.soa

import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.ifmo.soa.reports.ReportFault
import ru.ifmo.soa.reports.ReportService
import ru.ifmo.soa.reports.ReportXmlCodec
import java.nio.charset.StandardCharsets
import java.util.UUID

@RestController
@RequestMapping("/reports")
class ReportController(private val service: ReportService) {
    @PostMapping(
        "/payroll-forecast",
        consumes = [MediaType.APPLICATION_XML_VALUE],
        produces = [MediaType.APPLICATION_XML_VALUE],
    )
    fun submit(
        @RequestBody body: String,
        @RequestHeader(name = "Idempotency-Key", required = false) idempotencyKey: String?,
    ): ResponseEntity<*> = api {
        val result = service.submit(ReportXmlCodec.request(body), idempotencyKey)
        ResponseEntity.accepted()
            .header(HttpHeaders.LOCATION, "/orgdirectory/reports/${result.id}")
            .contentType(MediaType.APPLICATION_XML)
            .body(ReportXmlCodec.submission(result))
    }

    @GetMapping("/{id}", produces = [MediaType.APPLICATION_XML_VALUE])
    fun status(@PathVariable id: String): ResponseEntity<*> = api {
        ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
            .body(ReportXmlCodec.status(service.get(parseUuid(id))))
    }

    @GetMapping("/{id}/file")
    fun file(@PathVariable id: String, @RequestParam(defaultValue = "pdf") format: String): ResponseEntity<*> = api {
        val normalized = format.lowercase()
        require(normalized == "csv" || normalized == "pdf") { "format должен быть csv или pdf" }
        val stored = service.file(parseUuid(id), normalized)
        ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(stored.contentType))
            .contentLength(stored.bytes.size.toLong())
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename("payroll-report-${id}.$normalized", StandardCharsets.UTF_8).build().toString())
            .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
            .body(stored.bytes)
    }

    @PostMapping("/{id}/documents", produces = [MediaType.APPLICATION_XML_VALUE])
    fun submitDocument(@PathVariable id: String): ResponseEntity<*> = api {
        ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
            .body(ReportXmlCodec.document(service.submitToDocumentFlow(parseUuid(id))))
    }

    @GetMapping("/documents/pending", produces = [MediaType.APPLICATION_XML_VALUE])
    fun pendingDocuments(): ResponseEntity<*> = api {
        ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
            .body(ReportXmlCodec.documents(service.pendingDocuments()))
    }

    @GetMapping("/documents/{id}", produces = [MediaType.APPLICATION_XML_VALUE])
    fun document(@PathVariable id: String): ResponseEntity<*> = api {
        ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
            .body(ReportXmlCodec.document(service.document(parseUuid(id))))
    }

    @PostMapping("/documents/{id}/decision", consumes = [MediaType.APPLICATION_XML_VALUE], produces = [MediaType.APPLICATION_XML_VALUE])
    fun decision(@PathVariable id: String, @RequestBody body: String): ResponseEntity<*> = api {
        ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
            .body(ReportXmlCodec.document(service.decideDocument(parseUuid(id), ReportXmlCodec.decision(body))))
    }

    private fun parseUuid(value: String): UUID = try {
        UUID.fromString(value)
    } catch (_: IllegalArgumentException) {
        throw ReportFault(400, "Некорректный UUID")
    }

    private inline fun api(block: () -> ResponseEntity<*>): ResponseEntity<*> = try {
        block()
    } catch (fault: ReportFault) {
        error(fault.status, fault.message)
    } catch (invalid: IllegalArgumentException) {
        error(400, invalid.message ?: "Некорректный запрос")
    } catch (invalid: org.xml.sax.SAXException) {
        error(400, "Некорректный XML")
    } catch (_: Exception) {
        error(500, "Внутренняя ошибка сервиса")
    }

    private fun error(status: Int, message: String): ResponseEntity<String> {
        val xml = "<error><code>$status</code><message>${escapeXml(message)}</message></error>"
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_XML)
            .body(xml)
    }

    private fun escapeXml(value: String) = value.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
}
