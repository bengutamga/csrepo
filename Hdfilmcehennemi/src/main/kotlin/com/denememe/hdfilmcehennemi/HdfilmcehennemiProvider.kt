package com.denememe.hdfilmcehennemi

import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.base64Decode
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newTvSeriesLoadResponse

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

class HdfilmcehennemiProvider : MainAPI() {
    override var mainUrl = "https://www.hdfilmcehennemi.nl/"
    override var name = "Hdfilmcehennemi"
    override var lang = "tr"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true
    override val hasQuickSearch = true

    // "Just a moment" sayfalarini uygulamanin WebView cozucusu ile gec.
    private val cloudflareKiller by lazy { CloudflareKiller() }

    override var sequentialMainPage = true
    override var sequentialMainPageDelay = 50L
    override var sequentialMainPageScrollDelay = 50L

    private val ua =
        "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private fun api(path: String): String =
        if (path.isBlank() || path == "/") mainUrl
        else mainUrl.trimEnd('/') + "/" + path.trimStart('/')

    private fun reqHeaders(extra: Map<String, String> = emptyMap()): Map<String, String> =
        mapOf(
            "User-Agent" to ua,
            "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8"
        ) + extra

    private suspend fun getDoc(url: String, referer: String? = null): Document =
        app.get(url, headers = reqHeaders(), referer = referer, interceptor = cloudflareKiller).document

    // ---------------------------------------------------------------- ana sayfa

    override val mainPage: List<MainPageData> = listOf(
        MainPageData("Son Eklenenler", "/", false),
        MainPageData("Filmler", "category/film-izle-2", false),
        MainPageData("Diziler", "yabancidiziizle-17", false),
        MainPageData("2026 Filmleri", "yil/2026", false),
        MainPageData("Aksiyon", "tur/aksiyon-filmleri-izleyin-3", false),
        MainPageData("Komedi", "tur/komedi-filmlerini-izleyin-1", false),
        MainPageData("Korku", "tur/korku-filmleri-izle-2", false),
        MainPageData("Bilim Kurgu", "tur/bilim-kurgu-filmlerini-izleyin-2", false)
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = try {
            parsePosters(getDoc(api(request.data)))
        } catch (_: Exception) {
            emptyList()
        }
        return newHomePageResponse(request.name, items, false)
    }

    // ------------------------------------------------------------------- arama

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val items = try {
            searchJson(query)
        } catch (_: Exception) {
            emptyList()
        }
        return newSearchResponseList(items, false)
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> =
        try { searchJson(query) } catch (_: Exception) { emptyList() }

