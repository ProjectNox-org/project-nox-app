package eu.kanade.tachiyomi.source

import android.content.SharedPreferences
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import rx.Observable
import uy.kohesive.injekt.api.get
import java.security.MessageDigest

/**
 * Wraps an [AnimeSource] whose KSP-generated [AnimeSource.id] collides with a homonymous
 * Manga/Novel source (e.g. `Tomato` Manga and `Tomato` Anime both using `3298973071492789784L`).
 *
 * The wrapper assigns the canonical negative anime ID (`rawId or Long.MIN_VALUE`) inside
 * `SourceManager` without changing the published extension's `sourceId`, `pkgName`, or
 * SharedPreferences key.
 */
internal fun wrapCollidingAnimeSource(source: AnimeSource, aliasedId: Long): AnimeSource {
    if (source.id == aliasedId) return source
    return when (source) {
        is AnimeHttpSource -> if (source is ConfigurableAnimeSource) {
            AliasedConfigurableAnimeHttpSource(source, aliasedId)
        } else {
            AliasedAnimeHttpSource(source, aliasedId)
        }
        else -> AliasedAnimeSource(source, aliasedId)
    }
}

private fun novelCollisionId(source: Source): Long {
    val key = "novel_collision:${source.id}:${source.lang}:${source.name}"
    val bytes = MessageDigest.getInstance("MD5").digest(key.toByteArray(Charsets.UTF_8))
    val h = (0..7).map { (bytes[it].toLong() and 0xffL) shl (8 * (7 - it)) }.reduce(Long::or)
    // Positive deterministic non-zero ID distinct from raw colliding manga ID.
    return (h and Long.MAX_VALUE).let { if (it == 0L || it == source.id) it xor 0x4E4F56454CL else it }
}

private class AliasedNovelSource(
    private val delegate: Source,
    override val id: Long,
) : Source by delegate, eu.kanade.tachiyomi.source.CatalogueSource, INovelSource {
    private val catalogueDelegate: eu.kanade.tachiyomi.source.CatalogueSource?
        get() = delegate as? eu.kanade.tachiyomi.source.CatalogueSource

    override val lang: String get() = delegate.lang
    override val supportsLatest: Boolean get() = catalogueDelegate?.supportsLatest ?: false

    override fun getFilterList(): eu.kanade.tachiyomi.source.model.FilterList =
        catalogueDelegate?.getFilterList() ?: eu.kanade.tachiyomi.source.model.FilterList()

    override suspend fun getPopularManga(page: Int): eu.kanade.tachiyomi.source.model.MangasPage =
        catalogueDelegate?.getPopularManga(page)
            ?: eu.kanade.tachiyomi.source.model.MangasPage(emptyList(), false)

    override suspend fun getLatestUpdates(page: Int): eu.kanade.tachiyomi.source.model.MangasPage =
        catalogueDelegate?.getLatestUpdates(page)
            ?: eu.kanade.tachiyomi.source.model.MangasPage(emptyList(), false)

    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: eu.kanade.tachiyomi.source.model.FilterList,
    ): eu.kanade.tachiyomi.source.model.MangasPage =
        catalogueDelegate?.getSearchManga(page, query, filters)
            ?: eu.kanade.tachiyomi.source.model.MangasPage(emptyList(), false)

    override fun fetchPopularManga(page: Int): Observable<eu.kanade.tachiyomi.source.model.MangasPage> =
        catalogueDelegate?.fetchPopularManga(page) ?: Observable.empty()

    override fun fetchLatestUpdates(page: Int): Observable<eu.kanade.tachiyomi.source.model.MangasPage> =
        catalogueDelegate?.fetchLatestUpdates(page) ?: Observable.empty()

    override fun fetchSearchManga(
        page: Int,
        query: String,
        filters: eu.kanade.tachiyomi.source.model.FilterList,
    ): Observable<eu.kanade.tachiyomi.source.model.MangasPage> =
        catalogueDelegate?.fetchSearchManga(page, query, filters) ?: Observable.empty()

    override fun toString(): String = delegate.toString()
}

internal data class ResolvedSourcesBundle(
    val sources: MutableMap<Long, Source>,
    val legacyAliases: Map<Long, Source>,
    val aliasedAnimeIds: Set<Long>,
    val aliasedNovelIds: Set<Long>,
)

