package ru.ifmo.soa.reports

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

class ReportFault(val status: Int, override val message: String) : RuntimeException(message)

data class StoredReport(
    val id: UUID,
    val idempotencyKey: String,
    val requestHash: String,
    val cacheKey: String,
    val sourceRevision: Long,
    val requestJson: String,
    val snapshotJson: String,
    val state: String,
    val servedFromCache: Boolean,
    val createdAt: Instant,
    val attempts: Int,
    val resultJson: String?,
    val csvKey: String?,
    val pdfKey: String?,
    val error: String?,
)

@Repository
class ReportStore(
    private val jdbc: JdbcTemplate,
    @Value("\${reports.worker.max-queued:100}") private val maxQueued: Int,
    @Value("\${reports.worker.max-attempts:3}") private val maxAttempts: Int,
    @Value("\${reports.cache-days:90}") private val cacheDays: Int,
) {
    fun existing(idempotencyKey: String, requestHash: String): StoredReport? =
        findByIdempotencyKey(idempotencyKey)?.also { existing ->
            if (existing.requestHash != requestHash) {
                throw ReportFault(409, "Idempotency-Key уже использован для другого запроса")
            }
        }

    @Transactional
    fun enqueue(
        id: UUID,
        idempotencyKey: String,
        requestHash: String,
        cacheKey: String,
        sourceRevision: Long,
        requestJson: String,
        snapshotJson: String,
    ): Pair<StoredReport, Boolean> {
        jdbc.query("select id from orgdirectory.report_queue_guard where id=1 for update", { rs, _ -> rs.getInt(1) })
        findByIdempotencyKey(idempotencyKey)?.let { existing ->
            if (existing.requestHash != requestHash) {
                throw ReportFault(409, "Idempotency-Key уже использован для другого запроса")
            }
            return existing to false
        }
        val cached = jdbc.query(
            """select result_json, csv_key, pdf_key from orgdirectory.report_cache
               where cache_key=? and expires_at > current_timestamp""",
            { rs, _ -> CacheEntry(rs.getString("result_json"), rs.getString("csv_key"), rs.getString("pdf_key")) },
            cacheKey,
        ).firstOrNull()
        if (cached == null) {
            val inFlight = jdbc.query(
                """select * from orgdirectory.payroll_reports
                   where cache_key=? and status in ('QUEUED','RUNNING')
                   order by created_at limit 1""",
                REPORT_MAPPER,
                cacheKey,
            ).firstOrNull()
            if (inFlight != null) {
                saveIdempotencyKey(idempotencyKey, requestHash, inFlight.id)
                return inFlight to false
            }
            val active = jdbc.queryForObject(
                "select count(*) from orgdirectory.payroll_reports where status in ('QUEUED','RUNNING')",
                Long::class.java,
            ) ?: 0L
            if (active >= maxQueued) throw ReportFault(429, "Очередь отчётов заполнена; попробуйте позже")
            jdbc.update(
                """insert into orgdirectory.payroll_reports
                   (id,idempotency_key,request_hash,cache_key,source_revision,request_json,snapshot_json,status)
                   values (?,?,?,?,?,?,?,'QUEUED')""",
                id, idempotencyKey, requestHash, cacheKey, sourceRevision, requestJson, snapshotJson,
            )
            saveIdempotencyKey(idempotencyKey, requestHash, id)
        } else {
            jdbc.update(
                """insert into orgdirectory.payroll_reports
                   (id,idempotency_key,request_hash,cache_key,source_revision,request_json,snapshot_json,status,
                    served_from_cache,started_at,finished_at,result_json,csv_key,pdf_key)
                   values (?,?,?,?,?,?,?,'COMPLETED',true,current_timestamp,current_timestamp,?,?,?)""",
                id, idempotencyKey, requestHash, cacheKey, sourceRevision, requestJson, snapshotJson,
                cached.resultJson, cached.csvKey, cached.pdfKey,
            )
            saveIdempotencyKey(idempotencyKey, requestHash, id)
        }
        return requireNotNull(findById(id)) to (cached != null)
    }

    @Transactional
    fun claimNext(workerId: String, leaseSeconds: Int): StoredReport? {
        jdbc.update(
            """update orgdirectory.payroll_reports set status='FAILED',finished_at=current_timestamp,
               updated_at=current_timestamp,lease_owner=null,lease_until=null,last_error='Worker lease expired'
               where status='RUNNING' and lease_until < current_timestamp and attempts >= ?""",
            maxAttempts,
        )
        val id = jdbc.query(
            """select id from orgdirectory.payroll_reports
               where (status='QUEUED' and run_after <= current_timestamp)
                  or (status='RUNNING' and lease_until < current_timestamp and attempts < ?)
               order by created_at for update skip locked limit 1""",
            { rs, _ -> rs.getObject("id", UUID::class.java) },
            maxAttempts,
        ).firstOrNull() ?: return null
        jdbc.update(
            """update orgdirectory.payroll_reports
               set status='RUNNING',lease_owner=?,lease_until=current_timestamp + (? * interval '1 second'),
                   attempts=attempts+1,started_at=coalesce(started_at,current_timestamp),updated_at=current_timestamp
               where id=?""",
            workerId, leaseSeconds, id,
        )
        return findById(id)
    }

    @Transactional
    fun complete(id: UUID, resultJson: String, csvKey: String, pdfKey: String) {
        val report = findById(id) ?: throw ReportFault(404, "Отчёт не найден")
        jdbc.update(
            """insert into orgdirectory.report_cache
               (cache_key,source_revision,algorithm_version,result_json,csv_key,pdf_key,expires_at)
               values (?,?,?, ?,?,?, current_timestamp + (? * interval '1 day'))
               on conflict (cache_key) do update set source_revision=excluded.source_revision,
                   algorithm_version=excluded.algorithm_version,result_json=excluded.result_json,
                   csv_key=excluded.csv_key,pdf_key=excluded.pdf_key,created_at=current_timestamp,
                   expires_at=excluded.expires_at""",
            report.cacheKey, report.sourceRevision, PAYROLL_ALGORITHM_VERSION, resultJson,
            csvKey, pdfKey, cacheDays,
        )
        val changed = jdbc.update(
            """update orgdirectory.payroll_reports set status='COMPLETED',result_json=?,csv_key=?,pdf_key=?,
               finished_at=current_timestamp,updated_at=current_timestamp,lease_owner=null,lease_until=null,last_error=null
               where id=? and status='RUNNING'""",
            resultJson, csvKey, pdfKey, id,
        )
        check(changed == 1) { "Report $id was not in RUNNING state" }
    }

    @Transactional
    fun fail(id: UUID, message: String) {
        jdbc.update(
            """update orgdirectory.payroll_reports set
               status=case when attempts >= ? then 'FAILED' else 'QUEUED' end,
               run_after=case when attempts >= ? then run_after else current_timestamp + (least(attempts,30) * interval '5 seconds') end,
               finished_at=case when attempts >= ? then current_timestamp else null end,
               updated_at=current_timestamp,lease_owner=null,lease_until=null,last_error=?
               where id=? and status='RUNNING'""",
            maxAttempts, maxAttempts, maxAttempts, message.take(1000), id,
        )
    }

    fun findById(id: UUID): StoredReport? = jdbc.query(
        "select * from orgdirectory.payroll_reports where id=?",
        REPORT_MAPPER,
        id,
    ).firstOrNull()

    private fun findByIdempotencyKey(key: String): StoredReport? = jdbc.query(
        """select r.* from orgdirectory.report_request_keys k
           join orgdirectory.payroll_reports r on r.id=k.report_id
           where k.idempotency_key=?""",
        REPORT_MAPPER,
        key,
    ).firstOrNull()

    private fun saveIdempotencyKey(key: String, requestHash: String, reportId: UUID) {
        jdbc.update(
            "insert into orgdirectory.report_request_keys(idempotency_key,request_hash,report_id) values (?,?,?)",
            key, requestHash, reportId,
        )
    }

    private data class CacheEntry(val resultJson: String, val csvKey: String, val pdfKey: String)

    companion object {
        private val REPORT_MAPPER = RowMapper<StoredReport> { rs: ResultSet, _: Int ->
            StoredReport(
                id = rs.getObject("id", UUID::class.java),
                idempotencyKey = rs.getString("idempotency_key"),
                requestHash = rs.getString("request_hash").trim(),
                cacheKey = rs.getString("cache_key").trim(),
                sourceRevision = rs.getLong("source_revision"),
                requestJson = rs.getString("request_json"),
                snapshotJson = rs.getString("snapshot_json"),
                state = rs.getString("status"),
                servedFromCache = rs.getBoolean("served_from_cache"),
                createdAt = (rs.getTimestamp("created_at") ?: Timestamp.from(Instant.EPOCH)).toInstant(),
                attempts = rs.getInt("attempts"),
                resultJson = rs.getString("result_json"),
                csvKey = rs.getString("csv_key"),
                pdfKey = rs.getString("pdf_key"),
                error = rs.getString("last_error"),
            )
        }
    }
}
