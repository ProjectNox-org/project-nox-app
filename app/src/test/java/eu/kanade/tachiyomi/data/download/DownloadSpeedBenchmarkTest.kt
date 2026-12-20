package eu.kanade.tachiyomi.data.download

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/**
 * Deterministic loopback download benchmark comparing the pre-Rodada-05.5 baseline
 * (parallelPageLimit=5, default Dispatcher 64/5, 8KB buffer, DEFLATED CBZ) against the
 * Rodada 05.5/05.6 pipeline (parallelPageLimit=8, Dispatcher 64/12, 64KB buffer, STORED CBZ)
 * on 24 realistic ~180KB pages with 25ms per-request latency and full CRC32 CBZ verification.
 */
class DownloadSpeedBenchmarkTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `loopback 24-page chapter download benchmark beats baseline with 100 percent CBZ integrity`() = runBlocking {
        val pageCount = 24
        val pageSize = 180 * 1024
        val rng = Random(42)
        val pages = List(pageCount) { idx ->
            ByteArray(pageSize).also {
                rng.nextBytes(it)
                it[0] = 0xFF.toByte()
                it[1] = 0xD8.toByte()
                it[2] = idx.toByte()
            }
        }
        val expectedCrcs = pages.map { bytes ->
            CRC32().apply { update(bytes) }.value
        }

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newFixedThreadPool(16)
        server.executor = executor
        server.createContext("/page/") { ex ->
            val idx = ex.requestURI.path.removePrefix("/page/").toIntOrNull() ?: 0
            val payload = pages[idx]
            Thread.sleep(25L) // Simulate realistic CDN RTT per page
            ex.responseHeaders.add("Content-Type", "image/jpeg")
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()
        val port = server.address.port

        try {
            // Warm up loopback socket pool
            val warmClient = OkHttpClient()
            warmClient.newCall(Request.Builder().url("http://127.0.0.1:$port/page/0").build()).execute().use { it.body.bytes() }

            suspend fun runPipeline(
                name: String,
                parallelPages: Int,
                maxRequestsPerHost: Int,
                bufferSize: Int,
                stored: Boolean,
            ): Long {
                val dispatcher = Dispatcher().apply {
                    maxRequests = 64
                    this.maxRequestsPerHost = maxRequestsPerHost
                }
                val client = OkHttpClient.Builder().dispatcher(dispatcher).build()
                val sem = Semaphore(parallelPages)
                val t0 = System.nanoTime()
                val downloaded = (0 until pageCount).map { idx ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val req = Request.Builder().url("http://127.0.0.1:$port/page/$idx").build()
                            client.newCall(req).execute().use { resp ->
                                assertEquals(200, resp.code)
                                val buf = ByteArray(bufferSize)
                                val baos = ByteArrayOutputStream(pageSize)
                                resp.body.byteStream().use { input ->
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        baos.write(buf, 0, n)
                                    }
                                }
                                idx to baos.toByteArray()
                            }
                        }
                    }
                }.awaitAll().sortedBy { it.first }

                val cbz = tempDir.resolve("$name.cbz").toFile()
                ZipOutputStream(BufferedOutputStream(FileOutputStream(cbz), bufferSize)).use { zos ->
                    if (stored) zos.setMethod(ZipOutputStream.STORED)
                    for ((idx, data) in downloaded) {
                        val entry = ZipEntry("${idx.toString().padStart(3, '0')}.jpg")
                        if (stored) {
                            entry.method = ZipEntry.STORED
                            entry.size = data.size.toLong()
                            entry.compressedSize = data.size.toLong()
                            entry.crc = CRC32().apply { update(data) }.value
                        }
                        zos.putNextEntry(entry)
                        zos.write(data)
                        zos.closeEntry()
                    }
                }
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

                // Verify 100% CBZ integrity (entry count + CRC32 + exact length)
                ZipFile(cbz).use { zf ->
                    assertEquals(pageCount, zf.size(), "$name CBZ entry count mismatch")
                    for (idx in 0 until pageCount) {
                        val entry = zf.getEntry("${idx.toString().padStart(3, '0')}.jpg")
                        val readBytes = zf.getInputStream(entry).use { it.readBytes() }
                        assertEquals(pages[idx].size, readBytes.size)
                        val actualCrc = CRC32().apply { update(readBytes) }.value
                        assertEquals(expectedCrcs[idx], actualCrc, "$name CRC mismatch on page $idx")
                    }
                }
                client.dispatcher.executorService.shutdown()
                return elapsedMs
            }

            val beforeMs = runPipeline("before_baseline", parallelPages = 5, maxRequestsPerHost = 5, bufferSize = 8 * 1024, stored = false)
            val afterMs = runPipeline("after_rodada056", parallelPages = 8, maxRequestsPerHost = 12, bufferSize = 64 * 1024, stored = true)
            val speedupPct = ((beforeMs - afterMs) * 100.0) / beforeMs.coerceAtLeast(1L)
            println("DOWNLOAD_BENCHMARK: before=${beforeMs}ms after=${afterMs}ms speedup=${"%.1f".format(speedupPct)}% pages=$pageCount totalMB=${"%.2f".format(pageCount * pageSize / (1024.0 * 1024.0))}")
            assertTrue(afterMs < beforeMs, "Expected optimized pipeline (${afterMs}ms) < baseline (${beforeMs}ms)")
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