internal fun resolveRegisteredSources(
    extensionsSources: List<Source>,
    novelSources: List<Source> = emptyList(),
    externalAnimeSources: List<Source> = emptyList(),
    initialSources: Map<Long, Source> = emptyMap(),
): ResolvedSourcesBundle {
    val result = HashMap<Long, Source>(initialSources)
    val legacyAliases = HashMap<Long, Source>()
    val aliasedAnimeIds = HashSet<Long>()
    val aliasedNovelIds = HashSet<Long>()

    // 1. Register non-anime extension sources (Manga) first so existing Manga IDs stay untouched.
    // R15 §11: Deduplicate identical (canonical name + lang + baseUrl) entries to prevent duplicate cards
    // (e.g. KuroMangas), while keeping the duplicate source.id resolvable via legacyAliases so library works
    // are never stranded across versionId bumps or duplicate mirrors.
    val seenMangaIds = HashSet<Long>()
    val seenMangaBySig = HashMap<String, Source>()
    extensionsSources
        .filterNot { it is AnimeSource }
        .forEach { source ->
            if (!seenMangaIds.add(source.id)) {
                return@forEach
            }
            val httpBase = (source as? eu.kanade.tachiyomi.source.online.HttpSource)?.baseUrl
                ?.trim()?.lowercase()?.trimEnd('/').orEmpty()
            val sig = if (httpBase.isNotEmpty()) {
                "${source.name.trim().lowercase()}|${source.lang.trim().lowercase()}|$httpBase"
            } else {
                ""
            }
            val existingBySig = if (sig.isNotEmpty()) seenMangaBySig[sig] else null
            if (existingBySig != null) {
                legacyAliases.putIfAbsent(source.id, existingBySig)
                return@forEach
            }
            if (sig.isNotEmpty()) {
                seenMangaBySig[sig] = source
            }
            result[source.id] = source
        }

    // 2. Register Anime sources (and external Streaming Anime sources); namespace any colliding ID.
    val allAnimeCandidates = extensionsSources.filterIsInstance<AnimeSource>() +
        externalAnimeSources.filterIsInstance<AnimeSource>()
    allAnimeCandidates.forEach { source ->
        val rawId = source.id
        val existing = result[rawId]
        if (existing != null && existing !is AnimeSource) {
            val effectiveId = AnimeHttpSource.toAnimeSourceId(rawId)
            result[effectiveId] = wrapCollidingAnimeSource(source, effectiveId)
            aliasedAnimeIds.add(effectiveId)
        } else {
            result[rawId] = source
            if (rawId < 0L) {
                val legacyPositive = AnimeHttpSource.toLegacyPositiveId(rawId)
                if (result[legacyPositive] == null) {
                    legacyAliases[legacyPositive] = source
                }
            }
        }
    }

    // 3. Register Light Novel sources; preserve existing Manga/Anime on any accidental ID collision.
    novelSources.forEach { source ->
        val existing = result[source.id]
        if (existing != null && existing !is INovelSource) {
            val effectiveId = novelCollisionId(source)
            result[effectiveId] = AliasedNovelSource(source, effectiveId)
            aliasedNovelIds.add(effectiveId)
        } else {
            result[source.id] = source
        }
    }

    return ResolvedSourcesBundle(
        sources = result,
        legacyAliases = legacyAliases,
        aliasedAnimeIds = aliasedAnimeIds,
        aliasedNovelIds = aliasedNovelIds,
    )
}

private class AliasedAnimeSource(
    private val delegate: AnimeSource,
    override val id: Long,
) : AnimeSource by delegate {
    override fun toString(): String = delegate.toString()
}

