@file:JvmName("MainAPIKt")
package com.lagradost.cloudstream3

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.module.kotlin.KotlinModule
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.serialization.json.Json
import java.util.EnumSet

/**
 * Clean-room CloudStream 3 runtime contract shim (Issue #92 + Adendo 12) for Project Nox Desktop.
 * Implements the minimal binary ABI referenced by real plugins without copying GPL-3.0 code.
 */
val mapper: JsonMapper = JsonMapper.builder()
    .addModule(KotlinModule.Builder().build())
    .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    .build()

val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }

enum class TvType {
    Movie, Anime, TvSeries, Cartoon, AnimeMovie, OVA, AsianDrama, Documentary,
    Live, Audio, AudioBook, Podcast, CustomMedia, NSFW, Others
}

enum class DubStatus(val id: Int) {
    None(-1),
    Subbed(1),
    Dubbed(2),
}

enum class ShowStatus {
    Completed,
    Ongoing,
}

enum class SearchQuality {
    Cam,
    CamRip,
    HdCam,
    Telesync,
    WorkPrint,
    Telecine,
    HQ,
    HD,
    HDR,
    BlueRay,
    BluRay,
    DVD,
    SD,
    FourK,
    UHD,
    WebRip,
    WebDl,
    Rip,
    Unknown,
}

data class Score(val value: Double) {
    companion object {
        fun from10(v: Double?): Score? = v?.let { Score(it) }
        fun from10(v: Float?): Score? = v?.let { Score(it.toDouble()) }
        fun from10(v: Int?): Score? = v?.let { Score(it.toDouble()) }
        fun from10(v: String?): Score? = v?.toDoubleOrNull()?.let { Score(it) }
    }
}

enum class ActorRole {
    Main,
    Supporting,
    Background,
}

data class Actor(
    val name: String,
    val image: String? = null,
)

data class ActorData(
    val actor: Actor,
    val role: ActorRole? = null,
    val roleString: String? = null,
    val voiceActor: Actor? = null,
)

class ErrorLoadingException(message: String? = null) : RuntimeException(message)

data class MainPageData(
    val name: String,
    val data: String,
    val horizontalImages: Boolean = false,
)

data class MainPageRequest(
    val name: String,
    val data: String,
    val horizontalImages: Boolean = false,
)

fun mainPageOf(vararg elements: Pair<String, String>): List<MainPageData> =
    elements.map { (data, name) -> MainPageData(name = name, data = data) }

interface SearchResponse {
    val name: String
    val url: String
    val apiName: String
    var type: TvType?
    var posterUrl: String?
    var posterHeaders: Map<String, String>?
}

data class BasicSearchResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override var type: TvType? = TvType.Anime,
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
) : SearchResponse

data class MovieSearchResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override var type: TvType? = TvType.Movie,
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
    var year: Int? = null,
    var score: Score? = null,
    var quality: SearchQuality? = null,
) : SearchResponse

data class TvSeriesSearchResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override var type: TvType? = TvType.TvSeries,
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
    var year: Int? = null,
    var score: Score? = null,
    var quality: SearchQuality? = null,
    var episodes: Int? = null,
) : SearchResponse

data class LiveSearchResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override var type: TvType? = TvType.Live,
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
    var lang: String? = null,
    var quality: SearchQuality? = null,
) : SearchResponse

data class AnimeSearchResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override var type: TvType? = TvType.Anime,
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
    var year: Int? = null,
    var score: Score? = null,
    var quality: SearchQuality? = null,
    var dubStatus: EnumSet<DubStatus>? = null,
    var episodes: MutableMap<DubStatus, Int> = mutableMapOf(),
    var otherName: String? = null,
) : SearchResponse

data class HomePageList(
    val name: String,
    val list: List<SearchResponse>,
    val isHorizontalImages: Boolean = false,
)

data class HomePageResponse(
    val items: List<HomePageList>,
    val hasNext: Boolean = false,
)

data class SearchResponseList(
    val items: List<SearchResponse>,
    val hasNext: Boolean = false,
)

