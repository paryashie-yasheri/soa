package ru.ifmo.soa

import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import ru.ifmo.soa.reports.DirectoryStateStore
import ru.ifmo.soa.reports.ObjectStorage

@RestController
class HealthController(private val state: DirectoryStateStore, private val storage: ObjectStorage) {
    @GetMapping("/health", produces = [MediaType.TEXT_PLAIN_VALUE])
    fun health(): ResponseEntity<String> = try {
        storage.check()
        state.read()
        ResponseEntity.ok("OK")
    } catch (_: Exception) {
        ResponseEntity.status(503).body("NOT_READY")
    }
}
