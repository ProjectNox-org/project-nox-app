package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.GlobalProgressBus
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.delay
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

/** SyncYomi server rejected the request or is not configured. */
class SyncYomiException(message: String) : IOException(message)

/**
 * SyncYomi backend: a small self-hostable REST service used by TachiyomiSY.
 *
 * Contract: `GET/PUT {host}/api/sync/content` with an `X-API-Token` header. The content is the
 * same protobuf `Backup`; the server returns an ETag that guards concurrent writers.
 */
class SyncYomiSyncService(
    syncPreferences: SyncPreferences,
    private val client: OkHttpClient = Injekt.get<NetworkHelper>().client,
    private val protoBuf: ProtoBuf = Injekt.get(),
) : SyncService(syncPreferences) {

    private val host = syncPreferences.syncYomiHost().get().trim().trimEnd('/')
    private val token = syncPreferences.syncYomiToken().get().trim()

    private val contentUrl: String get() = "$host/api/sync/content"

    override suspend fun doSync(local: Backup): Backup? = withIOContext {
        checkSettings()
        GlobalProgressBus.start("Sincronizando biblioteca")
        try {
            val localHash = hashOf(local)
            var attempt = 1
            var outcome: Backup? = null
            while (outcome == null) {
                val lastEtag = syncPreferences.lastSyncEtag().get()
                val pulled = pull(lastEtag)
                if (pulled.status == PullStatus.NOT_FOUND && lastEtag.isNotEmpty()) {
                    syncPreferences.lastSyncEtag().set("")
                }

                val etagToMatch = if (pulled.status == PullStatus.NOT_FOUND) "" else lastEtag
                val merged = when {
                    pulled.status == PullStatus.NOT_MODIFIED -> {
                        if (localHash == syncPreferences.lastPushedHash().get()) return@withIOContext local
                        local
                    }
                    pulled.backup == null -> local
                    else -> mergeSyncData(local, pulled.backup)
                }

                when (push(merged, etagToMatch)) {
                    true -> outcome = merged
                    false -> {
                        if (attempt >= MAX_ATTEMPTS) {
                            throw SyncYomiException("SyncYomi kept rejecting the update. Try again later.")
                        }
                        delay(RETRY_DELAY_MS * attempt)
                        attempt++
                    }
                }
            }
            outcome
        } finally {
            GlobalProgressBus.finish()
        }
    }

    private fun checkSettings() {
        val parsed = host.toHttpUrlOrNull() ?: throw SyncYomiException("Invalid SyncYomi host")
        if (parsed.scheme != "https" && !(parsed.scheme == "http" && parsed.host.isLoopbackHost())) {
            throw SyncYomiException("SyncYomi over plain HTTP is not allowed outside localhost")
        }
        if (token.isBlank()) throw SyncYomiException("SyncYomi API token is empty")
    }

    private fun String.isLoopbackHost(): Boolean =
        this == "localhost" || this == "127.0.0.1" || this == "::1" || this == "[::1]"

    private fun pull(lastEtag: String): Pulled {
        val builder = Request.Builder().url(contentUrl).header("X-API-Token", token)
        if (lastEtag.isNotEmpty()) builder.header("If-None-Match", lastEtag)

        client.newCall(builder.build()).execute().use { response ->
            return when {
                response.code == 304 -> Pulled(PullStatus.NOT_MODIFIED, null)
                response.code == 404 -> Pulled(PullStatus.NOT_FOUND, null)
                response.isSuccessful -> {
                    val backup = runCatching {
                        protoBuf.decodeFromByteArray(Backup.serializer(), response.body.bytes())
                    }.onFailure {
                        logcat(LogPriority.ERROR, it) { "Remote SyncYomi payload is not a valid backup" }
                    }.getOrNull()
                    Pulled(PullStatus.LOADED, backup)
                }
                response.code == 401 || response.code == 403 ->
                    throw SyncYomiException("SyncYomi denied access: HTTP ${response.code}")
                else -> throw SyncYomiException("SyncYomi download failed: HTTP ${response.code}")
            }
        }
    }

    /** Returns true when the server accepted the update. */
    private fun push(backup: Backup, etag: String): Boolean {
        val bytes = protoBuf.encodeToByteArray(Backup.serializer(), backup)
        val body = bytes.toRequestBody("application/octet-stream".toMediaType())
        val builder = Request.Builder()
            .url(contentUrl)
            .put(body)
            .header("X-API-Token", token)
        if (etag.isNotEmpty()) builder.header("If-Match", etag)

        client.newCall(builder.build()).execute().use { response ->
            return when {
                response.isSuccessful -> {
                    response.header("ETag")?.trim('"')?.takeIf { it.isNotEmpty() }?.let {
                        syncPreferences.lastSyncEtag().set(it)
                    }
                    syncPreferences.lastPushedHash().set(hashOf(backup))
                    true
                }
                response.code == 412 -> false
                response.code in 500..599 -> false
                response.code == 401 || response.code == 403 ->
                    throw SyncYomiException("SyncYomi denied the update: HTTP ${response.code}")
                else -> throw SyncYomiException("SyncYomi upload failed: HTTP ${response.code}")
            }
        }
    }

    private fun hashOf(backup: Backup): String =
        hashOf(protoBuf.encodeToByteArray(Backup.serializer(), backup))

    private fun hashOf(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private enum class PullStatus { NOT_MODIFIED, NOT_FOUND, LOADED }

    private data class Pulled(val status: PullStatus, val backup: Backup?)

    private companion object {
        const val MAX_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 1_000L
    }
}
