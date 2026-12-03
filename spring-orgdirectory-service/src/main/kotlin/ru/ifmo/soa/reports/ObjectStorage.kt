package ru.ifmo.soa.reports

import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.annotation.PostConstruct
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import ru.ifmo.soa.discovery.ConsulEndpoints
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.ResponseBytes
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.endpoints.S3EndpointProvider
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.net.URI

data class StoredFile(val bytes: ByteArray, val contentType: String)

interface ObjectStorage {
    fun put(key: String, bytes: ByteArray, contentType: String)
    fun get(key: String): StoredFile
    fun check()
}

@Configuration
@ConditionalOnProperty(name = ["reports.s3.enabled"], havingValue = "true", matchIfMissing = true)
class S3Configuration {
    @Bean(initMethod = "start", destroyMethod = "close")
    internal fun minioEndpoints(
        @Value("\${ORGDIR_S3_ENDPOINT:http://localhost:9000}") endpoint: String,
        @Value("\${CONSUL_HTTP_ADDR:}") consulUrl: String,
        @Value("\${ORGDIR_S3_CONSUL_SERVICE:}") consulService: String,
        json: ObjectMapper,
    ) = ConsulEndpoints(URI.create(endpoint), consulUrl, consulService, json)

    @Bean(destroyMethod = "close")
    internal fun s3Client(
        @Value("\${ORGDIR_S3_ENDPOINT:http://localhost:9000}") endpoint: String,
        @Value("\${ORGDIR_S3_ACCESS_KEY:local-access-key}") accessKey: String,
        @Value("\${ORGDIR_S3_SECRET_KEY:local-secret-key-change-this}") secretKey: String,
        @Value("\${ORGDIR_S3_REGION:us-east-1}") region: String,
        discovery: ConsulEndpoints,
    ): S3Client {
        val fallback = URI.create(endpoint)
        val defaultProvider = S3EndpointProvider.defaultProvider()
        return S3Client.builder()
            .endpointOverride(fallback)
            .endpointProvider { params ->
                val endpoint = discovery.current().firstOrNull() ?: fallback
                defaultProvider.resolveEndpoint(params.toBuilder().endpoint(endpoint.toString()).build())
            }
            .region(Region.of(region))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
            .forcePathStyle(true)
            .build()
    }
}

@Component
@ConditionalOnProperty(name = ["reports.s3.enabled"], havingValue = "true", matchIfMissing = true)
class S3ObjectStorage(
    private val s3: S3Client,
    @Value("\${ORGDIR_S3_BUCKET:soa-reports}") private val bucket: String,
) : ObjectStorage {
    override fun check() {
        s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build())
    }

    @PostConstruct
    fun ensureBucket() {
        var lastFailure: Exception? = null
        repeat(30) { attempt ->
            try {
                s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build())
                return
            } catch (_: NoSuchBucketException) {
                createBucket()
                return
            } catch (failure: S3Exception) {
                if (failure.statusCode() == 404) {
                    createBucket()
                    return
                }
                if (failure.statusCode() < 500) throw failure
                lastFailure = failure
            } catch (failure: SdkClientException) {
                lastFailure = failure
            }
            if (attempt < 29) {
                try {
                    Thread.sleep(1000)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IllegalStateException("Interrupted while waiting for S3 storage", interrupted)
                }
            }
        }
        throw IllegalStateException("S3 storage did not become available", lastFailure)
    }

    override fun put(key: String, bytes: ByteArray, contentType: String) {
        require(key.startsWith("reports/") && !key.contains("..")) { "Invalid report object key" }
        s3.putObject(
            PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
            RequestBody.fromBytes(bytes),
        )
    }

    override fun get(key: String): StoredFile {
        require(key.startsWith("reports/") && !key.contains("..")) { "Invalid report object key" }
        val response: ResponseBytes<software.amazon.awssdk.services.s3.model.GetObjectResponse> =
            s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build())
        return StoredFile(response.asByteArray(), response.response().contentType() ?: "application/octet-stream")
    }

    private fun createBucket() {
        try {
            s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build())
        } catch (conflict: S3Exception) {
            if (conflict.statusCode() != 409) throw conflict
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build())
        }
    }
}

@Component
@ConditionalOnProperty(name = ["reports.s3.enabled"], havingValue = "false")
class DisabledObjectStorage : ObjectStorage {
    override fun put(key: String, bytes: ByteArray, contentType: String): Unit =
        error("Object storage is disabled in this process")

    override fun get(key: String): StoredFile = error("Object storage is disabled in this process")

    override fun check(): Unit = error("Object storage is disabled in this process")
}
