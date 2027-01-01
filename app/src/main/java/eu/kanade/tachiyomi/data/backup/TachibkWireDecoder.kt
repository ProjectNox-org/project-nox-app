package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupEntryMediaType
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergeGroup
import eu.kanade.tachiyomi.data.backup.models.BackupNovelPlugin
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupPrivateExtension
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import mihon.core.common.extensions.JsonObjectEmptyBytes
import okio.BufferedSource
import okio.buffer
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.merge.model.ContentType
import java.io.EOFException

/**
 * Lightweight aggregate summary extracted via streaming protobuf inspection without allocating
 * chapters, history entries, or embedded private extension APKs in memory.
 */
data class BackupInspectionSummary(
    val totalEntries: Int = 0,
    val categoriesCount: Int = 0,
    val sources: List<BackupSource> = emptyList(),
    val trackerIds: List<Int> = emptyList(),
    val preferencesCount: Int = 0,
    val sourcePreferencesCount: Int = 0,
    val extensionStoresCount: Int = 0,
    val privateExtensionsCount: Int = 0,
    val novelPluginsCount: Int = 0,
    val mergeGroupsCount: Int = 0,
    val compressedBytes: Long = -1L,
) {
    val hasAnyKnownData: Boolean
        get() = totalEntries > 0 ||
            categoriesCount > 0 ||
            sources.isNotEmpty() ||
            preferencesCount > 0 ||
            sourcePreferencesCount > 0 ||
            extensionStoresCount > 0 ||
            privateExtensionsCount > 0 ||
            novelPluginsCount > 0 ||
            mergeGroupsCount > 0
}

/**
 * Tolerant Protobuf wire-level decoder for Tachiyomi / Mihon / Sy / Aniyomi / Tadami `.tachibk`
 * backups. Handles:
 * - Native Tadami multi-media backups (f501 Animes, f502 AnimeCategories, f503 AnimeSources,
 *   f508 Novels, f510 NovelSources, plus non-destructive skip of f500/f505/f506/f600..f651/f20000).
 * - Wire-type drift on BackupManga f110 (Float fixed32 in Tadami vs String notes in Nox).
 * - Tadami UTF-8 JSON `memo` fields (f807 on entries, f14 on chapters/episodes) alongside
 *   Nox raw-byte `memo` fields (f112 on entries, f13 on chapters).
 */
