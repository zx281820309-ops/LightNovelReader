package indi.dmzz_yyhyy.lightnovelreader.data.customsource

import android.net.Uri
import io.nightfish.lightnovelreader.api.book.BookInformation
import io.nightfish.lightnovelreader.api.book.BookVolumes
import io.nightfish.lightnovelreader.api.book.ChapterContent
import io.nightfish.lightnovelreader.api.book.ChapterInformation
import io.nightfish.lightnovelreader.api.book.MutableBookInformation
import io.nightfish.lightnovelreader.api.book.MutableChapterContent
import io.nightfish.lightnovelreader.api.book.Volume
import io.nightfish.lightnovelreader.api.book.WordCount
import io.nightfish.lightnovelreader.api.content.builder.ContentBuilder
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Built-in Syosetu ("成为小说家吧 / 小説家になろう") data source using the official public Narou API
 * and ncode.syosetu.com HTML pages. Available directly inside the in-app Plugin Store.
 */
class SyosetuWebBookDataSource : WebBookDataSource {
    companion object {
        const val PLUGIN_ID = "builtin.syosetu"
        val SOURCE_ID = PLUGIN_ID.hashCode()
        private const val API_URL = "https://api.syosetu.com/novelapi/api/"
        private const val NCODE_BASE = "https://ncode.syosetu.com"
        private const val UA = "LightNovelReader/1.2.4"
        private const val PARAGRAPH_INDENT = "\u3000\u3000"
        private val DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        private val httpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        private val json = Json { ignoreUnknownKeys = true }
    }

    override val id: Int = SOURCE_ID
    override val permits: Int = 8
    override val cache: Cache = Cache(maxCountEachType = 200, timeout = 30 * 60 * 1000)

    private val _isOffLineFlow = MutableStateFlow(false)
    override val offLine: Boolean get() = _isOffLineFlow.value
    override val isOffLineFlow: StateFlow<Boolean> = _isOffLineFlow

    private val chapterListCache = ConcurrentHashMap<String, List<ChapterInformation>>()

    override suspend fun isOffLine(): Boolean {
        val ok = runCatching { fetchText("$API_URL?out=json&lim=1") != null }.getOrDefault(false)
        _isOffLineFlow.value = !ok
        return !ok
    }

    override val searchProvider: SearchProvider = object : AbstractSearchProvider() {
        init {
            registerSearchType("word", "关键词".local(), "输入日文书名、作者或关键词".local())
            registerSearchType("title", "书名".local(), "仅搜索作品标题".local())
        }

        override fun search(searchType: SearchType, keyword: String): Flow<SearchResult> = flow {
            if (keyword.isBlank()) {
                emit(SearchResult.Empty())
                return@flow
            }
            val encoded = URLEncoder.encode(keyword, "UTF-8")
            val titleOnly = if (searchType.type == "title") "&title=1" else ""
            val books = queryApi("out=json&lim=30&order=hyoka&word=$encoded$titleOnly")
            if (books == null) {
                emit(SearchResult.Error("无法连接到 Syosetu API"))
                return@flow
            }
            if (books.isEmpty()) {
                emit(SearchResult.Empty())
                return@flow
            }
            books.forEach { emit(SearchResult.MultipleBook(it)) }
            emit(SearchResult.End())
        }.flowOn(Dispatchers.IO)
    }