data class Episode(
    var data: String,
    var name: String? = null,
    var season: Int? = null,
    var episode: Int? = null,
    var posterUrl: String? = null,
    var runTime: Int? = null,
    var description: String? = null,
    var date: Long? = null,
    var score: Score? = null,
) {
    fun addDate(date: String?, format: String = "yyyy-MM-dd") {
        // Optional metadata hook.
    }
}

data class SettingsJson(
    var enableAdult: Boolean = false,
)

data class SeasonData(
    val season: Int,
    val name: String? = null,
    val displaySeason: Int? = null,
)

interface LoadResponse {
    val name: String
    val url: String
    val apiName: String
    val type: TvType
    var posterUrl: String?
    var posterHeaders: Map<String, String>?
    var plot: String?
    var year: Int?
    var tags: List<String>?
    var score: Score?
    var duration: Int?
    var actors: List<ActorData>?
    var recommendations: List<SearchResponse>?
    var rating: Int?
        get() = score?.let { kotlin.math.round(it.value * 1000.0).toInt() }
        set(value) {
            score = value?.let { Score.from10(if (it > 10) it / 1000.0 else it.toDouble()) }
        }

    companion object {
        fun LoadResponse.addActorNames(names: List<String>?) {
            if (names.isNullOrEmpty()) return
            this.actors = names.map { ActorData(actor = Actor(it)) }
        }
        fun LoadResponse.addActors(actors: List<*>?) {
            if (actors.isNullOrEmpty()) return
            this.actors = actors.mapNotNull { item ->
                when (item) {
                    is ActorData -> item
                    is Actor -> ActorData(actor = item)
                    is String -> ActorData(actor = Actor(item))
                    else -> null
                }
            }
        }
        fun LoadResponse.addActorsOnly(actors: List<Actor>?) {
            if (actors.isNullOrEmpty()) return
            this.actors = actors.map { ActorData(actor = it) }
        }
        suspend fun LoadResponse.addTrailer(
            trailerUrl: String?,
            referer: String? = null,
            addRaw: Boolean = false,
        ) {
            // Tracked metadata hook; no-op in minimal bridge shim.
        }
        fun LoadResponse.addMalId(id: Int?) {
            // Tracked metadata hook; no-op in minimal bridge shim.
        }
        fun LoadResponse.addAniListId(id: Int?) {
            // Tracked metadata hook; no-op in minimal bridge shim.
        }
        fun LoadResponse.addImdbId(id: String?) {
            // Tracked metadata hook; no-op in minimal bridge shim.
        }
        fun LoadResponse.addTMDbId(id: String?) {
            // Tracked metadata hook; no-op in minimal bridge shim.
        }
        fun LoadResponse.addKitsuId(id: String?) {
            // Tracked metadata hook; no-op in minimal bridge shim.
        }
    }
}

data class TvSeriesLoadResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override val type: TvType = TvType.TvSeries,
    var episodes: List<Episode> = emptyList(),
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
    override var plot: String? = null,
    override var year: Int? = null,
    override var tags: List<String>? = null,
    override var score: Score? = null,
    override var duration: Int? = null,
    override var actors: List<ActorData>? = null,
    override var recommendations: List<SearchResponse>? = null,
) : LoadResponse {
    var backgroundPosterUrl: String? = null
    var logoUrl: String? = null
    var showStatus: ShowStatus? = null
    var contentRating: String? = null
    var seasonNames: List<SeasonData>? = null
}

data class MovieLoadResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override val type: TvType = TvType.Movie,
    var dataUrl: String,
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
    override var plot: String? = null,
    override var year: Int? = null,
    override var tags: List<String>? = null,
    override var score: Score? = null,
    override var duration: Int? = null,
    override var actors: List<ActorData>? = null,
    override var recommendations: List<SearchResponse>? = null,
) : LoadResponse {
    var backgroundPosterUrl: String? = null
    var logoUrl: String? = null
    var contentRating: String? = null
    var comingSoon: Boolean = false
}

