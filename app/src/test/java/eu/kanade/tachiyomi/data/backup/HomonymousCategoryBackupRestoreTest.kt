package eu.kanade.tachiyomi.data.backup

import android.content.Context
import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.Category.MediaType
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/**
 * Integration tests for Issue #117 using a real SQLite 3 database driven through SQLDelight's
 * generated [Database.Schema], queries, triggers, and `libraryView`.
 */
class HomonymousCategoryBackupRestoreTest {

    /**
     * Lightweight real-SQLite [SqlDriver] backed by a persistent Python `sqlite3` worker so tests
     * execute the real SQLDelight schema, triggers, foreign keys, views, transactions, and file
     * reopen without adding a test-only Gradle dependency.
     */
    private class RealSqliteDriver(dbPath: String) : SqlDriver, Closeable {
        private val process = ProcessBuilder(
            "python3",
            "-u",
            "-c",
            PYTHON_SQLITE_WORKER,
            dbPath,
        )
            .redirectErrorStream(false)
            .start()

        private val stdin = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
        private val stdout = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))
        private val activeTx = ThreadLocal<Transacter.Transaction?>()

        private fun rpc(op: String, sql: String? = null, params: JSONArray? = null): JSONObject {
            val req = JSONObject().put("op", op)
            if (sql != null) req.put("sql", sql)
            if (params != null) req.put("params", params)
            synchronized(this) {
                stdin.write(req.toString())
                stdin.newLine()
                stdin.flush()
                val line = stdout.readLine()
                    ?: error("SQLite worker exited unexpectedly: ${process.errorStream.bufferedReader().readText()}")
                val resp = JSONObject(line)
                if (!resp.optBoolean("ok", false)) {
                    error("SQLite error for [$op] ${sql.orEmpty()}: ${resp.optString("error")}")
                }
                return resp
            }
        }

        private class BoundParams(size: Int) : SqlPreparedStatement {
            val array = JSONArray().apply {
                repeat(size) { put(JSONObject().put("t", "n")) }
            }

            override fun bindBytes(index: Int, bytes: ByteArray?) {
                val cell = if (bytes == null) {
                    JSONObject().put("t", "n")
                } else {
                    JSONObject().put("t", "b").put("v", Base64.getEncoder().encodeToString(bytes))
                }
                array.put(index, cell)
            }

            override fun bindLong(index: Int, long: Long?) {
                val cell = if (long == null) JSONObject().put("t", "n") else JSONObject().put("t", "i").put("v", long)
                array.put(index, cell)
            }

            override fun bindDouble(index: Int, double: Double?) {
                val cell = if (double == null) JSONObject().put("t", "n") else JSONObject().put("t", "f").put("v", double)
                array.put(index, cell)
            }

            override fun bindString(index: Int, string: String?) {
                val cell = if (string == null) JSONObject().put("t", "n") else JSONObject().put("t", "s").put("v", string)
                array.put(index, cell)
            }

            override fun bindBoolean(index: Int, boolean: Boolean?) {
                val cell = if (boolean == null) {
                    JSONObject().put("t", "n")
                } else {
                    JSONObject().put("t", "i").put("v", if (boolean) 1L else 0L)
                }
                array.put(index, cell)
            }
        }

        private class JsonCursor(private val rows: JSONArray) : SqlCursor {
            private var rowIndex = -1

            override fun next(): QueryResult<Boolean> {
                rowIndex += 1
                return QueryResult.Value(rowIndex < rows.length())
            }

            private fun cell(index: Int): JSONObject = rows.getJSONArray(rowIndex).getJSONObject(index)

            override fun getString(index: Int): String? {
                val c = cell(index)
                return when (c.getString("t")) {
                    "n" -> null
                    "b" -> Base64.getDecoder().decode(c.getString("v")).decodeToString()
                    else -> c.get("v").toString()
                }
            }

            override fun getLong(index: Int): Long? {
                val c = cell(index)
                return when (c.getString("t")) {
                    "n" -> null
                    "i" -> c.getLong("v")
                    "f" -> c.getDouble("v").toLong()
                    else -> c.getString("v").toLong()
                }
            }

            override fun getBytes(index: Int): ByteArray? {
                val c = cell(index)
                return when (c.getString("t")) {
                    "n" -> null
                    "b" -> Base64.getDecoder().decode(c.getString("v"))
                    "s" -> c.getString("v").encodeToByteArray()
                    else -> c.get("v").toString().encodeToByteArray()
                }
            }

            override fun getDouble(index: Int): Double? {
                val c = cell(index)
                return when (c.getString("t")) {
                    "n" -> null
                    "f" -> c.getDouble("v")
                    "i" -> c.getLong("v").toDouble()
                    else -> c.getString("v").toDouble()
                }
            }

            override fun getBoolean(index: Int): Boolean? = getLong(index)?.let { it != 0L }
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            val bound = BoundParams(parameters)
            binders?.invoke(bound)
            val resp = rpc("exec", sql, bound.array)
            return QueryResult.Value(resp.getLong("rowcount"))
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            val bound = BoundParams(parameters)
            binders?.invoke(bound)
            val resp = rpc("query", sql, bound.array)
            val cursor = JsonCursor(resp.getJSONArray("rows"))
            return mapper(cursor)
        }

        override fun newTransaction(): QueryResult<Transacter.Transaction> {
            val enclosing = activeTx.get()
            if (enclosing == null) {
                rpc("begin")
            }
            val tx = object : Transacter.Transaction() {
                override val enclosingTransaction: Transacter.Transaction? = enclosing
                override fun endTransaction(successful: Boolean): QueryResult<Unit> {
                    if (enclosing == null) {
                        rpc(if (successful) "commit" else "rollback")
                    }
                    activeTx.set(enclosing)
                    return QueryResult.Unit
                }
            }
            activeTx.set(tx)
            return QueryResult.Value(tx)
        }

        override fun currentTransaction(): Transacter.Transaction? = activeTx.get()

        override fun addListener(vararg queryKeys: String, listener: Query.Listener) = Unit
        override fun removeListener(vararg queryKeys: String, listener: Query.Listener) = Unit
        override fun notifyListeners(vararg queryKeys: String) = Unit

        override fun close() {
            runCatching { rpc("close") }
            runCatching { stdin.close() }
            runCatching { stdout.close() }
            process.waitFor()
        }
    }

    private class MutablePreferenceStore : PreferenceStore {
        private val backing = mutableMapOf<String, Any>()

        private class MapPreference<T>(
            private val backing: MutableMap<String, Any>,
            private val keyName: String,
            private val default: T,
        ) : Preference<T> {
            private val flow = MutableStateFlow(get())
            override fun key(): String = keyName
            @Suppress("UNCHECKED_CAST")
            override fun get(): T = (backing[keyName] as? T) ?: default
            override fun set(value: T) {
                backing[keyName] = value as Any
                flow.value = value
            }
            override fun isSet(): Boolean = backing.containsKey(keyName)
            override fun delete() {
                backing.remove(keyName)
                flow.value = default
            }
            override fun defaultValue(): T = default
            override fun changes(): Flow<T> = flow
            override fun stateIn(scope: kotlinx.coroutines.CoroutineScope): StateFlow<T> = flow.asStateFlow()
        }

        override fun getString(key: String, defaultValue: String): Preference<String> = MapPreference(backing, key, defaultValue)
        override fun getLong(key: String, defaultValue: Long): Preference<Long> = MapPreference(backing, key, defaultValue)
        override fun getInt(key: String, defaultValue: Int): Preference<Int> = MapPreference(backing, key, defaultValue)
        override fun getFloat(key: String, defaultValue: Float): Preference<Float> = MapPreference(backing, key, defaultValue)
        override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> = MapPreference(backing, key, defaultValue)
        override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> = MapPreference(backing, key, defaultValue)
        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ): Preference<T> = MapPreference(backing, key, defaultValue)
        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ): Preference<T> = MapPreference(backing, key, defaultValue)
        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ): Preference<Set<T>> = MapPreference(backing, key, defaultValue)
        override fun getAll(): Map<String, *> = backing.toMap()
    }

    private class TestEnv(val driver: RealSqliteDriver, val database: Database) : Closeable {
        val preferenceStore = MutablePreferenceStore()
        val libraryPreferences = LibraryPreferences(preferenceStore)
        val categoryRepo = CategoryRepositoryImpl(database)
        val mangaRepo = MangaRepositoryImpl(database)
        val chapterRepo = ChapterRepositoryImpl(database)
        val trackRepo = TrackRepositoryImpl(database)
        val getCategories = GetCategories(categoryRepo)
        val getMangaByUrlAndSourceId = GetMangaByUrlAndSourceId(mangaRepo)
        val getChaptersByMangaId = GetChaptersByMangaId(chapterRepo)
        val fetchInterval = FetchInterval(getChaptersByMangaId)
        val updateManga = UpdateManga(mangaRepo, fetchInterval)
        val getTracks = GetTracks(trackRepo)
        val insertTrack = InsertTrack(trackRepo)
        val categoriesRestorer = CategoriesRestorer(database, getCategories, libraryPreferences)
        val mangaRestorer = MangaRestorer(
            database = database,
            getCategories = getCategories,
            getMangaByUrlAndSourceId = getMangaByUrlAndSourceId,
            getChaptersByMangaId = getChaptersByMangaId,
            updateManga = updateManga,
            getTracks = getTracks,
            insertTrack = insertTrack,
            fetchInterval = fetchInterval,
            syncChapterProgressWithTrack = mockk(relaxed = true),
        )
        val preferenceRestorer = PreferenceRestorer(
            context = mockk<Context>(relaxed = true),
            getCategories = getCategories,
            preferenceStore = preferenceStore,
        )

        fun insertLocalCategory(name: String, order: Long, flags: Long): Category {
            runBlocking {
                database.categoriesQueries.insert(name, order, flags)
            }
            return runBlocking {
                getCategories.await().last { it.name == name && it.flags == flags }
            }
        }

        suspend fun groupedLibraryByCategory(): Map<Category, List<Long>> {
            assertFalse(libraryPreferences.singleListLibrary.get())
            val categories = getCategories.await()
            val libraryMangas = mangaRepo.getLibraryManga()
            val groupCache = mutableMapOf<Long, MutableList<Long>>()
            libraryMangas.forEach { lm ->
                lm.categories.forEach { catId ->
                    groupCache.getOrPut(catId) { mutableListOf() }.add(lm.id)
                }
            }
            val showSystem = libraryMangas.isEmpty() || libraryMangas.any { it.categories.contains(0L) }
            return categories
                .filter { showSystem || !it.isSystemCategory }
                .associateWith { groupCache[it.id]?.toList().orEmpty() }
        }

        override fun close() = driver.close()
    }

    private suspend fun openEnv(dbPath: String = ":memory:", createSchema: Boolean = true): TestEnv {
        val driver = RealSqliteDriver(dbPath)
        if (createSchema) {
            Database.Schema.create(driver).await()
        }
        val db = Database(
            driver = driver,
            historyAdapter = History.Adapter(last_readAdapter = DateColumnAdapter),
            mangasAdapter = Mangas.Adapter(
                genreAdapter = StringListColumnAdapter,
                update_strategyAdapter = UpdateStrategyColumnAdapter,
                memoAdapter = MemoColumnAdapter,
            ),
            chaptersAdapter = Chapters.Adapter(memoAdapter = MemoColumnAdapter),
        )
        return TestEnv(driver, db)
    }

    private fun backupManga(
        source: Long = 100L,
        url: String = "/manga/one",
        title: String = "Manga One",
        categories: List<Long> = emptyList(),
        favorite: Boolean = true,
    ) = BackupManga(
        source = source,
        url = url,
        title = title,
        categories = categories,
        favorite = favorite,
    )

    @Test
    fun `01 existing Manga category is reused without duplicating`() = runBlocking {
        openEnv().use { env ->
            val existing = env.insertLocalCategory("Lendo", order = 0L, flags = MediaType.MANGA.flag)
            val backupCats = listOf(BackupCategory(name = "Lendo", order = 5L, id = 99L, flags = MediaType.MANGA.flag))
            val manga = backupManga(categories = listOf(5L))

            env.categoriesRestorer(backupCats)
            env.mangaRestorer.restore(manga, backupCats)

            val allLendo = env.getCategories.await().filter { it.name == "Lendo" }
            assertEquals(1, allLendo.size)
            assertEquals(existing.id, allLendo.single().id)
            val restored = env.getMangaByUrlAndSourceId.await(manga.url, manga.source)!!
            assertEquals(listOf(existing.id), env.getCategories.await(restored.id).map { it.id })
        }
    }

    @Test
    fun `02 non-existent Manga category is created`() = runBlocking {
        openEnv().use { env ->
            val backupCats = listOf(BackupCategory(name = "Novos", order = 0L, id = 10L, flags = MediaType.MANGA.flag))
            val manga = backupManga(categories = listOf(0L))

            env.categoriesRestorer(backupCats)
            env.mangaRestorer.restore(manga, backupCats)

            val created = env.getCategories.await().single { it.name == "Novos" }
            assertEquals(MediaType.MANGA, created.mediaType)
            val restored = env.getMangaByUrlAndSourceId.await(manga.url, manga.source)!!
            assertEquals(listOf(created.id), env.getCategories.await(restored.id).map { it.id })
        }
    }

    @Test
    fun `03 homonymous Anime category creates separate Manga category and preserves Anime intact`() = runBlocking {
        openEnv().use { env ->
            val animeCat = env.insertLocalCategory("Concluídos", order = 0L, flags = MediaType.ANIME.flag)
            val backupCats = listOf(BackupCategory(name = "Concluídos", order = 1L, id = 50L, flags = MediaType.MANGA.flag))
            val manga = backupManga(url = "/manga/done", title = "Done Manga", categories = listOf(1L))

            env.categoriesRestorer(backupCats)
            env.mangaRestorer.restore(manga, backupCats)

            val matching = env.getCategories.await().filter { it.name == "Concluídos" }
            assertEquals(2, matching.size)
            val mangaCat = matching.single { it.mediaType == MediaType.MANGA }
            val preservedAnime = matching.single { it.mediaType == MediaType.ANIME }
            assertEquals(animeCat.id, preservedAnime.id)
            assertNotEquals(animeCat.id, mangaCat.id)

            val grouped = env.groupedLibraryByCategory()
            val restored = env.getMangaByUrlAndSourceId.await(manga.url, manga.source)!!
            assertEquals(listOf(restored.id), grouped[mangaCat])
            assertTrue(grouped[preservedAnime].orEmpty().isEmpty())
        }
    }

    @Test
    fun `04 homonymous Novel category creates separate Manga category and preserves Novel intact`() = runBlocking {
        openEnv().use { env ->
            val novelCat = env.insertLocalCategory("Concluídos", order = 0L, flags = MediaType.NOVEL.flag)
            val backupCats = listOf(BackupCategory(name = "Concluídos", order = 2L, id = 60L, flags = MediaType.MANGA.flag))
            val manga = backupManga(url = "/manga/novel-clash", title = "Novel Clash", categories = listOf(2L))

            env.categoriesRestorer(backupCats)
            env.mangaRestorer.restore(manga, backupCats)

            val matching = env.getCategories.await().filter { it.name == "Concluídos" }
            assertEquals(2, matching.size)
            val mangaCat = matching.single { it.mediaType == MediaType.MANGA }
            val preservedNovel = matching.single { it.mediaType == MediaType.NOVEL }
            assertEquals(novelCat.id, preservedNovel.id)
            val restored = env.getMangaByUrlAndSourceId.await(manga.url, manga.source)!!
            assertEquals(listOf(mangaCat.id), env.getCategories.await(restored.id).map { it.id })
        }
    }

    @Test
    fun `05 multiple homonymous categories across Manga Anime Novel and Streaming coexist`() = runBlocking {
        openEnv().use { env ->
            val backupCats = listOf(
                BackupCategory("Favoritos", order = 0L, id = 1L, flags = MediaType.MANGA.flag),
                BackupCategory("Favoritos", order = 1L, id = 2L, flags = MediaType.ANIME.flag),
                BackupCategory("Favoritos", order = 2L, id = 3L, flags = MediaType.NOVEL.flag),
                BackupCategory("Favoritos", order = 3L, id = 4L, flags = MediaType.STREAMING.flag),
            )
            env.categoriesRestorer(backupCats)

            val restoredCats = env.getCategories.await().filter { it.name == "Favoritos" }
            assertEquals(4, restoredCats.size)
            assertEquals(
                setOf(MediaType.MANGA, MediaType.ANIME, MediaType.NOVEL, MediaType.STREAMING),
                restoredCats.map { it.mediaType }.toSet(),
            )

            val m = backupManga(source = 1L, url = "/m", title = "M", categories = listOf(0L))
            val a = backupManga(source = 2L, url = "/a", title = "A", categories = listOf(1L))
            val n = backupManga(source = 3L, url = "/n", title = "N", categories = listOf(2L))
            val s = backupManga(source = 4L, url = "/s", title = "S", categories = listOf(3L))
            listOf(m, a, n, s).forEach { env.mangaRestorer.restore(it, backupCats) }

            val catByType = restoredCats.associateBy { it.mediaType }
            assertEquals(listOf(catByType[MediaType.MANGA]!!.id), env.getCategories.await(env.getMangaByUrlAndSourceId.await("/m", 1L)!!.id).map { it.id })
            assertEquals(listOf(catByType[MediaType.ANIME]!!.id), env.getCategories.await(env.getMangaByUrlAndSourceId.await("/a", 2L)!!.id).map { it.id })
            assertEquals(listOf(catByType[MediaType.NOVEL]!!.id), env.getCategories.await(env.getMangaByUrlAndSourceId.await("/n", 3L)!!.id).map { it.id })
            assertEquals(listOf(catByType[MediaType.STREAMING]!!.id), env.getCategories.await(env.getMangaByUrlAndSourceId.await("/s", 4L)!!.id).map { it.id })
        }
    }

    @Test
    fun `06 legacy backup with flags zero resolves as Manga without colliding with Anime or Novel`() = runBlocking {
        openEnv().use { env ->
            val animeCat = env.insertLocalCategory("Concluídos", order = 0L, flags = MediaType.ANIME.flag)
            val novelCat = env.insertLocalCategory("Concluídos", order = 1L, flags = MediaType.NOVEL.flag)
            val legacyBackupCats = listOf(BackupCategory(name = "Concluídos", order = 0L, id = 12L, flags = 0L))
            val manga = backupManga(url = "/manga/legacy", title = "Legacy Manga", categories = listOf(0L))

            env.categoriesRestorer(legacyBackupCats)
            env.mangaRestorer.restore(manga, legacyBackupCats)

            val allSameName = env.getCategories.await().filter { it.name == "Concluídos" }
            assertEquals(3, allSameName.size)
            val mangaCat = allSameName.single { it.mediaType == MediaType.MANGA }
            assertNotEquals(animeCat.id, mangaCat.id)
            assertNotEquals(novelCat.id, mangaCat.id)

            val restored = env.getMangaByUrlAndSourceId.await(manga.url, manga.source)!!
            assertEquals(listOf(mangaCat.id), env.getCategories.await(restored.id).map { it.id })
        }
    }

    @Test
    fun `07 backup without categories preserves existing local links`() = runBlocking {
        openEnv().use { env ->
            val localCat = env.insertLocalCategory("Minha Lista", order = 0L, flags = MediaType.MANGA.flag)
            val initial = backupManga(url = "/manga/keep", title = "Keep Me", categories = listOf(0L))
            env.mangaRestorer.restore(initial, listOf(BackupCategory("Minha Lista", order = 0L, flags = MediaType.MANGA.flag)))

            val mangaId = env.getMangaByUrlAndSourceId.await(initial.url, initial.source)!!.id
            assertEquals(listOf(localCat.id), env.getCategories.await(mangaId).map { it.id })

            // Restore backup carrying no category list at all
            val noCatBackupManga = backupManga(url = "/manga/keep", title = "Keep Me", categories = listOf(999L))
            env.mangaRestorer.restore(noCatBackupManga, emptyList())

            assertEquals(listOf(localCat.id), env.getCategories.await(mangaId).map { it.id })
        }
    }

    @Test
    fun `08 restore with options categories false preserves existing local links`() = runBlocking {
        openEnv().use { env ->
            val localCat = env.insertLocalCategory("Local", order = 0L, flags = MediaType.MANGA.flag)
            env.mangaRestorer.restore(
                backupManga(url = "/manga/opt-off", title = "Opt Off", categories = listOf(0L)),
                listOf(BackupCategory("Local", order = 0L, flags = MediaType.MANGA.flag)),
            )
            val mangaId = env.getMangaByUrlAndSourceId.await("/manga/opt-off", 100L)!!.id
            assertEquals(listOf(localCat.id), env.getCategories.await(mangaId).map { it.id })

            val backupRestorer = BackupRestorer(
                context = mockk<Context>(relaxed = true),
                notifier = mockk(relaxed = true),
                isSync = false,
                database = env.database,
                categoriesRestorer = env.categoriesRestorer,
                preferenceRestorer = env.preferenceRestorer,
                extensionStoreRestorer = mockk(relaxed = true),
                mangaRestorer = env.mangaRestorer,
                mergeGroupRepository = mockk(relaxed = true),
                getMangaByUrlAndSourceId = env.getMangaByUrlAndSourceId,
                entryMediaTypeRepository = mockk(relaxed = true),
            )

            val backup = Backup(
                backupManga = listOf(backupManga(url = "/manga/opt-off", title = "Opt Off", categories = listOf(7L))),
                backupCategories = listOf(BackupCategory("Nova Remota", order = 7L, flags = MediaType.MANGA.flag)),
            )
            backupRestorer.restore(
                backup,
                RestoreOptions(
                    libraryEntries = true,
                    categories = false,
                    appSettings = false,
                    extensionStores = false,
                    sourceSettings = false,
                ),
            )

            assertTrue(env.getCategories.await().none { it.name == "Nova Remota" })
            assertEquals(listOf(localCat.id), env.getCategories.await(mangaId).map { it.id })
        }
    }

    @Test
    fun `09 favorites are preserved during restore`() = runBlocking {
        openEnv().use { env ->
            env.insertLocalCategory("Concluídos", order = 0L, flags = MediaType.ANIME.flag)
            val cat = listOf(BackupCategory("Concluídos", order = 0L, flags = MediaType.MANGA.flag))
            env.categoriesRestorer(cat)
            env.mangaRestorer.restore(backupManga(url = "/manga/fav", title = "Fav Manga", favorite = true, categories = listOf(0L)), cat)

            // Re-restoring with favorite=false must not unfavorite an existing local favorite
            env.mangaRestorer.restore(backupManga(url = "/manga/fav", title = "Fav Manga", favorite = false, categories = listOf(0L)), cat)

            val restored = env.getMangaByUrlAndSourceId.await("/manga/fav", 100L)!!
            assertTrue(restored.favorite)
            assertEquals(1, env.mangaRepo.getLibraryManga().size)
        }
    }

    @Test
    fun `10 valid links preserved without duplications including duplicate backup categories and entries`() = runBlocking {
        openEnv().use { env ->
            val duplicateBackupCats = listOf(
                BackupCategory("Concluídos", order = 0L, id = 1L, flags = MediaType.MANGA.flag),
                BackupCategory("Concluídos", order = 1L, id = 2L, flags = MediaType.MANGA.flag),
                BackupCategory("Concluídos", order = 2L, id = 3L, flags = 0L),
            )
            env.categoriesRestorer(duplicateBackupCats)
            val mangaCats = env.getCategories.await().filter { it.name == "Concluídos" }
            assertEquals(1, mangaCats.size)

            val manga = backupManga(url = "/manga/dedupe", title = "Dedupe", categories = listOf(0L, 0L, 1L, 2L))
            env.mangaRestorer.restore(manga, duplicateBackupCats)
            env.mangaRestorer.restore(manga, duplicateBackupCats)

            val mangaId = env.getMangaByUrlAndSourceId.await("/manga/dedupe", 100L)!!.id
            val linkedIds = env.getCategories.await(mangaId).map { it.id }
            assertEquals(listOf(mangaCats.single().id), linkedIds)
        }
    }

    @Test
    fun `11 restored Manga is visible in grouped library when singleListLibrary is false`() = runBlocking {
        openEnv().use { env ->
            env.libraryPreferences.singleListLibrary.set(false)
            val animeCat = env.insertLocalCategory("Concluídos", order = 0L, flags = MediaType.ANIME.flag)
            val backupCats = listOf(BackupCategory("Concluídos", order = 1L, flags = MediaType.MANGA.flag))
            env.categoriesRestorer(backupCats)
            env.mangaRestorer.restore(backupManga(url = "/manga/grouped", title = "Grouped", categories = listOf(1L)), backupCats)

            val mangaCat = env.getCategories.await().single { it.name == "Concluídos" && it.mediaType == MediaType.MANGA }
            val mangaId = env.getMangaByUrlAndSourceId.await("/manga/grouped", 100L)!!.id
            val grouped = env.groupedLibraryByCategory()
            assertEquals(listOf(mangaId), grouped[mangaCat])
            assertTrue(grouped[animeCat].orEmpty().isEmpty())
            assertFalse(grouped.keys.any { it.isSystemCategory })
        }
    }

    @Test
    fun `12 homonymous categories and links persist across SQLite file reopen`() = runBlocking {
        val tempDir: Path = Files.createTempDirectory("nox-issue117-")
        val dbFile = tempDir.resolve("tachiyomi.db").toString()
        try {
            val expectedMangaCatId: Long
            val expectedAnimeCatId: Long
            val expectedMangaId: Long

            openEnv(dbPath = dbFile, createSchema = true).use { env ->
                expectedAnimeCatId = env.insertLocalCategory("Concluídos", order = 0L, flags = MediaType.ANIME.flag).id
                val backupCats = listOf(BackupCategory("Concluídos", order = 2L, flags = MediaType.MANGA.flag))
                env.categoriesRestorer(backupCats)
                env.mangaRestorer.restore(backupManga(url = "/manga/persist", title = "Persist", categories = listOf(2L)), backupCats)

                expectedMangaCatId = env.getCategories.await().single { it.name == "Concluídos" && it.mediaType == MediaType.MANGA }.id
                expectedMangaId = env.getMangaByUrlAndSourceId.await("/manga/persist", 100L)!!.id
            }

            openEnv(dbPath = dbFile, createSchema = false).use { reopened ->
                val cats = reopened.getCategories.await().filter { it.name == "Concluídos" }
                assertEquals(2, cats.size)
                assertEquals(expectedAnimeCatId, cats.single { it.mediaType == MediaType.ANIME }.id)
                assertEquals(expectedMangaCatId, cats.single { it.mediaType == MediaType.MANGA }.id)

                val manga = reopened.getMangaByUrlAndSourceId.await("/manga/persist", 100L)!!
                assertEquals(expectedMangaId, manga.id)
                assertTrue(manga.favorite)
                assertEquals(listOf(expectedMangaCatId), reopened.getCategories.await(manga.id).map { it.id })
                val grouped = reopened.groupedLibraryByCategory()
                assertEquals(listOf(expectedMangaId), grouped[cats.single { it.mediaType == MediaType.MANGA }])
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `13 PreferenceRestorer resolves homonymous categories by name and mediaType`() = runBlocking {
        openEnv().use { env ->
            val animeCat = env.insertLocalCategory("Concluídos", order = 0L, flags = MediaType.ANIME.flag)
            val mangaCat = env.insertLocalCategory("Concluídos", order = 1L, flags = MediaType.MANGA.flag)
            val novelCat = env.insertLocalCategory("Concluídos", order = 2L, flags = MediaType.NOVEL.flag)

            val backupCats = listOf(
                BackupCategory("Concluídos", order = 0L, id = 10L, flags = MediaType.ANIME.flag),
                BackupCategory("Concluídos", order = 1L, id = 20L, flags = MediaType.MANGA.flag),
                BackupCategory("Concluídos", order = 2L, id = 30L, flags = MediaType.NOVEL.flag),
            )
            val prefs = listOf(
                BackupPreference(LibraryPreferences.DEFAULT_CATEGORY_PREF_KEY, IntPreferenceValue(20)),
                BackupPreference("library_update_categories", StringSetPreferenceValue(setOf("10", "30"))),
                BackupPreference(
                    DownloadPreferences.categoryPreferenceKeys.first(),
                    StringSetPreferenceValue(setOf("20")),
                ),
            )

            env.preferenceRestorer.restoreApp(prefs, backupCats, scheduleJobs = false)

            assertEquals(mangaCat.id.toInt(), env.preferenceStore.getInt(LibraryPreferences.DEFAULT_CATEGORY_PREF_KEY, -1).get())
            assertEquals(
                setOf(animeCat.id.toString(), novelCat.id.toString()),
                env.preferenceStore.getStringSet("library_update_categories", emptySet()).get(),
            )
            assertEquals(
                setOf(mangaCat.id.toString()),
                env.preferenceStore.getStringSet(DownloadPreferences.categoryPreferenceKeys.first(), emptySet()).get(),
            )
        }
    }

    @Test
    fun `14 TachibkWireDecoder preserves explicit mediaType flags on field 2 and distincts by mediaType`() {
        fun pbBytes(block: PbWriter.() -> Unit): ByteArray = PbWriter().apply(block).toByteArray()

        val payload = pbBytes {
            writeBytes(
                2,
                pbBytes {
                    writeString(1, "Concluídos")
                    writeVarint(2, 1L)
                    writeVarint(3, 10L)
                    writeVarint(100, 0L)
                },
            )
            writeBytes(
                2,
                pbBytes {
                    writeString(1, "Concluídos")
                    writeVarint(2, 1L)
                    writeVarint(3, 20L)
                    writeVarint(100, MediaType.ANIME.flag)
                },
            )
            writeBytes(
                2,
                pbBytes {
                    writeString(1, "Concluídos")
                    writeVarint(2, 1L)
                    writeVarint(3, 30L)
                    writeVarint(100, MediaType.NOVEL.flag)
                },
            )
            writeBytes(
                2,
                pbBytes {
                    writeString(1, "Concluídos")
                    writeVarint(2, 1L)
                    writeVarint(3, 40L)
                    writeVarint(100, MediaType.STREAMING.flag)
                },
            )
        }

        val backup = TachibkWireDecoder(ProtoBuf).decode(payload)
        assertEquals(4, backup.backupCategories.size)
        assertEquals(
            setOf(MediaType.MANGA, MediaType.ANIME, MediaType.NOVEL, MediaType.STREAMING),
            backup.backupCategories.map { it.toCategory(0L).mediaType }.toSet(),
        )
    }

    private class PbWriter {
        private val out = ByteArrayOutputStream()
        fun writeVarint(field: Int, value: Long) {
            writeRawVarint(((field shl 3) or 0).toLong())
            writeRawVarint(value)
        }
        fun writeString(field: Int, s: String) = writeBytes(field, s.toByteArray(Charsets.UTF_8))
        fun writeBytes(field: Int, bytes: ByteArray) {
            writeRawVarint(((field shl 3) or 2).toLong())
            writeRawVarint(bytes.size.toLong())
            out.write(bytes)
        }
        private fun writeRawVarint(value: Long) {
            var v = value
            while ((v and 0x7FL.inv()) != 0L) {
                out.write(((v and 0x7FL) or 0x80L).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
        }
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    companion object {
        private val PYTHON_SQLITE_WORKER = """
            import base64, json, sqlite3, sys
            conn = sqlite3.connect(sys.argv[1], isolation_level=None)
            conn.execute("PRAGMA foreign_keys = ON;")

            def decode_param(p):
                t = p["t"]
                if t == "n": return None
                if t == "i": return int(p["v"])
                if t == "f": return float(p["v"])
                if t == "s": return str(p["v"])
                if t == "b": return base64.b64decode(p["v"])
                raise ValueError("unknown param type: " + str(t))

            def encode_val(v):
                if v is None: return {"t": "n"}
                if isinstance(v, bool): return {"t": "i", "v": 1 if v else 0}
                if isinstance(v, int): return {"t": "i", "v": v}
                if isinstance(v, float): return {"t": "f", "v": v}
                if isinstance(v, bytes): return {"t": "b", "v": base64.b64encode(v).decode("ascii")}
                if isinstance(v, memoryview): return {"t": "b", "v": base64.b64encode(bytes(v)).decode("ascii")}
                return {"t": "s", "v": str(v)}

            for line in sys.stdin:
                line = line.strip()
                if not line:
                    continue
                req = json.loads(line)
                op = req["op"]
                try:
                    if op == "exec":
                        params = [decode_param(p) for p in req.get("params", [])]
                        cur = conn.execute(req["sql"], params)
                        rc = cur.rowcount if cur.rowcount is not None and cur.rowcount >= 0 else 0
                        print(json.dumps({"ok": True, "rowcount": rc}), flush=True)
                    elif op == "query":
                        params = [decode_param(p) for p in req.get("params", [])]
                        cur = conn.execute(req["sql"], params)
                        rows = [[encode_val(v) for v in row] for row in cur.fetchall()]
                        print(json.dumps({"ok": True, "rows": rows}), flush=True)
                    elif op == "begin":
                        conn.execute("BEGIN")
                        print(json.dumps({"ok": True}), flush=True)
                    elif op == "commit":
                        conn.execute("COMMIT")
                        print(json.dumps({"ok": True}), flush=True)
                    elif op == "rollback":
                        conn.execute("ROLLBACK")
                        print(json.dumps({"ok": True}), flush=True)
                    elif op == "close":
                        conn.close()
                        print(json.dumps({"ok": True}), flush=True)
                        break
                    else:
                        print(json.dumps({"ok": False, "error": "unknown op"}), flush=True)
                except Exception as e:
                    print(json.dumps({"ok": False, "error": str(e)}), flush=True)
        """.trimIndent()
    }
}
