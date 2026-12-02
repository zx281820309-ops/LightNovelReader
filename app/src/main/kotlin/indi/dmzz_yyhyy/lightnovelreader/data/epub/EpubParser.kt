package indi.dmzz_yyhyy.lightnovelreader.data.epub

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
import io.nightfish.lightnovelreader.api.content.builder.image
import io.nightfish.lightnovelreader.api.content.builder.simpleText
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.File
import java.net.URLDecoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

data class ParsedEpubBook(
    val bookInformation: BookInformation,
    val bookVolumes: BookVolumes,
    val chapters: List<ChapterContent>
)

/**
 * Lightweight, self-contained EPUB 2/3 parser tailored for LightNovelReader 1.2.4.
 * Produces native [SimpleTextComponentData] & [ImageComponentData] via [ContentBuilder]
 * so local EPUBs share 100% identical typography, theme colors, and chapter dividers.
 */
object EpubParser {
    private const val PARAGRAPH_INDENT = "\u3000\u3000"

    private val BLOCK_TAGS = setOf(
        "p", "div", "h1", "h2", "h3", "h4", "h5", "h6",
        "li", "blockquote", "pre", "section", "article",
        "header", "footer", "tr", "hr", "figure", "figcaption"
    )
    private val SKIP_TAGS = setOf("script", "style", "title", "head", "rp", "noscript")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

    private data class ManifestItem(
        val id: String,
        val href: String,
        val resolvedPath: String,
        val mediaType: String,
        val properties: String
    ) {
        val isImage: Boolean
            get() = mediaType.startsWith("image/", ignoreCase = true) ||
                resolvedPath.substringAfterLast('.', "").lowercase(Locale.ROOT) in IMAGE_EXTENSIONS
    }

    private data class TocEntry(
        val title: String,
        val path: String,
        val fragment: String?
    )

    private data class TocVolume(
        val title: String,
        val entries: List<TocEntry>
    )

    private data class ChapterSegment(
        val path: String,
        val startFragment: String?,
        val endFragment: String?
    )