data class LiveStreamLoadResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override val type: TvType = TvType.Live,
    var dataUrl: String,
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
    override var plot: String? = null,
    override var year: Int? = null,
    override var tags: List<String>? = null,
    override var score: Score? = null,
    override var duration: Int? = null,
    override var actors: List<ActorData>? = null,
    override var recommendations: List<SearchResponse>? = null,
) : LoadResponse {
    var backgroundPosterUrl: String? = null
    var logoUrl: String? = null
}

data class AnimeLoadResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override val type: TvType = TvType.Anime,
    var episodes: MutableMap<DubStatus, List<Episode>> = mutableMapOf(),
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
    var backgroundPosterUrl: String? = null,
    override var plot: String? = null,
    override var year: Int? = null,
    override var tags: List<String>? = null,
    override var score: Score? = null,
    override var duration: Int? = null,
    override var actors: List<ActorData>? = null,
    override var recommendations: List<SearchResponse>? = null,
    var showStatus: ShowStatus? = null,
    var logoUrl: String? = null,
    var contentRating: String? = null,
    var japName: String? = null,
    var engName: String? = null,
) : LoadResponse

data class SubtitleFile(
    val lang: String,
    val url: String,
    var headers: Map<String, String>? = null,
)

abstract class MainAPI {
    companion object {
        var overrideData: Map<String, String>? = null
        var settingsForProvider: SettingsJson = SettingsJson()
    }

    open var mainUrl: String = ""
    open var name: String = ""
    open var lang: String = "pt-br"
    open var hasMainPage: Boolean = false
    open var supportedTypes: Set<TvType> = setOf(TvType.Anime)
    open val mainPage: List<MainPageData> = emptyList()

    open suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? = null

    open suspend fun search(query: String): List<SearchResponse>? = emptyList()

    open suspend fun search(query: String, page: Int): SearchResponseList? =
        search(query)?.toNewSearchResponseList(hasNext = false)

    open suspend fun load(url: String): LoadResponse? = null

    open suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean = false
}

object APIHolder {
    val allProviders: MutableList<MainAPI> = mutableListOf()
    val allExtractors: MutableList<ExtractorApi> = mutableListOf(
        com.lagradost.cloudstream3.extractors.Dailymotion(),
        com.lagradost.cloudstream3.extractors.DailymotionShort(),
    )

    fun registerProvider(api: MainAPI) {
        allProviders.removeAll { it.name == api.name && it.lang == api.lang }
        allProviders.add(api)
    }

    fun registerExtractor(api: ExtractorApi) {
        allExtractors.removeAll { it.name == api.name && it.mainUrl == api.mainUrl }
        allExtractors.add(api)
    }

    fun String.capitalize(): String =
        replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString() }
}

fun MainAPI.fixUrl(url: String): String {
    if (url.isBlank()) return ""
    if (url.startsWith("http://") || url.startsWith("https://")) return url
    if (url.startsWith("//")) return "https:$url"
    val base = mainUrl.trimEnd('/')
    return if (url.startsWith('/')) "$base$url" else "$base/$url"
}

fun MainAPI.fixUrlNull(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val fixed = fixUrl(url.trim())
    return fixed.ifBlank { null }
}

fun MainAPI.fixTitle(str: String): String = str.trim()

fun Episode.addDate(date: String?, format: String = "yyyy-MM-dd") {
    // Optional metadata hook producing MainAPIKt.addDate$default.
}

