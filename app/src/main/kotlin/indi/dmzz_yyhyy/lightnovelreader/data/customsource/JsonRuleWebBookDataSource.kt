package indi.dmzz_yyhyy.lightnovelreader.data.customsource

import android.net.Uri
import androidx.core.net.toUri
import io.nightfish.lightnovelreader.api.book.BookInformation
import io.nightfish.lightnovelreader.api.book.BookVolumes
import io.nightfish.lightnovelreader.api.book.ChapterContent
import io.nightfish.lightnovelreader.api.book.ChapterInformation
import io.nightfish.lightnovelreader.api.book.MutableBookInformation
import io.nightfish.lightnovelreader.api.book.MutableChapterContent
import io.nightfish.lightnovelreader.api.book.Volume
import io.nightfish.lightnovelreader.api.book.WordCount
import io.nightfish.lightnovelreader.api.content.builder.ContentBuilder
import io.nightfish.lightnovelreader.api.content.builder.image
import io.nightfish.lightnovelreader.api.content.builder.simpleText
import io.nightfish.lightnovelreader.api.explore.ExploreBooksRow
import io.nightfish.lightnovelreader.api.explore.ExploreDisplayBook
import io.nightfish.lightnovelreader.api.util.Cache
import io.nightfish.lightnovelreader.api.util.local
import io.nightfish.lightnovelreader.api.web.WebBookDataSource
import io.nightfish.lightnovelreader.api.web.explore.AbstractDefaultExplorePageProvider
import io.nightfish.lightnovelreader.api.web.explore.ExploreExpandedPageDataSource
import io.nightfish.lightnovelreader.api.web.explore.ExplorePageProvider
import io.nightfish.lightnovelreader.api.web.explore.ExploreTapPageDataSource
import io.nightfish.lightnovelreader.api.web.explore.filter.Filter
import io.nightfish.lightnovelreader.api.web.search.AbstractSearchProvider
import io.nightfish.lightnovelreader.api.web.search.SearchProvider
import io.nightfish.lightnovelreader.api.web.search.SearchResult
import io.nightfish.lightnovelreader.api.web.search.SearchType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.Charset
import java.time.LocalDateTime
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Generic JSON-rule driven [WebBookDataSource] powered by OkHttp + Jsoup.
 * Emits native 1.2.4 [SimpleTextComponentData] & [ImageComponentData] via [ContentBuilder].
 */
