package ru.ifmo.soa.reports

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Repository
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

data class ReportRequestKey(val requestHash: String, val reportId: UUID)
data class CachedReport(val reportId: UUID, val expiresAt: Instant)
data class DocumentEvent(val documentId: UUID, val type: String, val payload: String, val at: Instant)

data class DirectoryState(
    var version: UUID = UUID.randomUUID(),
    val reports: MutableMap<UUID, StoredReport> = mutableMapOf(),
    val requestKeys: MutableMap<String, ReportRequestKey> = mutableMapOf(),
    val cache: MutableMap<String, CachedReport> = mutableMapOf(),
    val documents: MutableMap<UUID, StoredDocument> = mutableMapOf(),
    val events: MutableList<DocumentEvent> = mutableListOf(),
)

@Repository
class DirectoryStateStore(
    private val s3: S3Client,
    private val json: ObjectMapper,
    @Value("\${ORGDIR_S3_BUCKET:soa-reports}") private val bucket: String,
) {
    private val key = "orgdirectory/state-v1.json"

    fun read(): DirectoryState = load().first

    // Apply each metadata change to one snapshot so queue, cache, and document
    // updates commit together. The callback may run again after a competing write.
    fun <T> update(change: (DirectoryState) -> T): T {
        repeat(12) {
            val (state, etag) = load()
            val version = state.version
            val result = change(state)
            if (state.version == version) return result

            val request = PutObjectRequest.builder().bucket(bucket).key(key).contentType("application/json")
            if (etag == null) request.ifNoneMatch("*") else request.ifMatch(etag)
            try {
                s3.putObject(request.build(), RequestBody.fromBytes(json.writeValueAsBytes(state)))
                return result
            } catch (failure: S3Exception) {
                if (failure.statusCode() !in listOf(409, 412)) throw unavailable(failure)
            } catch (failure: SdkException) {
                throw unavailable(failure)
            }
            Thread.sleep(ThreadLocalRandom.current().nextLong(10, 60))
        }
        throw ReportFault(503, "Хранилище состояния занято; попробуйте позже")
    }

    private fun load(): Pair<DirectoryState, String?> {
        val response = try {
            s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build())
        } catch (failure: S3Exception) {
            if (failure.awsErrorDetails()?.errorCode() == "NoSuchKey") return DirectoryState() to null
            throw unavailable(failure)
        } catch (failure: SdkException) {
            throw unavailable(failure)
        }
        return json.readValue(response.asByteArray(), DirectoryState::class.java) to
            requireNotNull(response.response().eTag())
    }

    private fun unavailable(cause: SdkException) =
        ReportFault(503, "Хранилище состояния временно недоступно").apply { initCause(cause) }
}
