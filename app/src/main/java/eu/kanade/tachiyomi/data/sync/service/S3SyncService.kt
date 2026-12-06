package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.GlobalProgressBus
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import logcat.LogPriority
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.security.MessageDigest
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Invalid bucket/endpoint/key configuration. */
class S3SettingsException(message: String) : IOException(message)

/**
 * S3-compatible object storage (AWS S3, Cloudflare R2, Backblaze B2, Migadu-compatible MinIO...).
 *
 * The remote object is the same plain protobuf `Backup` the local backup uses. Requests are signed
 * with AWS Signature V4, so no SDK is needed and any S3-compatible endpoint works.
 */
class S3SyncService(
    syncPreferences: SyncPreferences,
    private val client: OkHttpClient = Injekt.get<NetworkHelper>().client,
    private val protoBuf: ProtoBuf = Injekt.get(),
) : SyncService(syncPreferences) {

    private val endpoint = syncPreferences.s3Endpoint().get().trim().trimEnd('/')
    private val region = syncPreferences.s3Region().get().trim().ifBlank { "auto" }
    private val bucket = syncPreferences.s3Bucket().get().trim()
    private val accessKey = syncPreferences.s3AccessKey().get().trim()
    private val secretKey = syncPreferences.s3SecretKey().get()
    private val objectKey = syncPreferences.s3ObjectKey().get().trim().trimStart('/')

    override suspend fun doSync(local: Backup): Backup? = withIOContext {
        checkSettings()
        GlobalProgressBus.start("Sincronizando biblioteca")

        try {
            val remote = pull()
            val merged = if (remote == null) local else mergeSyncData(local, remote)
            if (remote != null && merged === local) return@withIOContext merged

            push(merged)
            merged
        } finally {
            GlobalProgressBus.finish()
        }
    }

    private fun checkSettings() {
        val parsed = endpoint.toHttpUrlOrNull() ?: throw S3SettingsException("Invalid S3 endpoint URL")
        if (parsed.scheme != "https" && !(parsed.scheme == "http" && parsed.host.isLoopbackHost())) {
            throw S3SettingsException("S3 over plain HTTP is not allowed outside localhost")
        }
        if (bucket.isBlank()) throw S3SettingsException("S3 bucket is empty")
        if (accessKey.isBlank() || secretKey.isBlank()) throw S3SettingsException("S3 credentials are empty")
        if (objectKey.isBlank()) throw S3SettingsException("S3 object key is empty")
    }

    private fun url(): okhttp3.HttpUrl {
        val base = endpoint.toHttpUrlOrNull()!!
        return base.newBuilder()
            .addPathSegment(bucket)
            .apply { objectKey.split('/').filter { it.isNotBlank() }.forEach(::addPathSegment) }
            .build()
    }

    private fun pull(): Backup? {
        val request = signedRequest("GET", url(), null)
        client.newCall(request).execute().use { response ->
            return when {
                response.code == 404 -> null
                response.isSuccessful -> runCatching {
                    protoBuf.decodeFromByteArray(Backup.serializer(), response.body.bytes())
                }.onFailure {
                    logcat(LogPriority.ERROR, it) { "Remote S3 sync object is not a valid backup" }
                }.getOrNull()
                response.code == 401 || response.code == 403 ->
                    throw IOException("S3 access denied: HTTP ${response.code}")
                else -> throw IOException("S3 download failed: HTTP ${response.code}")
            }
        }
    }

    private fun push(backup: Backup) {
        val bytes = protoBuf.encodeToByteArray(Backup.serializer(), backup)
        val body = bytes.toRequestBody("application/octet-stream".toMediaType())
        val request = signedRequest("PUT", url(), bytes)
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("S3 upload failed: HTTP ${response.code}")
            }
        }
    }

    private fun signedRequest(method: String, target: okhttp3.HttpUrl, payload: ByteArray?): Request {
        val payloadHash = payload?.let(::sha256Hex) ?: sha256Hex(ByteArray(0))
        val now = ZonedDateTime.now(ZoneOffset.UTC)
        val amzDate = now.format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))
        val dateStamp = now.format(DateTimeFormatter.ofPattern("yyyyMMdd"))

        val canonicalUri = target.encodedPath
        val canonicalHeaders = buildString {
            append("host:").append(target.host).append('\n')
            append("x-amz-content-sha256:").append(payloadHash).append('\n')
            append("x-amz-date:").append(amzDate).append('\n')
        }
        val signedHeaders = "host;x-amz-content-sha256;x-amz-date"
        val canonicalRequest = listOf(
            method,
            canonicalUri,
            "",
            canonicalHeaders,
            signedHeaders,
            payloadHash,
        ).joinToString("\n")

        val credentialScope = "$dateStamp/$region/s3/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256",
            amzDate,
            credentialScope,
            sha256Hex(canonicalRequest.toByteArray()),
        ).joinToString("\n")

        val signingKey = hmac(
            hmac(hmac(hmac("AWS4$secretKey".toByteArray(), dateStamp), region), "s3"),
            "aws4_request",
        )
        val signature = hmac(signingKey, stringToSign).toHex()

        val authorization = "AWS4-HMAC-SHA256 Credential=$accessKey/$credentialScope, " +
            "SignedHeaders=$signedHeaders, Signature=$signature"

        return Request.Builder()
            .url(target)
            .header("Host", target.host)
            .header("x-amz-content-sha256", payloadHash)
            .header("x-amz-date", amzDate)
            .header("Authorization", authorization)
            .method(method, payload?.toRequestBody("application/octet-stream".toMediaType()))
            .build()
    }

    private fun String.isLoopbackHost(): Boolean =
        this == "localhost" || this == "127.0.0.1" || this == "::1" || this == "[::1]"

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun hmac(key: ByteArray, value: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(value.toByteArray())
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        const val FILE_NAME = "nox_sync.proto"
    }
}
