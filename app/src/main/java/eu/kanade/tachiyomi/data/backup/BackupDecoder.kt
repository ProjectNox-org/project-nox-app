package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.models.Backup
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.gzip
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.invalid_backup_file_json
import tachiyomi.i18n.invalid_backup_file_missing_manga
import tachiyomi.i18n.invalid_backup_file_unknown
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

class BackupDecoder(
    private val context: Context,
    private val parser: ProtoBuf = Injekt.get(),
) {
    /**
     * Decode a potentially-gzipped backup.
     */
    fun decode(uri: Uri): Backup {
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IOException(context.stringResource(MR.strings.invalid_backup_file_unknown))

        return inputStream.use { stream ->
            val bytes = readBoundedBackupBytes(stream)

            val start = stripUtf8BomAndLeadingWhitespace(bytes)
            val jsonLike = start < bytes.size && bytes[start] == '{'.code.toByte()

            // JSON backups use the same model shape (supports UTF-8 BOM & lenient parsing).
            if (jsonLike) {
                try {
                    return@use requireKnownBackup(
                        json.decodeFromString(Backup.serializer(), bytes.decodeToString(start)),
                    )
                } catch (_: SerializationException) {
                    // A protobuf record may begin with field tag 0x0a and length 123 ('{').
                    if (bytes.firstOrNull() != 0x0a.toByte()) {
                        throw IOException(context.stringResource(MR.strings.invalid_backup_file_json))
                    }
                }
            }

            val wireDecoder = TachibkWireDecoder(parser)
            val backup = try {
                val requiresExtended = runCatching { wireDecoder.needsExtendedDecode(bytes) }.getOrDefault(false)
                if (requiresExtended) {
                    wireDecoder.decode(bytes)
                } else {
                    try {
                        parser.decodeFromByteArray(Backup.serializer(), bytes)
                    } catch (_: SerializationException) {
                        wireDecoder.decode(bytes)
                    }
                }
            } catch (_: Exception) {
                if (jsonLike) {
                    throw IOException(context.stringResource(MR.strings.invalid_backup_file_json))
                }
                throw IOException(context.stringResource(MR.strings.invalid_backup_file_unknown))
            }
            return@use requireKnownBackup(backup)
        }
    }

    private fun readBoundedBackupBytes(inputStream: java.io.InputStream): ByteArray {
        val source = inputStream.source().buffer()
        val isGzip = runCatching {
            source.peek().apply { require(2) }.readShort().toInt() == 0x1f8b
        }.getOrDefault(false)
        val payloadSource = (if (isGzip) source.gzip() else source).buffer()
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = payloadSource.read(chunk)
            if (read <= 0) break
            total += read
            if (total > MAX_DECOMPRESSED_BACKUP_BYTES) {
                throw IOException(
                    "Backup exceeds maximum allowed decompressed size ($MAX_DECOMPRESSED_BACKUP_BYTES bytes)",
                )
            }
            out.write(chunk, 0, read)
        }
        return out.toByteArray()
    }

    private fun stripUtf8BomAndLeadingWhitespace(bytes: ByteArray): Int {
        val bom = bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()
        var start = if (bom) 3 else 0
        while (start < bytes.size && bytes[start].toInt().toChar().isWhitespace()) start++
        return start
    }

    /**
     * Guards against payloads from an unparseable (future) version: protobuf silently drops fields
     * it does not know, so such a backup decodes to an empty shell instead of failing. An old
     * backup without the newer optional fields still decodes with its library intact.
     */
    private fun requireKnownBackup(backup: Backup): Backup {
        val empty = backup.backupManga.isEmpty() &&
            backup.backupCategories.isEmpty() &&
            backup.backupSources.isEmpty() &&
            backup.backupPreferences.isEmpty() &&
            backup.backupSourcePreferences.isEmpty() &&
            backup.backupExtensionStores.isEmpty() &&
            backup.backupPrivateExtensions.isEmpty() &&
            backup.backupMergeGroups.isEmpty()
        if (empty) {
            throw IOException(context.stringResource(MR.strings.invalid_backup_file_missing_manga))
        }
        return backup
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        coerceInputValues = true
    }

    companion object {
        private const val MAX_DECOMPRESSED_BACKUP_BYTES = 256L * 1024L * 1024L
        private const val MAGIC_JSON_SIGNATURE1 = 0x7b7d // `{}`
        private const val MAGIC_JSON_SIGNATURE2 = 0x7b22 // `{"`
        private const val MAGIC_JSON_SIGNATURE3 = 0x7b0a // `{\n`
    }
}