    override val explorePageProvider: ExplorePageProvider = object : AbstractDefaultExplorePageProvider() {
        init {
            registerRankingTab("syosetu_hot", "热门排行", listOf("综合高分榜" to "order=hyoka", "日榜人气" to "order=dailypoint", "周榜人气" to "order=weeklypoint"))
            registerRankingTab("syosetu_isekai", "异世界 & 完结", listOf("异世界转生/转移" to "order=hyoka&genre=201-202", "完结高分佳作" to "order=hyoka&type=er"))
        }

        private fun registerRankingTab(tabId: String, tabTitle: String, sections: List<Pair<String, String>>) {
            sections.forEachIndexed { idx, (secTitle, query) ->
                registerExpandedPageDataSource("${tabId}_$idx", createExpandedRanking(secTitle, query))
            }
            registerTapPage(
                id = tabId,
                exploreTapPageDataSource = object : ExploreTapPageDataSource {
                    override val title: String = tabTitle
                    override fun getRowsFlow(): Flow<List<ExploreBooksRow>> = flow {
                        val rows = sections.mapIndexedNotNull { idx, (secTitle, query) ->
                            val list = queryApi("out=json&lim=12&$query").orEmpty()
                            if (list.isEmpty()) null else ExploreBooksRow(
                                title = secTitle,
                                bookList = list.map {
                                    ExploreDisplayBook(it.id, it.title, it.author, it.coverUri)
                                },
                                expandable = true,
                                expandedPageDataSourceId = "${tabId}_$idx"
                            )
                        }
                        emit(rows)
                    }.flowOn(Dispatchers.IO)
                }
            )
        }
    }

    private fun createExpandedRanking(secTitle: String, query: String): ExploreExpandedPageDataSource =
        object : ExploreExpandedPageDataSource {
            override val title: String = secTitle
            override val filters: List<Filter<*>> = emptyList()
            private val targetPage = MutableStateFlow(1)

            override fun loadMore() {
                targetPage.value = targetPage.value + 1
            }

            override fun getResultFlow(): Flow<SearchResult> = flow {
                targetPage.value = 1
                var page = 1
                while (page <= 10) {
                    targetPage.first { it >= page }
                    val st = (page - 1) * 20 + 1
                    val books = queryApi("out=json&lim=20&st=$st&$query").orEmpty()
                    if (books.isEmpty()) {
                        emit(SearchResult.End())
                        return@flow
                    }
                    books.forEach { emit(SearchResult.MultipleBook(it)) }
                    page++
                }
                emit(SearchResult.End())
            }.flowOn(Dispatchers.IO)
        }

    override suspend fun getBookInformation(id: String): BookInformation {
        val ncode = id.lowercase(Locale.ROOT)
        return queryApi("out=json&ncode=$ncode")?.firstOrNull() ?: BookInformation.empty(id)
    }

    override suspend fun getBookVolumes(id: String): BookVolumes {
        val ncode = id.lowercase(Locale.ROOT)
        val volumes = mutableListOf<Volume>()
        var currentVolTitle = "正文"
        var currentChapters = mutableListOf<ChapterInformation>()

        var page = 1
        while (page <= 10) {
            val url = if (page == 1) "$NCODE_BASE/$ncode/" else "$NCODE_BASE/$ncode/?p=$page"
            val html = runCatching { fetchText(url) }.getOrNull() ?: break
            val doc = Jsoup.parse(html, url)

            val listRoot = doc.selectFirst("div.p-eplist, div.index_box")
            if (listRoot == null) {
                // Short story (single page without episode list)
                if (page == 1 && doc.selectFirst("div.p-novel__text, div#novel_honbun") != null) {
                    val title = doc.selectFirst("h1.p-novel__title, p.novel_title")?.text()?.trim().orEmpty().ifBlank { "正文" }
                    currentChapters.add(ChapterInformation(id = "${ncode}_0", title = title))
                }
                break
            }

            for (child in listRoot.children()) {
                when {
                    child.hasClass("p-eplist__chapter-title") || child.hasClass("chapter_title") -> {
                        if (currentChapters.isNotEmpty()) {
                            volumes.add(Volume("${ncode}_v${volumes.size}", currentVolTitle, currentChapters))
                            currentChapters = mutableListOf()
                        }
                        currentVolTitle = child.text().trim().ifBlank { "第 ${volumes.size + 1} 章" }
                    }
                    else -> {
                        val link = child.selectFirst("a.p-eplist__subtitle, dd.subtitle > a, a[href]") ?: continue
                        val href = link.attr("href").trim()
                        val epNum = Regex("/$ncode/(\\d+)/?", RegexOption.IGNORE_CASE).find(href)?.groupValues?.get(1)
                            ?: continue
                        val chTitle = link.text().trim().ifBlank { "第 $epNum 话" }
                        currentChapters.add(ChapterInformation(id = "${ncode}_$epNum", title = chTitle))
                    }
                }
            }

            val hasNextPage = doc.selectFirst("a.c-pager__item--next") != null
            if (!hasNextPage) break
            page++
        }

        if (currentChapters.isNotEmpty()) {
            volumes.add(Volume("${ncode}_v${volumes.size}", currentVolTitle, currentChapters))
        }
        val flat = volumes.flatMap { it.chapters }
        if (flat.isNotEmpty()) chapterListCache[ncode] = flat
        return BookVolumes(id, volumes)
    }

