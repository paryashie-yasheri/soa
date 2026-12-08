package ru.ifmo.soa.reports

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.slf4j.LoggerFactory
import ru.ifmo.soa.core.DirectoryPayrollSnapshot
import ru.ifmo.soa.core.OrganizationGateway
import ru.ifmo.soa.core.DirectoryFault
import ru.ifmo.soa.core.DirectoryTimeout
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

@Service
class ReportService(
    private val source: OrganizationGateway,
    private val store: ReportStore,
    private val storage: ObjectStorage,
    private val documents: DocumentStore,
    private val oneC: OneCAdapter,
    private val json: ObjectMapper,
) {
    private val engine = PayrollForecastEngine()

    fun submit(request: PayrollForecastRequest, idempotencyKey: String?): ReportSubmission {
        engine.validate(request)
        val key = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw ReportFault(400, "Заголовок Idempotency-Key обязателен")
        if (key.length > 200 || key.any { it.code < 0x21 || it.code > 0x7e }) {
            throw ReportFault(400, "Idempotency-Key должен быть ASCII и не длиннее 200 символов")
        }
        val requestJson = json.writeValueAsString(request)
        val requestHash = sha256(requestJson)
        store.existing(key, requestHash)?.let { existing ->
            return ReportSubmission(existing.id.toString(), existing.state, existing.sourceRevision, existing.servedFromCache)
        }
        val snapshot = try {
            source.payrollSnapshot()
        } catch (_: DirectoryTimeout) {
            throw ReportFault(504, "Истекло время ожидания ответа от Organization Service")
        } catch (fault: DirectoryFault) {
            throw ReportFault(fault.status, fault.message)
        } catch (failure: Exception) {
            throw ReportFault(502, "Не удалось получить сводный снимок Organization Service")
        }
        try {
            validateSnapshot(snapshot)
        } catch (_: IllegalArgumentException) {
            throw ReportFault(502, "Organization Service вернул некорректный снимок")
        }
        if (snapshot.employeesWithSalary == 0L) {
            throw ReportFault(422, "Нет сотрудников с корректной зарплатой для построения сценария")
        }
        val snapshotJson = json.writeValueAsString(snapshot)
        val cacheKey = sha256("$PAYROLL_ALGORITHM_VERSION|${PayrollReportPdf.FORMAT_VERSION}|${snapshot.revision}|$requestJson")
        val (stored, _) = store.enqueue(
            UUID.randomUUID(), key, requestHash, cacheKey, snapshot.revision, requestJson, snapshotJson,
        )
        return ReportSubmission(stored.id.toString(), stored.state, stored.sourceRevision, stored.servedFromCache)
    }

    fun get(id: UUID): ReportStatus {
        val stored = store.findById(id) ?: throw ReportFault(404, "Отчёт не найден")
        val result = stored.resultJson?.let {
            try {
                json.readValue(it, PayrollForecastResult::class.java)
            } catch (_: Exception) {
                throw ReportFault(500, "Сохранённый результат отчёта повреждён")
            }
        }
        val error = stored.error?.let {
            if (stored.state == "FAILED") "Не удалось сформировать отчёт (${it})." else "Повторная попытка формирования запланирована."
        }
        return ReportStatus(
            id = stored.id.toString(),
            state = stored.state,
            sourceRevision = stored.sourceRevision,
            cached = stored.servedFromCache,
            createdAt = stored.createdAt.toString(),
            error = error,
            result = result,
        )
    }

    fun file(id: UUID, format: String): StoredFile {
        val stored = store.findById(id) ?: throw ReportFault(404, "Отчёт не найден")
        if (stored.state != "COMPLETED") throw ReportFault(409, "Файл появится после завершения расчёта")
        val key = when (format.lowercase()) {
            "csv" -> stored.csvKey
            "pdf" -> stored.pdfKey
            else -> throw ReportFault(400, "format должен быть csv или pdf")
        } ?: throw ReportFault(404, "Файл отчёта не найден")
        return try {
            storage.get(key)
        } catch (_: Exception) {
            throw ReportFault(503, "Файл отчёта временно недоступен в объектном хранилище")
        }
    }

    fun submitToDocumentFlow(reportId: UUID): DocumentStatus {
        documents.findByReportId(reportId)?.let { return it.toView() }
        val report = store.findById(reportId) ?: throw ReportFault(404, "Отчёт не найден")
        if (report.state != "COMPLETED") throw ReportFault(409, "Передать в документооборот можно только готовый отчёт")
        val reference = oneC.submit(reportId)
        return documents.submit(reportId, reference).toView()
    }

    fun pendingDocuments(): List<DocumentStatus> = documents.pending().map { it.toView() }

    fun document(id: UUID): DocumentStatus =
        (documents.find(id) ?: throw ReportFault(404, "Документ не найден")).toView()

    fun decideDocument(id: UUID, decision: String): DocumentStatus {
        val current = documents.find(id) ?: throw ReportFault(404, "Документ не найден")
        if (current.state != "SUBMITTED") throw ReportFault(409, "Решение уже зафиксировано")
        val approvedDecision = try {
            oneC.decide(current.externalReference, decision)
        } catch (_: IllegalArgumentException) {
            throw ReportFault(400, "Недопустимое решение mock 1C")
        }
        return documents.decide(id, approvedDecision).toView()
    }

    private fun validateSnapshot(snapshot: DirectoryPayrollSnapshot) {
        require(snapshot.revision >= 0 && snapshot.organizationCount >= 0 && snapshot.employeeCount >= 0)
        require(snapshot.employeesWithSalary >= 0 && snapshot.employeesWithoutSalary >= 0 && snapshot.employeesWithInvalidSalary >= 0)
        require(snapshot.monthlyPayrollRub.isFinite() && snapshot.monthlyPayrollRub >= 0.0)
    }

    private fun StoredDocument.toView() = DocumentStatus(
        id.toString(), reportId.toString(), state, externalReference, createdAt.toString(), updatedAt.toString(),
    )

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

@Component
@ConditionalOnProperty(name = ["reports.worker.enabled"], havingValue = "true", matchIfMissing = true)
class PayrollReportWorker(
    private val store: ReportStore,
    private val storage: ObjectStorage,
    private val json: ObjectMapper,
    @Value("\${reports.worker.lease-seconds:300}") private val leaseSeconds: Int,
    @Value("\${HOSTNAME:orgdirectory}") private val hostName: String,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val engine = PayrollForecastEngine()
    private val workerId = "$hostName-${UUID.randomUUID()}"

    @Scheduled(fixedDelayString = "\${reports.worker.poll-interval-ms:1000}")
    fun processOne() {
        val job = store.claimNext(workerId, leaseSeconds) ?: return
        try {
            val request = json.readValue(job.requestJson, PayrollForecastRequest::class.java)
            val snapshot = json.readValue(job.snapshotJson, DirectoryPayrollSnapshot::class.java)
            val result = engine.forecast(snapshot, request)
            val csvKey = "reports/${job.id}/${job.attempts}/report.csv"
            val pdfKey = "reports/${job.id}/${job.attempts}/report.pdf"
            storage.put(csvKey, engine.csv(result), "text/csv; charset=utf-8")
            storage.put(pdfKey, engine.pdf(result), "application/pdf")
            store.complete(job, json.writeValueAsString(result), csvKey, pdfKey)
        } catch (failure: Exception) {
            logger.warn("Payroll report {} failed on attempt {} ({})", job.id, job.attempts, failure.javaClass.simpleName)
            store.fail(job, failure.javaClass.simpleName.ifBlank { "ReportProcessingFailure" })
        }
    }
}
