package com.denememe.webteizle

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
import org.json.JSONObject

class WebteizleProvider : MainAPI() {
    override var mainUrl = "https://webteizle.info/"
    override var name = "Webteizle"
    override var lang = "tr"
    override val supportedTypes = setOf(TvType.Movie)
    override val hasMainPage = true
    override val hasQuickSearch = false

    private val ua =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun api(path: String): String = mainUrl.trimEnd('/') + "/" + path.trimStart('/')

    private fun reqHeaders(extra: Map<String, String> = emptyMap()): Map<String, String> =
        mapOf(
            "User-Agent" to ua,
            "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8"
        ) + extra

    // ---------------------------------------------------------------- ana sayfa

    override val mainPage: List<MainPageData> = listOf(
        MainPageData("Son Eklenenler", "film-izle", false),
        MainPageData("Yeni Filmler", "yeni-filmler", false),
        MainPageData("Türkçe Dublaj", "tr-dublaj-filmler", false),
        MainPageData("Altyazılı", "tr-altyazili-filmler", false)
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val key = request.data
        val url = if (key == "film-izle") api("film-izle/$page") else api(key)
        val items = try {
            parseCards(app.get(url, headers = reqHeaders()).document)
        } catch (_: Exception) {
            emptyList()
        }
        val hasNext = key == "film-izle" && items.isNotEmpty()
        return newHomePageResponse(request.name, items, hasNext)
    }

