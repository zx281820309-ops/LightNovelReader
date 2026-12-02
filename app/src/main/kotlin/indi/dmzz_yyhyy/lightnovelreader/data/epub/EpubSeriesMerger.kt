package indi.dmzz_yyhyy.lightnovelreader.data.epub

import io.nightfish.lightnovelreader.api.book.BookInformation
import java.util.Locale

data class SeriesTitleInfo(
    val seriesKey: String,
    val displaySeriesTitle: String,
    val volumeLabel: String,
    val volumeOrder: Double,
    val hasVolumeMarker: Boolean
)

data class MergeCandidate(
    val bookId: String,
    val title: String,
    val author: String,
    val volumeLabel: String,
    val volumeOrder: Double,
    val isAlreadyMerged: Boolean
)

data class MergeableEpubGroup(
    val seriesKey: String,
    val displayTitle: String,
    val author: String,
    val candidates: List<MergeCandidate>
)

/**
 * Detects multi-volume light novel series among locally imported EPUBs and computes
 * natural volume ordering (1, 2, ..., 6.5, 7, ..., 10, 10.5, ..., 14.5, 短篇集/外传).
 */
object EpubSeriesMerger {
    const val SERIES_BOOK_ID_PREFIX = "local_epub_series_"

    private val LEADING_BRACKET_INDEX = Regex("^(?:\\[\\d+]|【\\d+】)\\s*")
    private val TRAILING_SEPARATORS = Regex("[\\s\\u3000。．.·•\\-_—\\u2015~～:：/\\\\]+$")

    private val PATTERN_CN_VOL = Regex(
        "^(.*?)\\s*第\\s*([0-9]+(?:\\.[0-9]+)?|[一二三四五六七八九十百零两]+)\\s*[卷册部集](?:\\s*(.*))?$"
    )
    private val PATTERN_EN_VOL = Regex(
        "^(.*?)[\\s。．.·\\-_—:：]+(?:vol\\.?|volume|ep\\.?|episode|part|book|v|#)\\s*([0-9]+(?:\\.[0-9]+)?)(?:\\s+(.*))?$",
        RegexOption.IGNORE_CASE
    )
    private val PATTERN_BRACKET_VOL = Regex(
        "^(.*?)\\s*[（(\\[【]\\s*([0-9]+(?:\\.[0-9]+)?|[一二三四五六七八九十]+|上|中|下|EX\\d*|SS\\d*|外传\\d*|番外\\d*|短篇集?\\d*)\\s*[）)\\]】]\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val PATTERN_EXTRA_TAG = Regex(
        "^(.*?)[\\s。．.·\\-_—\\u2015:：]+(外传|番外|短篇集?|特典|EX|SS|After|Another|新|结|续)\\s*([0-9]+(?:\\.[0-9]+)?)?\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val PATTERN_TRAILING_NUM = Regex(
        "^(.*?)[\\s。．.·\\-_—:：~～]*([0-9]+(?:\\.[0-9]+)?)\\s*$"
    )
    private val PATTERN_PART_OR_ROMAN = Regex(
        "^(.*?)[\\s。．.·\\-_—:：]+([上中下]|[ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫ])\\s*$"
    )

    private val ROMAN_VALUES = mapOf(
        "Ⅰ" to 1.0, "Ⅱ" to 2.0, "Ⅲ" to 3.0, "Ⅳ" to 4.0,
        "Ⅴ" to 5.0, "Ⅵ" to 6.0, "Ⅶ" to 7.0, "Ⅷ" to 8.0,
        "Ⅸ" to 9.0, "Ⅹ" to 10.0, "Ⅺ" to 11.0, "Ⅻ" to 12.0
    )

    fun isMergedSeriesId(bookId: String): Boolean = bookId.startsWith(SERIES_BOOK_ID_PREFIX)

