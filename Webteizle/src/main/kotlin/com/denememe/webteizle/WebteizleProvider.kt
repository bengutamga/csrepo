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
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.nicehttp.NiceResponse
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.nio.charset.Charset

class WebteizleProvider : MainAPI() {
    override var mainUrl = "https://webteizle.info/"
    override var name = "Webteizle"
    override var lang = "tr"
    override val supportedTypes = setOf(TvType.Movie)
    override val hasMainPage = true
    override val hasQuickSearch = false

    private val ua =
        "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private fun api(path: String): String = mainUrl.trimEnd('/') + "/" + path.trimStart('/')

    private fun reqHeaders(extra: Map<String, String> = emptyMap()): Map<String, String> =
        mapOf(
            "User-Agent" to ua,
            "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8"
        ) + extra

    private fun ajaxHeaders(extra: Map<String, String> = emptyMap()): Map<String, String> =
        reqHeaders(
            mapOf(
                "X-Requested-With" to "XMLHttpRequest",
                "Accept" to "application/json, text/javascript, */*; q=0.01",
                "Sec-Fetch-Dest" to "empty",
                "Sec-Fetch-Mode" to "cors",
                "Sec-Fetch-Site" to "same-origin"
            ) + extra
        )

    /** Site windows-1254 kullaniyor; gecerli UTF-8 degilse o sekilde coz. */
    private fun decode(bytes: ByteArray): String {
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (utf8.contains('\uFFFD')) String(bytes, Charset.forName("windows-1254")) else utf8
    }

    private fun NiceResponse.html(): Document {
        val bytes = body?.bytes()
        return if (bytes != null) Jsoup.parse(bytes.inputStream(), "windows-1254", url)
        else Jsoup.parse(text)
    }

