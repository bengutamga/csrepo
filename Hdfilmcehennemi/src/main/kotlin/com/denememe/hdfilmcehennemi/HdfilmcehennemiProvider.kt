package com.denememe.hdfilmcehennemi

import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.json.JSONObject

class HdfilmcehennemiProvider : MainAPI() {
    override var mainUrl = "https://www.hdfilmcehennemi.nl/"
    override var name = "Hdfilmcehennemi"
    override var lang = "tr"
    override val supportedTypes = setOf(TvType.Movie)
    override val hasMainPage = true
    override val hasQuickSearch = false

    private val ua =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun api(path: String): String =
        if (path.isBlank() || path == "/") mainUrl
        else mainUrl.trimEnd('/') + "/" + path.trimStart('/')

    private fun reqHeaders(extra: Map<String, String> = emptyMap()): Map<String, String> =
        mapOf(
            "User-Agent" to ua,
            "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8"
        ) + extra

    // ---------------------------------------------------------------- ana sayfa

    override val mainPage: List<MainPageData> = listOf(
        MainPageData("Son Eklenenler", "/", false),
        MainPageData("Filmler", "category/film-izle-2", false),
        MainPageData("2026 Filmleri", "yil/2026", false)
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = try {
            parsePosters(app.get(api(request.data), headers = reqHeaders()).document)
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

    /**
     * Site aramayi /search?q=... uzerinden JSON olarak dondurur:
     * {"query": "...", "results": ["<html parca>", ...]}
     */
    private suspend fun searchJson(query: String): List<SearchResponse> {
        val res = app.get(
            mainUrl.trimEnd('/') + "/search",
            headers = reqHeaders(
                mapOf(
                    "X-Requested-With" to "fetch",
                    "Accept" to "application/json, text/javascript, */*; q=0.01"
                )
            ),
            params = mapOf("q" to query)
        )
        val root = runCatching { JSONObject(res.text) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("results") ?: return emptyList()

        val out = ArrayList<SearchResponse>()
        for (i in 0 until arr.length()) {
            val snippet = arr.optString(i, "")
            if (snippet.isBlank()) continue
            try {
                val d = Jsoup.parse(snippet)
                val a = d.selectFirst("a[href]") ?: continue
                val href = a.attr("href").ifBlank { a.attr("data-href") }.trim()
                if (href.isEmpty()) continue
                val title = a.attr("title").ifBlank { a.text() }.trim().cleanTitle()
                if (title.isEmpty()) continue
                val img = d.selectFirst("img")
                val poster = (img?.attr("src")?.takeIf { it.startsWith("http") }
                    ?: img?.attr("data-src"))
                out.add(newMovieSearchResponse(title, fixUrl(href), TvType.Movie) {
                    this.posterUrl = poster
                })
            } catch (_: Exception) {
            }
        }
        return out.distinctBy { it.url }.take(40)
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
        val doc = app.get(url, headers = reqHeaders()).document

        val h1 = doc.selectFirst("h1.section-title") ?: doc.selectFirst("h1")
        val title = (h1?.ownText()?.trim()?.replace(Regex("""\s+izle$""", RegexOption.IGNORE_CASE), ""))
            ?.takeIf { it.isNotEmpty() }
            ?: doc.title().substringBefore(" izle").trim().ifEmpty { "Bilinmeyen Film" }

        val year = h1?.selectFirst("small")?.text()
            ?.let { Regex("""\((\d{4})\)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: doc.selectFirst(".post-info-year-country a")?.text()?.trim()?.toIntOrNull()
            ?: Regex("""\((\d{4})\)""").find(doc.title())?.groupValues?.get(1)?.toIntOrNull()

        val posterEl = doc.selectFirst("aside.post-info-poster img") ?: doc.selectFirst(".post-info-poster img")
        val poster = (posterEl?.attr("data-src")?.takeIf { it.startsWith("http") }
            ?: posterEl?.attr("src")?.takeIf { it.startsWith("http") }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content"))

        val plot = doc.selectFirst(".post-info-content p")?.text()?.trim()?.takeIf { it.length > 10 }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()

        val tags = doc.select(".post-info-genres a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val duration = doc.selectFirst(".post-info-duration")?.text()
            ?.let { Regex("""(\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }

        return newMovieLoadResponse(url, title, TvType.Movie, url) {
            this.posterUrl = poster
            this.year = year
            this.plot = plot
            this.tags = tags
            this.duration = duration
        }
    }

    // ------------------------------------------------------------------ video

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val doc = app.get(data, headers = reqHeaders()).document
            var found = false

            // varsayilan oynatici
            val iframeEl = doc.selectFirst(".video-container iframe")
            var iframe: String? = null
            if (iframeEl != null) {
                val dataSrc = iframeEl.attr("data-src").trim()
                iframe = if (dataSrc.isNotEmpty()) dataSrc else iframeEl.attr("src").trim()
            }

            if (!iframe.isNullOrEmpty()) {
                found = resolvePlayer(iframe, data, subtitleCallback, callback) || found
            }

            // sayfada gomulu medya adresi varsa onu da ekle
            val direct = findMedia(doc.html())
            if (direct != null) {
                found = emit(direct, "$name (dogrudan)", Qualities.Unknown.value, data, callback) || found
            }
            found
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun resolvePlayer(
        url: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val abs = if (url.startsWith("//")) "https:$url" else fixUrl(url)

        if (isMediaUrl(abs)) {
            return emit(abs, "$name 1080p", Qualities.P1080.value, referer, callback)
        }

        val page = runCatching {
            app.get(
                abs,
                headers = reqHeaders(mapOf("Referer" to referer, "Accept" to "*/*"))
            ).text
        }.getOrNull()

        if (!page.isNullOrEmpty()) {
            val media = findMedia(page)
                ?: findMedia(runCatching { getAndUnpack(page) }.getOrNull() ?: "")
            if (media != null) {
                val q = if (media.contains(".m3u8", true)) Qualities.P1080.value else Qualities.P720.value
                return emit(media, "$name 1080p", q, referer, callback)
            }
        }

        // taninan bir oynaticiysa CloudStream extractor havuzu
        return runCatching {
            loadExtractor(abs, referer, subtitleCallback, callback)
        }.getOrDefault(false)
    }

    private fun findMedia(text: String): String? {
        if (text.isEmpty()) return null
        val rx = Regex("""https?://[^"'\s\\<>]+?\.(?:m3u8|mp4)(?:[^"'\s\\<>]*)""")
        val cands = rx.findAll(text)
            .map { it.value }
            .filter { !it.contains("rekla") && !it.contains("/ads/") && !it.contains("banner") }
            .toList()
        return cands.firstOrNull { it.contains(".m3u8") } ?: cands.firstOrNull()
    }

    private fun isMediaUrl(url: String): Boolean =
        url.contains(".m3u8", true) || url.contains(".mp4", true)

    private suspend fun emit(
        url: String,
        label: String,
        quality: Int,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val type = if (url.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
        val link = newExtractorLink(name, label, url, type) {
            this.referer = referer
            this.quality = quality
        }
        callback.invoke(link)
        return true
    }
}