    fun parseSeriesTitle(rawTitle: String): SeriesTitleInfo {
        val cleaned = rawTitle.trim().replace(LEADING_BRACKET_INDEX, "").trim()

        // 1. "书名 第1卷" / "书名 第一卷 副标题"
        PATTERN_CN_VOL.matchEntire(cleaned)?.let { m ->
            val base = m.groupValues[1].trim()
            val numToken = m.groupValues[2]
            val sub = m.groupValues[3].trim()
            val order = parseNumberOrCn(numToken)
            if (base.length >= 2 && order != null) {
                val volLabel = buildString {
                    append("第 ").append(formatOrder(order)).append(" 卷")
                    if (sub.isNotEmpty()) append(" ").append(sub)
                }
                return makeInfo(base, volLabel, order, true)
            }
        }

        // 2. "书名 Vol.1" / "书名 Ep.2" / "书名 v03"
        PATTERN_EN_VOL.matchEntire(cleaned)?.let { m ->
            val base = m.groupValues[1].trim()
            val order = m.groupValues[2].toDoubleOrNull()
            val sub = m.groupValues[3].trim()
            if (base.length >= 2 && order != null && order <= 200.0) {
                val volLabel = buildString {
                    append("第 ").append(formatOrder(order)).append(" 卷")
                    if (sub.isNotEmpty()) append(" ").append(sub)
                }
                return makeInfo(base, volLabel, order, true)
            }
        }

        // 3. "书名（1）" / "书名 (6.5)" / "书名 [上]"
        PATTERN_BRACKET_VOL.matchEntire(cleaned)?.let { m ->
            val base = m.groupValues[1].trim()
            val token = m.groupValues[2].trim()
            if (base.length >= 2) {
                val num = parseNumberOrCn(token)
                if (num != null && num <= 200.0) {
                    return makeInfo(base, "第 ${formatOrder(num)} 卷", num, true)
                }
                val partOrder = when (token) {
                    "上" -> 1.0
                    "中" -> 2.0
                    "下" -> 3.0
                    else -> 10000.0 + (Regex("([0-9]+)").find(token)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0)
                }
                return makeInfo(base, token, partOrder, true)
            }
        }

        // 4. "书名 外传 1" / "书名 短篇集" / "书名 EX" / "书名 新 1"
        PATTERN_EXTRA_TAG.matchEntire(cleaned)?.let { m ->
            val base = m.groupValues[1].trim()
            val tag = m.groupValues[2].trim()
            val subNum = m.groupValues[3].toDoubleOrNull()
            if (base.length >= 2) {
                val label = if (subNum != null) "$tag ${formatOrder(subNum)}" else tag
                val order = 10000.0 + (subNum ?: 0.0)
                return makeInfo(base, label, order, true)
            }
        }

        // 5. "果然我的青春恋爱喜剧搞错了。1" / "果然我的青春恋爱喜剧搞错了。6.5" / "刀剑神域 01"
        PATTERN_TRAILING_NUM.matchEntire(cleaned)?.let { m ->
            val base = m.groupValues[1].trim()
            val num = m.groupValues[2].toDoubleOrNull()
            val strippedBase = base.replace(TRAILING_SEPARATORS, "")
            if (strippedBase.length >= 2 && num != null && num <= 200.0) {
                return makeInfo(base, "第 ${formatOrder(num)} 卷", num, true)
            }
        }

        // 6. "书名 上/中/下" or Roman numerals "书名 Ⅰ"
        PATTERN_PART_OR_ROMAN.matchEntire(cleaned)?.let { m ->
            val base = m.groupValues[1].trim()
            val token = m.groupValues[2]
            if (base.length >= 2) {
                val order = when (token) {
                    "上" -> 1.0
                    "中" -> 2.0
                    "下" -> 3.0
                    else -> ROMAN_VALUES[token] ?: 1.0
                }
                val label = if (token in ROMAN_VALUES) "第 ${formatOrder(order)} 卷" else token
                return makeInfo(base, label, order, true)
            }
        }

        return makeInfo(cleaned, cleaned, 0.0, false)
    }

