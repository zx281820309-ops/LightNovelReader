package indi.dmzz_yyhyy.lightnovelreader.data.epub

import android.net.Uri
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.core.net.toUri
import io.nightfish.lightnovelreader.api.book.BookInformation
import io.nightfish.lightnovelreader.api.book.BookVolumes
import io.nightfish.lightnovelreader.api.book.ChapterContent
import io.nightfish.lightnovelreader.api.book.ChapterInformation
import io.nightfish.lightnovelreader.api.book.Volume
import io.nightfish.lightnovelreader.api.book.WordCount
import io.nightfish.lightnovelreader.api.content.builder.ContentBuilder
import io.nightfish.lightnovelreader.api.content.builder.ParagraphBuilder
import io.nightfish.lightnovelreader.api.content.builder.image
import io.nightfish.lightnovelreader.api.content.builder.paragraph
import io.nightfish.lightnovelreader.api.identifier.Identifier
import kotlinx.serialization.json.JsonObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

data class ParsedEpubBook(
    val bookKey: String,
    val bookInformation: BookInformation,
    val bookVolumes: BookVolumes,
    val chapters: List<ChapterContent>,
)

/**
 * 本地 EPUB 轻小说解析器。
 *
 * 解析结果会转换为宿主原生的 [io.nightfish.lightnovelreader.api.content.component.data.ParagraphComponentData]
 * 与 [io.nightfish.lightnovelreader.api.content.component.data.ImageComponentData]，
 * 并且刻意忽略 EPUB 内部自定义的字体族、字号和文字颜色，以确保正文渲染字体与排版
 * 与项目阅读器样式（ReaderStyle / AppTypography）完全一致。
 */
object EpubParser {
    private data class ManifestItem(
        val id: String,
        val path: String,
        val mediaType: String,
        val properties: Set<String>,
    )

    private data class TocEntry(
        val title: String,
        val path: String?,
        val fragment: String?,
        val children: List<TocEntry> = emptyList(),
    )

    private data class InlineStyleState(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strikethrough: Boolean = false,
    )

    private data class InlineRun(
        val text: String,
        val style: InlineStyleState,
    )

    private data class RawChapter(
        val title: String,
        val content: JsonObject,
        val charCount: Int,
    )

    private data class RawVolume(
        val title: String,
        val chapters: List<RawChapter>,
    )

    private val blockTags = setOf(
        "p", "div", "section", "article", "header", "footer", "main", "aside",
        "blockquote", "pre", "li", "dt", "dd", "tr", "figure", "figcaption",
        "h1", "h2", "h3", "h4", "h5", "h6", "hr",
    )

    private val headingTags = setOf("h1", "h2", "h3", "h4", "h5", "h6")

    private val ignoredTags = setOf("script", "style", "head", "meta", "link", "title", "noscript")

    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")