    fun parse(
        epubFile: File,
        bookId: String,
        fallbackTitle: String,
        assetsDir: File,
        externalCoverBytes: ByteArray? = null,
        externalCoverName: String? = null
    ): ParsedEpubBook {
        if (assetsDir.exists()) assetsDir.deleteRecursively()
        assetsDir.mkdirs()

        ZipFile(epubFile).use { zip ->
            val entries = zip.entries().toList().filterNot { it.isDirectory }
            val entryByPath = entries.associateBy { normalizePath(it.name) }
            val entryByLower = entries.associateBy { normalizePath(it.name).lowercase(Locale.ROOT) }

            fun findEntry(path: String): ZipEntry? {
                val normalized = normalizePath(path)
                return entryByPath[normalized] ?: entryByLower[normalized.lowercase(Locale.ROOT)]
            }

            fun readText(path: String): String? =
                findEntry(path)?.let { zip.getInputStream(it).bufferedReader(Charsets.UTF_8).use { r -> r.readText() } }

            fun readBytes(path: String): ByteArray? =
                findEntry(path)?.let { zip.getInputStream(it).use { s -> s.readBytes() } }

            val opfPath = locateOpfPath(entries, ::readText)
                ?: error("Invalid EPUB: missing OPF package document")
            val opfDir = parentDir(opfPath)
            val opfDoc = Jsoup.parse(readText(opfPath).orEmpty(), "", Parser.xmlParser())

            // 1. Metadata
            val title = opfDoc.select("metadata > *[name=title], metadata dc|title, metadata title")
                .firstOrNull { it.text().isNotBlank() }?.text()?.trim()
                ?: fallbackTitle.ifBlank { epubFile.nameWithoutExtension }
            val author = opfDoc.select("metadata dc|creator, metadata creator")
                .map { it.text().trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" / ")
            val publisher = opfDoc.select("metadata dc|publisher, metadata publisher")
                .firstOrNull { it.text().isNotBlank() }?.text()?.trim().orEmpty()
            val rawDesc = opfDoc.select("metadata dc|description, metadata description")
                .firstOrNull { it.text().isNotBlank() }?.text().orEmpty()
            val description = cleanDescription(rawDesc)
            val tags = opfDoc.select("metadata dc|subject, metadata subject")
                .map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()
            val lastUpdated = opfDoc.select("metadata dc|date, metadata date")
                .firstOrNull { it.text().isNotBlank() }?.text()?.trim()?.let(::parseDate)
                ?: LocalDateTime.now()

            // 2. Manifest & Spine
            val manifest = opfDoc.select("manifest > item").mapNotNull { item ->
                val id = item.attr("id")
                val href = item.attr("href")
                if (href.isBlank()) return@mapNotNull null
                ManifestItem(
                    id = id,
                    href = href,
                    resolvedPath = resolvePath(opfDir, decodeHref(href)),
                    mediaType = item.attr("media-type"),
                    properties = item.attr("properties")
                )
            }
            val manifestById = manifest.associateBy { it.id }
            val spineItems = opfDoc.select("spine > itemref").mapNotNull { ref ->
                manifestById[ref.attr("idref")]
            }

            // 3. Auto-detect Cover (6-level priority + optional external sibling image)
            val (coverUri, coverWrapperPath) = detectAndExtractCover(
                opfDoc = opfDoc,
                opfDir = opfDir,
                manifest = manifest,
                manifestById = manifestById,
                spineItems = spineItems,
                assetsDir = assetsDir,
                readText = ::readText,
                readBytes = ::readBytes,
                findEntry = ::findEntry,
                externalCoverBytes = externalCoverBytes,
                externalCoverName = externalCoverName
            )

            // 4. TOC -> Volumes & Chapters (EPUB 3 nav -> EPUB 2 ncx -> Spine)
            val navItem = manifest.firstOrNull { it.properties.split(Regex("\\s+")).contains("nav") }
            val navPath = navItem?.resolvedPath
            val tocVolumes = parseEpub3Nav(navItem, ::readText)
                ?: parseEpub2Ncx(opfDoc, manifest, manifestById, ::readText)
                ?: buildSpineFallback(spineItems, title, coverWrapperPath, navPath, ::readText)

            // Map OPF spine reading order so each TOC chapter includes all linear spine files
            // between its start point and the next TOC entry (standard EPUB reading order).
            val spinePaths = spineItems.map { it.resolvedPath }
            val spineIndexByPath = mutableMapOf<String, Int>()
            spinePaths.forEachIndexed { idx, path -> spineIndexByPath.putIfAbsent(path, idx) }

            data class IndexedTocEntry(
                val volumeIndex: Int,
                val volumeTitle: String,
                val entry: TocEntry,
                val spineIndex: Int?
            )

            val flatToc = mutableListOf<IndexedTocEntry>()
            tocVolumes.forEachIndexed { vIdx, vol ->
                vol.entries.forEach { entry ->
                    val prev = flatToc.lastOrNull()?.entry
                    if (prev != null && prev.path == entry.path && prev.fragment == entry.fragment) {
                        return@forEach
                    }
                    flatToc.add(
                        IndexedTocEntry(
                            volumeIndex = vIdx,
                            volumeTitle = vol.title,
                            entry = entry,
                            spineIndex = spineIndexByPath[entry.path]
                        )
                    )
                }
            }

            val claimedSpineIndices = flatToc.mapNotNull { it.spineIndex }.toHashSet()
            val entriesByFile = flatToc.groupBy { it.entry.path }

            fun resolveSegments(item: IndexedTocEntry): List<ChapterSegment> {
                val entry = item.entry
                val sameFileEntries = entriesByFile[entry.path].orEmpty()
                val posInFile = sameFileEntries.indexOfFirst { it === item }
                val nextInSameFile = if (posInFile >= 0 && posInFile + 1 < sameFileEntries.size) {
                    sameFileEntries[posInFile + 1].entry
                } else null

                // Another chapter starts later inside this same XHTML file via #fragment
                if (nextInSameFile != null && !nextInSameFile.fragment.isNullOrBlank() &&
                    nextInSameFile.fragment != entry.fragment
                ) {
                    return listOf(ChapterSegment(entry.path, entry.fragment, nextInSameFile.fragment))
                }

                val segments = mutableListOf(ChapterSegment(entry.path, entry.fragment, null))
                val startSpineIdx = item.spineIndex ?: return segments
                // Only the last TOC entry pointing to this spine file claims trailing unclaimed spine files
                if (posInFile >= 0 && posInFile + 1 < sameFileEntries.size) return segments

                var k = startSpineIdx + 1
                while (k < spinePaths.size && k !in claimedSpineIndices) {
                    val path = spinePaths[k]
                    if (path != coverWrapperPath && path != navPath) {
                        segments.add(ChapterSegment(path, null, null))
                    }
                    k++
                }
                // If the next claimed spine file starts mid-file at an anchor, include its leading content
                if (k < spinePaths.size) {
                    val nextPath = spinePaths[k]
                    val firstFragOnNext = entriesByFile[nextPath]?.firstOrNull()?.entry?.fragment
                    if (!firstFragOnNext.isNullOrBlank()) {
                        segments.add(ChapterSegment(nextPath, null, firstFragOnNext))
                    }
                }
                return segments
            }

            val extractedImages = mutableMapOf<String, Uri>()
            var imageCounter = 0
            fun extractImage(resolvedPath: String): Uri? {
                val key = resolvedPath.lowercase(Locale.ROOT)
                extractedImages[key]?.let { return it }
                val bytes = readBytes(resolvedPath) ?: return null
                if (bytes.isEmpty()) return null
                val ext = detectImageExtension(resolvedPath, bytes)
                val outFile = File(assetsDir, "img_${imageCounter++}.$ext")
                outFile.writeBytes(bytes)
                return Uri.fromFile(outFile).also { extractedImages[key] = it }
            }

            // 5. Extract chapter contents across full spine ranges
            val docCache = mutableMapOf<String, Document>()
            fun loadHtml(path: String): Document? = docCache.getOrPut(path) {
                val raw = readText(path) ?: return null
                Jsoup.parse(raw)
            }

            data class RawChapter(
                val volumeIndex: Int,
                val chapterId: String,
                val title: String,
                val content: JsonObject,
                val charCount: Int
            )

            val rawChapters = mutableListOf<RawChapter>()
            val volumeTitles = mutableListOf<String>()
            val volumeIndexMap = mutableMapOf<Int, Int>()
            var chapterSeq = 0

            flatToc.forEach { item ->
                val segments = resolveSegments(item)
                val (contentJson, charCount) = buildChapterContent(
                    segments = segments,
                    chapterTitle = item.entry.title,
                    loadHtml = ::loadHtml,
                    extractImage = ::extractImage
                )
                if (contentJson["components"]?.jsonArray?.isNotEmpty() == true) {
                    val mappedVolIdx = volumeIndexMap.getOrPut(item.volumeIndex) {
                        volumeTitles.add(item.volumeTitle.ifBlank { title })
                        volumeTitles.lastIndex
                    }
                    rawChapters.add(
                        RawChapter(
                            volumeIndex = mappedVolIdx,
                            chapterId = "${bookId}_c${chapterSeq++}",
                            title = item.entry.title,
                            content = contentJson,
                            charCount = charCount
                        )
                    )
                }
            }

            require(rawChapters.isNotEmpty()) { "EPUB contains no readable chapters" }

            // Link previous / next chapters across volumes
            val chapters = rawChapters.mapIndexed { idx, raw ->
                MutableChapterContent(
                    id = raw.chapterId,
                    title = raw.title,
                    content = raw.content,
                    lastChapter = rawChapters.getOrNull(idx - 1)?.chapterId.orEmpty(),
                    nextChapter = rawChapters.getOrNull(idx + 1)?.chapterId.orEmpty()
                )
            }

            val volumes = volumeTitles.mapIndexed { vIdx, vTitle ->
                Volume(
                    volumeId = "${bookId}_v$vIdx",
                    volumeTitle = vTitle,
                    chapters = rawChapters
                        .filter { it.volumeIndex == vIdx }
                        .map { ChapterInformation(id = it.chapterId, title = it.title) }
                )
            }

            val totalWordCount = rawChapters.sumOf { it.charCount }
            val bookInfo = MutableBookInformation(
                id = bookId,
                title = title,
                subtitle = "",
                coverUrl = coverUri,
                author = author,
                description = description,
                tags = tags,
                publishingHouse = publisher,
                wordCount = WordCount(totalWordCount),
                lastUpdated = lastUpdated,
                isComplete = true
            )

            return ParsedEpubBook(
                bookInformation = bookInfo,
                bookVolumes = BookVolumes(bookId, volumes),
                chapters = chapters
            )
        }
    }