    private fun NiceResponse.jsonText(): String {
        val bytes = body?.bytes()
        return if (bytes != null) decode(bytes) else text
    }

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
            parseCards(app.get(url, headers = reqHeaders()).html())
        } catch (_: Exception) {
            emptyList()
        }
        return newHomePageResponse(request.name, items, key == "film-izle" && items.isNotEmpty())
    }

    // ------------------------------------------------------------------- arama

    /**
     * Sitenin kendi canli arama ucu. /filtre?a=... Cloudflare tarafindan 403 ile
     * kapatildigi icin bu JSON uc kullaniliyor.
     */
    override suspend fun search(query: String, page: Int): SearchResponseList {
        val items = try {
            searchAjax(query)
        } catch (_: Exception) {
            emptyList()
        }
        return newSearchResponseList(items, false)
    }

    private suspend fun searchAjax(query: String): List<SearchResponse> {
        val res = app.post(
            api("ajax/arama.asp"),
            headers = ajaxHeaders(),
            referer = mainUrl,
            data = mapOf("q" to query)
        )
        val root = JSONObject(res.jsonText())
        if (root.optString("status") != "success") return emptyList()
        val groups = root.optJSONObject("results") ?: return emptyList()

        val out = LinkedHashMap<String, SearchResponse>()
        val keys = groups.keys()
        while (keys.hasNext()) {
            val group = groups.optJSONObject(keys.next()) ?: continue
            val arr = group.optJSONArray("results") ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url").trim()
                if (url.isEmpty()) continue
                val rawTitle = o.optString("title").trim()
                if (rawTitle.isEmpty()) continue
                val year = Regex("""\((\d{4})\)""").find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()
                val title = rawTitle.replace(Regex("""\s*\(\d{4}\)\s*$"""), "").trim()
                val img = o.optString("image").trim()
                val res2 = newMovieSearchResponse(title, fixUrl(url), TvType.Movie) {
                    this.posterUrl = img.takeIf { it.isNotEmpty() }?.let { fixUrl(it) }
                    this.year = year
                }
                out[res2.url] = res2
            }
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------- liste karti

    private fun parseCards(doc: Document): List<SearchResponse> {
        val out = LinkedHashMap<String, SearchResponse>()

        doc.select("div.card.golgever").forEach { card ->
            cardToResponse(card)?.let { out[it.url] = it }
        }
        doc.select("a.card.golge").forEach { card ->
            sliderToResponse(card)?.let { out[it.url] = it }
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
        val doc = app.get(url, headers = reqHeaders()).html()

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

        // Detay sayfasindaki /izle/ linkleri arasinda baska filmlerin (oneriler)
        // linkleri de var; sadece bu filmin slug'ina ait olanlari al.
        val slug = url.trimEnd('/').substringAfterLast('/')
        var watches = doc.select("a[href*=/izle/altyazi/], a[href*=/izle/dublaj/]")
            .map { fixUrl(it.attr("href")) }
            .filter { it.startsWith("http") && it.contains("/$slug") }
            .distinct()

        if (watches.isEmpty()) {
            watches = listOf(
                api("izle/dublaj/$slug"),
                api("izle/altyazi/$slug")
            )
        }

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
                val doc = app.get(page, headers = reqHeaders()).html()
                val filmId = doc.selectFirst("#dilsec")?.attr("data-id")?.trim()
                if (filmId.isNullOrEmpty()) continue

                val altJson = app.post(
                    api("ajax/dataAlternatif3.asp"),
                    headers = ajaxHeaders(),
                    referer = page,
                    data = mapOf("filmid" to filmId, "dil" to dil, "s" to "", "b" to "", "bot" to "0")
                ).jsonText()

                val root = runCatching { JSONObject(altJson) }.getOrNull() ?: continue
                if (root.optString("status") != "success") continue
                val arr = root.optJSONArray("data") ?: continue

                for (i in 0 until arr.length()) {
                    val alt = arr.optJSONObject(i) ?: continue
                    val altId = alt.optString("id")
                    if (altId.isEmpty()) continue
                    val altName = alt.optString("baslik").ifEmpty { "Alternatif" }.trim()
                    val quality = qualityFromIndex(alt.optInt("kalitesi", -1))

                    val embedHtml = app.post(
                        api("ajax/dataEmbed.asp"),
                        headers = ajaxHeaders(),
                        referer = page,
                        data = mapOf("id" to altId)
                    ).jsonText()

                    // Turnstile/reCAPTCHA kapisi olan alternatifleri atla
                    if (embedHtml.contains("reCAPTCHA", true) || embedHtml.contains("turnstile", true)) continue

                    val playerUrl = playerUrlFromEmbed(embedHtml) ?: continue
                    val ok = resolvePlayer(playerUrl, page, altName, quality, subtitleCallback, callback)
                    // FileMoon gibi dogrudan dis adresler loadExtractor ile cozulur
                    if (!ok) {
                        runCatching {
                            loadExtractor(playerUrl, page, subtitleCallback, callback)
                        }.getOrDefault(false).let { if (it) found = true }
                    } else {
                        found = true
                    }
                }
            } catch (_: Exception) {
                // tek bir dil/alternatif bozuksa digerlerine devam et
            }
        }
        return found
    }

    /**
     * dataEmbed.asp icerigi: <script>vidmoly('r3lx4i93n48a','rv1');</script>
     * player.js'deki fonksiyon adlarina gore gercek oynatici adresini kurar.
     */
    private fun playerUrlFromEmbed(html: String): String? {
        val m = Regex("""([A-Za-z]+)\('([^']+)'""").find(html) ?: return null
        val fn = m.groupValues[1]
        val id = m.groupValues[2]
        return when (fn) {
            "vidmoly" -> api("player/vidmoly.asp?v=$id")
            "okru" -> api("player/ok.ru.asp?v=$id")
            "pixel" -> api("player/pixel.asp?v=$id")
            "mailru" -> api("player/video-mail-ru.asp?v=$id")
            "filemoon" -> "https://bysezoxexe.com/e/$id"
            else -> null
        }
    }

    private suspend fun resolvePlayer(
        playerUrl: String,
        referer: String,
        altName: String,
        quality: Int,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val label = "$name $altName"
        val html = try {
            app.get(playerUrl, headers = reqHeaders(mapOf("Referer" to referer, "Accept" to "text/html,*/*")), referer = referer).text
        } catch (_: Exception) {
            return false
        }

        val iframe = Regex("""<iframe[^>]+src=["']([^"']+)["']""").find(html)?.groupValues?.get(1)?.trim()
        if (!iframe.isNullOrEmpty()) {
            val target = if (iframe.startsWith("//")) "https:$iframe" else fixUrl(iframe)

            // bilinen oynaticilari CloudStream extractor havuzuna birak
            val extracted = runCatching {
                loadExtractor(target, playerUrl, subtitleCallback, callback)
            }.getOrDefault(false)
            if (extracted) return true

            // extractor tanimadiysa sayfadan m3u8/mp4 cikar
            val page = runCatching {
                app.get(target, headers = reqHeaders(mapOf("Referer" to playerUrl)), referer = playerUrl).text
            }.getOrNull()
            if (!page.isNullOrEmpty()) {
                val media = findMedia(page) ?: findMedia(runCatching { getAndUnpack(page) }.getOrNull() ?: "")
                if (media != null) return emit(media, label, quality, playerUrl, callback)
            }
        }

        val direct = findMedia(html)
        if (direct != null) return emit(direct, label, quality, playerUrl, callback)
        return false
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

    /** player.js: kalitesi = ["4K","1080p","720p","480p","360p"] dizisinin indeksi. */
    private fun qualityFromIndex(idx: Int): Int = when (idx) {
        0 -> Qualities.P2160.value
        1 -> Qualities.P1080.value
        2 -> Qualities.P720.value
        3 -> Qualities.P480.value
        4 -> Qualities.P360.value
        else -> Qualities.Unknown.value
    }
}