    fun computeBookKey(epubFile: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        epubFile.inputStream().buffered().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    fun parse(
        epubFile: File,
        bookKey: String,
        assetsDir: File,
        fallbackTitle: String,
        defaultAuthor: String,
        defaultVolumeTitle: String,
        chapterTitleFormatter: (Int) -> String,
    ): ParsedEpubBook {
        if (assetsDir.exists()) {
            assetsDir.deleteRecursively()
        }
        assetsDir.mkdirs()
        val imagesDir = File(assetsDir, "images").apply { mkdirs() }

        ZipFile(epubFile).use { zip ->
            val entryIndex = buildZipEntryIndex(zip)
            val opfPath = findOpfPath(zip, entryIndex)
                ?: error("Invalid EPUB: OPF package document not found")
            val opfDir = parentPath(opfPath)
            val opfDoc = readXmlDocument(zip, entryIndex, opfPath)
                ?: error("Invalid EPUB: failed to read OPF document")

            val metadata = opfDoc.firstElementByLocalName("metadata")
            val rawTitle = metadata?.firstTextByLocalName("title")
                ?.normalizeWhitespace()
                ?.takeIf { it.isNotEmpty() }
                ?: fallbackTitle.ifBlank { "Untitled" }
            val author = metadata?.allTextsByLocalName("creator")
                ?.map { it.normalizeWhitespace() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                ?.joinToString(" / ")
                ?.takeIf { it.isNotEmpty() }
                ?: defaultAuthor
            val description = metadata?.firstTextByLocalName("description")
                ?.let { raw ->
                    Jsoup.parse(raw).text().trim().ifEmpty { raw.trim() }
                }
                ?: ""
            val publisher = metadata?.firstTextByLocalName("publisher")
                ?.normalizeWhitespace()
                ?: ""
            val lastUpdated = metadata?.firstTextByLocalName("date")
                ?.let(::parseEpubDate)
                ?: LocalDateTime.now()

            val manifestById = linkedMapOf<String, ManifestItem>()
            opfDoc.firstElementByLocalName("manifest")
                ?.children()
                ?.filter { it.localTagName() == "item" }
                ?.forEach { itemEl ->
                    val id = itemEl.attr("id").trim()
                    val href = itemEl.attr("href").trim()
                    if (id.isEmpty() || href.isEmpty()) return@forEach
                    val resolved = resolvePath(opfDir, href)
                    val item = ManifestItem(
                        id = id,
                        path = resolved,
                        mediaType = itemEl.attr("media-type").trim().lowercase(Locale.ROOT),
                        properties = itemEl.attr("properties")
                            .trim()
                            .split(Regex("\\s+"))
                            .filter { it.isNotEmpty() }
                            .toSet(),
                    )
                    manifestById[id] = item
                }

            val spineElement = opfDoc.firstElementByLocalName("spine")
            val spineItems = spineElement
                ?.children()
                ?.filter { it.localTagName() == "itemref" }
                ?.mapNotNull { itemRef ->
                    val idRef = itemRef.attr("idref").trim()
                    manifestById[idRef]
                }
                ?.filter { item ->
                    item.mediaType.contains("html") ||
                        item.mediaType.contains("xml") ||
                        item.path.endsWith(".xhtml", ignoreCase = true) ||
                        item.path.endsWith(".html", ignoreCase = true) ||
                        item.path.endsWith(".htm", ignoreCase = true)
                }
                .orEmpty()

            val extractedImages = mutableMapOf<String, Uri>()
            var imageCounter = 0

            fun extractImageUri(zipImagePath: String): Uri? {
                val entry = findZipEntry(entryIndex, zipImagePath) ?: return null
                extractedImages[entry.name]?.let { return it }
                val ext = entry.name.substringAfterLast('.', "")
                    .lowercase(Locale.ROOT)
                    .takeIf { it in imageExtensions }
                    ?: "jpg"
                val outFile = File(imagesDir, "img_${imageCounter++}.$ext")
                zip.getInputStream(entry).buffered().use { input ->
                    outFile.outputStream().buffered().use { output ->
                        input.copyTo(output)
                    }
                }
                val uri = outFile.toUri()
                extractedImages[entry.name] = uri
                return uri
            }

            val coverPath = findCoverImagePath(
                zip = zip,
                entryIndex = entryIndex,
                opfDoc = opfDoc,
                opfDir = opfDir,
                manifestById = manifestById,
            )
            val coverUri = coverPath?.let { path ->
                val entry = findZipEntry(entryIndex, path) ?: return@let null
                val ext = entry.name.substringAfterLast('.', "")
                    .lowercase(Locale.ROOT)
                    .takeIf { it in imageExtensions }
                    ?: "jpg"
                val coverFile = File(assetsDir, "cover.$ext")
                zip.getInputStream(entry).buffered().use { input ->
                    coverFile.outputStream().buffered().use { output ->
                        input.copyTo(output)
                    }
                }
                coverFile.toUri()
            } ?: Uri.EMPTY

            val tocEntries = parseTocEntries(
                zip = zip,
                entryIndex = entryIndex,
                spineElement = spineElement,
                manifestById = manifestById,
            )

            val navItemPaths = manifestById.values
                .filter { "nav" in it.properties }
                .map { it.path }
                .toSet()

            val rawVolumes = buildVolumes(
                zip = zip,
                entryIndex = entryIndex,
                tocEntries = tocEntries,
                spineItems = spineItems,
                navItemPaths = navItemPaths,
                bookTitle = rawTitle,
                defaultVolumeTitle = defaultVolumeTitle,
                chapterTitleFormatter = chapterTitleFormatter,
                extractImageUri = ::extractImageUri,
            )

            if (rawVolumes.isEmpty() || rawVolumes.all { it.chapters.isEmpty() }) {
                error("No readable chapters found in EPUB")
            }

            val bookId = LocalEpubConstants.bookId(bookKey)
            val volumes = mutableListOf<Volume>()
            val flatChapters = mutableListOf<Triple<Identifier.Chapter, String, JsonObject>>()
            var totalChars = 0
            var chapterCounter = 0

            rawVolumes.forEachIndexed { volumeIndex, rawVolume ->
                if (rawVolume.chapters.isEmpty()) return@forEachIndexed
                val chapterInfos = mutableListOf<ChapterInformation>()
                rawVolume.chapters.forEach { rawChapter ->
                    val chId = LocalEpubConstants.chapterId(bookKey, chapterCounter++)
                    chapterInfos += ChapterInformation(id = chId, title = rawChapter.title)
                    flatChapters += Triple(chId, rawChapter.title, rawChapter.content)
                    totalChars += rawChapter.charCount
                }
                volumes += Volume(
                    volumeId = LocalEpubConstants.volumeId(bookKey, volumeIndex),
                    volumeTitle = rawVolume.title,
                    chapters = chapterInfos,
                )
            }

            val chapterContents = flatChapters.mapIndexed { index, (chId, title, contentJson) ->
                ChapterContent(
                    id = chId,
                    title = title,
                    content = contentJson,
                    prevChapter = flatChapters.getOrNull(index - 1)?.first,
                    nextChapter = flatChapters.getOrNull(index + 1)?.first,
                )
            }

            val bookInformation = BookInformation(
                id = bookId,
                title = rawTitle,
                subtitle = "",
                coverUri = coverUri,
                author = author,
                description = description,
                tags = emptyList(),
                publishingHouse = publisher,
                wordCount = WordCount(totalChars),
                lastUpdated = lastUpdated,
                isComplete = true,
            )

            return ParsedEpubBook(
                bookKey = bookKey,
                bookInformation = bookInformation,
                bookVolumes = BookVolumes(bookId = bookId, volumes = volumes),
                chapters = chapterContents,
            )
        }
    }

    private fun buildVolumes(
        zip: ZipFile,
        entryIndex: Map<String, ZipEntry>,
        tocEntries: List<TocEntry>,
        spineItems: List<ManifestItem>,
        navItemPaths: Set<String>,
        bookTitle: String,
        defaultVolumeTitle: String,
        chapterTitleFormatter: (Int) -> String,
        extractImageUri: (String) -> Uri?,
    ): List<RawVolume> {
        val docCache = mutableMapOf<String, Document>()
        fun loadDoc(path: String): Document? {
            docCache[path]?.let { return it }
            val entry = findZipEntry(entryIndex, path) ?: return null
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            val html = decodeHtmlBytes(bytes)
            val doc = Jsoup.parse(html)
            docCache[path] = doc
            return doc
        }

        val spinePaths = spineItems.map { it.path }
        val spineOrder = spinePaths.withIndex().associate { it.value to it.index }

        val hasMultiVolumeHierarchy = tocEntries.size >= 1 && tocEntries.any { it.children.isNotEmpty() }

        if (tocEntries.isNotEmpty()) {
            val coveredPaths = mutableSetOf<String>()
            val resultVolumes = mutableListOf<RawVolume>()

            if (hasMultiVolumeHierarchy) {
                val topLevelLooseChapters = mutableListOf<TocEntry>()
                for (entry in tocEntries) {
                    if (entry.children.isNotEmpty()) {
                        if (topLevelLooseChapters.isNotEmpty()) {
                            val loose = materializeFlatEntries(
                                entries = topLevelLooseChapters,
                                loadDoc = ::loadDoc,
                                coveredPaths = coveredPaths,
                                extractImageUri = extractImageUri,
                            )
                            if (loose.isNotEmpty()) {
                                resultVolumes += RawVolume(
                                    title = defaultVolumeTitle,
                                    chapters = loose,
                                )
                            }
                            topLevelLooseChapters.clear()
                        }

                        val flattenedChildren = mutableListOf<TocEntry>()
                        val childPaths = entry.children.mapNotNull { it.path }.toSet()
                        if (entry.path != null && entry.path !in childPaths) {
                            flattenedChildren += TocEntry(
                                title = entry.title,
                                path = entry.path,
                                fragment = entry.fragment,
                            )
                        }
                        collectLeafEntries(entry.children, flattenedChildren)

                        val chapters = materializeFlatEntries(
                            entries = flattenedChildren,
                            loadDoc = ::loadDoc,
                            coveredPaths = coveredPaths,
                            extractImageUri = extractImageUri,
                        )
                        if (chapters.isNotEmpty()) {
                            resultVolumes += RawVolume(
                                title = entry.title.ifBlank { defaultVolumeTitle },
                                chapters = chapters,
                            )
                        }
                    } else {
                        topLevelLooseChapters += entry
                    }
                }
                if (topLevelLooseChapters.isNotEmpty()) {
                    val loose = materializeFlatEntries(
                        entries = topLevelLooseChapters,
                        loadDoc = ::loadDoc,
                        coveredPaths = coveredPaths,
                        extractImageUri = extractImageUri,
                    )
                    if (loose.isNotEmpty()) {
                        resultVolumes += RawVolume(
                            title = if (resultVolumes.isEmpty()) bookTitle.ifBlank { defaultVolumeTitle } else defaultVolumeTitle,
                            chapters = loose,
                        )
                    }
                }
            } else {
                val chapters = materializeFlatEntries(
                    entries = tocEntries,
                    loadDoc = ::loadDoc,
                    coveredPaths = coveredPaths,
                    extractImageUri = extractImageUri,
                )
                if (chapters.isNotEmpty()) {
                    resultVolumes += RawVolume(
                        title = bookTitle.ifBlank { defaultVolumeTitle },
                        chapters = chapters,
                    )
                }
            }

            // 补全未被 TOC 覆盖但包含实质正文或插图的 spine 条目（例如未入目录的彩页/插图页）
            val uncoveredSpineChapters = mutableListOf<Pair<Int, RawChapter>>()
            spineItems.forEachIndexed { idx, item ->
                if (item.path in coveredPaths || item.path in navItemPaths) return@forEachIndexed
                val doc = loadDoc(item.path) ?: return@forEachIndexed
                val chapterTitle = extractDocumentTitle(doc)
                    ?: chapterTitleFormatter(idx + 1)
                val built = buildChapterContentFromNodes(
                    nodes = doc.body()?.childNodes().orEmpty(),
                    chapterDir = parentPath(item.path),
                    chapterTitle = chapterTitle,
                    extractImageUri = extractImageUri,
                )
                if (built != null) {
                    uncoveredSpineChapters += idx to RawChapter(
                        title = chapterTitle,
                        content = built.first,
                        charCount = built.second,
                    )
                }
            }

            if (resultVolumes.isNotEmpty()) {
                if (uncoveredSpineChapters.isNotEmpty()) {
                    val firstCoveredIndex = coveredPaths.mapNotNull { spineOrder[it] }.minOrNull() ?: Int.MAX_VALUE
                    val leading = uncoveredSpineChapters.filter { it.first < firstCoveredIndex }.map { it.second }
                    val trailing = uncoveredSpineChapters.filter { it.first >= firstCoveredIndex }.map { it.second }
                    if (leading.isNotEmpty()) {
                        val first = resultVolumes.first()
                        resultVolumes[0] = first.copy(chapters = leading + first.chapters)
                    }
                    if (trailing.isNotEmpty()) {
                        val lastIdx = resultVolumes.lastIndex
                        val last = resultVolumes[lastIdx]
                        resultVolumes[lastIdx] = last.copy(chapters = last.chapters + trailing)
                    }
                }
                return resultVolumes
            }
        }

        // 回退：无 TOC 或 TOC 全部失效时，直接按 spine 顺序生成章节
        val fallbackChapters = mutableListOf<RawChapter>()
        var index = 1
        for (item in spineItems) {
            if (item.path in navItemPaths && spineItems.size > 1) continue
            val doc = loadDoc(item.path) ?: continue
            val chapterTitle = extractDocumentTitle(doc) ?: chapterTitleFormatter(index)
            val built = buildChapterContentFromNodes(
                nodes = doc.body()?.childNodes().orEmpty(),
                chapterDir = parentPath(item.path),
                chapterTitle = chapterTitle,
                extractImageUri = extractImageUri,
            ) ?: continue
            fallbackChapters += RawChapter(
                title = chapterTitle,
                content = built.first,
                charCount = built.second,
            )
            index++
        }
        return if (fallbackChapters.isEmpty()) emptyList()
        else listOf(RawVolume(title = bookTitle.ifBlank { defaultVolumeTitle }, chapters = fallbackChapters))
    }

    private fun collectLeafEntries(entries: List<TocEntry>, out: MutableList<TocEntry>) {
        for (entry in entries) {
            if (entry.children.isEmpty()) {
                out += entry
            } else {
                val childPaths = entry.children.mapNotNull { it.path }.toSet()
                if (entry.path != null && entry.path !in childPaths) {
                    out += TocEntry(entry.title, entry.path, entry.fragment)
                }
                collectLeafEntries(entry.children, out)
            }
        }
    }

    private fun materializeFlatEntries(
        entries: List<TocEntry>,
        loadDoc: (String) -> Document?,
        coveredPaths: MutableSet<String>,
        extractImageUri: (String) -> Uri?,
    ): List<RawChapter> {
        val result = mutableListOf<RawChapter>()
        val validEntries = entries.filter { !it.path.isNullOrBlank() }
        var i = 0
        while (i < validEntries.size) {
            val current = validEntries[i]
            val path = current.path!!
            coveredPaths += path
            val doc = loadDoc(path)
            if (doc == null) {
                i++
                continue
            }

            // 收集连续指向同一 XHTML 文件的不同锚点目录项
            var j = i + 1
            while (j < validEntries.size && validEntries[j].path == path) {
                j++
            }
            val group = validEntries.subList(i, j)
            val hasDistinctFragments = group.size > 1 && group.any { !it.fragment.isNullOrBlank() }

            if (hasDistinctFragments) {
                val splitChapters = splitDocumentByFragments(
                    doc = doc,
                    entries = group,
                    chapterDir = parentPath(path),
                    extractImageUri = extractImageUri,
                )
                result += splitChapters
            } else {
                val built = buildChapterContentFromNodes(
                    nodes = doc.body()?.childNodes().orEmpty(),
                    chapterDir = parentPath(path),
                    chapterTitle = current.title,
                    extractImageUri = extractImageUri,
                )
                if (built != null) {
                    result += RawChapter(
                        title = current.title,
                        content = built.first,
                        charCount = built.second,
                    )
                }
            }
            i = j
        }
        return result
    }

    private fun splitDocumentByFragments(
        doc: Document,
        entries: List<TocEntry>,
        chapterDir: String,
        extractImageUri: (String) -> Uri?,
    ): List<RawChapter> {
        val body = doc.body() ?: return emptyList()
        val topLevelChildren = body.childNodes()
        if (topLevelChildren.isEmpty()) return emptyList()

        val anchorToTopIndex = mutableMapOf<String, Int>()
        topLevelChildren.forEachIndexed { idx, node ->
            if (node is Element) {
                val selfId = node.id()
                if (selfId.isNotEmpty()) anchorToTopIndex.putIfAbsent(selfId, idx)
                node.select("[id], a[name]").forEach { el ->
                    val id = el.id().ifEmpty { el.attr("name") }
                    if (id.isNotEmpty()) anchorToTopIndex.putIfAbsent(id, idx)
                }
            }
        }

        val startIndices = entries.mapIndexed { idx, entry ->
            val frag = entry.fragment
            val mapped = frag?.let { anchorToTopIndex[it] }
            mapped ?: if (idx == 0) 0 else -1
        }

        if (startIndices.count { it >= 0 } <= 1) {
            val built = buildChapterContentFromNodes(
                nodes = topLevelChildren,
                chapterDir = chapterDir,
                chapterTitle = entries.first().title,
                extractImageUri = extractImageUri,
            ) ?: return emptyList()
            return listOf(RawChapter(entries.first().title, built.first, built.second))
        }

        val chapters = mutableListOf<RawChapter>()
        entries.forEachIndexed { idx, entry ->
            val start = startIndices[idx]
            if (start < 0) return@forEachIndexed
            val end = ((idx + 1) until entries.size)
                .map { startIndices[it] }
                .firstOrNull { it > start }
                ?: topLevelChildren.size
            if (end <= start) return@forEachIndexed
            val slice = topLevelChildren.subList(start, end)
            val built = buildChapterContentFromNodes(
                nodes = slice,
                chapterDir = chapterDir,
                chapterTitle = entry.title,
                extractImageUri = extractImageUri,
            )
            if (built != null) {
                chapters += RawChapter(entry.title, built.first, built.second)
            }
        }
        return chapters
    }

    private fun buildChapterContentFromNodes(
        nodes: List<Node>,
        chapterDir: String,
        chapterTitle: String,
        extractImageUri: (String) -> Uri?,
    ): Pair<JsonObject, Int>? {
        val builder = ContentBuilder()
        var charCount = 0
        var hasImage = false
        var skippedDuplicateHeading = false
        val normalizedTitle = chapterTitle.normalizeTitleForCompare()
        val pendingInline = mutableListOf<InlineRun>()

        fun flushInline(
            isHeading: Boolean = false,
            centered: Boolean = false,
        ) {
            if (pendingInline.isEmpty()) return
            val merged = mergeInlineRuns(pendingInline)
            pendingInline.clear()
            if (merged.isEmpty()) return

            val fullText = merged.joinToString("") { it.text }.trim()
            if (fullText.isEmpty()) return

            // 宿主 ChapterContent 会在章节开头自动插入 chapterHeading(chapter.title)，
            // 因此跳过正文首个与章节标题完全重复的标题节点，避免显示两遍标题。
            if (
                isHeading &&
                !skippedDuplicateHeading &&
                builder.components.isEmpty() &&
                fullText.normalizeTitleForCompare() == normalizedTitle
            ) {
                skippedDuplicateHeading = true
                return
            }

            charCount += fullText.length
            builder.paragraph {
                if (isHeading) {
                    style {
                        fontWeight(FontWeight.SemiBold)
                        textAlign(TextAlign.Center)
                        textIndent(TextIndent.None)
                    }
                } else if (centered) {
                    style {
                        textAlign(TextAlign.Center)
                        textIndent(TextIndent.None)
                    }
                }
                appendTrimmedRuns(merged)
            }
        }

        fun visit(node: Node, style: InlineStyleState) {
            when (node) {
                is TextNode -> {
                    val cleaned = cleanInlineText(node.wholeText)
                    if (cleaned.isNotEmpty()) {
                        pendingInline += InlineRun(cleaned, style)
                    }
                }

                is Element -> {
                    val tag = node.localTagName()
                    if (tag in ignoredTags) return

                    when (tag) {
                        "br" -> {
                            flushInline()
                        }

                        "hr" -> {
                            flushInline()
                            builder.paragraph {
                                style {
                                    textAlign(TextAlign.Center)
                                    textIndent(TextIndent.None)
                                }
                                text("———")
                            }
                        }

                        "img" -> {
                            val src = node.attr("src").trim()
                            val uri = resolveImageSource(src, chapterDir, extractImageUri)
                            if (uri != null) {
                                flushInline()
                                builder.image(uri)
                                hasImage = true
                            }
                        }

                        "image" -> {
                            // 轻小说 EPUB 常见的 SVG 封面/彩页插图：<svg><image xlink:href="..."/></svg>
                            val href = node.attr("xlink:href")
                                .ifBlank { node.attr("href") }
                                .trim()
                            val uri = resolveImageSource(href, chapterDir, extractImageUri)
                            if (uri != null) {
                                flushInline()
                                builder.image(uri)
                                hasImage = true
                            }
                        }

                        "svg" -> {
                            val svgImages = node.select("image")
                            if (svgImages.isNotEmpty()) {
                                flushInline()
                                svgImages.forEach { imgEl ->
                                    val href = imgEl.attr("xlink:href")
                                        .ifBlank { imgEl.attr("href") }
                                        .trim()
                                    val uri = resolveImageSource(href, chapterDir, extractImageUri)
                                    if (uri != null) {
                                        builder.image(uri)
                                        hasImage = true
                                    }
                                }
                            }
                        }

                        "ruby" -> {
                            val rubyText = renderRubyText(node)
                            if (rubyText.isNotEmpty()) {
                                pendingInline += InlineRun(rubyText, style)
                            }
                        }

                        "rt", "rp" -> {
                            // 已由 <ruby> 统一处理，孤立出现时直接忽略
                        }

                        else -> {
                            val nextStyle = style.copy(
                                bold = style.bold || tag == "b" || tag == "strong",
                                italic = style.italic || tag == "i" || tag == "em",
                                underline = style.underline || tag == "u",
                                strikethrough = style.strikethrough || tag == "s" || tag == "del" || tag == "strike",
                            )
                            val isBlock = tag in blockTags
                            val isHeading = tag in headingTags
                            val isCentered = isHeading || node.hasCenterAlignHint()

                            if (isBlock) {
                                flushInline()
                            }
                            node.childNodes().forEach { child ->
                                visit(child, nextStyle)
                            }
                            if (isBlock) {
                                flushInline(isHeading = isHeading, centered = isCentered)
                            }
                        }
                    }
                }
            }
        }

        nodes.forEach { visit(it, InlineStyleState()) }
        flushInline()

        if (builder.components.isEmpty() || (charCount == 0 && !hasImage)) {
            return null
        }
        return builder.build() to charCount
    }

    private fun ParagraphBuilder.appendTrimmedRuns(runs: List<InlineRun>) {
        if (runs.isEmpty()) return
        val mutable = runs.toMutableList()

        while (mutable.isNotEmpty()) {
            val trimmed = mutable.first().text.trimStart()
            if (trimmed.isEmpty()) {
                mutable.removeAt(0)
            } else {
                mutable[0] = mutable[0].copy(text = trimmed)
                break
            }
        }
        while (mutable.isNotEmpty()) {
            val lastIdx = mutable.lastIndex
            val trimmed = mutable[lastIdx].text.trimEnd()
            if (trimmed.isEmpty()) {
                mutable.removeAt(lastIdx)
            } else {
                mutable[lastIdx] = mutable[lastIdx].copy(text = trimmed)
                break
            }
        }

        for (run in mutable) {
            if (run.text.isEmpty()) continue
            val s = run.style
            if (!s.bold && !s.italic && !s.underline && !s.strikethrough) {
                text(run.text)
            } else {
                text(run.text) {
                    if (s.bold) fontWeight(FontWeight.Bold)
                    if (s.italic) italic(true)
                    if (s.underline) underline(true)
                    if (s.strikethrough) throughline(true)
                }
            }
        }
    }

    private fun mergeInlineRuns(runs: List<InlineRun>): List<InlineRun> {
        if (runs.isEmpty()) return emptyList()
        val merged = mutableListOf<InlineRun>()
        for (run in runs) {
            val prev = merged.lastOrNull()
            if (prev != null && prev.style == run.style) {
                merged[merged.lastIndex] = prev.copy(text = prev.text + run.text)
            } else {
                merged += run
            }
        }
        return merged
    }

    private fun renderRubyText(rubyElement: Element): String {
        val sb = StringBuilder()
        var pendingBase = StringBuilder()

        fun flushBase() {
            if (pendingBase.isNotEmpty()) {
                sb.append(pendingBase)
                pendingBase = StringBuilder()
            }
        }

        for (child in rubyElement.childNodes()) {
            when (child) {
                is TextNode -> pendingBase.append(cleanInlineText(child.wholeText))
                is Element -> {
                    when (child.localTagName()) {
                        "rp" -> Unit
                        "rt" -> {
                            val rt = child.text().normalizeWhitespace()
                            flushBase()
                            if (rt.isNotEmpty()) {
                                sb.append('（').append(rt).append('）')
                            }
                        }

                        else -> pendingBase.append(cleanInlineText(child.text()))
                    }
                }
            }
        }
        flushBase()
        return sb.toString()
    }

    private fun resolveImageSource(
        rawSrc: String,
        chapterDir: String,
        extractImageUri: (String) -> Uri?,
    ): Uri? {
        if (rawSrc.isBlank() || rawSrc.startsWith("data:", ignoreCase = true)) return null
        if (rawSrc.startsWith("http://", ignoreCase = true) || rawSrc.startsWith("https://", ignoreCase = true)) {
            return rawSrc.toUri()
        }
        val cleanHref = rawSrc.substringBefore('#').substringBefore('?')
        val resolved = resolvePath(chapterDir, cleanHref)
        return extractImageUri(resolved)
    }

    private fun parseTocEntries(
        zip: ZipFile,
        entryIndex: Map<String, ZipEntry>,
        spineElement: Element?,
        manifestById: Map<String, ManifestItem>,
    ): List<TocEntry> {
        // 优先使用 EPUB 3 Nav 文档，其次回退到 EPUB 2 NCX
        val navItem = manifestById.values.firstOrNull { "nav" in it.properties }
        if (navItem != null) {
            val navEntries = parseNavDocument(zip, entryIndex, navItem.path)
            if (navEntries.isNotEmpty()) return navEntries
        }

        val tocId = spineElement?.attr("toc")?.trim().orEmpty()
        val ncxItem = manifestById[tocId]
            ?: manifestById.values.firstOrNull {
                it.mediaType == "application/x-dtbncx+xml" || it.path.endsWith(".ncx", ignoreCase = true)
            }
        if (ncxItem != null) {
            val ncxEntries = parseNcxDocument(zip, entryIndex, ncxItem.path)
            if (ncxEntries.isNotEmpty()) return ncxEntries
        }
        return emptyList()
    }

    private fun parseNavDocument(
        zip: ZipFile,
        entryIndex: Map<String, ZipEntry>,
        navPath: String,
    ): List<TocEntry> {
        val entry = findZipEntry(entryIndex, navPath) ?: return emptyList()
        val html = decodeHtmlBytes(zip.getInputStream(entry).use { it.readBytes() })
        val doc = Jsoup.parse(html)
        val navDir = parentPath(navPath)

        val tocNav = doc.select("nav").firstOrNull { nav ->
            nav.attr("epub:type").contains("toc", ignoreCase = true) ||
                nav.attr("type").contains("toc", ignoreCase = true) ||
                nav.attr("role").equals("doc-toc", ignoreCase = true) ||
                nav.id().equals("toc", ignoreCase = true)
        } ?: doc.selectFirst("nav") ?: return emptyList()

        val rootOl = tocNav.children().firstOrNull { it.localTagName() == "ol" }
            ?: tocNav.selectFirst("ol")
            ?: return emptyList()

        fun parseOl(ol: Element): List<TocEntry> = ol.children()
            .filter { it.localTagName() == "li" }
            .mapNotNull { li ->
                val anchor = li.children().firstOrNull { it.localTagName() == "a" }
                val span = li.children().firstOrNull { it.localTagName() == "span" }
                val label = (anchor?.text() ?: span?.text() ?: li.ownText()).normalizeWhitespace()
                val href = anchor?.attr("href")?.trim()?.takeIf { it.isNotEmpty() }
                val (resolvedPath, fragment) = splitHref(navDir, href)
                val childOl = li.children().firstOrNull { it.localTagName() == "ol" }
                val children = childOl?.let(::parseOl).orEmpty()
                if (label.isEmpty() && children.isEmpty()) null
                else TocEntry(
                    title = label,
                    path = resolvedPath,
                    fragment = fragment,
                    children = children,
                )
            }

        return parseOl(rootOl)
    }

    private fun parseNcxDocument(
        zip: ZipFile,
        entryIndex: Map<String, ZipEntry>,
        ncxPath: String,
    ): List<TocEntry> {
        val doc = readXmlDocument(zip, entryIndex, ncxPath) ?: return emptyList()
        val ncxDir = parentPath(ncxPath)
        val navMap = doc.firstElementByLocalName("navMap") ?: return emptyList()

        fun parseNavPoints(parent: Element): List<TocEntry> = parent.children()
            .filter { it.localTagName() == "navpoint" }
            .mapNotNull { point ->
                val label = point.children()
                    .firstOrNull { it.localTagName() == "navlabel" }
                    ?.firstTextByLocalName("text")
                    ?.normalizeWhitespace()
                    .orEmpty()
                val src = point.children()
                    .firstOrNull { it.localTagName() == "content" }
                    ?.attr("src")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                val (resolvedPath, fragment) = splitHref(ncxDir, src)
                val children = parseNavPoints(point)
                if (label.isEmpty() && children.isEmpty()) null
                else TocEntry(
                    title = label,
                    path = resolvedPath,
                    fragment = fragment,
                    children = children,
                )
            }

        return parseNavPoints(navMap)
    }

    private fun findCoverImagePath(
        zip: ZipFile,
        entryIndex: Map<String, ZipEntry>,
        opfDoc: Document,
        opfDir: String,
        manifestById: Map<String, ManifestItem>,
    ): String? {
        // 1. EPUB 3 cover-image property
        manifestById.values.firstOrNull { "cover-image" in it.properties }?.let { return it.path }

        // 2. EPUB 2 <meta name="cover" content="..."/>
        val metaCoverValue = opfDoc.firstElementByLocalName("metadata")
            ?.children()
            ?.firstOrNull {
                it.localTagName() == "meta" && it.attr("name").equals("cover", ignoreCase = true)
            }
            ?.attr("content")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        if (metaCoverValue != null) {
            manifestById[metaCoverValue]?.takeIf { it.mediaType.startsWith("image/") }?.let { return it.path }
            manifestById.values.firstOrNull {
                it.mediaType.startsWith("image/") &&
                    (it.path.equals(metaCoverValue, ignoreCase = true) ||
                        it.path.endsWith("/$metaCoverValue", ignoreCase = true))
            }?.let { return it.path }
        }

        // 3. Manifest item with "cover" in id or filename
        manifestById.values.firstOrNull {
            it.mediaType.startsWith("image/") &&
                (it.id.contains("cover", ignoreCase = true) ||
                    it.path.substringAfterLast('/').contains("cover", ignoreCase = true))
        }?.let { return it.path }

        // 4. <guide><reference type="cover" href="..."/>
        val guideCoverHref = opfDoc.firstElementByLocalName("guide")
            ?.children()
            ?.firstOrNull {
                it.localTagName() == "reference" && it.attr("type").equals("cover", ignoreCase = true)
            }
            ?.attr("href")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        if (guideCoverHref != null) {
            val coverDocPath = resolvePath(opfDir, guideCoverHref.substringBefore('#'))
            val coverEntry = findZipEntry(entryIndex, coverDocPath)
            if (coverEntry != null) {
                val coverDoc = Jsoup.parse(decodeHtmlBytes(zip.getInputStream(coverEntry).use { it.readBytes() }))
                val imgSrc = coverDoc.selectFirst("img")?.attr("src")
                    ?: coverDoc.selectFirst("image")?.let {
                        it.attr("xlink:href").ifBlank { it.attr("href") }
                    }
                if (!imgSrc.isNullOrBlank()) {
                    return resolvePath(parentPath(coverDocPath), imgSrc.substringBefore('#'))
                }
            }
        }

        return null
    }

    private fun findOpfPath(zip: ZipFile, entryIndex: Map<String, ZipEntry>): String? {
        val containerDoc = readXmlDocument(zip, entryIndex, "META-INF/container.xml")
        val fullPath = containerDoc
            ?.allElements
            ?.firstOrNull { it.localTagName() == "rootfile" }
            ?.attr("full-path")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (fullPath != null) return normalizeZipPath(fullPath)

        return entryIndex.values
            .firstOrNull { it.name.endsWith(".opf", ignoreCase = true) }
            ?.name
    }

    private fun buildZipEntryIndex(zip: ZipFile): Map<String, ZipEntry> {
        val index = linkedMapOf<String, ZipEntry>()
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.isDirectory) continue
            val normalized = normalizeZipPath(entry.name)
            index[normalized] = entry
            index.putIfAbsent(normalized.lowercase(Locale.ROOT), entry)
        }
        return index
    }