    private fun detectAndExtractCover(
        opfDoc: Document,
        opfDir: String,
        manifest: List<ManifestItem>,
        manifestById: Map<String, ManifestItem>,
        spineItems: List<ManifestItem>,
        assetsDir: File,
        readText: (String) -> String?,
        readBytes: (String) -> ByteArray?,
        findEntry: (String) -> ZipEntry?,
        externalCoverBytes: ByteArray?,
        externalCoverName: String?
    ): Pair<Uri, String?> {
        var coverWrapperPath: String? = null

        fun saveCover(bytes: ByteArray, hintName: String): Uri {
            val ext = detectImageExtension(hintName, bytes)
            val coverFile = File(assetsDir, "cover.$ext")
            coverFile.writeBytes(bytes)
            return Uri.fromFile(coverFile)
        }

        fun extractFirstImageFromXhtml(xhtmlPath: String): String? {
            val html = readText(xhtmlPath) ?: return null
            val doc = Jsoup.parse(html)
            val img = doc.selectFirst("img[src]")
            if (img != null) return resolvePath(parentDir(xhtmlPath), decodeHref(img.attr("src")))
            val svgImage = doc.select("image").firstOrNull()
            if (svgImage != null) {
                val href = svgImage.attr("xlink:href").ifBlank { svgImage.attr("href") }
                if (href.isNotBlank()) return resolvePath(parentDir(xhtmlPath), decodeHref(href))
            }
            return null
        }

        val candidates = linkedSetOf<String>()

        // Level 1: EPUB 3 properties="cover-image"
        manifest.firstOrNull { it.properties.split(Regex("\\s+")).contains("cover-image") }
            ?.let { candidates.add(it.resolvedPath) }

        // Level 2: EPUB 2 <meta name="cover" content="..."/>
        opfDoc.select("metadata > meta[name=cover]").firstOrNull()?.attr("content")?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { metaCover ->
                manifestById[metaCover]?.let { item ->
                    if (item.isImage) candidates.add(item.resolvedPath)
                    else {
                        coverWrapperPath = item.resolvedPath
                        extractFirstImageFromXhtml(item.resolvedPath)?.let(candidates::add)
                    }
                }
                val decoded = decodeHref(metaCover)
                manifest.firstOrNull { it.href.equals(decoded, true) || it.resolvedPath.endsWith(decoded, true) }
                    ?.takeIf { it.isImage }?.let { candidates.add(it.resolvedPath) }
                findEntry(resolvePath(opfDir, decoded))?.let { candidates.add(normalizePath(it.name)) }
            }

        // Level 3: <guide><reference type="cover" href="..."/>
        opfDoc.select("guide > reference[type=cover]").firstOrNull()?.attr("href")?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { guideHref ->
                val resolved = resolvePath(opfDir, decodeHref(guideHref.substringBefore('#')))
                val ext = resolved.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext in IMAGE_EXTENSIONS) {
                    candidates.add(resolved)
                } else {
                    coverWrapperPath = resolved
                    extractFirstImageFromXhtml(resolved)?.let(candidates::add)
                }
            }