    override suspend fun getChapterContent(chapterId: String, bookId: String): ChapterContent {
        val ncode = bookId.lowercase(Locale.ROOT)
        val epNum = chapterId.substringAfterLast('_')
        val url = if (epNum == "0") "$NCODE_BASE/$ncode/" else "$NCODE_BASE/$ncode/$epNum/"
        val html = runCatching { fetchText(url) }.getOrNull() ?: return ChapterContent.empty(chapterId)
        val doc = Jsoup.parse(html, url)

        val chapterList = chapterListCache[ncode] ?: getBookVolumes(bookId).volumes.flatMap { it.chapters }
        val idx = chapterList.indexOfFirst { it.id == chapterId }
        val lastChapter = if (idx > 0) chapterList[idx - 1].id else ""
        val nextChapter = if (idx >= 0 && idx + 1 < chapterList.size) chapterList[idx + 1].id else ""
        val title = doc.selectFirst("h1.p-novel__title, p.novel_subtitle")?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: chapterList.getOrNull(idx)?.title.orEmpty()

        val bodyBlocks = doc.select("div.p-novel__text, div#novel_honbun")
        val paragraphs = mutableListOf<String>()
        for (block in bodyBlocks) {
            val ps = block.select("p")
            if (ps.isNotEmpty()) {
                for (p in ps) {
                    val line = p.text().trim { it.isWhitespace() || it == '\u3000' }
                    if (line.isNotEmpty()) paragraphs.add("$PARAGRAPH_INDENT$line")
                }
            } else {
                val line = block.text().trim { it.isWhitespace() || it == '\u3000' }
                if (line.isNotEmpty()) paragraphs.add("$PARAGRAPH_INDENT$line")
            }
        }

        val contentJson = ContentBuilder().apply {
            if (paragraphs.isNotEmpty()) simpleText(paragraphs.joinToString("\n\n"))
        }.build()

        return MutableChapterContent(
            id = chapterId,
            title = title,
            content = contentJson,
            lastChapter = lastChapter,
            nextChapter = nextChapter
        )
    }

    private fun queryApi(params: String): List<BookInformation>? {
        val raw = runCatching { fetchText("$API_URL?$params") }.getOrNull() ?: return null
        return runCatching {
            val arr = json.parseToJsonElement(raw).jsonArray
            arr.drop(1).mapNotNull { el -> parseNovelJson(el.jsonObject) }
        }.getOrNull()
    }

    private fun parseNovelJson(obj: JsonObject): BookInformation? {
        val ncode = obj["ncode"]?.jsonPrimitive?.contentOrNull?.lowercase(Locale.ROOT) ?: return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isBlank()) return null
        val author = obj["writer"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val story = obj["story"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val keywords = obj["keyword"]?.jsonPrimitive?.contentOrNull
            ?.split(Regex("\\s+"))?.filter { it.isNotBlank() }.orEmpty()
        val length = obj["length"]?.jsonPrimitive?.intOrNull ?: 0
        val isComplete = obj["end"]?.jsonPrimitive?.intOrNull == 0
        val updatedStr = obj["general_lastup"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val updated = runCatching { LocalDateTime.parse(updatedStr, DATE_FMT) }.getOrElse { LocalDateTime.now() }

        return MutableBookInformation(
            id = ncode,
            title = title,
            subtitle = ncode.uppercase(Locale.ROOT),
            coverUrl = Uri.EMPTY,
            author = author,
            description = story,
            tags = keywords,
            publishingHouse = "小説家になろう",
            wordCount = WordCount(length),
            lastUpdated = updated,
            isComplete = isComplete
        )
    }

    private fun fetchText(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return resp.body.string()
        }
    }
}
