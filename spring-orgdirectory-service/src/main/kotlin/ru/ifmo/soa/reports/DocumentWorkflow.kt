package ru.ifmo.soa.reports

import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

interface OneCAdapter {
    fun submit(reportId: UUID): String
    fun decide(externalReference: String, decision: String): String
}

/** Local adapter for the lab. It preserves the document workflow contract without an Infobase. */
@Component
class MockOneCAdapter : OneCAdapter {
    override fun submit(reportId: UUID): String = "1c-demo-$reportId"

    override fun decide(externalReference: String, decision: String): String {
        require(externalReference.startsWith("1c-demo-")) { "Документ не зарегистрирован в mock 1C" }
        return decision
    }
}

data class StoredDocument(
    val id: UUID,
    val reportId: UUID,
    val state: String,
    val externalReference: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

@Repository
class DocumentStore(private val state: DirectoryStateStore) {
    fun submit(reportId: UUID, externalReference: String): StoredDocument = state.update { current ->
        current.documents.values.firstOrNull { it.reportId == reportId }?.let { return@update it }
        val report = current.reports[reportId] ?: throw ReportFault(404, "Отчёт не найден")
        if (report.state != "COMPLETED") throw ReportFault(409, "Передать в документооборот можно только готовый отчёт")
        val now = Instant.now()
        StoredDocument(UUID.randomUUID(), reportId, "SUBMITTED", externalReference, now, now).also {
            save(current, it)
        }
    }

    fun decide(id: UUID, decision: String): StoredDocument = state.update { current ->
        val document = current.documents[id] ?: throw ReportFault(404, "Документ не найден")
        if (document.state != "SUBMITTED") throw ReportFault(409, "Решение уже зафиксировано")
        document.copy(state = decision, updatedAt = Instant.now()).also { save(current, it) }
    }

    fun pending(): List<StoredDocument> = state.read().documents.values
        .filter { it.state == "SUBMITTED" }
        .sortedWith(compareBy<StoredDocument> { it.createdAt }.thenBy { it.id })

    fun find(id: UUID): StoredDocument? = state.read().documents[id]

    fun findByReportId(id: UUID): StoredDocument? = state.read().documents.values.firstOrNull { it.reportId == id }

    private fun save(current: DirectoryState, document: StoredDocument) {
        current.documents[document.id] = document
        current.events += DocumentEvent(
            document.id, document.state, "mock-1c:${document.externalReference}", document.updatedAt,
        )
        current.version = UUID.randomUUID()
    }
}