        // Level 4: Manifest image whose id or filename contains "cover"
        manifest.filter { it.isImage }
            .firstOrNull { item ->
                item.id.contains("cover", ignoreCase = true) ||
                    item.resolvedPath.substringAfterLast('/').contains("cover", ignoreCase = true)
            }?.let { candidates.add(it.resolvedPath) }

        // Level 5: First 2 spine XHTML files if image-dominant cover page
        spineItems.take(2).forEach { spineItem ->
            val html = readText(spineItem.resolvedPath) ?: return@forEach
            val doc = Jsoup.parse(html)
            val textLen = doc.body()?.text()?.trim()?.length ?: 0
            val imgPath = extractFirstImageFromXhtml(spineItem.resolvedPath)
            val looksLikeCover = spineItem.id.contains("cover", true) ||
                spineItem.resolvedPath.contains("cover", true) ||
                spineItem.resolvedPath.contains("titlepage", true) ||
                textLen < 120
            if (imgPath != null && looksLikeCover) {
                if (coverWrapperPath == null) coverWrapperPath = spineItem.resolvedPath
                candidates.add(imgPath)
            }
        }

        // Level 6: First substantial image in manifest
        val imageItems = manifest.filter { it.isImage }
        imageItems.firstOrNull { (findEntry(it.resolvedPath)?.size ?: 0L) >= 2048L }
            ?.let { candidates.add(it.resolvedPath) }
        imageItems.firstOrNull()?.let { candidates.add(it.resolvedPath) }