internal class TachibkWireDecoder(
    private val proto: ProtoBuf,
) {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class SinglePreferenceEnvelope(
        @ProtoNumber(104) val prefs: List<BackupPreference> = emptyList(),
    )

    @Serializable
    private data class SingleSourcePreferenceEnvelope(
        @ProtoNumber(105) val prefs: List<BackupSourcePreferences> = emptyList(),
    )

    fun inspectStream(
        source: BufferedSource,
        compressedBytes: Long = -1L,
        onBytesConsumed: ((Long) -> Unit)? = null,
    ): BackupInspectionSummary {
        var totalEntries = 0
        var categoriesCount = 0
        val sources = ArrayList<BackupSource>(64)
        val trackerIds = LinkedHashSet<Int>(16)
        var preferencesCount = 0
        var sourcePreferencesCount = 0
        var extensionStoresCount = 0
        var privateExtensionsCount = 0
        var novelPluginsCount = 0
        var mergeGroupsCount = 0

        val stream = StreamWireReader(source, onBytesConsumed)
        while (!source.exhausted()) {
            val tag = stream.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x7L).toInt()
            if (wt != WT_LENGTH_DELIMITED) {
                stream.skipField(wt)
                continue
            }
            val len = stream.readLengthBounded(MAX_TOP_FIELD_BYTES)
            when (fn) {
                1, 501, 508 -> {
                    totalEntries++
                    val end = stream.bytesRead + len
                    while (stream.bytesRead < end) {
                        val subTag = stream.readVarint()
                        val subFn = (subTag ushr 3).toInt()
                        val subWt = (subTag and 0x7L).toInt()
                        if (subFn == 18 && subWt == WT_LENGTH_DELIMITED) {
                            val trackLen = stream.readLengthBounded(MAX_SUB_MSG_BYTES)
                            val trackEnd = stream.bytesRead + trackLen
                            while (stream.bytesRead < trackEnd) {
                                val tTag = stream.readVarint()
                                val tFn = (tTag ushr 3).toInt()
                                val tWt = (tTag and 0x7L).toInt()
                                if (tFn == 1 && tWt == WT_VARINT) {
                                    trackerIds.add(stream.readVarint().toInt())
                                } else {
                                    stream.skipField(tWt)
                                }
                            }
                            if (stream.bytesRead > trackEnd) {
                                throw IllegalStateException("Malformed BackupTracking length")
                            }
                        } else {
                            // Skip heavy chapters (f16), history (f104), memos, covers, etc.
                            stream.skipField(subWt)
                        }
                    }
                    if (stream.bytesRead > end) {
                        throw IllegalStateException("Malformed BackupManga length")
                    }
                }
                2, 502 -> {
                    categoriesCount++
                    stream.skipBytes(len)
                }
                101, 503, 510 -> {
                    if (len <= MAX_SOURCE_MSG_BYTES) {
                        val end = stream.bytesRead + len
                        var name = ""
                        var sourceId = 0L
                        while (stream.bytesRead < end) {
                            val sTag = stream.readVarint()
                            val sFn = (sTag ushr 3).toInt()
                            val sWt = (sTag and 0x7L).toInt()
                            when {
                                sFn == 1 && sWt == WT_LENGTH_DELIMITED -> {
                                    val strLen = stream.readLengthBounded(MAX_SOURCE_MSG_BYTES)
                                    name = stream.readUtf8(strLen)
                                }
                                sFn == 2 && sWt == WT_VARINT -> sourceId = stream.readVarint()
                                else -> stream.skipField(sWt)
                            }
                        }
                        if (stream.bytesRead > end) {
                            throw IllegalStateException("Malformed BackupSource length")
                        }
                        if (sourceId != 0L || name.isNotEmpty()) {
                            sources.add(BackupSource(name = name, sourceId = sourceId))
                        }
                    } else {
                        stream.skipBytes(len)
                    }
                }
                104 -> {
                    preferencesCount++
                    stream.skipBytes(len)
                }
                105 -> {
                    sourcePreferencesCount++
                    stream.skipBytes(len)
                }
                106 -> {
                    extensionStoresCount++
                    stream.skipBytes(len)
                }
                107 -> {
                    privateExtensionsCount++
                    stream.skipBytes(len)
                }
                108 -> {
                    novelPluginsCount++
                    stream.skipBytes(len)
                }
                109 -> {
                    mergeGroupsCount++
                    stream.skipBytes(len)
                }
                else -> stream.skipBytes(len)
            }
            stream.maybeReportProgress()
        }

        stream.flushProgress()
        val dedupedSources = sources
            .groupBy { it.sourceId }
            .map { (_, group) -> group.firstOrNull { it.name.isNotBlank() } ?: group.first() }

        return BackupInspectionSummary(
            totalEntries = totalEntries,
            categoriesCount = categoriesCount,
            sources = dedupedSources,
            trackerIds = trackerIds.toList(),
            preferencesCount = preferencesCount,
            sourcePreferencesCount = sourcePreferencesCount,
            extensionStoresCount = extensionStoresCount,
            privateExtensionsCount = privateExtensionsCount,
            novelPluginsCount = novelPluginsCount,
            mergeGroupsCount = mergeGroupsCount,
            compressedBytes = compressedBytes,
        )
    }

    private class StreamWireReader(
        private val src: BufferedSource,
        private val onBytesConsumed: ((Long) -> Unit)?,
    ) {
        var bytesRead: Long = 0L
            private set
        private var lastReported: Long = 0L

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (shift < 64) {
                val b = (src.readByte().toInt() and 0xFF)
                bytesRead++
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            throw IllegalStateException("Malformed protobuf varint")
        }

        fun readLengthBounded(maxBytes: Long): Long {
            val len = readVarint()
            if (len < 0L || len > maxBytes) {
                throw IllegalStateException("Invalid protobuf length $len")
            }
            return len
        }

        fun skipBytes(len: Long) {
            if (len > 0L) {
                src.skip(len)
                bytesRead += len
            }
        }

        fun readUtf8(len: Long): String {
            if (len <= 0L) return ""
            val str = src.readUtf8(len)
            bytesRead += len
            return str
        }

        fun skipField(wireType: Int) {
            when (wireType) {
                WT_VARINT -> readVarint()
                WT_FIXED64 -> skipBytes(8L)
                WT_LENGTH_DELIMITED -> skipBytes(readLengthBounded(MAX_TOP_FIELD_BYTES))
                WT_FIXED32 -> skipBytes(4L)
                else -> throw IllegalStateException("Unsupported protobuf wireType $wireType")
            }
        }

        fun maybeReportProgress() {
            val cb = onBytesConsumed ?: return
            if (bytesRead - lastReported >= PROGRESS_STEP_BYTES) {
                lastReported = bytesRead
                cb(bytesRead)
            }
        }

        fun flushProgress() {
            val cb = onBytesConsumed ?: return
            if (bytesRead != lastReported) {
                lastReported = bytesRead
                cb(bytesRead)
            }
        }
    }

    fun needsExtendedDecode(bytes: ByteArray): Boolean {
        val reader = WireReader(bytes)
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            if (fieldNumber in TADAMI_EXTENDED_TOP_FIELDS) {
                return true
            }
            if (fieldNumber == 1 && wireType == WT_LENGTH_DELIMITED) {
                val len = reader.readLengthBounded()
                val subEnd = reader.position + len
                if (scanMangaForDriftOrMemo(bytes, reader.position, subEnd)) {
                    return true
                }
                reader.position = subEnd
            } else {
                reader.skipField(wireType)
            }
        }
        return false
    }

    private fun scanMangaForDriftOrMemo(bytes: ByteArray, start: Int, end: Int): Boolean {
        val sub = WireReader(bytes, start, end)
        while (sub.hasRemaining()) {
            val tag = sub.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x7L).toInt()
            if (fn == 110 && wt != WT_LENGTH_DELIMITED) return true
            if (fn == 807 || fn in 800..806) return true
            if (fn == 16 && wt == WT_LENGTH_DELIMITED) {
                val cLen = sub.readLengthBounded()
                val cEnd = sub.position + cLen
                val ch = WireReader(bytes, sub.position, cEnd)
                while (ch.hasRemaining()) {
                    val cTag = ch.readVarint()
                    val cFn = (cTag ushr 3).toInt()
                    val cWt = (cTag and 0x7L).toInt()
                    if (cFn == 14) return true
                    ch.skipField(cWt)
                }
                sub.position = cEnd
            } else {
                sub.skipField(wt)
            }
        }
        return false
    }

    fun decode(bytes: ByteArray): Backup {
        val mangaEntries = mutableListOf<BackupManga>()
        val animeEntries = mutableListOf<BackupManga>()
        val novelEntries = mutableListOf<BackupManga>()

        val mangaCategories = mutableListOf<BackupCategory>()
        val animeCategories = mutableListOf<BackupCategory>()

        val sources = mutableListOf<BackupSource>()
        val preferences = mutableListOf<BackupPreference>()
        val sourcePreferences = mutableListOf<BackupSourcePreferences>()
        val extensionStores = mutableListOf<BackupExtensionStore>()
        val privateExtensions = mutableListOf<BackupPrivateExtension>()
        val novelPlugins = mutableListOf<BackupNovelPlugin>()
        val mergeGroups = mutableListOf<BackupMergeGroup>()
        val entryMediaTypes = mutableListOf<BackupEntryMediaType>()

        val reader = WireReader(bytes)
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x7L).toInt()
            if (wt != WT_LENGTH_DELIMITED) {
                reader.skipField(wt)
                continue
            }
            val payload = reader.readLengthPrefixedBytes()
            when (fn) {
                1 -> decodeMediaEntry(payload)?.let(mangaEntries::add)
                2 -> decodeCategory(payload)?.let(mangaCategories::add)
                101 -> decodeSource(payload)?.let(sources::add)
                104 -> {
                    val wrapped = wrapSingleField(104, payload)
                    runCatching { proto.decodeFromByteArray<SinglePreferenceEnvelope>(wrapped) }
                        .getOrNull()?.prefs?.let(preferences::addAll)
                }
                105 -> {
                    val wrapped = wrapSingleField(105, payload)
                    runCatching { proto.decodeFromByteArray<SingleSourcePreferenceEnvelope>(wrapped) }
                        .getOrNull()?.prefs?.let(sourcePreferences::addAll)
                }
                106 -> runCatching { proto.decodeFromByteArray<BackupExtensionStore>(payload) }
                    .getOrNull()?.let(extensionStores::add)
                107 -> runCatching { proto.decodeFromByteArray<BackupPrivateExtension>(payload) }
                    .getOrNull()?.let(privateExtensions::add)
                108 -> runCatching { proto.decodeFromByteArray<BackupNovelPlugin>(payload) }
                    .getOrNull()?.let(novelPlugins::add)
                109 -> runCatching { proto.decodeFromByteArray<BackupMergeGroup>(payload) }
                    .getOrNull()?.let(mergeGroups::add)
                110 -> runCatching { proto.decodeFromByteArray<BackupEntryMediaType>(payload) }
                    .getOrNull()?.let(entryMediaTypes::add)
                501 -> decodeMediaEntry(payload)?.let(animeEntries::add)
                502 -> decodeCategory(payload)?.let(animeCategories::add)
                503 -> decodeSource(payload)?.let(sources::add)
                508 -> decodeMediaEntry(payload)?.let(novelEntries::add)
                510 -> decodeSource(payload)?.let(sources::add)
                // Known Tadami/Aniyomi optional blocks safely ignored during Nox restore
                500, 505, 506 -> Unit
                in 600..699, 20000 -> Unit
                else -> Unit
            }
        }

        val normalizedMangaCategories = mangaCategories.map { cat ->
            val flags = if ((cat.flags and Category.MediaType.MANGA.mask) == 0L) {
                (cat.flags and Category.MediaType.MANGA.mask.inv()) or Category.MediaType.MANGA.flag
            } else {
                cat.flags
            }
            BackupCategory(
                name = cat.name,
                order = cat.order,
                id = cat.id,
                flags = flags,
            )
        }

        // Prevent order collisions between Manga categories (f2) and Anime categories (f502),
        // and stamp Nox Category.MediaType.ANIME flags so Anime categories render in the Anime tab.
        val animeOrderOffset = if (animeCategories.isNotEmpty()) {
            (normalizedMangaCategories.maxOfOrNull { it.order } ?: -1L) + 1000L
        } else {
            0L
        }
        val remappedAnimeCategories = animeCategories.map { cat ->
            BackupCategory(
                name = cat.name,
                order = cat.order + animeOrderOffset,
                id = cat.id,
                flags = (cat.flags and Category.MediaType.ANIME.mask.inv()) or Category.MediaType.ANIME.flag,
            )
        }
        val remappedAnimes = if (animeOrderOffset > 0L) {
            animeEntries.map { entry ->
                entry.categories = entry.categories.map { order -> order + animeOrderOffset }
                entry
            }
        } else {
            animeEntries
        }

        val combinedEntries = ArrayList<BackupManga>(
            mangaEntries.size + remappedAnimes.size + novelEntries.size,
        ).apply {
            addAll(mangaEntries)
            addAll(remappedAnimes)
            addAll(novelEntries)
        }

        val mediaTypeMap = LinkedHashMap<Pair<Long, String>, BackupEntryMediaType>()
        mangaEntries.forEach {
            mediaTypeMap.putIfAbsent(it.source to it.url, BackupEntryMediaType(it.source, it.url, ContentType.MANGA.id))
        }
        remappedAnimes.forEach {
            mediaTypeMap[it.source to it.url] = BackupEntryMediaType(it.source, it.url, ContentType.ANIME.id)
        }
        novelEntries.forEach {
            mediaTypeMap[it.source to it.url] = BackupEntryMediaType(it.source, it.url, ContentType.NOVEL.id)
        }
        entryMediaTypes.forEach { explicit ->
            mediaTypeMap[explicit.source to explicit.url] = explicit
        }

        val dedupedSources = sources
            .groupBy { it.sourceId }
            .map { (_, group) -> group.firstOrNull { it.name.isNotBlank() } ?: group.first() }

        return Backup(
            backupManga = combinedEntries,
            backupCategories = (normalizedMangaCategories + remappedAnimeCategories)
                .distinctBy { Triple(it.order, it.name, it.toCategory(0L).mediaType) },
            backupSources = dedupedSources,
            backupPreferences = preferences,
            backupSourcePreferences = sourcePreferences,
            backupExtensionStores = extensionStores,
            backupPrivateExtensions = privateExtensions,
            backupNovelPlugins = novelPlugins,
            backupMergeGroups = mergeGroups,
            backupEntryMediaTypes = mediaTypeMap.values.toList(),
        )
    }

    private fun decodeCategory(bytes: ByteArray): BackupCategory? {
        var name = ""
        var order = 0L
        var id = 0L
        var flags = 0L
        val r = WireReader(bytes)
        while (r.hasRemaining()) {
            val tag = r.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x7L).toInt()
            when {
                fn == 1 && wt == WT_LENGTH_DELIMITED -> name = r.readString()
                fn == 2 && wt == WT_VARINT -> order = r.readVarint()
                fn == 3 && wt == WT_VARINT -> id = r.readVarint()
                fn == 100 && wt == WT_VARINT -> flags = r.readVarint()
                else -> r.skipField(wt)
            }
        }
        if (name.isEmpty()) return null
        return BackupCategory(name = name, order = order, id = id, flags = flags)
    }

    private fun decodeSource(bytes: ByteArray): BackupSource? {
        var name = ""
        var sourceId = 0L
        val r = WireReader(bytes)
        while (r.hasRemaining()) {
            val tag = r.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x7L).toInt()
            when {
                fn == 1 && wt == WT_LENGTH_DELIMITED -> name = r.readString()
                fn == 2 && wt == WT_VARINT -> sourceId = r.readVarint()
                else -> r.skipField(wt)
            }
        }
        if (sourceId == 0L && name.isEmpty()) return null
        return BackupSource(name = name, sourceId = sourceId)
    }

    private fun decodeMediaEntry(bytes: ByteArray): BackupManga? {
        var source = 0L
        var url = ""
        var title = ""
        var artist: String? = null
        var author: String? = null
        var description: String? = null
        val genres = mutableListOf<String>()
        var status = 0
        var thumbnailUrl: String? = null
        var dateAdded = 0L
        var viewer = 0
        val chapters = mutableListOf<BackupChapter>()
        val categories = mutableListOf<Long>()
        val tracking = mutableListOf<BackupTracking>()
        var favorite = true
        var chapterFlags = 0
        var viewerFlags: Int? = null
        val history = mutableListOf<BackupHistory>()
        var updateStrategy = UpdateStrategy.ALWAYS_UPDATE
        var lastModifiedAt = 0L
        var favoriteModifiedAt: Long? = null
        val excludedScanlators = mutableListOf<String>()
        var version = 0L
        var notes = ""
        var initialized = false
        var noxMemoBytes: ByteArray? = null
        var tadamiMemoString: String? = null
        var customTitle: String? = null
        var customArtist: String? = null
        var customAuthor: String? = null
        var customDescription: String? = null
        val customGenres = mutableListOf<String>()
        var customStatus: Int? = null
        var customCover: String? = null

        val r = WireReader(bytes)
        while (r.hasRemaining()) {
            val tag = r.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x7L).toInt()
            when {
                fn == 1 && wt == WT_VARINT -> source = r.readVarint()
                fn == 2 && wt == WT_LENGTH_DELIMITED -> url = r.readString()
                fn == 3 && wt == WT_LENGTH_DELIMITED -> title = r.readString()
                fn == 4 && wt == WT_LENGTH_DELIMITED -> artist = r.readString()
                fn == 5 && wt == WT_LENGTH_DELIMITED -> author = r.readString()
                fn == 6 && wt == WT_LENGTH_DELIMITED -> description = r.readString()
                fn == 7 && wt == WT_LENGTH_DELIMITED -> genres.add(r.readString())
                fn == 8 && wt == WT_VARINT -> status = r.readVarint().toInt()
                fn == 9 && wt == WT_LENGTH_DELIMITED -> thumbnailUrl = r.readString()
                fn == 13 && wt == WT_VARINT -> dateAdded = r.readVarint()
                fn == 14 && wt == WT_VARINT -> viewer = r.readVarint().toInt()
                fn == 16 && wt == WT_LENGTH_DELIMITED -> decodeChapterOrEpisode(r.readLengthPrefixedBytes())?.let(chapters::add)
                fn == 17 && wt == WT_VARINT -> categories.add(r.readVarint())
                fn == 17 && wt == WT_LENGTH_DELIMITED -> r.readPackedVarints().forEach(categories::add)
                fn == 18 && wt == WT_LENGTH_DELIMITED -> runCatching {
                    proto.decodeFromByteArray<BackupTracking>(r.readLengthPrefixedBytes())
                }.getOrNull()?.let(tracking::add)
                fn == 100 && wt == WT_VARINT -> favorite = r.readVarint() != 0L
                fn == 101 && wt == WT_VARINT -> chapterFlags = r.readVarint().toInt()
                fn == 103 && wt == WT_VARINT -> viewerFlags = r.readVarint().toInt()
                fn == 104 && wt == WT_LENGTH_DELIMITED -> decodeHistory(r.readLengthPrefixedBytes())?.let(history::add)
                fn == 105 && wt == WT_VARINT -> updateStrategy = UpdateStrategy.entries.getOrElse(r.readVarint().toInt()) { UpdateStrategy.ALWAYS_UPDATE }
                fn == 106 && wt == WT_VARINT -> lastModifiedAt = r.readVarint()
                fn == 107 && wt == WT_VARINT -> favoriteModifiedAt = r.readVarint()
                fn == 108 && wt == WT_LENGTH_DELIMITED -> excludedScanlators.add(r.readString())
                fn == 109 && wt == WT_VARINT -> version = r.readVarint()
                // Nox stores notes: String (wt=2) on f110, whereas Tadami stores score/rating: Float (wt=5) on f110!
                fn == 110 && wt == WT_LENGTH_DELIMITED -> notes = r.readString()
                fn == 111 && wt == WT_VARINT -> initialized = r.readVarint() != 0L
                fn == 112 && wt == WT_LENGTH_DELIMITED -> noxMemoBytes = r.readLengthPrefixedBytes()
                fn == 800 && wt == WT_LENGTH_DELIMITED -> customTitle = r.readString()
                fn == 801 && wt == WT_LENGTH_DELIMITED -> customArtist = r.readString()
                fn == 802 && wt == WT_LENGTH_DELIMITED -> customAuthor = r.readString()
                fn == 803 && wt == WT_LENGTH_DELIMITED -> customDescription = r.readString()
                fn == 804 && wt == WT_LENGTH_DELIMITED -> customGenres.add(r.readString())
                fn == 805 && wt == WT_VARINT -> customStatus = r.readVarint().toInt()
                fn == 806 && wt == WT_LENGTH_DELIMITED -> customCover = r.readString()
                fn == 807 && wt == WT_LENGTH_DELIMITED -> tadamiMemoString = r.readString()
                else -> r.skipField(wt)
            }
        }

        if (url.isEmpty() && title.isEmpty() && customTitle.isNullOrEmpty()) return null
        val memoBytes = selectValidMemoBytes(noxMemoBytes, tadamiMemoString)

        return BackupManga(
            source = source,
            url = url,
            title = title.ifBlank { customTitle.orEmpty() },
            artist = artist?.ifBlank { null } ?: customArtist?.ifBlank { null },
            author = author?.ifBlank { null } ?: customAuthor?.ifBlank { null },
            description = description?.ifBlank { null } ?: customDescription?.ifBlank { null },
            genre = genres.ifEmpty { customGenres },
            status = if (status != 0) status else (customStatus ?: 0),
            thumbnailUrl = thumbnailUrl?.ifBlank { null } ?: customCover?.ifBlank { null },
            dateAdded = dateAdded,
            viewer = viewer,
            chapters = chapters,
            categories = categories,
            tracking = tracking,
            favorite = favorite,
            chapterFlags = chapterFlags,
            viewer_flags = viewerFlags,
            history = history,
            updateStrategy = updateStrategy,
            lastModifiedAt = lastModifiedAt,
            favoriteModifiedAt = favoriteModifiedAt,
            excludedScanlators = excludedScanlators,
            version = version,
            notes = notes,
            initialized = initialized,
            memo = memoBytes,
        )
    }

    private fun decodeChapterOrEpisode(bytes: ByteArray): BackupChapter? {
        var url = ""
        var name = ""
        var scanlator: String? = null
        var read = false
        var bookmark = false
        var lastPageRead = 0L
        var dateFetch = 0L
        var dateUpload = 0L
        var chapterNumber = 0F
        var sourceOrder = 0L
        var lastModifiedAt = 0L
        var version = 0L
        var noxMemoBytes: ByteArray? = null
        var tadamiMemoString: String? = null

        val r = WireReader(bytes)
        while (r.hasRemaining()) {
            val tag = r.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x7L).toInt()
            when {
                fn == 1 && wt == WT_LENGTH_DELIMITED -> url = r.readString()
                fn == 2 && wt == WT_LENGTH_DELIMITED -> name = r.readString()
                fn == 3 && wt == WT_LENGTH_DELIMITED -> scanlator = r.readString()
                fn == 4 && wt == WT_VARINT -> read = r.readVarint() != 0L
                fn == 5 && wt == WT_VARINT -> bookmark = r.readVarint() != 0L
                fn == 6 && wt == WT_VARINT -> lastPageRead = r.readVarint()
                fn == 7 && wt == WT_VARINT -> dateFetch = r.readVarint()
                fn == 8 && wt == WT_VARINT -> dateUpload = r.readVarint()
                fn == 9 && wt == WT_FIXED32 -> chapterNumber = java.lang.Float.intBitsToFloat(r.readFixed32())
                fn == 10 && wt == WT_VARINT -> sourceOrder = r.readVarint()
                fn == 11 && wt == WT_VARINT -> lastModifiedAt = r.readVarint()
                fn == 12 && wt == WT_VARINT -> version = r.readVarint()
                fn == 13 && wt == WT_LENGTH_DELIMITED -> noxMemoBytes = r.readLengthPrefixedBytes()
                fn == 14 && wt == WT_LENGTH_DELIMITED -> tadamiMemoString = r.readString()
                else -> r.skipField(wt)
            }
        }
        if (url.isEmpty()) return null
        return BackupChapter(
            url = url,
            name = name,
            scanlator = scanlator,
            read = read,
            bookmark = bookmark,
            lastPageRead = lastPageRead,
            dateFetch = dateFetch,
            dateUpload = dateUpload,
            chapterNumber = chapterNumber,
            sourceOrder = sourceOrder,
            lastModifiedAt = lastModifiedAt,
            version = version,
            memo = selectValidMemoBytes(noxMemoBytes, tadamiMemoString),
        )
    }

    private fun decodeHistory(bytes: ByteArray): BackupHistory? {
        var url = ""
        var lastRead = 0L
        var readDuration = 0L
        val r = WireReader(bytes)
        while (r.hasRemaining()) {
            val tag = r.readVarint()
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 0x7L).toInt()
            when {
                fn == 1 && wt == WT_LENGTH_DELIMITED -> url = r.readString()
                fn == 2 && wt == WT_VARINT -> lastRead = r.readVarint()
                fn == 3 && wt == WT_VARINT -> readDuration = r.readVarint()
                else -> r.skipField(wt)
            }
        }
        if (url.isEmpty()) return null
        return BackupHistory(url = url, lastRead = lastRead, readDuration = readDuration)
    }

    private fun selectValidMemoBytes(noxBytes: ByteArray?, tadamiJson: String?): ByteArray {
        val primary = noxBytes?.takeIf { isNonEmptyJsonObject(it) }
        if (primary != null) return primary
        val fallbackStr = tadamiJson?.trim()?.takeIf { it.startsWith("{") && it.endsWith("}") }
        if (fallbackStr != null) {
            val encoded = fallbackStr.encodeToByteArray()
            if (isNonEmptyJsonObject(encoded)) return encoded
        }
        return noxBytes?.takeIf { isValidJsonObject(it) } ?: JsonObjectEmptyBytes
    }

    private fun isValidJsonObject(bytes: ByteArray): Boolean = runCatching {
        json.decodeFromString<JsonObject>(bytes.decodeToString())
        true
    }.getOrDefault(false)

    private fun isNonEmptyJsonObject(bytes: ByteArray): Boolean = runCatching {
        json.decodeFromString<JsonObject>(bytes.decodeToString()).isNotEmpty()
    }.getOrDefault(false)

    private fun wrapSingleField(fieldNumber: Int, payload: ByteArray): ByteArray {
        val tag = (fieldNumber shl 3) or WT_LENGTH_DELIMITED
        val out = ByteArray(varintSize(tag) + varintSize(payload.size) + payload.size)
        var pos = writeVarint(out, 0, tag)
        pos = writeVarint(out, pos, payload.size)
        System.arraycopy(payload, 0, out, pos, payload.size)
        return out
    }

    private fun varintSize(value: Int): Int {
        var v = value
        var n = 1
        while ((v and 0x7F.inv()) != 0) {
            n++
            v = v ushr 7
        }
        return n
    }

    private fun writeVarint(out: ByteArray, offset: Int, value: Int): Int {
        var v = value
        var pos = offset
        while ((v and 0x7F.inv()) != 0) {
            out[pos++] = ((v and 0x7F) or 0x80).toByte()
            v = v ushr 7
        }
        out[pos++] = v.toByte()
        return pos
    }

    private class WireReader(
        private val buf: ByteArray,
        var position: Int = 0,
        private val limit: Int = buf.size,
    ) {
        fun hasRemaining(): Boolean = position < limit

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (shift < 64) {
                if (position >= limit) throw EOFException("Truncated protobuf varint")
                val b = buf[position++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            throw IllegalStateException("Malformed protobuf varint")
        }

        fun readFixed32(): Int {
            if (position + 4 > limit) throw EOFException("Truncated protobuf fixed32")
            val b0 = buf[position++].toInt() and 0xFF
            val b1 = buf[position++].toInt() and 0xFF
            val b2 = buf[position++].toInt() and 0xFF
            val b3 = buf[position++].toInt() and 0xFF
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        fun readLengthBounded(): Int {
            val lenLong = readVarint()
            if (lenLong < 0 || lenLong > (limit - position)) {
                throw IllegalStateException("Invalid protobuf length $lenLong")
            }
            return lenLong.toInt()
        }

        fun readLengthPrefixedBytes(): ByteArray {
            val len = readLengthBounded()
            val slice = buf.copyOfRange(position, position + len)
            position += len
            return slice
        }

        fun readString(): String {
            val len = readLengthBounded()
            val str = String(buf, position, len, Charsets.UTF_8)
            position += len
            return str
        }

        fun readPackedVarints(): List<Long> {
            val len = readLengthBounded()
            val end = position + len
            val out = mutableListOf<Long>()
            while (position < end) {
                out.add(readVarint())
            }
            return out
        }

        fun skipField(wireType: Int) {
            when (wireType) {
                WT_VARINT -> readVarint()
                WT_FIXED64 -> {
                    if (position + 8 > limit) throw EOFException("Truncated fixed64")
                    position += 8
                }
                WT_LENGTH_DELIMITED -> {
                    val len = readLengthBounded()
                    position += len
                }
                WT_FIXED32 -> {
                    if (position + 4 > limit) throw EOFException("Truncated fixed32")
                    position += 4
                }
                else -> throw IllegalStateException("Unsupported protobuf wireType $wireType")
            }
        }
    }

    companion object {
        private const val WT_VARINT = 0
        private const val WT_FIXED64 = 1
        private const val WT_LENGTH_DELIMITED = 2
        private const val WT_FIXED32 = 5

        private const val MAX_TOP_FIELD_BYTES = 128L * 1024L * 1024L
        private const val MAX_SUB_MSG_BYTES = 1024L * 1024L
        private const val MAX_SOURCE_MSG_BYTES = 8L * 1024L
        private const val PROGRESS_STEP_BYTES = 512L * 1024L

        private val TADAMI_EXTENDED_TOP_FIELDS = setOf(500, 501, 502, 503, 505, 506, 508, 510)
    }
}
