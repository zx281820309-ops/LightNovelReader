package indi.dmzz_yyhyy.lightnovelreader.data.customsource

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Open, declarative JSON rule schema for custom web book data sources.
 * Supports Jsoup CSS selectors with optional `@attr` extraction, `||` fallback chains,
 * and `##regex##replacement` cleanup.
 */
@Serializable
data class CustomSourceRule(
    val id: String,
    val name: String,
    val provider: String = "",
    val version: String = "1.0.0",
    val description: String = "",
    val baseUrl: String,
    val charset: String = "UTF-8",
    val headers: Map<String, String> = emptyMap(),
    val imageHeaders: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val search: SearchRule? = null,
    val detail: DetailRule? = null,
    val toc: TocRule? = null,
    val content: ContentRule? = null,
    val explore: ExploreRule? = null
) {
    val numericId: Int
        get() = "custom_source:$id".hashCode()
}

@Serializable
data class SearchRule(
    val url: String,
    val method: String = "GET",
    val body: String = "",
    val list: String,
    val title: String,
    val author: String = "",
    val cover: String = "",
    val intro: String = "",
    val bookUrl: String
)

@Serializable
data class DetailRule(
    val url: String = "",
    val title: String = "",
    val author: String = "",
    val cover: String = "",
    val description: String = "",
    val tags: String = "",
    val wordCount: String = "",
    val status: String = "",
    val tocUrl: String = ""
)

@Serializable
data class TocRule(
    val url: String = "",
    val volumeList: String = "",
    val volumeTitle: String = "",
    val chapterList: String,
    val chapterTitle: String,
    val chapterUrl: String
)

@Serializable
data class ContentRule(
    val url: String = "",
    val title: String = "",
    val body: String,
    val remove: List<String> = emptyList(),
    val nextPage: String = ""
)

@Serializable
data class ExploreRule(
    val tabs: List<ExploreTabRule> = emptyList(),
    val list: String = "",
    val title: String = "",
    val author: String = "",
    val cover: String = "",
    val bookUrl: String = ""
)

@Serializable
data class ExploreTabRule(
    val name: String,
    val url: String
)

