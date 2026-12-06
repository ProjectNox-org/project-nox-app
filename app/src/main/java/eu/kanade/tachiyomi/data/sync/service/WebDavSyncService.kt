package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.GlobalProgressBus
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.delay
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import okhttp3.Credentials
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
import java.security.MessageDigest

/** Invalid WebDAV configuration (URL scheme or empty credentials). */
class WebDavSettingsException(message: String) : IOException(message)

/** The WebDAV server rejected our credentials or our permissions. */
class WebDavAuthException(message: String) : IOException(message)

/** The remote copy kept changing while we were publishing the merged backup. */
class WebDavConflictException(message: String) : IOException(message)

/**
 * WebDAV backend (Nextcloud, ownCloud, Synology, ...). The remote file is the plain protobuf
 * `Backup`, the same payload the local backup uses, so a file can be inspected/restored manually.
 * ETags guard against two devices writing at once; a precondition failure triggers a re-pull,
 * re-merge and bounded retry.
 */
class WebDavSyncService(
    syncPreferences: SyncPreferences,
    private val client: OkHttpClient = Injekt.get<NetworkHelper>().client,
    private val protoBuf: ProtoBuf = Injekt.get(),
) : SyncService(syncPreferences) {

    private val baseUrl = syncPreferences.webDavUrl().get().trim().trimEnd('/')
    private val folder = syncPreferences.webDavFolder().get().trim().trim('/')
    private val username = syncPreferences.webDavUsername().get().trim()
    private val password = syncPreferences.webDavPassword().get()

    private val authorization: String = Credentials.basic(username, password)

    private val fileUrl: String
        get() = if (folder.isEmpty()) "$baseUrl/$FILE_NAME" else "$baseUrl/$folder/$FILE_NAME"

    override suspend fun doSync(local: Backup): Backup? = withIOContext {
        checkSettings()
        GlobalProgressBus.start("Sincronizando biblioteca")
        try {
            ensureFolder()

            var attempt = 1
            var outcome: Backup? = null
            while (outcome == null) {
                val lastEtag = syncPreferences.lastSyncEtag().get()
                val pulled = pull(lastEtag)
                if (pulled.status == PullStatus.NOT_FOUND && lastEtag.isNotEmpty()) {
                    // The remote copy was deleted or replaced elsewhere: the stored validator is
                    // stale, so drop it and republish the local data.
                    syncPreferences.lastSyncEtag().set("")
                }

                val remote = pulled.backup
                val etagToMatch = if (pulled.status == PullStatus.NOT_FOUND) "" else lastEtag
                val merged = when {
                    // 304 means the remote did not change, not that the local copy is unchanged.
                    // Publishing only when our own payload changed keeps the remote current without
                    // hammering the server on every app start.
                    // 304 means the server still holds what this device published last, so the
                    // local copy wins and must be uploaded. A content-hash shortcut is not viable
                    // here: the sync pipeline itself rewrites volatile fields (restore timestamps,
                    // versions), so the payload legitimately differs between two runs.
                    pulled.status == PullStatus.NOT_MODIFIED -> {
                        logcat(LogPriority.DEBUG) {
                            "Sync 304: publishing local copy (${local.backupManga.size} entries)"
                        }
                        local
                    }
                    remote == null -> local
                    else -> mergeSyncData(local, remote)
                }

                // Compare against the remote, not the local copy: `merged == local` only means the
                // merge added nothing from the server, while the server may still be missing the
                // local changes. Comparing with local skipped the upload of every local edit.
                if (remote != null && merged == remote && attempt == 1) {
                    return@withIOContext merged
                }

                when (push(merged, etagToMatch)) {
                    PushResult.SUCCESS -> outcome = merged
                    PushResult.PRECONDITION_FAILED, PushResult.SERVER_ERROR -> {
                        if (attempt >= MAX_ATTEMPTS) {
                            throw WebDavConflictException(
                                "Sync conflict: the remote backup kept changing. Try again later.",
                            )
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
        val parsed = baseUrl.toHttpUrlOrNull()
            ?: throw WebDavSettingsException("Invalid WebDAV URL")
        if (parsed.scheme != "https" && !(parsed.scheme == "http" && parsed.host.isLoopbackHost())) {
            throw WebDavSettingsException(
                "WebDAV over plain HTTP is not allowed. Use HTTPS (or localhost for local servers).",
            )
        }
        if (username.isBlank() || password.isBlank()) {
            throw WebDavAuthException("WebDAV credentials are empty")
        }
    }

    /** Legacy rows stored the tag without its mandatory quotes. */
    private fun String.asEntityTag(): String =
        if (startsWith("\"") || startsWith("W/")) this else "\"$this\""

    private fun String.isLoopbackHost(): Boolean =
        this == "localhost" || this == "127.0.0.1" || this == "::1" || this == "[::1]"

    private fun ensureFolder() {
        if (folder.isEmpty()) return
        var current = baseUrl
        folder.split('/').filter { it.isNotBlank() }.forEach { part ->
            current = "$current/$part"
            client.newCall(
                Request.Builder().url(current).method("MKCOL", null).header("Authorization", authorization).build(),
            ).execute().use { response ->
                when {
                    response.isSuccessful -> Unit
                    // 405/409 mean the collection already exists.
                    response.code == 405 || response.code == 409 -> Unit
                    response.code == 401 || response.code == 403 ->
                        throw WebDavAuthException("WebDAV folder creation denied: HTTP ${response.code}")
                    else -> throw IOException("WebDAV folder creation failed: HTTP ${response.code}")
                }
            }
        }
    }

    private fun pull(lastEtag: String): Pulled {
        val builder = Request.Builder()
            .url(fileUrl)
            .header("Authorization", authorization)
        if (lastEtag.isNotEmpty()) builder.header("If-None-Match", lastEtag.asEntityTag())

        client.newCall(builder.build()).execute().use { response ->
            return when {
                response.code == 304 -> Pulled(PullStatus.NOT_MODIFIED, null)
                response.code == 404 -> Pulled(PullStatus.NOT_FOUND, null)
                response.isSuccessful -> {
                    // Never persist the ETag here: a failing merge/PUT would leave the new
                    // validator stored and the next run would get 304 and skip the remote changes.
                    val bytes = response.body.bytes()
                    if (bytes.isEmpty()) {
                        // A zero-byte object is what an interrupted upload leaves behind; treating
                        // it as a valid empty backup silently wiped the remote library.
                        logcat(LogPriority.WARN) { "Remote sync file is empty; treating it as absent" }
                        Pulled(PullStatus.NOT_FOUND, null)
                    } else {
                        val backup = runCatching {
                            protoBuf.decodeFromByteArray(Backup.serializer(), bytes)
                        }.onFailure {
                            logcat(LogPriority.ERROR, it) { "Remote sync file is not a valid backup" }
                        }.getOrNull()
                        Pulled(if (backup == null) PullStatus.NOT_FOUND else PullStatus.LOADED, backup)
                    }
                }
                response.code == 401 || response.code == 403 ->
                    throw WebDavAuthException("WebDAV download denied: HTTP ${response.code}")
                else -> throw IOException("WebDAV download failed: HTTP ${response.code}")
            }
        }
    }

    private fun push(backup: Backup, etag: String): PushResult {
        val body = payloadOf(backup).toRequestBody("application/octet-stream".toMediaType())
        val builder = Request.Builder()
            .url(fileUrl)
            .put(body)
            .header("Authorization", authorization)
        if (etag.isNotEmpty()) builder.header("If-Match", etag.asEntityTag())

        val payloadHash = hashOf(backup)
        client.newCall(builder.build()).execute().use { response ->
            return when {
                response.isSuccessful -> {
                    // Only a successful PUT establishes the validator for the next sync.
                    // Store the validator verbatim: entity tags are quoted, and sending them back
                    // unquoted makes the server answer 200 instead of 304 on every sync.
                    response.header("ETag")?.takeIf { it.isNotBlank() }?.let {
                        syncPreferences.lastSyncEtag().set(it)
                    }
                    syncPreferences.lastPushedHash().set(payloadHash)
                    logcat(LogPriority.INFO) {
                        "Sync pushed ${backup.backupManga.size} entries hash=${payloadHash.take(8)}"
                    }
                    PushResult.SUCCESS
                }
                response.code == 412 -> PushResult.PRECONDITION_FAILED
                response.code in 500..599 -> PushResult.SERVER_ERROR
                response.code == 401 || response.code == 403 ->
                    throw WebDavAuthException("WebDAV upload denied: HTTP ${response.code}")
                else -> throw IOException("WebDAV upload failed: HTTP ${response.code}")
            }
        }
    }

    private fun hashOf(backup: Backup): String = hashOf(protoBuf.encodeToByteArray(Backup.serializer(), backup))

    private fun payloadOf(backup: Backup): ByteArray = protoBuf.encodeToByteArray(
        Backup.serializer(),
        normalize(backup),
    )

    private fun hashOf(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private enum class PullStatus { NOT_MODIFIED, NOT_FOUND, LOADED }

    private data class Pulled(val status: PullStatus, val backup: Backup?)

    private enum class PushResult { SUCCESS, PRECONDITION_FAILED, SERVER_ERROR }

    private companion object {
        const val FILE_NAME = "nox_sync.proto"
        const val MAX_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 1_000L
    }
}