private open class AliasedAnimeHttpSource(
    protected val delegate: AnimeHttpSource,
    override val id: Long,
) : AnimeHttpSource() {

    override val name: String
        get() = delegate.name

    override val lang: String
        get() = delegate.lang

    override val baseUrl: String
        get() = delegate.baseUrl

    override val versionId: Int
        get() = delegate.versionId

    override val supportsLatest: Boolean
        get() = delegate.supportsLatest

    override val supportsRelatedAnimes: Boolean
        get() = delegate.supportsRelatedAnimes

    override val supportsRelatedMangas: Boolean
        get() = delegate.supportsRelatedMangas

    override val headers: Headers
        get() = delegate.headers

    override val client: OkHttpClient
        get() = delegate.client

    override fun toString(): String = delegate.toString()

    override fun getFilterList(): AnimeFilterList = delegate.getFilterList()

    override suspend fun getPopularAnime(page: Int): AnimesPage = delegate.getPopularAnime(page)

    override fun fetchPopularAnime(page: Int): Observable<AnimesPage> = delegate.fetchPopularAnime(page)

    override suspend fun getLatestUpdates(page: Int): AnimesPage = delegate.getLatestUpdates(page)

    override fun fetchLatestUpdates(page: Int): Observable<AnimesPage> = delegate.fetchLatestUpdates(page)

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage =
        delegate.getSearchAnime(page, query, filters)

    override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): Observable<AnimesPage> =
        delegate.fetchSearchAnime(page, query, filters)

    override suspend fun getAnimeDetails(anime: SAnime): SAnime = delegate.getAnimeDetails(anime)

    override fun fetchAnimeDetails(anime: SAnime): Observable<SAnime> = delegate.fetchAnimeDetails(anime)

    override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = delegate.getEpisodeList(anime)

    override fun fetchEpisodeList(anime: SAnime): Observable<List<SEpisode>> = delegate.fetchEpisodeList(anime)

    override suspend fun getSeasonList(anime: SAnime): List<SAnime> = delegate.getSeasonList(anime)

    override suspend fun getHosterList(episode: SEpisode): List<Hoster> = delegate.getHosterList(episode)

    override suspend fun getVideoList(hoster: Hoster): List<Video> = delegate.getVideoList(hoster)

    override suspend fun getVideoList(episode: SEpisode): List<Video> = delegate.getVideoList(episode)

    override fun fetchVideoList(episode: SEpisode): Observable<List<Video>> = delegate.fetchVideoList(episode)

    override suspend fun resolveVideo(video: Video): Video? = delegate.resolveVideo(video)

    override suspend fun getVideoUrl(video: Video): String = delegate.getVideoUrl(video)

    override fun fetchVideoUrl(video: Video): Observable<String> = delegate.fetchVideoUrl(video)

    override suspend fun getRelatedAnimeList(
        anime: SAnime,
        exceptionHandler: (Throwable) -> Unit,
        pushResults: suspend (relatedAnime: Pair<String, List<SAnime>>, completed: Boolean) -> Unit,
    ) = delegate.getRelatedAnimeList(anime, exceptionHandler, pushResults)

    override suspend fun fetchRelatedAnimeList(anime: SAnime): List<SAnime> = delegate.fetchRelatedAnimeList(anime)

    override fun getAnimeUrl(anime: SAnime): String = delegate.getAnimeUrl(anime)

    override fun getEpisodeUrl(episode: SEpisode): String = delegate.getEpisodeUrl(episode)

    override fun prepareNewEpisode(episode: SEpisode, anime: SAnime) = delegate.prepareNewEpisode(episode, anime)

    override fun List<Hoster>.sortHosters(): List<Hoster> = with(delegate) { sortHosters() }

    override fun List<Video>.sortVideos(): List<Video> = with(delegate) { sortVideos() }

    override fun popularAnimeRequest(page: Int): Request = throw UnsupportedOperationException()

    override fun popularAnimeParse(response: Response): AnimesPage = throw UnsupportedOperationException()

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request =
        throw UnsupportedOperationException()

    override fun searchAnimeParse(response: Response): AnimesPage = throw UnsupportedOperationException()

    override fun latestUpdatesRequest(page: Int): Request = throw UnsupportedOperationException()

    override fun latestUpdatesParse(response: Response): AnimesPage = throw UnsupportedOperationException()

    override fun animeDetailsRequest(anime: SAnime): Request = delegate.animeDetailsRequest(anime)

    override fun animeDetailsParse(response: Response): SAnime = throw UnsupportedOperationException()

    override fun episodeListRequest(anime: SAnime): Request = throw UnsupportedOperationException()

    override fun episodeListParse(response: Response): List<SEpisode> = throw UnsupportedOperationException()

    override fun episodeVideoParse(response: Response): SEpisode = throw UnsupportedOperationException()

    override fun seasonListParse(response: Response): List<SAnime> = throw UnsupportedOperationException()

    override fun hosterListParse(response: Response): List<Hoster> = throw UnsupportedOperationException()

    override fun videoListParse(response: Response, hoster: Hoster): List<Video> =
        throw UnsupportedOperationException()

    override fun videoListParse(response: Response): List<Video> = throw UnsupportedOperationException()

    override fun videoUrlParse(response: Response): String = throw UnsupportedOperationException()
}

private class AliasedConfigurableAnimeHttpSource(
    delegate: AnimeHttpSource,
    aliasedId: Long,
) : AliasedAnimeHttpSource(delegate, aliasedId), ConfigurableAnimeSource {
    private val configurable: ConfigurableAnimeSource = delegate as ConfigurableAnimeSource

    override fun getSourcePreferences(): SharedPreferences {
        // Isolate colliding Anime source preferences under the aliased negative ID so they
        // never overwrite the homonymous Manga source's `source_<rawId>.xml`.
        return uy.kohesive.injekt.Injekt.get<android.app.Application>()
            .getSharedPreferences("source_$id", android.content.Context.MODE_PRIVATE)
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) = configurable.setupPreferenceScreen(screen)
}