    /** /search?q=... JSON dondurur: {"results": ["<html parca>", ...]} */
    private suspend fun searchJson(query: String): List<SearchResponse> {
        val res = app.get(
            mainUrl.trimEnd('/') + "/search",
            headers = reqHeaders(
                mapOf(
                    "X-Requested-With" to "fetch",
                    "Accept" to "application/json, text/javascript, */*; q=0.01"
                )
            ),
            params = mapOf("q" to query),
            interceptor = cloudflareKiller
        )
        val root = runCatching { JSONObject(res.text) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("results") ?: return emptyList()

        val out = LinkedHashMap<String, SearchResponse>()
        for (i in 0 until arr.length()) {
            val snippet = arr.optString(i, "")
            if (snippet.isBlank()) continue
            try {
                val d = Jsoup.parse(snippet)
                val a = d.selectFirst("h4.title a") ?: d.selectFirst("a[href]") ?: continue
                val href = a.attr("href").trim()
                if (href.isEmpty()) continue
                val title = (d.selectFirst("h4.title")?.text() ?: a.attr("title")).cleanTitle()
                if (title.isEmpty()) continue
                val img = d.selectFirst("img")
                val poster = (img?.attr("src")?.takeIf { it.startsWith("http") }
                    ?: img?.attr("data-src"))
                    ?.replace("/thumb/", "/list/")
                val res2 = newMovieSearchResponse(title, fixUrl(href), TvType.Movie) {
                    this.posterUrl = poster
                }
                out[res2.url] = res2
            } catch (_: Exception) {
            }
        }
        return out.values.toList().take(40)
    }

    // ------------------------------------------------------------- liste karti

    private fun parsePosters(doc: Document): List<SearchResponse> {
        val out = LinkedHashMap<String, SearchResponse>()
        doc.select("a.poster[href]").forEach { a ->
            try {
                val href = a.attr("href").trim()
                if (href.isEmpty()) return@forEach
                val title = (a.selectFirst(".poster-title")?.text() ?: a.attr("title")).cleanTitle()
                if (title.isEmpty()) return@forEach
                val img = a.selectFirst("img")
                val poster = (img?.attr("src")?.takeIf { it.startsWith("http") }
                    ?: img?.attr("data-src"))
                val year = a.selectFirst(".poster-meta span")?.text()?.trim()?.toIntOrNull()
                val res = newMovieSearchResponse(title, href, TvType.Movie) {
                    this.posterUrl = poster
                    this.year = year
                }
                out[res.url] = res
            } catch (_: Exception) {
            }
        }
        return out.values.toList()
    }

    private fun String.cleanTitle(): String =
        this.replace("&nbsp;", " ")
            .replace(Regex("""\s+izle\s*$""", RegexOption.IGNORE_CASE), "")
            .trim()

    // ------------------------------------------------------------------- detay

    override suspend fun load(url: String): LoadResponse? {
        val doc = getDoc(url)

        val h1 = doc.selectFirst("h1.section-title") ?: doc.selectFirst("h1")
        val title = (h1?.ownText()?.trim()?.replace(Regex("""\s+izle$""", RegexOption.IGNORE_CASE), ""))
            ?.takeIf { it.isNotEmpty() }
            ?: doc.title().substringBefore(" izle").trim().ifEmpty { "Bilinmeyen Film" }

        val year = h1?.selectFirst("small")?.text()
            ?.let { Regex("""\((\d{4})\)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: doc.selectFirst(".post-info-year-country a")?.text()?.trim()?.toIntOrNull()

        val posterEl = doc.select("aside.post-info-poster img.lazyload").lastOrNull()
            ?: doc.selectFirst("aside.post-info-poster img")
        val poster = posterEl?.attr("data-src")?.takeIf { it.startsWith("http") }
            ?: posterEl?.attr("src")?.takeIf { it.startsWith("http") }

        val plot = doc.selectFirst("article.post-info-content > p")?.text()?.trim()
            ?.takeIf { it.length > 10 }
            ?: doc.selectFirst(".post-info-content p")?.text()?.trim()

        val tags = doc.select("div.post-info-genres a").map { it.text().trim() }.filter { it.isNotEmpty() }
        val duration = doc.selectFirst(".post-info-duration")?.text()
            ?.let { Regex("""(\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val actors = doc.select("div.post-info-cast a").mapNotNull {
            val actorName = it.selectFirst("strong")?.text()?.trim() ?: return@mapNotNull null
            Actor(actorName, fixUrlNull(it.selectFirst("img")?.attr("data-src")))
        }

        val trailer = doc.selectFirst("div.post-info-trailer button")
            ?.attr("data-modal")?.substringAfter("trailer/", "")
            ?.takeIf { it.isNotEmpty() }
            ?.let { "https://www.youtube.com/embed/$it" }

        val recommendations = doc.select("div.section-slider-container div.slider-slide").mapNotNull {
            val recName = it.selectFirst("a")?.attr("title")?.cleanTitle() ?: return@mapNotNull null
            val recHref = fixUrlNull(it.selectFirst("a")?.attr("href")) ?: return@mapNotNull null
            val recPoster = fixUrlNull(it.selectFirst("img")?.attr("data-src"))
                ?: fixUrlNull(it.selectFirst("img")?.attr("src"))
            newMovieSearchResponse(recName, recHref, TvType.Movie) { this.posterUrl = recPoster }
        }

        val isSeries = doc.select("div.seasons").isNotEmpty()

        return if (isSeries) {
            val episodes = doc.select("div.seasons-tab-content a").mapNotNull {
                val epName = it.selectFirst("h4")?.text()?.trim() ?: return@mapNotNull null
                val epHref = fixUrlNull(it.attr("href")) ?: return@mapNotNull null
                val epNo = Regex("""(\d+)\.\s*BÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¶lÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¼m""").find(epName)?.groupValues?.get(1)?.toIntOrNull()
                val seasonNo = Regex("""(\d+)\.\s*Sezon""").find(epName)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                newEpisode(epHref) {
                    this.name = epName
                    this.season = seasonNo
                    this.episode = epNo
                }
            }
            newTvSeriesLoadResponse(url, title, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.year = year
                this.plot = plot
                this.tags = tags
                this.recommendations = recommendations
                addActors(actors)
                addTrailer(trailer)
            }
        } else {
            newMovieLoadResponse(url, title, TvType.Movie, url) {
                this.posterUrl = poster
                this.year = year
                this.plot = plot
                this.tags = tags
                this.duration = duration
                this.recommendations = recommendations
                addActors(actors)
                addTrailer(trailer)
            }
        }
    }

    // ------------------------------------------------------------------ video

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false
        val doc = try {
            getDoc(data)
        } catch (_: Exception) {
            return false
        }

        val groups = doc.select("div.alternative-links")
        if (groups.isEmpty()) {
            val iframeEl = doc.selectFirst("div.video-container iframe")
            if (iframeEl != null) {
                val src = iframeEl.attr("data-src").ifBlank { iframeEl.attr("src") }
                if (src.isNotEmpty()) {
                    found = resolveIframe(fixUrl(src), data, name, subtitleCallback, callback) || found
                }
            }
            return found
        }

        for (group in groups) {
            val langCode = group.attr("data-lang").uppercase().ifEmpty { "TR" }
            for (btn in group.select("button.alternative-link")) {
                val videoId = btn.attr("data-video").trim()
                if (videoId.isEmpty()) continue
                val sourceName = btn.text().trim().replace("(HDrip Xbet)", "").trim() + " " + langCode

                try {
                    val apiGet = app.get(
                        "${mainUrl}video/$videoId/",
                        headers = reqHeaders(
                            mapOf(
                                "Content-Type" to "application/json",
                                "X-Requested-With" to "fetch"
                            )
                        ),
                        referer = data,
                        interceptor = cloudflareKiller
                    ).text

                    var iframe = Regex("""data-src=\\?"([^"\\]+)""").find(apiGet)
                        ?.groupValues?.get(1)?.replace("\\", "") ?: continue

                    if (iframe.contains("?rapidrame_id=")) {
                        iframe = "${mainUrl}playerr/" + iframe.substringAfter("?rapidrame_id=")
                    }

                    found = resolveIframe(fixUrl(iframe), data, sourceName, subtitleCallback, callback) || found
                } catch (_: Exception) {
                }
            }
        }
        return found
    }

    /**
     * Oynatici sayfasindaki "sources:" scriptini cozer:
     * file_link base64 kodlu m3u8, tracks ise altyazi listesi.
     */
    private suspend fun resolveIframe(
        iframeUrl: String,
        referer: String,
        sourceName: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = try {
            app.get(iframeUrl, headers = reqHeaders(), referer = referer, interceptor = cloudflareKiller).text
        } catch (_: Exception) {
            return false
        }

        val script = Jsoup.parse(html).select("script").firstOrNull { it.data().contains("sources:") }?.data()

        if (script != null && script.contains("file_link=")) {
            val unpacked = runCatching { getAndUnpack(script) }.getOrDefault(script)
            val encoded = unpacked.substringAfter("file_link=\"", "").substringBefore("\";", "")
            if (encoded.isNotEmpty()) {
                val m3u8 = runCatching { base64Decode(encoded) }.getOrNull()
                if (!m3u8.isNullOrBlank() && m3u8.startsWith("http")) {
                    val link = newExtractorLink(sourceName, sourceName, m3u8, INFER_TYPE) {
                        this.referer = mainUrl
                        this.quality = Qualities.Unknown.value
                    }
                    callback.invoke(link)
                    parseTracks(unpacked, subtitleCallback)
                    return true
                }
            }
        }

        return runCatching {
            loadExtractor(iframeUrl, mainUrl, subtitleCallback, callback)
        }.getOrDefault(false)
    }

    private fun parseTracks(script: String, subtitleCallback: (SubtitleFile) -> Unit) {
        val block = script.substringAfter("tracks: [", "")
        if (block.isEmpty()) return
        Regex("""\{[^}]*}""").findAll(block).forEach { m ->
            val obj = m.value
            val file = Regex("""file:\s*"([^"]+)"""").find(obj)?.groupValues?.get(1) ?: return@forEach
            val label = Regex("""label:\s*"([^"]+)"""").find(obj)?.groupValues?.get(1) ?: "TÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¼rkÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â§e"
            subtitleCallback.invoke(SubtitleFile(label, fixUrl(file)))
        }
    }
}
