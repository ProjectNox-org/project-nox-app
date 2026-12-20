// Ported from Yomotsu (https://github.com/kiritsuguxs/yomotsu) StagedFileInstall.kt (AGPL-3.0).
package eu.kanade.tachiyomi.util.storage

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Stage in the same directory so a failed write leaves the installed file intact. */
internal fun installStagedFile(target: File, bytes: ByteArray, readOnly: Boolean = false) {
    require(bytes.isNotEmpty()) { "Empty archive file" }
    if (target.isDirectory) throw java.io.IOException("Target is a directory: ${target.name}")
    target.parentFile?.mkdirs()
    val temp = File.createTempFile("restore-", ".tmp", target.parentFile)
    try {
        FileOutputStream(temp).use {
            it.write(bytes)
            it.fd.sync()
        }
        check(temp.length() == bytes.size.toLong())
        if (readOnly) check(temp.setReadOnly()) { "Unable to mark extension file read-only" }
        runCatching {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }.getOrElse {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        temp.delete()
    }
}

/** Serialize plugin updates and restore the previous script if metadata cannot be published. */
@Synchronized
internal fun installNovelFiles(script: File, metadata: File, code: String, json: String) {
    require(code.isNotBlank() && !code.trimStart('\uFEFF', ' ', '\n', '\r', '\t').startsWith("<")) {
        "Extension returned an empty script or HTML page"
    }
    require(kotlinx.serialization.json.Json.parseToJsonElement(json) is kotlinx.serialization.json.JsonObject) {
        "Invalid extension metadata"
    }
    val previous = if (script.exists()) script.readBytes() else null
    installStagedFile(script, code.encodeToByteArray())
    try {
        installStagedFile(metadata, json.encodeToByteArray())
    } catch (failure: Exception) {
        try {
            if (previous != null && previous.isNotEmpty()) {
                installStagedFile(script, previous)
            } else {
                check(script.delete())
            }
        } catch (rollback: Exception) {
            failure.addSuppressed(rollback)
        }
        throw failure
    }
}