    private fun findZipEntry(index: Map<String, ZipEntry>, path: String): ZipEntry? {
        val normalized = normalizeZipPath(path)
        return index[normalized]
            ?: index[safeUrlDecode(normalized)]
            ?: index[normalized.lowercase(Locale.ROOT)]
            ?: index[safeUrlDecode(normalized).lowercase(Locale.ROOT)]
    }

    private fun readXmlDocument(
        zip: ZipFile,
        entryIndex: Map<String, ZipEntry>,
        path: String,
    ): Document? {
        val entry = findZipEntry(entryIndex, path) ?: return null
        val content = decodeHtmlBytes(zip.getInputStream(entry).use { it.readBytes() })
        return Jsoup.parse(content, "", Parser.xmlParser())
    }

    private fun decodeHtmlBytes(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
            }
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
            }
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun splitHref(baseDir: String, href: String?): Pair<String?, String?> {
        if (href.isNullOrBlank()) return null to null
        val hashIndex = href.indexOf('#')
        val rawPath = if (hashIndex >= 0) href.substring(0, hashIndex) else href
        val fragment = if (hashIndex >= 0) safeUrlDecode(href.substring(hashIndex + 1)).ifBlank { null } else null
        val cleanPath = rawPath.substringBefore('?').trim()
        if (cleanPath.isEmpty()) return null to fragment
        return resolvePath(baseDir, cleanPath) to fragment
    }

    private fun parentPath(path: String): String {
        val normalized = normalizeZipPath(path)
        val idx = normalized.lastIndexOf('/')
        return if (idx <= 0) "" else normalized.substring(0, idx)
    }

    private fun resolvePath(baseDir: String, relative: String): String {
        val decoded = safeUrlDecode(relative).replace('\\', '/')
        val combined = when {
            decoded.startsWith("/") -> decoded.removePrefix("/")
            baseDir.isEmpty() -> decoded
            else -> "$baseDir/$decoded"
        }
        return normalizeZipPath(combined)
    }

    private fun normalizeZipPath(path: String): String {
        val parts = ArrayDeque<String>()
        path.replace('\\', '/')
            .split('/')
            .forEach { segment ->
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeLast()
                    else -> parts.addLast(segment)
                }
            }
        return parts.joinToString("/")
    }

    private fun safeUrlDecode(value: String): String =
        runCatching {
            URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(value)

    private fun extractDocumentTitle(doc: Document): String? {
        val heading = doc.body()?.selectFirst("h1, h2, h3")?.text()?.normalizeWhitespace()
        if (!heading.isNullOrEmpty() && heading.length <= 80) return heading
        val headTitle = doc.title().normalizeWhitespace()
        if (headTitle.isNotEmpty() && !headTitle.equals("unknown", ignoreCase = true)) {
            return headTitle
        }
        return null
    }

    private fun parseEpubDate(raw: String): LocalDateTime {
        val trimmed = raw.trim()
        runCatching { return OffsetDateTime.parse(trimmed).toLocalDateTime() }
        runCatching { return LocalDateTime.parse(trimmed) }
        runCatching { return LocalDate.parse(trimmed.take(10)).atStartOfDay() }
        val year = trimmed.take(4).toIntOrNull()
        if (year != null && year in 1900..2100) {
            return LocalDate.of(year, 1, 1).atStartOfDay()
        }
        return LocalDateTime.now()
    }

    private fun cleanInlineText(raw: String): String =
        raw.replace('\u00A0', ' ')
            .replace("\r\n", " ")
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
            .replace(Regex(" {2,}"), " ")

    private fun String.normalizeWhitespace(): String =
        replace('\u00A0', ' ')
            .replace('\u3000', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun String.normalizeTitleForCompare(): String =
        normalizeWhitespace().lowercase(Locale.ROOT)

    private fun Element.localTagName(): String =
        tagName().substringAfter(':').lowercase(Locale.ROOT)

    private fun Element.firstElementByLocalName(localName: String): Element? =
        allElements.firstOrNull { it !== this && it.localTagName() == localName.lowercase(Locale.ROOT) }

    private fun Element.firstTextByLocalName(localName: String): String? =
        firstElementByLocalName(localName)?.text()?.trim()?.takeIf { it.isNotEmpty() }

    private fun Element.allTextsByLocalName(localName: String): List<String> =
        allElements
            .filter { it !== this && it.localTagName() == localName.lowercase(Locale.ROOT) }
            .mapNotNull { it.text().trim().takeIf(String::isNotEmpty) }

    private fun Element.hasCenterAlignHint(): Boolean {
        val align = attr("align")
        if (align.equals("center", ignoreCase = true)) return true
        val style = attr("style")
        if (style.contains("text-align", ignoreCase = true) && style.contains("center", ignoreCase = true)) {
            return true
        }
        val cls = className()
        return cls.contains("center", ignoreCase = true)
    }
}
