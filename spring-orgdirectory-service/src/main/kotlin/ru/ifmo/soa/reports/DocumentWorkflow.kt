package ru.ifmo.soa.reports

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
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
class DocumentStore(private val jdbc: JdbcTemplate) {
    @Transactional
    fun submit(reportId: UUID, externalReference: String): StoredDocument {
        jdbc.query("select id from orgdirectory.report_queue_guard where id=1 for update", { rs, _ -> rs.getInt(1) })
        val report = jdbc.query(
            "select status from orgdirectory.payroll_reports where id=? for update",
            { rs, _ -> rs.getString("status") },
            reportId,
        ).firstOrNull() ?: throw ReportFault(404, "Отчёт не найден")
        if (report != "COMPLETED") throw ReportFault(409, "Передать в документооборот можно только готовый отчёт")
        val id = UUID.randomUUID()
        val inserted = jdbc.update(
            """insert into orgdirectory.documents(id,report_id,status,external_reference)
               values (?,?,'SUBMITTED',?) on conflict (report_id) do nothing""",
            id, reportId, externalReference,
        )
        if (inserted > 0) {
            jdbc.update(
                "insert into orgdirectory.document_events(document_id,event_type,payload) values (?,? ,?)",
                id, "SUBMITTED", "mock-1c:$externalReference",
            )
        }
        return findByReportId(reportId) ?: throw IllegalStateException("Document insert disappeared")
    }

    @Transactional
    fun decide(id: UUID, decision: String): StoredDocument {
        jdbc.query("select id from orgdirectory.report_queue_guard where id=1 for update", { rs, _ -> rs.getInt(1) })
        val current = jdbc.query(
            "select * from orgdirectory.documents where id=? for update",
            DOCUMENT_MAPPER,
            id,
        ).firstOrNull() ?: throw ReportFault(404, "Документ не найден")
        if (current.state != "SUBMITTED") throw ReportFault(409, "Решение уже зафиксировано")
        jdbc.update(
            "update orgdirectory.documents set status=?,updated_at=current_timestamp where id=?",
            decision, id,
        )
        jdbc.update(
            "insert into orgdirectory.document_events(document_id,event_type,payload) values (?,?,?)",
            id, decision, "mock-1c:${current.externalReference}",
        )
        return find(id) ?: throw IllegalStateException("Document update disappeared")
    }

    fun find(id: UUID): StoredDocument? = jdbc.query(
        "select * from orgdirectory.documents where id=?",
        DOCUMENT_MAPPER,
        id,
    ).firstOrNull()

    fun findByReportId(id: UUID): StoredDocument? = jdbc.query(
        "select * from orgdirectory.documents where report_id=?",
        DOCUMENT_MAPPER,
        id,
    ).firstOrNull()

    companion object {
        private val DOCUMENT_MAPPER = RowMapper<StoredDocument> { rs: ResultSet, _: Int ->
            StoredDocument(
                id = rs.getObject("id", UUID::class.java),
                reportId = rs.getObject("report_id", UUID::class.java),
                state = rs.getString("status"),
                externalReference = rs.getString("external_reference"),
                createdAt = (rs.getTimestamp("created_at") ?: Timestamp.from(Instant.EPOCH)).toInstant(),
                updatedAt = (rs.getTimestamp("updated_at") ?: Timestamp.from(Instant.EPOCH)).toInstant(),
            )
        }
    }
}
