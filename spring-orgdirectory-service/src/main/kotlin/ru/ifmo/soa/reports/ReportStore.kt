package ru.ifmo.soa.reports

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Repository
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
    val runAfter: Instant = createdAt,
    val leaseOwner: String? = null,
    val leaseUntil: Instant? = null,
)

@Repository
class ReportStore(
    private val state: DirectoryStateStore,
    @Value("\${reports.worker.max-queued:100}") private val maxQueued: Int,
    @Value("\${reports.worker.max-attempts:3}") private val maxAttempts: Int,
    @Value("\${reports.cache-days:90}") private val cacheDays: Int,
) {
    fun existing(idempotencyKey: String, requestHash: String): StoredReport? =
        existing(state.read(), idempotencyKey, requestHash)

    fun enqueue(
        id: UUID,
        idempotencyKey: String,
        requestHash: String,
        cacheKey: String,
        sourceRevision: Long,
        requestJson: String,
        snapshotJson: String,
    ): Pair<StoredReport, Boolean> = state.update { current ->
        existing(current, idempotencyKey, requestHash)?.let { return@update it to false }
        val now = Instant.now()
        val cached = current.cache[cacheKey]?.takeIf { it.expiresAt > now }
            ?.let { current.reports.getValue(it.reportId) }
        val active = current.reports.values.filter { it.state == "QUEUED" || it.state == "RUNNING" }
        val inFlight = if (cached == null) active.filter { it.cacheKey == cacheKey }.minByOrNull { it.createdAt } else null
        if (cached == null && inFlight == null && active.size >= maxQueued) {
            throw ReportFault(429, "Очередь отчётов заполнена; попробуйте позже")
        }
        val report = inFlight ?: StoredReport(
            id, idempotencyKey, requestHash, cacheKey, sourceRevision, requestJson, snapshotJson,
            if (cached == null) "QUEUED" else "COMPLETED", cached != null, now, 0,
            cached?.resultJson, cached?.csvKey, cached?.pdfKey, null,
        ).also { current.reports[id] = it }
        current.requestKeys[idempotencyKey] = ReportRequestKey(requestHash, report.id)
        current.cache.values.removeIf { it.expiresAt <= now }
        current.version = UUID.randomUUID()
        report to (cached != null)
    }

    fun claimNext(workerId: String, leaseSeconds: Int): StoredReport? = state.update { current ->
        val now = Instant.now()
        val expired = current.reports.values.filter {
            it.state == "RUNNING" && requireNotNull(it.leaseUntil) <= now
        }
        for (report in expired.filter { it.attempts >= maxAttempts }) {
            current.reports[report.id] = report.copy(
                state = "FAILED", leaseOwner = null, leaseUntil = null, error = "Worker lease expired",
            )
            current.version = UUID.randomUUID()
        }
        val runnable = current.reports.values.asSequence().filter { it.state == "QUEUED" && it.runAfter <= now }
        val retryable = expired.asSequence().filter { it.attempts < maxAttempts }
        val next = (runnable + retryable).minByOrNull { it.createdAt } ?: return@update null
        next.copy(
            state = "RUNNING", attempts = next.attempts + 1,
            leaseOwner = workerId, leaseUntil = now.plusSeconds(leaseSeconds.toLong()),
        ).also {
            current.reports[it.id] = it
            current.version = UUID.randomUUID()
        }
    }

    fun complete(job: StoredReport, resultJson: String, csvKey: String, pdfKey: String) {
        state.update { current ->
            val report = current.reports[job.id] ?: return@update
            if (!report.ownsLease(job)) return@update
            current.reports[job.id] = report.copy(
                state = "COMPLETED", resultJson = resultJson, csvKey = csvKey, pdfKey = pdfKey,
                leaseOwner = null, leaseUntil = null, error = null,
            )
            current.cache[report.cacheKey] = CachedReport(job.id, Instant.now().plusSeconds(cacheDays * 86400L))
            current.version = UUID.randomUUID()
        }
    }

    fun fail(job: StoredReport, message: String) {
        state.update { current ->
            val report = current.reports[job.id] ?: return@update
            if (!report.ownsLease(job)) return@update
            current.reports[job.id] = report.copy(
                state = if (report.attempts >= maxAttempts) "FAILED" else "QUEUED",
                runAfter = Instant.now().plusSeconds(report.attempts.coerceAtMost(30) * 5L),
                leaseOwner = null, leaseUntil = null, error = message.take(1000),
            )
            current.version = UUID.randomUUID()
        }
    }

    fun findById(id: UUID): StoredReport? = state.read().reports[id]

    private fun existing(current: DirectoryState, key: String, hash: String): StoredReport? {
        val request = current.requestKeys[key] ?: return null
        if (request.requestHash != hash) {
            throw ReportFault(409, "Idempotency-Key уже использован для другого запроса")
        }
        return current.reports.getValue(request.reportId)
    }

    private fun StoredReport.ownsLease(job: StoredReport): Boolean =
        state == "RUNNING" && leaseOwner == job.leaseOwner && attempts == job.attempts &&
            requireNotNull(leaseUntil) > Instant.now()
}