    fun detectMergeableGroups(localEpubBooks: List<BookInformation>): List<MergeableEpubGroup> {
        if (localEpubBooks.size < 2) return emptyList()

        data class Analyzed(
            val info: BookInformation,
            val parsed: SeriesTitleInfo,
            val normAuthor: String,
            val isMerged: Boolean
        )

        val analyzed = localEpubBooks.map { info ->
            Analyzed(
                info = info,
                parsed = parseSeriesTitle(info.title),
                normAuthor = info.author.replace(Regex("\\s+"), "").lowercase(Locale.ROOT),
                isMerged = isMergedSeriesId(info.id)
            )
        }

        val byKey = analyzed
            .filter { it.parsed.seriesKey.length >= 2 }
            .groupBy { it.parsed.seriesKey }

        val result = mutableListOf<MergeableEpubGroup>()
        for ((seriesKey, items) in byKey) {
            if (items.size < 2) continue
            // Split by author if two completely different non-blank authors somehow share a title
            val authorBuckets = mutableListOf<MutableList<Analyzed>>()
            for (item in items) {
                val bucket = authorBuckets.firstOrNull { list ->
                    val existingAuthor = list.firstNotNullOfOrNull { it.normAuthor.ifBlank { null } }
                    existingAuthor == null || item.normAuthor.isBlank() || existingAuthor == item.normAuthor
                }
                if (bucket != null) bucket.add(item) else authorBuckets.add(mutableListOf(item))
            }

            for (bucket in authorBuckets) {
                if (bucket.size < 2) continue
                // Require at least one volume marker or an existing merged series book
                if (bucket.none { it.parsed.hasVolumeMarker || it.isMerged }) continue

                val sorted = bucket.sortedWith(
                    compareByDescending<Analyzed> { it.isMerged }
                        .thenBy { it.parsed.volumeOrder }
                        .thenBy { it.info.title.lowercase(Locale.ROOT) }
                )
                val displayTitle = sorted.firstOrNull { it.isMerged }?.info?.title
                    ?: sorted.first().parsed.displaySeriesTitle
                val author = sorted.firstNotNullOfOrNull { it.info.author.trim().ifBlank { null } }.orEmpty()

                result.add(
                    MergeableEpubGroup(
                        seriesKey = seriesKey,
                        displayTitle = displayTitle,
                        author = author,
                        candidates = sorted.map {
                            MergeCandidate(
                                bookId = it.info.id,
                                title = it.info.title,
                                author = it.info.author,
                                volumeLabel = it.parsed.volumeLabel,
                                volumeOrder = it.parsed.volumeOrder,
                                isAlreadyMerged = it.isMerged
                            )
                        }
                    )
                )
            }
        }
        return result.sortedByDescending { it.candidates.size }
    }

    private fun makeInfo(
        rawBase: String,
        volumeLabel: String,
        volumeOrder: Double,
        hasVolumeMarker: Boolean
    ): SeriesTitleInfo {
        val displayTitle = rawBase.replace(Regex("[\\s\\u3000·•\\-_—~～:：/\\\\]+$"), "").trim()
            .ifBlank { rawBase.trim() }
        val key = displayTitle
            .replace(TRAILING_SEPARATORS, "")
            .replace(Regex("[\\s\\u3000]+"), "")
            .lowercase(Locale.ROOT)
        return SeriesTitleInfo(
            seriesKey = key,
            displaySeriesTitle = displayTitle,
            volumeLabel = volumeLabel,
            volumeOrder = volumeOrder,
            hasVolumeMarker = hasVolumeMarker
        )
    }

    private fun formatOrder(order: Double): String {
        val asInt = order.toInt()
        return if (order == asInt.toDouble()) asInt.toString() else order.toString()
    }

    private fun parseNumberOrCn(token: String): Double? {
        token.toDoubleOrNull()?.let { return it }
        val digitMap = mapOf(
            '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        var total = 0
        var current = 0
        var matchedAny = false
        for (ch in token) {
            when (ch) {
                '十' -> {
                    matchedAny = true
                    total += (if (current == 0) 1 else current) * 10
                    current = 0
                }
                '百' -> {
                    matchedAny = true
                    total += (if (current == 0) 1 else current) * 100
                    current = 0
                }
                else -> {
                    val d = digitMap[ch] ?: return null
                    matchedAny = true
                    current = d
                }
            }
        }
        total += current
        return if (matchedAny && total > 0) total.toDouble() else null
    }
}
