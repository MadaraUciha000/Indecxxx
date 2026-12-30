package com.venice.eporner

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getQualityFromName
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URLEncoder

class EpornerProvider : MainAPI() {

    override var mainUrl = "https://www.eporner.com"
    override var name = "Eporner"
    override var lang = "en"

    override val hasMainPage = true
    override val hasQuickSearch = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.NSFW)

    private val baseHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9",
        "Referer" to "https://www.eporner.com/"
    )

    private val xhrHeaders = baseHeaders + mapOf(
        "X-Requested-With" to "XMLHttpRequest",
        "Accept" to "application/json, text/javascript, */*; q=0.01"
    )

    override val mainPage = mainPageOf(
        "$mainUrl/latest/" to "Latest",
        "$mainUrl/top-rated/" to "Top rated",
        "$mainUrl/best-videos/" to "Best videos",
        "$mainUrl/cat/4k-porn/" to "4K",
        "$mainUrl/cat/hd-1080p/" to "HD 1080p",
        "$mainUrl/cat/60fps/" to "60 FPS",
        "$mainUrl/cat/vr-porn/" to "VR",
        "$mainUrl/cat/big-tits/" to "Big tits",
        "$mainUrl/cat/lesbians/" to "Lesbian",
        "$mainUrl/cat/anal/" to "Anal",
        "$mainUrl/cat/milf/" to "MILF",
        "$mainUrl/cat/ebony/" to "Ebony",
        "$mainUrl/cat/hentai/" to "Hentai",
        "$mainUrl/cat/all/" to "All categories",
        "$mainUrl/cats/" to "Browse categories",
        "$mainUrl/pornstar-list/" to "Pornstars"
    )

    // --------------------------------------------------------------- main page

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = request.data
        val items: List<SearchResponse> = when {
            base.contains("/cats/") -> browseCategories()
            base.contains("/pornstar-list/") -> browsePornstars(withPage(base, page))
            else -> fetchListing(withPage(base, page))
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        return fetchListing("$mainUrl/search/$encoded/")
    }

    // ------------------------------------------------------------------- load

    override suspend fun load(url: String): LoadResponse {
        val doc = fetch(url)

        // listing pages become a series so pornstars / categories are browsable
        if (!isVideoUrl(url)) {
            val episodes = doc.select("div.mb[data-id]").mapNotNull { it.toEpisode() }
            val title = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: slugToTitle(url)
            if (episodes.isEmpty()) {
                return newMovieLoadResponse(title, url, TvType.NSFW, url) {
                    this.posterUrl = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
                }
            }
            val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: doc.selectFirst("img.v-thumb, .mbimg img")?.attr("src")
            return newTvSeriesLoadResponse(title, url, TvType.NSFW, episodes) {
                this.posterUrl = fixUrlNull(poster)
                this.plot = doc.selectFirst("meta[name=description]")?.attr("content")
                this.tags = collectTags(doc)
            }
        }

        val ld = ldJson(doc)
        val title = ld.string("name")
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
                ?.substringBefore(" - EPORNER")?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.clone()?.also { it.select(".vid-length, .vid-quality").remove() }
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: slugToTitle(url)

        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?: doc.selectFirst("[data-vid]")?.attr("poster")
            ?: doc.selectFirst(".vjs-poster img")?.attr("src")

        val duration = doc.selectFirst("meta[property=og:duration]")?.attr("content")?.toIntOrNull()
            ?: parseIsoDuration(ld.string("duration"))
            ?: parseDuration(doc.selectFirst(".vid-length")?.text())

        val actors = doc.select("li.vit-pornstar a").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()
            .map { ActorData(Actor(it)) }

        val recommendations = doc.select("#relateddiv div.mb[data-id]")
            .mapNotNull { it.toSearchResult() }

        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            this.posterUrl = fixUrlNull(poster)
            this.plot = ld.string("description")
                ?: doc.selectFirst("meta[name=description]")?.attr("content")
            this.tags = collectTags(doc)
            this.actors = actors
            this.duration = duration
            this.recommendations = recommendations
        }
    }

    // ------------------------------------------------------------------ links

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = fetch(data)
        val html = doc.outerHtml()
        if (isChallengePage(doc)) {
            throw ErrorLoadingException("Eporner returned a verification challenge. Playback cannot continue until the site is accessible.")
        }

        var emitted = false
        val seen = HashSet<String>()

        suspend fun emit(src: String?, label: String, type: ExtractorLinkType, quality: Int) {
            val clean = src?.let { Parser.unescapeEntities(it.replace("\\/", "/"), false) }
                ?.trim()?.takeIf { it.startsWith("http") } ?: return
            if (!seen.add(clean)) return
            emitted = true
            callback.invoke(newExtractorLink(this.name, label, clean, type) {
                this.referer = data
                this.quality = quality
            })
        }

        // 1. direct per-quality MP4 from the download panel (h264 only, AV1 skipped)
        Regex("""https?://www\.eporner\.com/dload/[^"'\s\\]+?\.mp4""")
            .findAll(html)
            .map { it.value.replace("\\/", "/") }
            .filter { !it.contains("-av1") }
            .forEach { src ->
                val q = Regex("""/(\d{3,4})/""").find(src)?.groupValues?.get(1)?.toIntOrNull()
                    ?: parseQuality(src) ?: Qualities.Unknown.value
                emit(src, "$name ${q}p", ExtractorLinkType.VIDEO, q)
            }

        // 2. canonical single-file source advertised in ld+json / data-vid
        val contentUrl = Regex(""""contentUrl"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: doc.selectFirst("[data-vid]")?.attr("data-vid")?.takeIf { it.isNotBlank() }
                ?.let {
                    when {
                        it.startsWith("http", ignoreCase = true) -> it
                        it.startsWith("//") -> "https:$it"
                        else -> "https://gvideo.eporner.com/${it.trimStart('/')}"
                    }
                }
        emit(contentUrl, "$name Direct", ExtractorLinkType.VIDEO, Qualities.Unknown.value)

        // 3. hash endpoint (HLS + MP4 ladder) when the page exposes a hash
        val videoIdPattern = Regex("""/(?:video-|hd-porn/)([A-Za-z0-9]+)""")
        val vid = ldJson(doc).string("url")?.let { videoIdPattern.find(it)?.groupValues?.get(1) }
            ?: videoIdPattern.find(data)?.groupValues?.get(1)
            ?: Regex("""EP\.video\.player\.vid\s*=\s*['"]([A-Za-z0-9]+)['"]""").find(html)?.groupValues?.get(1)

        val hash = Regex("""EP\.video\.player\.hash\s*=\s*['"]([A-Za-z0-9]+)['"]""").find(html)?.groupValues?.get(1)
            ?: Regex(""""hash"\s*:\s*"([A-Za-z0-9]+)"""").find(html)?.groupValues?.get(1)

        if (vid != null && hash != null) {
            val endpoint = "$mainUrl/xhr/video/$vid" +
                "?hash=$hash&domain=www.eporner.com&fallback=false&supported_formats=dash,hls,mp4"
            val body = app.get(endpoint, headers = xhrHeaders).text
            val xhrResponse = runCatching { JsonParser.parseString(body) }
                .getOrElse { throw ErrorLoadingException("Eporner's stream API did not return valid JSON.") }
            val sources = xhrResponse.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?.getAsJsonObject("sources")

            sources?.getAsJsonObject("hls")?.entrySet()?.forEach { (_, value) ->
                emit(value.srcOrNull(), "$name HLS", ExtractorLinkType.M3U8, Qualities.Unknown.value)
            }
            sources?.getAsJsonObject("mp4")?.entrySet()?.forEach { (key, value) ->
                emit(
                    value.srcOrNull(),
                    "$name $key",
                    ExtractorLinkType.VIDEO,
                    parseQuality(key) ?: getQualityFromName(key)
                )
            }
        }

        // 4. last resort: any plain media URL in the document
        if (!emitted) {
            Regex("""https?://[^"'\s\\]+?\.mp4[^"'\s\\]*""").findAll(html)
                .map { it.value.replace("\\/", "/") }
                .forEach { emit(it, name, ExtractorLinkType.VIDEO, Qualities.Unknown.value) }
            Regex("""https?://[^"'\s\\]+?\.m3u8[^"'\s\\]*""").findAll(html)
                .map { it.value.replace("\\/", "/") }
                .forEach { emit(it, "$name HLS", ExtractorLinkType.M3U8, Qualities.Unknown.value) }
        }

        if (!emitted) {
            throw ErrorLoadingException("Eporner did not provide any playable stream URLs.")
        }
        return true
    }

    // ---------------------------------------------------------------- helpers

    private fun isVideoUrl(url: String) =
        Regex("""/(?:video-|hd-porn/)[A-Za-z0-9]+""").containsMatchIn(url)

    private fun isChallengePage(doc: Document): Boolean {
        val title = doc.title().lowercase()
        val text = doc.body()?.text()?.lowercase().orEmpty()
        return "just a moment" in title ||
            "verify you are human" in text ||
            "proof of work" in text
    }

    private suspend fun fetch(url: String): Document {
        val response = app.get(url, headers = baseHeaders)
        val finalUrl = response.url
        if (finalUrl.isNotBlank()) {
            Regex("""^https?://[^/]+""").find(finalUrl)?.value?.let { origin ->
                if (origin.isNotBlank() && origin != mainUrl) mainUrl = origin
            }
        }
        return response.document
    }

    private suspend fun fetchListing(url: String): List<SearchResponse> {
        val doc = fetch(url)
        val seen = LinkedHashSet<String>()
        val results = ArrayList<SearchResponse>()
        doc.select("div.mb[data-id]").forEach { card ->
            val item = card.toSearchResult() ?: return@forEach
            if (seen.add(item.url)) results.add(item)
        }
        return results
    }

    private suspend fun browseCategories(): List<SearchResponse> {
        val doc = fetch("$mainUrl/cats/")
        val seen = LinkedHashSet<String>()
        val out = ArrayList<SearchResponse>()
        doc.select("a[href*=/cat/]").forEach { a ->
            val href = a.attr("href").trim()
            if (href.isBlank() || !a.selectFirst("img").let { it != null }) return@forEach
            val abs = fixUrl(href)
            if (!seen.add(abs)) return@forEach
            val label = a.selectFirst("span")?.text()?.trim()
                ?: a.attr("title").removeSuffix(" Porn").trim()
            if (label.isBlank()) return@forEach
            out.add(newMovieSearchResponse(label, abs, TvType.NSFW) {
                this.posterUrl = fixUrlNull(a.selectFirst("img")?.attr("data-src")
                    ?: a.selectFirst("img")?.attr("src"))
            })
        }
        return out
    }

    private suspend fun browsePornstars(url: String): List<SearchResponse> {
        val doc = fetch(url)
        val seen = LinkedHashSet<String>()
        val out = ArrayList<SearchResponse>()
        doc.select("a[href*=/pornstar/]").forEach { a ->
            val href = a.attr("href").trim()
            if (href.isBlank() || href.contains("/pornstar-list/")) return@forEach
            val abs = fixUrl(href)
            if (!seen.add(abs)) return@forEach
            val img = a.selectFirst("img")
            val label = img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                ?: a.attr("title").trim().takeIf { it.isNotBlank() }
                ?: slugToTitle(href)
            out.add(newMovieSearchResponse(label, abs, TvType.NSFW) {
                this.posterUrl = fixUrlNull(img?.attr("data-src") ?: img?.attr("src"))
            })
        }
        return out
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = selectFirst("a[href*=/video-]") ?: selectFirst("a[href*=/hd-porn/]") ?: return null
        val href = anchor.attr("href").trim()
        if (href.isBlank()) return null
        val abs = fixUrl(href)

        val img = selectFirst("img")
        val poster = img?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            ?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
            ?.let { fixUrlNull(it) }

        val title = selectFirst("p.mbtit a")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
            ?: slugToTitle(href)

        val qualityText = selectFirst(".mvhdico span")?.text()

        return newMovieSearchResponse(title, abs, TvType.NSFW) {
            this.posterUrl = poster
            this.quality = parseSearchQuality(qualityText)
        }
    }

    private fun Element.toEpisode(): Episode? {
        val item = toSearchResult() ?: return null
        val index = Regex("""data-id="(\d+)"""").find(outerHtml())?.groupValues?.get(1)?.toIntOrNull()
        return newEpisode(item.url) {
            this.name = item.name
            this.posterUrl = item.posterUrl
            this.episode = index
            this.runTime = parseDuration(selectFirst("span.mbtim")?.text())
        }
    }

    private fun collectTags(doc: Document): List<String> =
        (doc.select("li.vit-category a").map { it.text() } + doc.select("li.vit-tag a").map { it.text() })
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(30)

    private fun ldJson(doc: Document): LdBlock {
        val raw = doc.select("script[type=application/ld+json]")
            .map { it.data() }
            .firstOrNull { it.contains("\"VideoObject\"") }
            ?: return LdBlock(null)
        return LdBlock(runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull())
    }

    private class LdBlock(private val obj: com.google.gson.JsonObject?) {
        fun string(key: String): String? = runCatching {
            obj?.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun withPage(base: String, page: Int): String {
        if (page <= 1) return base
        val trimmed = base.trimEnd('/')
        return "$trimmed/$page/"
    }

    private fun parseIsoDuration(text: String?): Int? {
        val raw = text ?: return null
        val m = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""").find(raw) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val s = m.groupValues[3].toIntOrNull() ?: 0
        val total = h * 3600 + min * 60 + s
        return total.takeIf { it > 0 }
    }

    private fun parseDuration(text: String?): Int? {
        val raw = text?.trim()?.takeIf { it.isNotBlank() } ?: return null
        Regex("""(?:(\d+)\s*min)""").find(raw)?.let {
            return it.groupValues[1].toIntOrNull()?.times(60)
        }
        val match = Regex("""(\d{1,3}:)?\d{1,3}:\d{2}""").find(raw)?.value ?: return null
        val parts = match.split(":").mapNotNull { it.toIntOrNull() }
        if (parts.isEmpty()) return null
        return when (parts.size) {
            1 -> parts[0]
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> null
        }
    }

    private fun parseQuality(text: String?): Int? {
        val upper = text?.uppercase() ?: return null
        return when {
            upper.contains("4K") || upper.contains("2160") -> 2160
            upper.contains("1440") || upper.contains("2K") -> 1440
            upper.contains("1080") -> 1080
            upper.contains("720") -> 720
            upper.contains("480") -> 480
            upper.contains("360") -> 360
            upper.contains("240") -> 240
            else -> null
        }
    }

    private fun parseSearchQuality(text: String?): SearchQuality? {
        val upper = text?.uppercase() ?: return null
        return when {
            upper.contains("4K") || upper.contains("2160") -> SearchQuality.FourK
            upper.contains("1080") || upper.contains("720") || upper.contains("HD") -> SearchQuality.HD
            upper.contains("480") || upper.contains("360") || upper.contains("SD") -> SearchQuality.SD
            else -> null
        }
    }

    private fun slugToTitle(href: String): String {
        val slug = href.trimEnd('/').substringAfterLast('/')
            .replace(Regex("""^[A-Za-z0-9]{9,13}$"""), "")
        return slug.split('-', '_')
            .filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercaseChar() } }
            .ifBlank { "Eporner" }
    }

    private fun JsonElement?.srcOrNull(): String? = when {
        this == null || isJsonNull -> null
        isJsonPrimitive -> asString.takeIf { it.isNotBlank() }
        isJsonObject -> asJsonObject.get("src")?.let { value ->
            value.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }
        else -> null
    }
}