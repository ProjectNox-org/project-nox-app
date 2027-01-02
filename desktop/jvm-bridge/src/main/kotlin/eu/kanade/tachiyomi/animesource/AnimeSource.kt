package eu.kanade.tachiyomi.animesource

import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import rx.Observable

interface AnimeSource {
    val id: Long
    val name: String
    val lang: String get() = ""

    suspend fun getAnimeDetails(anime: SAnime): SAnime = throw NotImplementedError("getAnimeDetails")
    suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = throw NotImplementedError("getEpisodeList")
    suspend fun getSeasonList(anime: SAnime): List<SAnime> = emptyList()
    suspend fun getHosterList(episode: SEpisode): List<Hoster> = throw IllegalStateException("Not used")
    suspend fun getVideoList(hoster: Hoster): List<Video> = throw IllegalStateException("Not used")
    suspend fun getVideoList(episode: SEpisode): List<Video> = throw NotImplementedError("getVideoList")
    suspend fun getRelatedAnimeList(anime: SAnime): List<SAnime> = emptyList()

    @Deprecated("Use suspend getAnimeDetails")
    fun fetchAnimeDetails(anime: SAnime): Observable<SAnime> = Observable.empty()
    @Deprecated("Use suspend getEpisodeList")
    fun fetchEpisodeList(anime: SAnime): Observable<List<SEpisode>> = Observable.empty()
    @Deprecated("Use suspend getVideoList")
    fun fetchVideoList(episode: SEpisode): Observable<List<Video>> = Observable.empty()
}

interface AnimeCatalogueSource : AnimeSource {
    override val lang: String
    val supportsLatest: Boolean

    fun fetchPopularAnime(page: Int): Observable<AnimesPage>
    fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): Observable<AnimesPage>
    fun fetchLatestUpdates(page: Int): Observable<AnimesPage>
    fun getFilterList(): AnimeFilterList

    suspend fun getPopularAnime(page: Int): AnimesPage =
        fetchPopularAnime(page).toBlocking().first()
    suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage =
        fetchSearchAnime(page, query, filters).toBlocking().first()
    suspend fun getLatestUpdates(page: Int): AnimesPage =
        fetchLatestUpdates(page).toBlocking().first()
}

interface AnimeSourceFactory {
    fun createSources(): List<AnimeSource>
}

interface ConfigurableAnimeSource : AnimeSource {
    fun getSourcePreferences(): android.content.SharedPreferences {
        val app = uy.kohesive.injekt.InjektRegistry.get<android.app.Application>(android.app.Application::class.java)
        val canonicalName = "source_$id"
        val legacyName = "anime_source_$id"
        val canonical = app.getSharedPreferences(canonicalName, 0)
        // One-time transparent migration from legacy Desktop `anime_source_$id` prefs into Aniyomi-standard `source_$id`.
        if (canonical.all.isEmpty()) {
            val legacy = app.getSharedPreferences(legacyName, 0)
            val legacyAll = legacy.all
            if (legacyAll.isNotEmpty()) {
                val ed = canonical.edit()
                for ((k, v) in legacyAll) {
                    when (v) {
                        is String -> ed.putString(k, v)
                        is Int -> ed.putInt(k, v)
                        is Long -> ed.putLong(k, v)
                        is Float -> ed.putFloat(k, v)
                        is Boolean -> ed.putBoolean(k, v)
                        is Set<*> -> ed.putStringSet(k, v.filterNotNull().map { it.toString() }.toSet())
                    }
                }
                ed.commit()
            }
        }
        return canonical
    }

    fun setupPreferenceScreen(screen: PreferenceScreen)
}

interface UnmeteredSource
