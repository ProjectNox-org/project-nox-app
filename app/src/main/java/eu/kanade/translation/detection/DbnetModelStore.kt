package eu.kanade.translation.detection

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

data class DbnetModelAsset(val name: String, val url: String, val size: Long, val sha256: String)

data class DbnetModelDownloadResponse(
    val input: InputStream,
    /** True when the stream starts exactly at the requested byte offset. */
    val rangeAccepted: Boolean,
)

/** Detector-only distribution pins from Houri-engine 85351aa/models.json (GPL-3.0 weights).
 * See docs/yakuyomi-dbnet-upstream.md. No weights are packaged with the app.
 */
class DbnetModelStore(
    private val directory: File,
    private val assets: List<DbnetModelAsset> = ASSETS,
    private val openRangeStream: ((String, Long) -> DbnetModelDownloadResponse)? = null,
    private val openStream: (String) -> InputStream,
) {
    fun ensureAvailable(
        checkCancelled: () -> Unit = {},
        onDownloadRequired: () -> Unit = {},
    ): File = synchronized(downloadLock) {
        require(assets.isNotEmpty())
        assets.forEach {
            require(it.name.matches(Regex("[a-zA-Z0-9_.-]+")) && it.name != "." && it.name != "..")
            require(it.size > 0 && it.sha256.matches(Regex("[0-9a-f]{64}")))
        }
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Não foi possível criar a pasta DBNet")
        var downloadReported = false
        for (asset in assets) {
            checkCancelled()
            withAssetLock(directory, asset.name) {
                ensureAssetAvailable(asset, checkCancelled) {
                    if (!downloadReported) {
                        onDownloadRequired()
                        downloadReported = true
                    }
                }
            }
        }
        directory
    }

    private fun ensureAssetAvailable(
        asset: DbnetModelAsset,
        checkCancelled: () -> Unit,
        onDownloadRequired: () -> Unit,
    ) {
        val target = File(directory, asset.name)
        val canonicalPath = runCatching { target.canonicalPath }.getOrElse { target.absolutePath }
        if (target.isFile && target.length() == asset.size) {
            val currentStamp = VerifiedModelStamp(target.length(), target.lastModified(), asset.sha256)
            if (verifiedStamps[canonicalPath] == currentStamp) return
            if (target.inputStream().use { digest(it, asset.size, checkCancelled) } == asset.sha256) {
                verifiedStamps[canonicalPath] = VerifiedModelStamp(target.length(), target.lastModified(), asset.sha256)
                return
            }
            verifiedStamps.remove(canonicalPath)
        }

        val partial = File(directory, "${asset.name}.part")
        var written = partial.length().takeIf { partial.isFile } ?: 0L
        if (written > asset.size) {
            partial.delete()
            written = 0L
        }
        if (written == asset.size) {
            val partialHash = partial.inputStream().use { digest(it, asset.size, checkCancelled) }
            if (partialHash == asset.sha256) {
                Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                verifiedStamps[canonicalPath] = VerifiedModelStamp(target.length(), target.lastModified(), asset.sha256)
                return
            }
            partial.delete()
            written = 0L
        }

        checkCancelled()
        onDownloadRequired()
        val rangeResponse = if (written > 0L) openRangeStream?.invoke(asset.url, written) else null
        val append = written > 0L && rangeResponse?.rangeAccepted == true
        if (written > 0L && !append) {
            partial.delete()
            written = 0L
        }

        val digest = MessageDigest.getInstance("SHA-256")
        var count = if (append) written else 0L
        val input = rangeResponse?.input ?: openStream(asset.url)
        try {
            input.use { source ->
                if (append) {
                    partial.inputStream().use { existing ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            checkCancelled()
                            val read = existing.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            digest.update(buffer, 0, read)
                        }
                    }
                }
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        checkCancelled()
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        count += read
                        if (count > asset.size) {
                            partial.delete()
                            throw IOException("Modelo DBNet maior que o tamanho esperado")
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            checkCancelled()
            if (count != asset.size) {
                if (openRangeStream == null) partial.delete()
                throw IOException("Download incompleto do modelo DBNet; tente retomar.")
            }
            if (digest.digest().hex() != asset.sha256) {
                partial.delete()
                throw IOException("Falha na verificação SHA-256 do modelo DBNet")
            }
        } catch (t: Throwable) {
            if (openRangeStream == null) {
                partial.delete()
            }
            throw t
        }
        Files.move(
            partial.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        verifiedStamps[canonicalPath] = VerifiedModelStamp(target.length(), target.lastModified(), asset.sha256)
    }

    private fun digest(input: InputStream, expectedSize: Long, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var count = 0L
        while (true) {
            checkCancelled()
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            count += read
            if (count > expectedSize) return ""
            digest.update(buffer, 0, read)
        }
        return if (count == expectedSize) digest.digest().hex() else ""
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private data class VerifiedModelStamp(
        val length: Long,
        val lastModified: Long,
        val sha256: String,
    )

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private val downloadLock = Any()
        private val assetLocks = ConcurrentHashMap<String, Any>()
        private val verifiedStamps = ConcurrentHashMap<String, VerifiedModelStamp>()

        internal fun <T> withAssetLock(directory: File, assetName: String, action: () -> T): T {
            val partial = File(directory, "${assetName}.part")
            val key = runCatching { partial.canonicalPath }.getOrElse { partial.absolutePath }
            val lock = assetLocks.computeIfAbsent(key) { Any() }
            return synchronized(lock) { action() }
        }

        val ASSETS = listOf(
            DbnetModelAsset(
                "dbnet_detect.ncnn.param",
                "https://github.com/joyeli/yakuyomi-engine/releases/download/models-v3/dbnet_detect.ncnn.param",
                13_392L,
                "9e6db2f8c6b0662ab00eb2100b3373d3c984a235eaac0e61c0b2a484ee1ff7b5",
            ),
            DbnetModelAsset(
                "dbnet_detect.ncnn.bin",
                "https://github.com/joyeli/yakuyomi-engine/releases/download/models-v3/dbnet_detect.ncnn.bin",
                153_010_556L,
                "f57bdbede7764a534c56e88be0269602259a7fcd47e54e8b7d954fd0fcc55c3d",
            ),
        )
        val INPAINTER_ASSETS = listOf(
            DbnetModelAsset(
                "mit_aot_fixed512.ncnn.param",
                "https://github.com/joyeli/yakuyomi-engine/releases/download/models-v2/mit_aot_fixed512.ncnn.param",
                33_810L,
                "f21ef860d21a6cdf60dfb1742c08d1c0d98837bceeb2ee3fe9c2dbbeee7d32b5",
            ),
            DbnetModelAsset(
                "mit_aot_fixed512.ncnn.bin",
                "https://github.com/joyeli/yakuyomi-engine/releases/download/models-v2/mit_aot_fixed512.ncnn.bin",
                11_366_088L,
                "a52db45eafc1dd2aa4ce9a339c711917fa98fefb31ce4506d4c95e8b5e3560b6",
            ),
        )
    }
}