class JsonRuleWebBookDataSource(
    val rule: CustomSourceRule
) : WebBookDataSource {
    companion object {
        private const val PARAGRAPH_INDENT = "\u3000\u3000"
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val MAX_NEXT_PAGES = 15
        private val BLOCK_TAGS = setOf(
            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6",
            "li", "blockquote", "pre", "section", "article", "tr", "hr"
        )
        private val SKIP_TAGS = setOf("script", "style", "noscript", "head", "title")

        private val sharedHttpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    override val id: Int = rule.numericId
    override val permits: Int = 8
    override val cache: Cache = Cache(maxCountEachType = 200, timeout = 30 * 60 * 1000)
    override val imageHeader: Map<String, String> = buildMap {
        put("User-Agent", DEFAULT_UA)
        put("Referer", "${rule.baseUrl.trimEnd('/')}/")
        putAll(rule.headers)
        putAll(rule.imageHeaders)
    }

    private val _isOffLineFlow = MutableStateFlow(false)
    override val offLine: Boolean get() = _isOffLineFlow.value
    override val isOffLineFlow: StateFlow<Boolean> = _isOffLineFlow

    private val tocUrlCache = ConcurrentHashMap<String, String>()
    private val chapterListCache = ConcurrentHashMap<String, List<ChapterInformation>>()

    override suspend fun isOffLine(): Boolean {
        val ok = runCatching { fetchDocument(rule.baseUrl) != null }.getOrDefault(false)
        _isOffLineFlow.value = !ok
        return !ok
    }

    override val searchProvider: SearchProvider = object : AbstractSearchProvider() {
        init {
            registerSearchType(
                typeId = "default",
                name = "搜索".local(),
                tip = "在 ${rule.name} 中搜索书名或作者".local()
            )
        }

        override fun search(searchType: SearchType, keyword: String): Flow<SearchResult> = flow {
            val sRule = rule.search
            if (sRule == null || keyword.isBlank()) {
                emit(SearchResult.Empty())
                return@flow
            }
            val encodedKey = runCatching { URLEncoder.encode(keyword, rule.charset) }
                .getOrElse { URLEncoder.encode(keyword, "UTF-8") }
            val url = resolveUrl(
                rule.baseUrl,
                sRule.url.replace("{{key}}", encodedKey).replace("{{page}}", "1")
            )
            val body = sRule.body.replace("{{key}}", encodedKey).replace("{{page}}", "1")
            val doc = runCatching { fetchDocument(url, sRule.method, body) }.getOrNull()
            if (doc == null) {
                emit(SearchResult.Error("无法连接到 ${rule.name}"))
                return@flow
            }
            val items = selectSafe(doc, sRule.list)
            var count = 0
            for (el in items) {
                val title = evalRule(el, sRule.title, doc.location())
                val rawBookUrl = evalRule(el, sRule.bookUrl, doc.location())
                if (title.isBlank() || rawBookUrl.isBlank()) continue
                val bookId = normalizeBookId(rawBookUrl)
                val cover = evalUrlRule(el, sRule.cover, doc.location())
                val author = evalRule(el, sRule.author, doc.location())
                val intro = evalRule(el, sRule.intro, doc.location())
                emit(
                    SearchResult.MultipleBook(
                        MutableBookInformation(
                            id = bookId,
                            title = title,
                            subtitle = "",
                            coverUrl = cover.toUri(),
                            author = author,
                            description = intro,
                            tags = emptyList(),
                            publishingHouse = rule.name,
                            wordCount = WordCount(0),
                            lastUpdated = LocalDateTime.now(),
                            isComplete = false
                        )
                    )
                )
                count++
            }
            if (count == 0) emit(SearchResult.Empty()) else emit(SearchResult.End())
        }.flowOn(Dispatchers.IO)
    }

    override val explorePageProvider: ExplorePageProvider = object : AbstractDefaultExplorePageProvider() {
        init {
            val exp = rule.explore
            if (exp != null && exp.tabs.isNotEmpty() && exp.list.isNotBlank()) {
                exp.tabs.forEachIndexed { idx, tab ->
                    val expandedId = "${rule.id}_exp_$idx"
                    registerExpandedPageDataSource(expandedId, createExpandedSource(tab, exp))
                    registerTapPage(
                        id = "${rule.id}_tab_$idx",
                        exploreTapPageDataSource = object : ExploreTapPageDataSource {
                            override val title: String = tab.name
                            override fun getRowsFlow(): Flow<List<ExploreBooksRow>> = flow {
                                val books = loadExplorePage(tab, exp, 1).map {
                                    ExploreDisplayBook(
                                        id = it.id,
                                        title = it.title,
                                        author = it.author,
                                        coverUri = it.coverUri
                                    )
                                }
                                if (books.isNotEmpty()) {
                                    emit(
                                        listOf(
                                            ExploreBooksRow(
                                                title = tab.name,
                                                bookList = books,
                                                expandable = true,
                                                expandedPageDataSourceId = expandedId
                                            )
                                        )
                                    )
                                } else {
                                    emit(emptyList())
                                }
                            }.flowOn(Dispatchers.IO)
                        }
                    )
                }
            }
        }
    }

    private fun createExpandedSource(
        tab: ExploreTabRule,
        exp: ExploreRule
    ): ExploreExpandedPageDataSource = object : ExploreExpandedPageDataSource {
        override val title: String = tab.name
        override val filters: List<Filter<*>> = emptyList()
        private val targetPage = MutableStateFlow(1)

        override fun loadMore() {
            targetPage.value = targetPage.value + 1
        }

        override fun getResultFlow(): Flow<SearchResult> = flow {
            targetPage.value = 1
            var currentPage = 1
            val supportsPaging = tab.url.contains("{{page}}")
            while (true) {
                targetPage.first { it >= currentPage }
                val books = loadExplorePage(tab, exp, currentPage)
                if (books.isEmpty()) {
                    emit(SearchResult.End())
                    return@flow
                }
                books.forEach { emit(SearchResult.MultipleBook(it)) }
                if (!supportsPaging) {
                    emit(SearchResult.End())
                    return@flow
                }
                currentPage++
            }
        }.flowOn(Dispatchers.IO)
    }

    private fun loadExplorePage(tab: ExploreTabRule, exp: ExploreRule, page: Int): List<BookInformation> {
        val url = resolveUrl(rule.baseUrl, tab.url.replace("{{page}}", page.toString()))
        val doc = runCatching { fetchDocument(url) }.getOrNull() ?: return emptyList()
        return selectSafe(doc, exp.list).mapNotNull { el ->
            val title = evalRule(el, exp.title, doc.location())
            val rawUrl = evalRule(el, exp.bookUrl, doc.location())
            if (title.isBlank() || rawUrl.isBlank()) return@mapNotNull null
            MutableBookInformation(
                id = normalizeBookId(rawUrl),
                title = title,
                subtitle = "",
                coverUrl = evalUrlRule(el, exp.cover, doc.location()).toUri(),
                author = evalRule(el, exp.author, doc.location()),
                description = "",
                tags = emptyList(),
                publishingHouse = rule.name,
                wordCount = WordCount(0),
                lastUpdated = LocalDateTime.now(),
                isComplete = false
            )
        }
    }

    override suspend fun getBookInformation(id: String): BookInformation {
        val dRule = rule.detail ?: return BookInformation.empty(id)
        val url = buildUrl(dRule.url, "{{id}}", id)
        val doc = runCatching { fetchDocument(url) }.getOrNull() ?: return BookInformation.empty(id)

        val title = evalRule(doc, dRule.title, doc.location())
        if (title.isBlank()) return BookInformation.empty(id)
        val author = evalRule(doc, dRule.author, doc.location())
        val cover = evalUrlRule(doc, dRule.cover, doc.location())
        val description = evalRule(doc, dRule.description, doc.location())
        val tags = evalListRule(doc, dRule.tags, doc.location())
        val statusText = evalRule(doc, dRule.status, doc.location())
        val isComplete = statusText.contains("完结") || statusText.contains("完本") || statusText.contains("已完成")
        val wordCountNum = parseWordCount(evalRule(doc, dRule.wordCount, doc.location()))
        val tocUrl = evalUrlRule(doc, dRule.tocUrl, doc.location())
        if (tocUrl.isNotBlank()) {
            tocUrlCache[id] = tocUrl
        }

        return MutableBookInformation(
            id = id,
            title = title,
            subtitle = "",
            coverUrl = cover.toUri(),
            author = author,
            description = description,
            tags = tags,
            publishingHouse = rule.name,
            wordCount = WordCount(wordCountNum),
            lastUpdated = LocalDateTime.now(),
            isComplete = isComplete
        )
    }

    override suspend fun getBookVolumes(id: String): BookVolumes {
        val tRule = rule.toc ?: return BookVolumes.empty(id)
        val targetUrl = tocUrlCache[id]
            ?: if (tRule.url.isNotBlank()) buildUrl(tRule.url, "{{id}}", id)
            else buildUrl(rule.detail?.url.orEmpty(), "{{id}}", id)

        val doc = runCatching { fetchDocument(targetUrl) }.getOrNull() ?: return BookVolumes.empty(id)
        val volumes = mutableListOf<Volume>()

        if (tRule.volumeList.isNotBlank()) {
            val volEls = selectSafe(doc, tRule.volumeList)
            volEls.forEachIndexed { vIdx, volEl ->
                val vTitle = evalRule(volEl, tRule.volumeTitle, doc.location()).ifBlank { "第 ${vIdx + 1} 卷" }
                val chapters = selectSafe(volEl, tRule.chapterList).mapNotNull { chEl ->
                    val chTitle = evalRule(chEl, tRule.chapterTitle, doc.location())
                    val chUrl = evalUrlRule(chEl, tRule.chapterUrl, doc.location())
                    if (chTitle.isBlank() || chUrl.isBlank()) null
                    else ChapterInformation(id = normalizeBookId(chUrl), title = chTitle)
                }
                if (chapters.isNotEmpty()) {
                    volumes.add(Volume(volumeId = "${id}_v$vIdx", volumeTitle = vTitle, chapters = chapters))
                }
            }
        }

        if (volumes.isEmpty()) {
            val chapters = selectSafe(doc, tRule.chapterList).mapNotNull { chEl ->
                val chTitle = evalRule(chEl, tRule.chapterTitle, doc.location())
                val chUrl = evalUrlRule(chEl, tRule.chapterUrl, doc.location())
                if (chTitle.isBlank() || chUrl.isBlank()) null
                else ChapterInformation(id = normalizeBookId(chUrl), title = chTitle)
            }
            if (chapters.isNotEmpty()) {
                volumes.add(Volume(volumeId = "${id}_v0", volumeTitle = "正文", chapters = chapters))
            }
        }

        val flat = volumes.flatMap { it.chapters }
        if (flat.isNotEmpty()) {
            chapterListCache[id] = flat
        }
        return BookVolumes(id, volumes)
    }

    override suspend fun getChapterContent(chapterId: String, bookId: String): ChapterContent {
        val cRule = rule.content ?: return ChapterContent.empty(chapterId)
        val chapterList = chapterListCache[bookId] ?: getBookVolumes(bookId).volumes.flatMap { it.chapters }
        val idx = chapterList.indexOfFirst { it.id == chapterId }
        val fallbackTitle = chapterList.getOrNull(idx)?.title.orEmpty()
        val lastChapter = if (idx > 0) chapterList[idx - 1].id else ""
        val nextChapter = if (idx >= 0 && idx + 1 < chapterList.size) chapterList[idx + 1].id else ""

        val firstUrl = buildUrl(cRule.url, "{{chapterId}}", chapterId)
        val visited = linkedSetOf<String>()
        var currentUrl: String? = firstUrl
        var pageTitle = ""
        val builder = ContentBuilder()

        while (!currentUrl.isNullOrBlank() && visited.size < MAX_NEXT_PAGES && visited.add(currentUrl)) {
            val doc = runCatching { fetchDocument(currentUrl) }.getOrNull() ?: break
            if (pageTitle.isBlank() && cRule.title.isNotBlank()) {
                pageTitle = evalRule(doc, cRule.title, doc.location())
            }
            val bodyEl = selectSafe(doc, cRule.body).firstOrNull()
            if (bodyEl != null) {
                val clone = bodyEl.clone()
                cRule.remove.forEach { remSel ->
                    runCatching { clone.select(remSel).remove() }
                }
                appendElementToContentBuilder(clone, doc.location(), builder)
            }
            currentUrl = if (cRule.nextPage.isNotBlank()) {
                val nextUrl = evalUrlRule(doc, cRule.nextPage, doc.location())
                if (nextUrl.isNotBlank() && nextUrl != currentUrl && nextUrl != nextChapter &&
                    !nextUrl.endsWith(nextChapter)
                ) nextUrl else null
            } else null
        }

        val jsonObj = builder.build()
        return MutableChapterContent(
            id = chapterId,
            title = pageTitle.ifBlank { fallbackTitle },
            content = jsonObj,
            lastChapter = lastChapter,
            nextChapter = nextChapter
        )
    }

    private fun appendElementToContentBuilder(root: Element, pageUrl: String, builder: ContentBuilder) {
        val paragraphs = mutableListOf<String>()
        val inline = StringBuilder()

        fun flushInline() {
            val cleaned = inline.toString()
                .replace('\u00A0', ' ')
                .replace(Regex("[ \\t\\x0B\\f\\r\\n]+"), " ")
                .trim { it.isWhitespace() || it == '\u3000' }
            inline.clear()
            if (cleaned.isNotEmpty()) {
                paragraphs.add("$PARAGRAPH_INDENT$cleaned")
            }
        }

        fun flushParagraphs() {
            flushInline()
            if (paragraphs.isNotEmpty()) {
                builder.simpleText(paragraphs.joinToString("\n\n"))
                paragraphs.clear()
            }
        }

        fun walk(node: Node) {
            when (node) {
                is TextNode -> inline.append(node.wholeText)
                is Element -> {
                    val tag = node.tagName().lowercase(Locale.ROOT)
                    if (tag in SKIP_TAGS) return
                    if (tag == "br") {
                        flushInline()
                        return
                    }
                    if (tag == "img") {
                        val src = node.attr("data-src")
                            .ifBlank { node.attr("data-original") }
                            .ifBlank { node.attr("src") }
                            .trim()
                        if (src.isNotEmpty() && !src.startsWith("data:", true)) {
                            flushParagraphs()
                            builder.image(resolveUrl(pageUrl, src).toUri())
                        }
                        return
                    }
                    val isBlock = tag in BLOCK_TAGS
                    if (isBlock) flushInline()
                    for (child in node.childNodes()) walk(child)
                    if (isBlock) flushInline()
                }
            }
        }

        walk(root)
        flushParagraphs()
    }

    private fun fetchDocument(url: String, method: String = "GET", postBody: String = ""): Document? {
        val reqBuilder = Request.Builder().url(url)
        val mergedHeaders = buildMap {
            put("User-Agent", DEFAULT_UA)
            put("Referer", "${rule.baseUrl.trimEnd('/')}/")
            putAll(rule.headers)
        }
        mergedHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
        if (method.equals("POST", ignoreCase = true)) {
            val mediaType = "application/x-www-form-urlencoded; charset=${rule.charset}".toMediaTypeOrNull()
            reqBuilder.post(postBody.toRequestBody(mediaType))
        } else {
            reqBuilder.get()
        }
        sharedHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val bytes = resp.body.bytes()
            val cs = runCatching { Charset.forName(rule.charset) }.getOrDefault(Charsets.UTF_8)
            val html = String(bytes, cs)
            return Jsoup.parse(html, resp.request.url.toString())
        }
    }

    private fun buildUrl(template: String, placeholder: String, value: String): String {
        val raw = if (template.isBlank()) value else template.replace(placeholder, value)
        return resolveUrl(rule.baseUrl, raw)
    }

    private fun normalizeBookId(rawUrl: String): String {
        val resolved = resolveUrl(rule.baseUrl, rawUrl)
        val base = rule.baseUrl.trimEnd('/')
        return if (resolved.startsWith(base, ignoreCase = true)) {
            resolved.removePrefix(base).ifBlank { "/" }
        } else resolved
    }

    private fun evalUrlRule(root: Element, expr: String, baseUrl: String): String {
        val raw = evalRule(root, expr, baseUrl)
        return if (raw.isBlank()) "" else resolveUrl(baseUrl, raw)
    }

    private fun evalListRule(root: Element, expr: String, baseUrl: String): List<String> {
        if (expr.isBlank()) return emptyList()
        val (selectorPart, regexPart) = splitRegex(expr)
        val (css, attr) = splitAttr(selectorPart)
        val els = if (css.isBlank()) listOf(root) else selectSafe(root, css)
        return els.mapNotNull { el ->
            extractAttr(el, attr, baseUrl).let { applyRegex(it, regexPart) }.trim().takeIf { it.isNotEmpty() }
        }.distinct()
    }

    private fun evalRule(root: Element, expr: String, baseUrl: String): String {
        if (expr.isBlank()) return ""
        val alternatives = expr.split("||")
        for (alt in alternatives) {
            val (selectorPart, regexPart) = splitRegex(alt.trim())
            val (css, attr) = splitAttr(selectorPart)
            val target = if (css.isBlank()) root else selectSafe(root, css).firstOrNull()
            if (target != null) {
                val raw = extractAttr(target, attr, baseUrl)
                val cleaned = applyRegex(raw, regexPart).trim()
                if (cleaned.isNotEmpty()) return cleaned
            }
        }
        return ""
    }

    private fun splitRegex(expr: String): Pair<String, Pair<String, String>?> {
        val idx = expr.indexOf("##")
        if (idx < 0) return expr to null
        val sel = expr.substring(0, idx).trim()
        val rest = expr.substring(idx + 2)
        val idx2 = rest.indexOf("##")
        return if (idx2 >= 0) {
            sel to (rest.substring(0, idx2) to rest.substring(idx2 + 2))
        } else {
            sel to (rest to "")
        }
    }

    private fun splitAttr(expr: String): Pair<String, String> {
        val idx = expr.lastIndexOf('@')
        if (idx < 0) return expr.trim() to "text"
        val css = expr.substring(0, idx).trim()
        val attr = expr.substring(idx + 1).trim().ifBlank { "text" }
        return css to attr
    }

    private fun extractAttr(el: Element, attr: String, baseUrl: String): String = when (attr.lowercase(Locale.ROOT)) {
        "text" -> el.text()
        "owntext", "textnodes" -> el.ownText()
        "html" -> el.html()
        "href" -> el.attr("href").ifBlank { el.absUrl("href") }
        "src" -> el.attr("src").ifBlank { el.absUrl("src") }
        else -> el.attr(attr)
    }

    private fun applyRegex(input: String, regexPair: Pair<String, String>?): String {
        if (regexPair == null || regexPair.first.isEmpty()) return input
        return runCatching { input.replace(Regex(regexPair.first), regexPair.second) }.getOrDefault(input)
    }

    private fun selectSafe(root: Element, css: String): List<Element> {
        if (css.isBlank()) return emptyList()
        return runCatching { root.select(css) }.getOrDefault(emptyList())
    }

    private fun resolveUrl(baseUrl: String, relative: String): String {
        val trimmed = relative.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) return trimmed
        if (trimmed.startsWith("//")) return "https:$trimmed"
        return runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrDefault(trimmed)
    }

    private fun parseWordCount(text: String): Int {
        val m = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*(万|w|W|千|k|K)?").find(text) ?: return 0
        val num = m.groupValues[1].toDoubleOrNull() ?: return 0
        return when (m.groupValues[2].lowercase(Locale.ROOT)) {
            "万", "w" -> (num * 10000).toInt()
            "千", "k" -> (num * 1000).toInt()
            else -> num.toInt()
        }
    }
}