    // ------------------------------------------------------------------- arama

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val items = try {
            val path = if (page > 1) "filtre/$page" else "filtre"
            val doc = app.get(
                api(path),
                headers = reqHeaders(),
                params = mapOf("a" to query)
            ).document
            parseCards(doc)
        } catch (_: Exception) {
            emptyList()
        }
        return newSearchResponseList(items, items.size >= 20)
    }

    // ------------------------------------------------------------- liste karti

    private fun parseCards(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        val out = LinkedHashMap<String, SearchResponse>()

        // ana sayfa / arama / filtre listesi
        doc.select("div.card.golgever").forEach { card ->
            val res = cardToResponse(card) ?: return@forEach
            out[res.url] = res
        }
        // ana sayfa ust slider
        doc.select("a.card.golge").forEach { card ->
            val res = sliderToResponse(card) ?: return@forEach
            out[res.url] = res
        }
        return out.values.toList()
    }

    private fun cardToResponse(card: org.jsoup.nodes.Element): SearchResponse? {
        return try {
            val a = card.selectFirst("a.image[href]")
                ?: card.selectFirst("a[href*=/hakkinda/]")
                ?: card.selectFirst("a[href*=/izle/]")
                ?: return null
            val href = a.attr("href").trim()
            if (href.isEmpty()) return null
            val title = (card.selectFirst(".filmname")?.text()
                ?: card.selectFirst(".filmtitle")?.text()
                ?: a.attr("title")).cleanTitle()
            if (title.isEmpty()) return null
            val img = card.selectFirst("img")
            val poster = img?.attr("data-src")?.takeIf { it.isNotBlank() } ?: img?.attr("src")
            val year = card.selectFirst(".year")?.text()?.trim()?.toIntOrNull()
            newMovieSearchResponse(title, detailUrl(href), TvType.Movie) {
                this.posterUrl = poster?.let { fixUrl(it) }
                this.year = year
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sliderToResponse(card: org.jsoup.nodes.Element): SearchResponse? {
        return try {
            val href = card.attr("href").trim()
            if (href.isEmpty()) return null
            val title = (card.selectFirst(".filmtitle")?.text() ?: card.attr("title")).cleanTitle()
            if (title.isEmpty()) return null
            val img = card.selectFirst("img")
            val poster = img?.attr("data-src")?.takeIf { it.isNotBlank() } ?: img?.attr("src")
            newMovieSearchResponse(title, detailUrl(href), TvType.Movie) {
                this.posterUrl = poster?.let { fixUrl(it) }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun String.cleanTitle(): String =
        this.replace("&nbsp;", " ")
            .replace(Regex("""\s+izle\s*$""", RegexOption.IGNORE_CASE), "")
            .substringBefore("1080p")
            .trim()

    /** /izle/altyazi/slug ve /izle/dublaj/slug adreslerini detay adresine cevirir. */
    private fun detailUrl(href: String): String {
        var h = href.trim()
        if (h.startsWith("/izle/")) {
            h = h.replaceFirst("/izle/altyazi/", "/hakkinda/")
                .replaceFirst("/izle/dublaj/", "/hakkinda/")
        }
        return fixUrl(h)
    }

    // ------------------------------------------------------------------- detay

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = reqHeaders()).document

        val h1 = doc.selectFirst("h1")
        val rawTitle = (h1?.text() ?: doc.title()).replace("&nbsp;", " ").trim()
        val yearRx = Regex("""\((\d{4})\)""")
        val year = yearRx.find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""(\d{4})""").find(doc.title())?.groupValues?.get(1)?.toIntOrNull()
        val title = rawTitle.replace(yearRx, "").cleanTitle().ifEmpty { "Bilinmeyen Film" }

        val img = doc.selectFirst("img[data-src*=/i/afis/b/]")
            ?: doc.selectFirst("img[src*=/i/afis/b/]")
            ?: doc.selectFirst("img[data-src*=/i/afis/]")
            ?: doc.selectFirst("img[src*=/i/afis/]")
        val poster = (img?.attr("data-src")?.takeIf { it.isNotBlank() } ?: img?.attr("src")
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content"))?.let { fixUrl(it) }

        val plot = doc.selectFirst("blockquote")?.text()?.trim()?.takeIf { it.length > 20 }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()

        val tags = doc.select("a[href*=/filtre?tur=]")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val duration = Regex("""(\d+)\s*dakika""").find(doc.text())?.groupValues?.get(1)?.toIntOrNull()

        val watches = doc.select("a[href*=/izle/altyazi/], a[href*=/izle/dublaj/]")
            .map { fixUrl(it.attr("href")) }
            .filter { it.startsWith("http") }
            .distinct()

        val data = if (watches.isEmpty()) url else watches.joinToString("|")

        return newMovieLoadResponse(url, title, TvType.Movie, data) {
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
        var found = false
        val pages = data.split("|").filter { it.contains("/izle/") }

        for (page in pages) {
            try {
                val dil = if (page.contains("/dublaj/")) "0" else "1"
                val doc = app.get(page, headers = reqHeaders()).document
                val filmId = doc.selectFirst("#dilsec")?.attr("data-id")?.trim()
                if (filmId.isNullOrEmpty()) continue

                val altJson = app.post(
                    api("ajax/dataAlternatif3.asp"),
                    headers = reqHeaders(mapOf("X-Requested-With" to "XMLHttpRequest")),
                    referer = page,
                    data = mapOf("filmid" to filmId, "dil" to dil, "s" to "", "b" to "", "bot" to "0")
                ).text

                val root = runCatching { JSONObject(altJson) }.getOrNull() ?: continue
                if (root.optString("status") != "success") continue
                val arr = root.optJSONArray("data") ?: continue

                for (i in 0 until arr.length()) {
                    val alt = arr.optJSONObject(i) ?: continue
                    val altId = alt.optString("id")
                    if (altId.isEmpty()) continue
                    val altName = alt.optString("baslik").ifEmpty { "Alternatif" }
                    val quality = qualityFromIndex(alt.optInt("kalitesi", 0))

                    val embedHtml = app.post(
                        api("ajax/dataEmbed.asp"),
                        headers = reqHeaders(mapOf("X-Requested-With" to "XMLHttpRequest")),
                        referer = page,
                        data = mapOf("id" to altId)
                    ).text

                    if (emitFromEmbed(embedHtml, page, altName, quality, subtitleCallback, callback)) {
                        found = true
                    }
                }
            } catch (_: Exception) {
                // tek bir dil/alternatif bozuksa digerlerine devam et
            }
        }
        return found
    }

    private suspend fun emitFromEmbed(
        html: String,
        referer: String,
        altName: String,
        quality: Int,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (html.isBlank()) return false
        val label = "$name $altName"

        val doc = runCatching { Jsoup.parse(html) }.getOrNull()
        val src = doc?.selectFirst("iframe[src]")?.attr("src")?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc?.selectFirst("video[src]")?.attr("src")?.trim()?.takeIf { it.isNotEmpty() }

        if (src.isNullOrEmpty()) {
            val direct = findMedia(html)
            return if (direct != null) emit(direct, label, quality, referer, callback) else false
        }

        val abs = fixUrl(src)

        // dogrudan medya adresi
        if (isMediaUrl(abs)) {
            return emit(abs, label, quality, referer, callback)
        }

        // iframe icinde baska bir sayfa: medya adresini ara
        val nested = runCatching {
            app.get(abs, headers = reqHeaders(mapOf("Referer" to referer, "Accept" to "*/*"))).text
        }.getOrNull()

        if (!nested.isNullOrEmpty()) {
            val media = findMedia(nested) ?: findMedia(runCatching { getAndUnpack(nested) }.getOrNull() ?: "")
            if (media != null) return emit(media, label, quality, referer, callback)
        }

        // bilinen bir oynatici ise CloudStream'in extractor havuzunu dene
        return runCatching {
            loadExtractor(abs, referer, subtitleCallback, callback)
        }.getOrDefault(false)
    }

    private fun findMedia(text: String): String? {
        if (text.isEmpty()) return null
        val rx = Regex("""https?://[^"'\s\\<>]+?\.(?:m3u8|mp4)(?:[^"'\s\\<>]*)""")
        val cand = rx.findAll(text)
            .map { it.value }
            .filter { !it.contains("rekla") && !it.contains("banner") && !it.contains("/ads/") }
            .filter { !it.contains("vid-onu") && !it.contains("/i/malker") }
            .toList()
        return cand.firstOrNull { it.contains(".m3u8") } ?: cand.firstOrNull()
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

    private fun qualityFromIndex(idx: Int): Int = when (idx) {
        1 -> Qualities.P2160.value
        2 -> Qualities.P1080.value
        3 -> Qualities.P720.value
        4 -> Qualities.P480.value
        5 -> Qualities.P360.value
        else -> Qualities.Unknown.value
    }
}
