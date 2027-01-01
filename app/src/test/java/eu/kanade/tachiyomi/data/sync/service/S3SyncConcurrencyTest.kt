package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression suite for Issue #110: S3SyncService must use conditional PUTs (If-None-Match: * on
 * first create, If-Match: <etag> on update), include conditional headers in AWS SigV4 SignedHeaders,
 * retry with re-pull + re-merge on HTTP 412/409, and never fall back to unconditional PUT.
 */
class S3SyncConcurrencyTest {

    private val proto = ProtoBuf

    @Test
    fun `first create sends If-None-Match star signed in SigV4`() {
        val observedIfNoneMatch = mutableListOf<String?>()
        val observedAuth = mutableListOf<String?>()
        var stored: ByteArray? = null
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when (req.method) {
                "GET" -> resp(req, 404, ByteArray(0))
                "PUT" -> {
                    observedIfNoneMatch.add(req.header("If-None-Match"))
                    observedAuth.add(req.header("Authorization"))
                    stored = Buffer().also { req.body!!.writeTo(it) }.readByteArray()
                    resp(req, 200, ByteArray(0), etag = "\"v1\"")
                }
                else -> error("unexpected method ${req.method}")
            }
        }.build()

        runBlocking { S3SyncService(prefs(), client, proto).doSync(backup("a")) }