fun getQualityFromString(quality: String?): SearchQuality {
    val q = quality?.trim()?.lowercase().orEmpty()
    return when {
        q.isEmpty() -> SearchQuality.Unknown
        "4k" in q || "2160" in q -> SearchQuality.FourK
        "uhd" in q -> SearchQuality.UHD
        "hdr" in q -> SearchQuality.HDR
        "bluray" in q || "blueray" in q || "bdrip" in q || "brrip" in q -> SearchQuality.BlueRay
        "webdl" in q || "web-dl" in q -> SearchQuality.WebDl
        "webrip" in q || "web-rip" in q -> SearchQuality.WebRip
        "hdcam" in q -> SearchQuality.HdCam
        "camrip" in q -> SearchQuality.CamRip
        "cam" in q -> SearchQuality.Cam
        "telesync" in q || q == "ts" -> SearchQuality.Telesync
        "telecine" in q || q == "tc" -> SearchQuality.Telecine
        "workprint" in q -> SearchQuality.WorkPrint
        "dvd" in q -> SearchQuality.DVD
        "hq" in q -> SearchQuality.HQ
        "1080" in q || "720" in q || "fhd" in q || "hd" in q -> SearchQuality.HD
        "480" in q || "360" in q || "sd" in q -> SearchQuality.SD
        "rip" in q -> SearchQuality.Rip
        else -> SearchQuality.Unknown
    }
}

fun AnimeSearchResponse.addSub(episodes: Int?) {
    addDubStatus(dubExist = false, subExist = true, subEpisodes = episodes)
}

fun AnimeSearchResponse.addDub(episodes: Int?) {
    addDubStatus(dubExist = true, subExist = false, dubEpisodes = episodes)
}

fun AnimeLoadResponse.addSub(episodes: List<Episode>?) = addEpisodes(DubStatus.Subbed, episodes)

fun AnimeLoadResponse.addDub(episodes: List<Episode>?) = addEpisodes(DubStatus.Dubbed, episodes)

fun AnimeSearchResponse.addDubStatus(
    dubExist: Boolean,
    subExist: Boolean,
    dubEpisodes: Int? = null,
    subEpisodes: Int? = null,
) {
    val set = dubStatus ?: EnumSet.noneOf(DubStatus::class.java)
    if (dubExist) {
        set.add(DubStatus.Dubbed)
        if (dubEpisodes != null) episodes[DubStatus.Dubbed] = dubEpisodes
    }
    if (subExist) {
        set.add(DubStatus.Subbed)
        if (subEpisodes != null) episodes[DubStatus.Subbed] = subEpisodes
    }
    dubStatus = set
}

fun AnimeSearchResponse.addDubStatus(
    isDub: Boolean,
    episodes: Int? = null,
) = addDubStatus(
    dubExist = isDub,
    subExist = !isDub,
    dubEpisodes = if (isDub) episodes else null,
    subEpisodes = if (!isDub) episodes else null,
)

fun AnimeSearchResponse.addDubStatus(
    status: DubStatus,
    episodes: Int? = null,
) = addDubStatus(
    dubExist = status == DubStatus.Dubbed,
    subExist = status == DubStatus.Subbed,
    dubEpisodes = if (status == DubStatus.Dubbed) episodes else null,
    subEpisodes = if (status == DubStatus.Subbed) episodes else null,
)

fun AnimeLoadResponse.addEpisodes(type: DubStatus, episodes: List<Episode>?) {
    if (episodes != null) {
        this.episodes[type] = episodes
    }
}

fun MainAPI.newEpisode(
    data: Any,
    initializer: Episode.() -> Unit = {},
): Episode {
    val ep = Episode(data = data.toString())
    ep.initializer()
    return ep
}

fun MainAPI.newMovieSearchResponse(
    name: String,
    url: String,
    type: TvType = TvType.Movie,
    fix: Boolean = true,
    initializer: MovieSearchResponse.() -> Unit = {},
): MovieSearchResponse {
    val res = MovieSearchResponse(
        name = name,
        url = if (fix) fixUrl(url) else url,
        apiName = this.name,
        type = type,
    )
    res.initializer()
    return res
}

fun MainAPI.newTvSeriesSearchResponse(
    name: String,
    url: String,
    type: TvType = TvType.TvSeries,
    fix: Boolean = true,
    initializer: TvSeriesSearchResponse.() -> Unit = {},
): TvSeriesSearchResponse {
    val res = TvSeriesSearchResponse(
        name = name,
        url = if (fix) fixUrl(url) else url,
        apiName = this.name,
        type = type,
    )
    res.initializer()
    return res
}

