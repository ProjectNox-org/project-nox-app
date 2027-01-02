package com.lagradost.cloudstream3.extractors

import com.lagradost.cloudstream3.utils.ExtractorApi

/**
 * Clean-room base extractor ABI stubs referenced by third-party CloudStream 3 plugins.
 */
open class VidStack : ExtractorApi() {
    override val name: String = "VidStack"
    override val mainUrl: String = "https://vidstack.io"
    override val requiresReferer: Boolean = true
}

open class Vidmoly : ExtractorApi() {
    override val name: String = "Vidmoly"
    override val mainUrl: String = "https://vidmoly.to"
    override val requiresReferer: Boolean = true
}

open class FileMoon : ExtractorApi() {
    override val name: String = "FileMoon"
    override val mainUrl: String = "https://filemoon.sx"
    override val requiresReferer: Boolean = true
}

open class FilemoonV2 : FileMoon()

open class StreamWishExtractor : ExtractorApi() {
    override val name: String = "StreamWish"
    override val mainUrl: String = "https://streamwish.to"
    override val requiresReferer: Boolean = true
}

open class VidHidePro : ExtractorApi() {
    override val name: String = "VidHidePro"
    override val mainUrl: String = "https://vidhidepro.com"
    override val requiresReferer: Boolean = true
}

open class StreamSB : ExtractorApi() {
    override val name: String = "StreamSB"
    override val mainUrl: String = "https://streamsb.net"
    override val requiresReferer: Boolean = true
}

open class Filesim : ExtractorApi() {
    override val name: String = "Filesim"
    override val mainUrl: String = "https://files.im"
    override val requiresReferer: Boolean = true
}

open class PixelDrain : ExtractorApi() {
    override val name: String = "PixelDrain"
    override val mainUrl: String = "https://pixeldrain.com"
    override val requiresReferer: Boolean = false
}

open class ByseSX : ExtractorApi() {
    override val name: String = "ByseSX"
    override val mainUrl: String = "https://bysesx.com"
    override val requiresReferer: Boolean = true
}

open class Krakenfiles : ExtractorApi() {
    override val name: String = "Krakenfiles"
    override val mainUrl: String = "https://krakenfiles.com"
    override val requiresReferer: Boolean = false
}

open class VidhideExtractor : ExtractorApi() {
    override val name: String = "Vidhide"
    override val mainUrl: String = "https://vidhidevip.com"
    override val requiresReferer: Boolean = true
}

open class Voe : ExtractorApi() {
    override val name: String = "Voe"
    override val mainUrl: String = "https://voe.sx"
    override val requiresReferer: Boolean = false
}

open class EmturbovidExtractor : ExtractorApi() {
    override val name: String = "Emturbovid"
    override val mainUrl: String = "https://emturbovid.com"
    override val requiresReferer: Boolean = true
}

open class DoodLaExtractor : ExtractorApi() {
    override val name: String = "DoodStream"
    override val mainUrl: String = "https://dood.la"
    override val requiresReferer: Boolean = true
}

open class DoodStream : DoodLaExtractor()

open class MixDrop : ExtractorApi() {
    override val name: String = "MixDrop"
    override val mainUrl: String = "https://mixdrop.co"
    override val requiresReferer: Boolean = true
}

open class StreamTape : ExtractorApi() {
    override val name: String = "StreamTape"
    override val mainUrl: String = "https://streamtape.com"
    override val requiresReferer: Boolean = true
}

open class Upstream : ExtractorApi() {
    override val name: String = "Upstream"
    override val mainUrl: String = "https://upstream.to"
    override val requiresReferer: Boolean = true
}

open class Mp4Upload : ExtractorApi() {
    override val name: String = "Mp4Upload"
    override val mainUrl: String = "https://www.mp4upload.com"
    override val requiresReferer: Boolean = true
}

open class Gofile : ExtractorApi() {
    override val name: String = "Gofile"
    override val mainUrl: String = "https://gofile.io"
    override val requiresReferer: Boolean = false
}

open class Sendvid : ExtractorApi() {
    override val name: String = "Sendvid"
    override val mainUrl: String = "https://sendvid.com"
    override val requiresReferer: Boolean = true
}

open class Uqload : ExtractorApi() {
    override val name: String = "Uqload"
    override val mainUrl: String = "https://uqload.to"
    override val requiresReferer: Boolean = true
}

open class Filelions : ExtractorApi() {
    override val name: String = "Filelions"
    override val mainUrl: String = "https://filelions.to"
    override val requiresReferer: Boolean = true
}

