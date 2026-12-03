package ru.ifmo.soa

import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import ru.ifmo.soa.reports.ObjectStorage

@RestController
class HealthController(private val jdbc: JdbcTemplate, private val storage: ObjectStorage) {
    @GetMapping("/health", produces = [MediaType.TEXT_PLAIN_VALUE])
    fun health(): ResponseEntity<String> = try {
        jdbc.queryForObject("select 1", Int::class.java)
        storage.check()
        ResponseEntity.ok("OK")
    } catch (_: Exception) {
        ResponseEntity.status(503).body("NOT_READY")
    }
}
