package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.source.local.io.PdfCoverHelper
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import tachiyomi.i18n.doc_error_encrypted_pdf
import tachiyomi.i18n.pdf_error_corrupt
import tachiyomi.i18n.pdf_error_empty
import tachiyomi.i18n.pdf_error_invalid
import tachiyomi.i18n.pdf_error_open
import tachiyomi.i18n.pdf_error_read_stream
import tachiyomi.i18n.pdf_error_too_large

/**
 * Thread-safe, on-demand `android.graphics.pdf.PdfRenderer` session.
 *
 * `PdfRenderer` requires single-page exclusive access and a seekable file descriptor;
 * this wrapper enforces sequential page rendering via [renderMutex], detects password
 * protection / invalid headers early, caps bitmap dimensions to prevent OOM, and deletes
 * any stream-fallback temp file on [close].
 */
class PdfDocumentSession private constructor(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    private val tempCacheFile: File?,
) : Closeable {

    private val renderMutex = Mutex()
    private val closed = AtomicBoolean(false)

    val pageCount: Int
        get() = if (closed.get()) 0 else renderer.pageCount

    suspend fun renderBitmap(pageIndex: Int, maxSidePx: Int = DEFAULT_MAX_SIDE_PX): Bitmap {
        return renderMutex.withLock {
            check(!closed.get()) { "PDF session is already closed" }
            require(pageIndex in 0 until renderer.pageCount) { "Invalid PDF page index $pageIndex" }

            renderer.openPage(pageIndex).use { page ->
                val srcW = page.width.coerceAtLeast(1)
                val srcH = page.height.coerceAtLeast(1)
                val desiredScale = 2.0f
                val maxCapScale = maxSidePx.toFloat() / maxOf(srcW, srcH)
                val scale = minOf(desiredScale, maxCapScale).coerceAtLeast(0.15f)
                val dstW = (srcW * scale).toInt().coerceAtLeast(1)
                val dstH = (srcH * scale).toInt().coerceAtLeast(1)

                val bitmap = createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
                try {
                    Canvas(bitmap).drawColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                } catch (t: Throwable) {
                    bitmap.recycle()
                    throw t
                }
            }
        }
    }

    fun renderPngBytesBlocking(pageIndex: Int, maxSidePx: Int = DEFAULT_MAX_SIDE_PX): ByteArray {
        return runBlocking {
            val bitmap = renderBitmap(pageIndex, maxSidePx)
            try {
                ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    out.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runBlocking {
            renderMutex.withLock {
                runCatching { renderer.close() }
                runCatching { pfd.close() }
                tempCacheFile?.delete()
            }
        }
    }

    companion object {
        private const val DEFAULT_MAX_SIDE_PX = 2048
        private const val MAX_STREAM_CACHE_BYTES = 512L * 1024L * 1024L

        fun open(context: Context, uri: Uri): PdfDocumentSession {
            val resolver = context.contentResolver
            val headerOk = resolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(5)
                val read = input.read(buf)
                read == 5 && PdfCoverHelper.isValidPdfHeader(buf)
            } ?: throw IOException(context.stringResource(MR.strings.pdf_error_open))

            if (!headerOk) {
                throw IllegalArgumentException(context.stringResource(MR.strings.pdf_error_invalid))
            }

            // Try direct seekable FD first
            val directPfd = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull()
            if (directPfd != null) {
                try {
                    val renderer = PdfRenderer(directPfd)
                    if (renderer.pageCount <= 0) {
                        renderer.close()
                        directPfd.close()
                        throw IllegalArgumentException(context.stringResource(MR.strings.pdf_error_empty))
                    }
                    return PdfDocumentSession(directPfd, renderer, null)
                } catch (sec: SecurityException) {
                    runCatching { directPfd.close() }
                    throw SecurityException(context.stringResource(MR.strings.doc_error_encrypted_pdf), sec)
                } catch (_: Throwable) {
                    runCatching { directPfd.close() }
                    // Fall through to bounded temp file for non-seekable providers
                }
            }

            val cacheDir = File(context.cacheDir, "pdf_render_cache").apply { mkdirs() }
            val tempFile = File(cacheDir, "${UUID.randomUUID()}.pdf")
            try {
                resolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            total += read
                            if (total > MAX_STREAM_CACHE_BYTES) {
                                throw IOException(context.stringResource(MR.strings.pdf_error_too_large))
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                } ?: throw IOException(context.stringResource(MR.strings.pdf_error_read_stream))

                val filePfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = try {
                    PdfRenderer(filePfd)
                } catch (sec: SecurityException) {
                    runCatching { filePfd.close() }
                    throw SecurityException(context.stringResource(MR.strings.doc_error_encrypted_pdf), sec)
                } catch (t: Throwable) {
                    runCatching { filePfd.close() }
                    throw IllegalArgumentException(context.stringResource(MR.strings.pdf_error_corrupt), t)
                }
                if (renderer.pageCount <= 0) {
                    renderer.close()
                    filePfd.close()
                    throw IllegalArgumentException(context.stringResource(MR.strings.pdf_error_empty))
                }
                return PdfDocumentSession(filePfd, renderer, tempFile)
            } catch (t: Throwable) {
                tempFile.delete()
                throw t
            }
        }
    }
}