object CustomSourceParser {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        isLenient = true
    }

    /**
     * Parses either a single source JSON object or a JSON array of sources.
     * Supports both native LightNovelReader CustomSourceRule JSON and basic
     * CSS-selector Legado ("阅读") bookSource JSON objects.
     */
    fun parseJson(raw: String): List<CustomSourceRule> {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "JSON 内容为空" }
        val root = json.parseToJsonElement(trimmed)
        val objects = when (root) {
            is JsonArray -> root.map { it.jsonObject }
            is JsonObject -> {
                val nested = root["sources"] ?: root["plugins"]
                if (nested is JsonArray) nested.map { it.jsonObject } else listOf(root)
            }
            else -> error("JSON 根节点必须是对象或数组")
        }
        val parsed = objects.mapNotNull(::parseSingleObject)
        require(parsed.isNotEmpty()) { "未解析到有效的书源规则，请检查必需字段（name / baseUrl）" }
        return parsed
    }

    private fun parseSingleObject(obj: JsonObject): CustomSourceRule? {
        if (obj.containsKey("baseUrl")) {
            val rule = json.decodeFromJsonElement(CustomSourceRule.serializer(), obj)
            return rule.takeIf { it.name.isNotBlank() && it.baseUrl.isNotBlank() }
                ?.let { if (it.id.isBlank()) it.copy(id = sanitizeId(it.name, it.baseUrl)) else it }
        }
        if (obj.containsKey("bookSourceUrl") && obj.containsKey("bookSourceName")) {
            return adaptLegadoSource(obj)
        }
        return null
    }

    private fun adaptLegadoSource(obj: JsonObject): CustomSourceRule? {
        val name = obj["bookSourceName"].str()
        val baseUrl = obj["bookSourceUrl"].str().trimEnd('/')
        if (name.isBlank() || baseUrl.isBlank()) return null

        val comment = obj["bookSourceComment"].str()
        val group = obj["bookSourceGroup"].str()
        val rawSearchUrl = obj["searchUrl"].str()
        val (searchUrl, searchMethod, searchBody, searchCharset) = parseLegadoSearchUrl(rawSearchUrl)

        val ruleSearch = obj["ruleSearch"] as? JsonObject
        val search = if (searchUrl.isNotBlank() && ruleSearch != null) {
            val list = cleanLegadoSelector(ruleSearch["bookList"].str())
            val title = cleanLegadoSelector(ruleSearch["name"].str())
            val bookUrl = cleanLegadoSelector(ruleSearch["bookUrl"].str())
            if (list.isNotBlank() && title.isNotBlank() && bookUrl.isNotBlank()) {
                SearchRule(
                    url = searchUrl,
                    method = searchMethod,
                    body = searchBody,
                    list = list,
                    title = title,
                    author = cleanLegadoSelector(ruleSearch["author"].str()),
                    cover = cleanLegadoSelector(ruleSearch["coverUrl"].str()),
                    intro = cleanLegadoSelector(ruleSearch["intro"].str()),
                    bookUrl = bookUrl
                )
            } else null
        } else null

        val ruleInfo = obj["ruleBookInfo"] as? JsonObject
        val detail = ruleInfo?.let {
            DetailRule(
                title = cleanLegadoSelector(it["name"].str()),
                author = cleanLegadoSelector(it["author"].str()),
                cover = cleanLegadoSelector(it["coverUrl"].str()),
                description = cleanLegadoSelector(it["intro"].str()),
                tags = cleanLegadoSelector(it["kind"].str()),
                wordCount = cleanLegadoSelector(it["wordCount"].str()),
                tocUrl = cleanLegadoSelector(it["tocUrl"].str())
            )
        }

        val ruleToc = obj["ruleToc"] as? JsonObject
        val toc = ruleToc?.let {
            val chList = cleanLegadoSelector(it["chapterList"].str())
            val chName = cleanLegadoSelector(it["chapterName"].str())
            val chUrl = cleanLegadoSelector(it["chapterUrl"].str())
            if (chList.isNotBlank() && chName.isNotBlank() && chUrl.isNotBlank()) {
                TocRule(
                    chapterList = chList,
                    chapterTitle = chName,
                    chapterUrl = chUrl
                )
            } else null
        }

        val ruleContent = obj["ruleContent"] as? JsonObject
        val content = ruleContent?.let {
            val bodySel = cleanLegadoSelector(it["content"].str())
            if (bodySel.isNotBlank()) {
                ContentRule(
                    body = bodySel,
                    nextPage = cleanLegadoSelector(it["nextContentUrl"].str())
                )
            } else null
        }

        val headerMap = parseLegadoHeaders(obj["header"].str())

        return CustomSourceRule(
            id = sanitizeId(name, baseUrl),
            name = name,
            provider = group.ifBlank { baseUrl.removePrefix("https://").removePrefix("http://").substringBefore('/') },
            version = "1.0.0",
            description = comment.ifBlank { "由 Legado 规则自动适配导入" },
            baseUrl = baseUrl,
            charset = searchCharset.ifBlank { "UTF-8" },
            headers = headerMap,
            imageHeaders = headerMap,
            enabled = obj["enabled"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true,
            search = search,
            detail = detail,
            toc = toc,
            content = content
        )
    }

    private data class ParsedSearchSpec(
        val url: String,
        val method: String,
        val body: String,
        val charset: String
    )

    private fun parseLegadoSearchUrl(raw: String): ParsedSearchSpec {
        if (raw.isBlank()) return ParsedSearchSpec("", "GET", "", "UTF-8")
        val commaIdx = raw.indexOf(",{")
        val basePart = if (commaIdx > 0) raw.substring(0, commaIdx).trim() else raw.trim()
        val optPart = if (commaIdx > 0) raw.substring(commaIdx + 1).trim() else ""
        var method = "GET"
        var body = ""
        var charset = "UTF-8"
        if (optPart.startsWith("{")) {
            runCatching {
                val opt = json.parseToJsonElement(optPart).jsonObject
                method = opt["method"].str().uppercase().ifBlank { "GET" }
                body = opt["body"].str()
                charset = opt["charset"].str().ifBlank { "UTF-8" }
            }
        }
        return ParsedSearchSpec(basePart, method, body, charset)
    }

    private fun parseLegadoHeaders(raw: String): Map<String, String> {
        if (!raw.trim().startsWith("{")) return emptyMap()
        return runCatching {
            json.parseToJsonElement(raw).jsonObject.mapValues { it.value.str() }.filterValues { it.isNotBlank() }
        }.getOrDefault(emptyMap())
    }

    private fun cleanLegadoSelector(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("@js:", true) || trimmed.startsWith("<js>", true)) return ""
        return trimmed
            .removePrefix("@css:")
            .removePrefix("@CSS:")
            .replace(Regex("@css:", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun JsonElement?.str(): String = this?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

    private fun sanitizeId(name: String, baseUrl: String): String {
        val host = baseUrl.removePrefix("https://").removePrefix("http://")
            .substringBefore('/').replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val hash = (name + baseUrl).hashCode().toUInt().toString(16)
        return "${host.take(24)}_$hash".trim('_')
    }

    val TEMPLATE_JSON: String = """
        {
          "id": "demo_lightnovel_site",
          "name": "示例自定义轻小说源",
          "provider": "example.com",
          "version": "1.0.0",
          "description": "标准 JSON 书源模板：支持 CSS 选择器、@属性提取、|| 备选、##正则##替换、多页正文与插图",
          "baseUrl": "https://www.example.com",
          "charset": "UTF-8",
          "headers": {
            "User-Agent": "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"
          },
          "imageHeaders": {
            "Referer": "https://www.example.com/"
          },
          "explore": {
            "tabs": [
              { "name": "热门轻小说", "url": "/top/popular/{{page}}.html" },
              { "name": "最新更新", "url": "/top/latest/{{page}}.html" }
            ],
            "list": "div.book-list > div.book-item",
            "title": "h3 a@text",
            "author": "span.author@text",
            "cover": "img@data-src||img@src",
            "bookUrl": "h3 a@href"
          },
          "search": {
            "url": "/search?q={{key}}&page={{page}}",
            "method": "GET",
            "list": "div.search-list > li",
            "title": "a.title@text",
            "author": "span.author@text",
            "cover": "img@data-src||img@src",
            "intro": "p.desc@text",
            "bookUrl": "a.title@href"
          },
          "detail": {
            "title": "h1.book-title@text",
            "author": "a.author@text",
            "cover": "div.cover img@src",
            "description": "div.intro@text",
            "tags": "div.tags a@text",
            "status": "span.status@text",
            "tocUrl": "a.catalog-link@href"
          },
          "toc": {
            "volumeList": "div.volume",
            "volumeTitle": "h2.volume-title@text",
            "chapterList": "ul.chapters > li > a",
            "chapterTitle": "@text",
            "chapterUrl": "@href"
          },
          "content": {
            "title": "h1.chapter-title@text",
            "body": "div#chapter-content",
            "remove": [".ads", "script", ".tips"],
            "nextPage": "a.next-page@href"
          }
        }
    """.trimIndent()

    val FORMAT_GUIDE: String = """
        自定义数据源采用轻量开放的 JSON 规则格式（同时自动兼容基础 CSS 规则的 Legado/阅读 书源 JSON，支持单个对象或数组批量导入）：

        1. 基础字段
        • id：唯一标识（英文/数字/下划线）
        • name / provider / description：显示名称、来源说明与简介
        • baseUrl：网站主域名，如 https://example.com
        • charset：网页编码，默认 UTF-8，老站可填 GBK / GB18030
        • headers / imageHeaders：可选请求头（如 User-Agent、Referer、Cookie）

        2. 选择器语法（基于标准 CSS 选择器）
        • 元素@属性：如 a@href、img@data-src、h1@text、div@html（省略 @ 默认取文本）
        • || 备选链：如 img@data-src||img@src（前者为空时自动取后者）
        • ##正则##替换：如 span.author@text##作者：##（清洗多余文字）

        3. 模板变量
        • {{key}}：搜索关键词（自动按 charset 进行 URL 编码）
        • {{page}}：页码（从 1 开始）
        • {{id}} / {{chapterId}}：书本或章节路径（留空默认直接使用抓取到的 URL）

        4. 懒人技巧
        点击下方「复制标准模板」，直接发给猫猫或任意 AI 并附上你想看的小说网站页面结构，让它按模板生成 JSON，回来点「粘贴 / 新建」导入并启用即可！
    """.trimIndent()
}