        for (candidate in candidates) {
            val bytes = readBytes(candidate) ?: continue
            if (bytes.size >= 64) {
                return saveCover(bytes, candidate) to coverWrapperPath
            }
        }

        // Optional external sibling cover image (e.g., BookName.jpg next to BookName.epub)
        if (externalCoverBytes != null && externalCoverBytes.size >= 64) {
            return saveCover(externalCoverBytes, externalCoverName ?: "cover.jpg") to coverWrapperPath
        }

        return Uri.EMPTY to coverWrapperPath
    }

    private fun parseEpub3Nav(
        navItem: ManifestItem?,
        readText: (String) -> String?
    ): List<TocVolume>? {
        navItem ?: return null
        val raw = readText(navItem.resolvedPath) ?: return null
        val doc = Jsoup.parse(raw)
        val nav = doc.select("nav").firstOrNull { el ->
            el.attr("epub:type").split(Regex("\\s+")).contains("toc") ||
                el.attr("type").equals("toc", ignoreCase = true) ||
                el.attr("role").equals("doc-toc", ignoreCase = true)
        } ?: doc.selectFirst("nav") ?: return null
        val rootOl = nav.selectFirst("ol") ?: return null
        val navDir = parentDir(navItem.resolvedPath)
        return parseNavOl(rootOl, navDir)
    }

    private fun parseNavOl(rootOl: Element, baseDir: String): List<TocVolume>? {
        val topLis = rootOl.children().filter { it.tagName().equals("li", ignoreCase = true) }
        if (topLis.isEmpty()) return null
        val hasNested = topLis.any { li -> li.select("ol > li a[href]").isNotEmpty() }

        fun Element.toTocEntry(): TocEntry? {
            val a = children().firstOrNull { it.tagName().equals("a", ignoreCase = true) }
                ?: selectFirst("a[href]") ?: return null
            val href = a.attr("href").trim()
            if (href.isBlank()) return null
            val rawPath = href.substringBefore('#')
            val frag = href.substringAfter('#', "").ifBlank { null }
            val resolved = resolvePath(baseDir, decodeHref(rawPath))
            val label = a.text().trim().ifBlank { resolved.substringAfterLast('/').substringBeforeLast('.') }
            return TocEntry(label, resolved, frag)
        }

        if (!hasNested) {
            val flat = topLis.mapNotNull { it.toTocEntry() }
            return if (flat.isNotEmpty()) listOf(TocVolume("", flat)) else null
        }

        val volumes = mutableListOf<TocVolume>()
        val looseEntries = mutableListOf<TocEntry>()

        for (li in topLis) {
            val subOl = li.children().firstOrNull { it.tagName().equals("ol", ignoreCase = true) }
            if (subOl == null) {
                li.toTocEntry()?.let(looseEntries::add)
            } else {
                if (looseEntries.isNotEmpty()) {
                    volumes.add(TocVolume("", looseEntries.toList()))
                    looseEntries.clear()
                }
                val volLabel = li.children()
                    .firstOrNull { it.tagName().equals("a", true) || it.tagName().equals("span", true) }
                    ?.text()?.trim().orEmpty()
                val childEntries = subOl.select("a[href]").mapNotNull { a ->
                    val href = a.attr("href").trim()
                    if (href.isBlank()) return@mapNotNull null
                    val resolved = resolvePath(baseDir, decodeHref(href.substringBefore('#')))
                    val frag = href.substringAfter('#', "").ifBlank { null }
                    TocEntry(a.text().trim().ifBlank { resolved.substringAfterLast('/') }, resolved, frag)
                }
                val directA = li.children().firstOrNull { it.tagName().equals("a", true) }
                val directEntry = directA?.attr("href")?.trim()?.takeIf { it.isNotBlank() }?.let { href ->
                    val resolved = resolvePath(baseDir, decodeHref(href.substringBefore('#')))
                    val frag = href.substringAfter('#', "").ifBlank { null }
                    TocEntry(volLabel.ifBlank { resolved.substringAfterLast('/') }, resolved, frag)
                }
                val combined = buildList {
                    if (directEntry != null && childEntries.none { it.path == directEntry.path && it.fragment == directEntry.fragment }) {
                        add(directEntry)
                    }
                    addAll(childEntries)
                }
                if (combined.isNotEmpty()) {
                    volumes.add(TocVolume(volLabel, combined))
                }
            }
        }
        if (looseEntries.isNotEmpty()) {
            volumes.add(TocVolume("", looseEntries.toList()))
        }
        return volumes.takeIf { it.isNotEmpty() }
    }

    private fun parseEpub2Ncx(
        opfDoc: Document,
        manifest: List<ManifestItem>,
        manifestById: Map<String, ManifestItem>,
        readText: (String) -> String?
    ): List<TocVolume>? {
        val tocId = opfDoc.selectFirst("spine")?.attr("toc").orEmpty()
        val ncxItem = manifestById[tocId]
            ?: manifest.firstOrNull { it.mediaType.equals("application/x-dtbncx+xml", true) || it.resolvedPath.endsWith(".ncx", true) }
            ?: return null
        val raw = readText(ncxItem.resolvedPath) ?: return null
        val ncxDir = parentDir(ncxItem.resolvedPath)
        val ncxDoc = Jsoup.parse(raw, "", Parser.xmlParser())
        val navPoints = ncxDoc.select("navMap > navPoint")
        if (navPoints.isEmpty()) return null

        fun Element.toEntry(): TocEntry? {
            val src = children().firstOrNull { it.tagName().equals("content", true) }?.attr("src")?.trim()
                ?: return null
            if (src.isBlank()) return null
            val resolved = resolvePath(ncxDir, decodeHref(src.substringBefore('#')))
            val frag = src.substringAfter('#', "").ifBlank { null }
            val label = children().firstOrNull { it.tagName().equals("navLabel", true) }?.text()?.trim()
                ?.ifBlank { resolved.substringAfterLast('/').substringBeforeLast('.') }
                ?: resolved.substringAfterLast('/').substringBeforeLast('.')
            return TocEntry(label, resolved, frag)
        }

        fun Element.collectLeafEntries(): List<TocEntry> {
            val subPoints = children().filter { it.tagName().equals("navPoint", true) }
            if (subPoints.isEmpty()) return listOfNotNull(toEntry())
            val self = toEntry()
            val nested = subPoints.flatMap { it.collectLeafEntries() }
            return buildList {
                if (self != null && nested.none { it.path == self.path && it.fragment == self.fragment }) {
                    add(self)
                }
                addAll(nested)
            }
        }

        val hasNested = navPoints.any { np -> np.children().any { it.tagName().equals("navPoint", true) } }
        if (!hasNested) {
            val entries = navPoints.mapNotNull { it.toEntry() }
            return if (entries.isNotEmpty()) listOf(TocVolume("", entries)) else null
        }

        val volumes = mutableListOf<TocVolume>()
        val loose = mutableListOf<TocEntry>()
        for (np in navPoints) {
            val subPoints = np.children().filter { it.tagName().equals("navPoint", true) }
            if (subPoints.isEmpty()) {
                np.toEntry()?.let(loose::add)
            } else {
                if (loose.isNotEmpty()) {
                    volumes.add(TocVolume("", loose.toList()))
                    loose.clear()
                }
                val volTitle = np.children().firstOrNull { it.tagName().equals("navLabel", true) }?.text()?.trim().orEmpty()
                val entries = np.collectLeafEntries()
                if (entries.isNotEmpty()) {
                    volumes.add(TocVolume(volTitle, entries))
                }
            }
        }
        if (loose.isNotEmpty()) {
            volumes.add(TocVolume("", loose.toList()))
        }
        return volumes.takeIf { it.isNotEmpty() }
    }

    private fun buildSpineFallback(
        spineItems: List<ManifestItem>,
        bookTitle: String,
        coverWrapperPath: String?,
        navPath: String?,
        readText: (String) -> String?
    ): List<TocVolume> {
        val entries = spineItems.mapIndexedNotNull { idx, item ->
            if (item.resolvedPath == coverWrapperPath || item.resolvedPath == navPath) return@mapIndexedNotNull null
            val html = readText(item.resolvedPath) ?: return@mapIndexedNotNull null
            val doc = Jsoup.parse(html)
            val heading = doc.selectFirst("h1, h2, h3, title")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: "Chapter ${idx + 1}"
            TocEntry(heading, item.resolvedPath, null)
        }
        return listOf(TocVolume(bookTitle, entries))
    }

    private fun buildChapterContent(
        segments: List<ChapterSegment>,
        chapterTitle: String,
        loadHtml: (String) -> Document?,
        extractImage: (String) -> Uri?
    ): Pair<JsonObject, Int> {
        val builder = ContentBuilder()
        val paragraphs = mutableListOf<String>()
        val inlineBuffer = StringBuilder()
        var totalChars = 0
        var isFirstParagraph = true
        val normalizedTitle = normalizeTitleForCompare(chapterTitle)

        fun flushInline() {
            val cleaned = inlineBuffer.toString()
                .replace('\u00A0', ' ')
                .replace(Regex("[ \\t\\x0B\\f\\r\\n]+"), " ")
                .trim { it.isWhitespace() || it == '\u3000' }
            inlineBuffer.clear()
            if (cleaned.isEmpty()) return
            if (isFirstParagraph) {
                isFirstParagraph = false
                if (normalizedTitle.isNotEmpty() && normalizeTitleForCompare(cleaned) == normalizedTitle) {
                    return
                }
            }
            paragraphs.add("$PARAGRAPH_INDENT$cleaned")
            totalChars += cleaned.count { !it.isWhitespace() }
        }

        fun flushParagraphs() {
            flushInline()
            if (paragraphs.isNotEmpty()) {
                builder.simpleText(paragraphs.joinToString("\n\n"))
                paragraphs.clear()
            }
        }

        for (segment in segments) {
            val doc = loadHtml(segment.path) ?: continue
            val body = doc.body() ?: continue
            val chapterDir = parentDir(segment.path)
            var capturing = segment.startFragment == null
            var stopped = false

            fun walk(node: Node) {
                if (stopped) return
                when (node) {
                    is TextNode -> {
                        if (capturing) {
                            inlineBuffer.append(node.wholeText)
                        }
                    }
                    is Element -> {
                        val tag = node.tagName().lowercase(Locale.ROOT)
                        if (tag in SKIP_TAGS) return

                        val nodeId = node.id()
                        if (!capturing && segment.startFragment != null && nodeId == segment.startFragment) {
                            capturing = true
                        } else if (capturing && segment.endFragment != null && nodeId == segment.endFragment) {
                            stopped = true
                            return
                        }

                        if (tag == "br") {
                            if (capturing) flushInline()
                            return
                        }

                        if (tag == "img" || tag == "image") {
                            if (capturing) {
                                val src = node.attr("src")
                                    .ifBlank { node.attr("xlink:href") }
                                    .ifBlank { node.attr("href") }
                                    .trim()
                                if (src.isNotEmpty() && !src.startsWith("data:", true)) {
                                    val resolved = resolvePath(chapterDir, decodeHref(src))
                                    extractImage(resolved)?.let { uri ->
                                        flushParagraphs()
                                        builder.image(uri)
                                    }
                                }
                            }
                            return
                        }

                        if (tag == "ruby") {
                            if (capturing) {
                                val rtText = node.select("rt").text().trim()
                                val baseText = node.childNodes()
                                    .filterNot { it is Element && (it.tagName().equals("rt", true) || it.tagName().equals("rp", true)) }
                                    .joinToString("") { if (it is TextNode) it.wholeText else (it as? Element)?.text().orEmpty() }
                                    .trim()
                                inlineBuffer.append(baseText)
                                if (rtText.isNotEmpty() && rtText != baseText) {
                                    inlineBuffer.append("（").append(rtText).append("）")
                                }
                            }
                            return
                        }

                        val isBlock = tag in BLOCK_TAGS
                        if (isBlock && capturing) flushInline()
                        for (child in node.childNodes()) {
                            walk(child)
                            if (stopped) break
                        }
                        if (tag == "td" || tag == "th") {
                            if (capturing) inlineBuffer.append(' ')
                        }
                        if (isBlock && capturing) flushInline()
                    }
                }
            }

            walk(body)
            flushInline()
        }

        flushParagraphs()
        return builder.build() to totalChars
    }

    private fun locateOpfPath(entries: List<ZipEntry>, readText: (String) -> String?): String? {
        val containerXml = readText("META-INF/container.xml")
        if (containerXml != null) {
            val doc = Jsoup.parse(containerXml, "", Parser.xmlParser())
            val fullPath = doc.selectFirst("rootfile[full-path]")?.attr("full-path")?.trim()
            if (!fullPath.isNullOrEmpty()) return normalizePath(fullPath)
        }
        return entries.firstOrNull { it.name.endsWith(".opf", ignoreCase = true) }?.name?.let(::normalizePath)
    }

    private fun cleanDescription(raw: String): String {
        if (raw.isBlank()) return ""
        return Jsoup.parse(raw).text().trim()
    }

    private fun normalizeTitleForCompare(text: String): String =
        text.replace(Regex("[\\s\\u3000\\u00A0]+"), "").lowercase(Locale.ROOT)

    private fun parseDate(raw: String): LocalDateTime? {
        runCatching { return OffsetDateTime.parse(raw).toLocalDateTime() }
        runCatching { return LocalDateTime.parse(raw) }
        runCatching { return LocalDate.parse(raw.take(10)).atStartOfDay() }
        return null
    }

    private fun decodeHref(href: String): String =
        runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)

    private fun parentDir(path: String): String {
        val norm = normalizePath(path)
        val idx = norm.lastIndexOf('/')
        return if (idx >= 0) norm.substring(0, idx + 1) else ""
    }

    private fun resolvePath(baseDir: String, relative: String): String {
        val cleanRel = relative.substringBefore('?').substringBefore('#')
        val combined = if (cleanRel.startsWith("/")) cleanRel.drop(1) else baseDir + cleanRel
        return normalizePath(combined)
    }

    private fun normalizePath(path: String): String {
        val stack = ArrayDeque<String>()
        path.replace('\\', '/').split('/').forEach { segment ->
            when {
                segment.isEmpty() || segment == "." -> {}
                segment == ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(segment)
            }
        }
        return stack.joinToString("/")
    }

    private fun detectImageExtension(hintName: String, bytes: ByteArray): String {
        if (bytes.size >= 4) {
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return "jpg"
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
            ) return "png"
            if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) return "gif"
            if (bytes.size >= 12 &&
                bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() &&
                bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte()
            ) return "webp"
        }
        val ext = hintName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (ext in IMAGE_EXTENSIONS) ext else "jpg"
    }
}