open class LuluStream : ExtractorApi() {
    override val name: String = "LuluStream"
    override val mainUrl: String = "https://lulustream.com"
    override val requiresReferer: Boolean = true
}

open class Wishonly : StreamWishExtractor() {
    override val name: String = "Wishonly"
    override val mainUrl: String = "https://wishonly.site"
}

open class Streamhg : StreamWishExtractor() {
    override val name: String = "Streamhg"
    override val mainUrl: String = "https://streamhg.com"
}

open class HGLink : StreamWishExtractor() {
    override val name: String = "HGLink"
    override val mainUrl: String = "https://hglink.to"
}

open class EarnVids : ExtractorApi() {
    override val name: String = "EarnVids"
    override val mainUrl: String = "https://earnvids.com"
    override val requiresReferer: Boolean = true
}

open class VixCloud : ExtractorApi() {
    override val name: String = "VixCloud"
    override val mainUrl: String = "https://vixcloud.co"
    override val requiresReferer: Boolean = true
}

/**
 * Clean-room Dailymotion extractor using Dailymotion's public player metadata JSON endpoint
 * (no DRM/auth bypass). Resolves `/embed/video/<id>`, `/video/<id>`, `?video=<id>`, and `dai.ly/<id>`.
 */
open class Dailymotion : ExtractorApi() {
    override val name: String = "Dailymotion"
    override val mainUrl: String = "https://www.dailymotion.com"
    override val requiresReferer: Boolean = false

    private val idRegex = Regex("""(?:dailymotion\.com/(?:embed/)?video/|dai\.ly/|[?&]video=)([a-zA-Z0-9]+)""", RegexOption.IGNORE_CASE)

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (com.lagradost.cloudstream3.SubtitleFile) -> Unit,
        callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit,
    ) {
        val videoId = idRegex.find(url)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return
        val metaUrl = "https://www.dailymotion.com/player/metadata/video/$videoId"
        val resp = runCatching {
            com.lagradost.cloudstream3.app.get(
                metaUrl,
                headers = mapOf("Accept" to "application/json"),
                referer = "https://www.dailymotion.com/embed/video/$videoId",
                timeout = 12L,
            )
        }.getOrNull() ?: return
        if (!resp.isSuccessful || resp.text.isBlank()) return
        val root = runCatching { com.lagradost.cloudstream3.mapper.readTree(resp.text) }.getOrNull() ?: return
        val subtitlesNode = root.path("subtitles").path("data")
        if (subtitlesNode.isObject) {
            subtitlesNode.fields().forEach { (lang, entry) ->
                val urls = entry.path("urls")
                val subUrl = if (urls.isArray && urls.size() > 0) urls[0].asText("") else ""
                if (subUrl.startsWith("http")) {
                    subtitleCallback(com.lagradost.cloudstream3.SubtitleFile(lang, subUrl))
                }
            }
        }
        val qualitiesNode = root.path("qualities")
        val seen = mutableSetOf<String>()
        if (qualitiesNode.isObject) {
            qualitiesNode.fields().forEach { (qKey, arr) ->
                if (!arr.isArray) return@forEach
                arr.forEach { item ->
                    val streamUrl = item.path("url").asText("").trim()
                    if (streamUrl.isBlank() || !seen.add(streamUrl)) return@forEach
                    val mime = item.path("type").asText("").lowercase()
                    val isM3u8 = mime.contains("mpegurl") || streamUrl.contains(".m3u8", ignoreCase = true)
                    if (isM3u8) {
                        val generated = com.lagradost.cloudstream3.utils.M3u8Helper.generateM3u8(
                            source = name,
                            streamUrl = streamUrl,
                            referer = "https://www.dailymotion.com/",
                            quality = com.lagradost.cloudstream3.utils.getQualityFromName(qKey),
                            headers = mapOf("Origin" to "https://www.dailymotion.com", "Referer" to "https://www.dailymotion.com/"),
                            name = name,
                        )
                        generated.forEach(callback)
                    } else if (streamUrl.startsWith("http")) {
                        callback(
                            com.lagradost.cloudstream3.utils.ExtractorLink(
                                source = name,
                                name = "$name ${qKey}p",
                                url = streamUrl,
                                referer = "https://www.dailymotion.com/",
                                quality = com.lagradost.cloudstream3.utils.getQualityFromName(qKey),
                                type = com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO,
                            ),
                        )
                    }
                }
            }
        }
    }
}

open class DailymotionShort : Dailymotion() {
    override val name: String = "Dailymotion"
    override val mainUrl: String = "https://dai.ly"
}