        assertEquals(listOf("*"), observedIfNoneMatch)
        assertTrue(observedAuth.single()!!.contains("if-none-match"), "SigV4 must sign if-none-match")
        assertNotNull(stored)
    }

    @Test
    fun `update sends If-Match quoted etag signed in SigV4`() {
        val observedIfMatch = mutableListOf<String?>()
        val observedAuth = mutableListOf<String?>()
        val initial = proto.encodeToByteArray(Backup.serializer(), backup("remote"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when (req.method) {
                "GET" -> resp(req, 200, initial, etag = "\"etag-42\"")
                "PUT" -> {
                    observedIfMatch.add(req.header("If-Match"))
                    observedAuth.add(req.header("Authorization"))
                    resp(req, 200, ByteArray(0), etag = "\"etag-43\"")
                }
                else -> error("unexpected method ${req.method}")
            }
        }.build()

        runBlocking { S3SyncService(prefs(), client, proto).doSync(backup("local")) }

        assertEquals(listOf("\"etag-42\""), observedIfMatch)
        assertTrue(observedAuth.single()!!.contains("if-match"), "SigV4 must sign if-match")
    }

    @Test
    fun `concurrent writer 412 and 409 trigger repull merge and retry without losing data`() {
        val putCalls = AtomicInteger(0)
        var remoteBytes = proto.encodeToByteArray(Backup.serializer(), backup("base"))
        var remoteEtag = "\"v1\""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when (req.method) {
                "GET" -> resp(req, 200, remoteBytes, etag = remoteEtag)
                "PUT" -> {
                    val call = putCalls.incrementAndGet()
                    assertNotNull(req.header("If-Match"), "Never send unconditional PUT on conflict retry")
                    if (call == 1) {
                        // Another writer committed "peer-y" before our PUT landed.
                        remoteBytes = proto.encodeToByteArray(Backup.serializer(), backup("base", "peer-y"))
                        remoteEtag = "\"v2\""
                        resp(req, 412, ByteArray(0), etag = remoteEtag)
                    } else if (call == 2) {
                        // Second concurrent write answered 409 with "peer-z".
                        remoteBytes = proto.encodeToByteArray(Backup.serializer(), backup("base", "peer-y", "peer-z"))
                        remoteEtag = "\"v3\""
                        resp(req, 409, ByteArray(0), etag = remoteEtag)
                    } else {
                        assertEquals("\"v3\"", req.header("If-Match"))
                        remoteBytes = Buffer().also { req.body!!.writeTo(it) }.readByteArray()
                        remoteEtag = "\"v4\""
                        resp(req, 200, ByteArray(0), etag = remoteEtag)
                    }
                }
                else -> error("unexpected method ${req.method}")
            }
        }.build()

        runBlocking { S3SyncService(prefs(), client, proto).doSync(backup("local-x")) }

        assertEquals(3, putCalls.get())
        val finalUrls = proto.decodeFromByteArray(Backup.serializer(), remoteBytes).backupManga.map { it.url }.toSet()
        assertEquals(setOf("base", "peer-y", "peer-z", "local-x"), finalUrls)
    }

    @Test
    fun `persistent 412 conflict aborts after 4 attempts and never sends unconditional PUT`() {
        val putCalls = AtomicInteger(0)
        val remoteBytes = proto.encodeToByteArray(Backup.serializer(), backup("base"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when (req.method) {
                "GET" -> resp(req, 200, remoteBytes, etag = "\"v1\"")
                "PUT" -> {
                    putCalls.incrementAndGet()
                    assertEquals("\"v1\"", req.header("If-Match"))
                    resp(req, 412, ByteArray(0), etag = "\"v2\"")
                }
                else -> error("unexpected method ${req.method}")
            }
        }.build()

        assertThrows(S3ConflictException::class.java) {
            runBlocking { S3SyncService(prefs(), client, proto).doSync(backup("local")) }
        }
        assertEquals(4, putCalls.get())
    }

    @Test
    fun `zero byte remote object is replaced with If-Match`() {
        var stored = ByteArray(0)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when (req.method) {
                "GET" -> resp(req, 200, stored, etag = "\"empty\"")
                "PUT" -> if (req.header("If-None-Match") == "*") {
                    resp(req, 412, ByteArray(0)) // the object exists
                } else {
                    assertEquals("\"empty\"", req.header("If-Match"))
                    stored = Buffer().also { req.body!!.writeTo(it) }.readByteArray()
                    resp(req, 200, ByteArray(0), etag = "\"v1\"")
                }
                else -> error("unexpected method ${req.method}")
            }
        }.build()

        runBlocking { S3SyncService(prefs(), client, proto).doSync(backup("a")) }

        assertTrue(stored.isNotEmpty())
    }

    private fun backup(vararg urls: String) =
        Backup(backupManga = urls.map { BackupManga(source = 1L, url = it) })

    private fun resp(request: okhttp3.Request, code: Int, body: ByteArray, etag: String? = null): Response {
        val b = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .body(body.toResponseBody())
        if (etag != null) b.header("ETag", etag)
        return b.build()
    }

    private fun prefs() = SyncPreferences(MapStore()).also {
        it.s3Endpoint().set("http://localhost:9")
        it.s3Bucket().set("bucket")
        it.s3AccessKey().set("ak")
        it.s3SecretKey().set("sk")
    }

    private class MapStore(
        private val base: PreferenceStore = InMemoryPreferenceStore(),
    ) : PreferenceStore by base {
        private val data = mutableMapOf<String, Any>()
        private fun <T : Any> pref(key: String, default: T) = object : Preference<T> {
            override fun key() = key

            @Suppress("UNCHECKED_CAST")
            override fun get(): T = data[key] as T? ?: default
            override fun set(value: T) { data[key] = value }
            override fun isSet() = data.containsKey(key)
            override fun delete() { data.remove(key) }
            override fun defaultValue() = default
            override fun changes() = kotlinx.coroutines.flow.flowOf(get())
            override fun stateIn(scope: kotlinx.coroutines.CoroutineScope) =
                kotlinx.coroutines.flow.MutableStateFlow(get())
        }
        override fun getString(key: String, defaultValue: String) = pref(key, defaultValue)
        override fun getInt(key: String, defaultValue: Int) = pref(key, defaultValue)
        override fun getLong(key: String, defaultValue: Long) = pref(key, defaultValue)
        override fun getBoolean(key: String, defaultValue: Boolean) = pref(key, defaultValue)
    }
}