fun MainAPI.newLiveSearchResponse(
    name: String,
    url: String,
    type: TvType = TvType.Live,
    fix: Boolean = true,
    initializer: LiveSearchResponse.() -> Unit = {},
): LiveSearchResponse {
    val res = LiveSearchResponse(
        name = name,
        url = if (fix) fixUrl(url) else url,
        apiName = this.name,
        type = type,
    )
    res.initializer()
    return res
}

suspend fun MainAPI.newLiveStreamLoadResponse(
    name: String,
    url: String,
    dataUrl: String,
    initializer: suspend LiveStreamLoadResponse.() -> Unit = {},
): LiveStreamLoadResponse {
    val res = LiveStreamLoadResponse(
        name = name,
        url = fixUrl(url),
        apiName = this.name,
        type = TvType.Live,
        dataUrl = dataUrl,
    )
    res.initializer()
    return res
}

fun MainAPI.newAnimeSearchResponse(
    name: String,
    url: String,
    type: TvType = TvType.Anime,
    fix: Boolean = true,
    initializer: AnimeSearchResponse.() -> Unit = {},
): AnimeSearchResponse {
    val res = AnimeSearchResponse(
        name = name,
        url = if (fix) fixUrl(url) else url,
        apiName = this.name,
        type = type,
    )
    res.initializer()
    return res
}

suspend fun MainAPI.newMovieLoadResponse(
    name: String,
    url: String,
    type: TvType,
    dataUrl: String,
    initializer: suspend MovieLoadResponse.() -> Unit = {},
): MovieLoadResponse {
    val res = MovieLoadResponse(
        name = name,
        url = fixUrl(url),
        apiName = this.name,
        type = type,
        dataUrl = dataUrl,
    )
    res.initializer()
    return res
}

suspend fun MainAPI.newMovieLoadResponse(
    name: String,
    url: String,
    type: TvType,
    data: Any?,
    initializer: suspend MovieLoadResponse.() -> Unit = {},
): MovieLoadResponse {
    val dataStr = when (data) {
        null -> ""
        is String -> data
        else -> runCatching { mapper.writeValueAsString(data) }.getOrDefault(data.toString())
    }
    return newMovieLoadResponse(name, url, type, dataStr, initializer)
}

suspend fun MainAPI.newTvSeriesLoadResponse(
    name: String,
    url: String,
    type: TvType,
    episodes: List<Episode>,
    initializer: suspend TvSeriesLoadResponse.() -> Unit = {},
): TvSeriesLoadResponse {
    val res = TvSeriesLoadResponse(
        name = name,
        url = fixUrl(url),
        apiName = this.name,
        type = type,
        episodes = episodes,
    )
    res.initializer()
    return res
}

suspend fun MainAPI.newAnimeLoadResponse(
    name: String,
    url: String,
    type: TvType,
    fix: Boolean = true,
    initializer: suspend AnimeLoadResponse.() -> Unit = {},
): AnimeLoadResponse {
    val res = AnimeLoadResponse(
        name = name,
        url = if (fix) fixUrl(url) else url,
        apiName = this.name,
        type = type,
    )
    res.initializer()
    return res
}

fun newHomePageResponse(list: List<HomePageList>, hasNext: Boolean? = null): HomePageResponse =
    HomePageResponse(items = list, hasNext = hasNext ?: false)

fun newHomePageResponse(list: HomePageList, hasNext: Boolean? = null): HomePageResponse =
    HomePageResponse(items = listOf(list), hasNext = hasNext ?: false)

fun newHomePageResponse(name: String, list: List<SearchResponse>, hasNext: Boolean? = null): HomePageResponse =
    HomePageResponse(items = listOf(HomePageList(name, list)), hasNext = hasNext ?: false)

fun List<SearchResponse>.toNewSearchResponseList(hasNext: Boolean? = null): SearchResponseList =
    SearchResponseList(items = this, hasNext = hasNext ?: false)

suspend fun newSubtitleFile(
    lang: String,
    url: String,
    initializer: suspend SubtitleFile.() -> Unit = {},
): SubtitleFile {
    val sub = SubtitleFile(lang = lang, url = url)
    sub.initializer()
    return sub
}
