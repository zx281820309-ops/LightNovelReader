package indi.dmzz_yyhyy.lightnovelreader.data.epub

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import indi.dmzz_yyhyy.lightnovelreader.data.bookshelf.BookshelfRepository
import indi.dmzz_yyhyy.lightnovelreader.data.local.room.LightNovelReaderDatabase
import indi.dmzz_yyhyy.lightnovelreader.data.local.room.converter.ListConverter
import indi.dmzz_yyhyy.lightnovelreader.data.storage.StorageUsageRepository
import indi.dmzz_yyhyy.lightnovelreader.data.userdata.UserDataRepository
import io.nightfish.lightnovelreader.api.book.BookInformation
import io.nightfish.lightnovelreader.api.book.BookVolumes
import io.nightfish.lightnovelreader.api.book.ChapterContent
import io.nightfish.lightnovelreader.api.book.ChapterInformation
import io.nightfish.lightnovelreader.api.book.MutableBookInformation
import io.nightfish.lightnovelreader.api.book.MutableChapterContent
import io.nightfish.lightnovelreader.api.book.Volume
import io.nightfish.lightnovelreader.api.book.WordCount
import io.nightfish.lightnovelreader.api.content.component.ImageComponentData
import io.nightfish.lightnovelreader.api.userdata.UserDataPath
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class ScannedEpubFile(
    val uri: Uri,
    val documentId: String,
    val displayName: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val siblingCoverUri: Uri? = null,
    val siblingCoverName: String? = null,
    val isImported: Boolean = false
) {
    val fingerprint: String get() = "$documentId|$sizeBytes|$lastModified"
    val titleHint: String get() = displayName.removeSuffix(".epub").removeSuffix(".EPUB")
}

data class EpubBatchImportResult(
    val importedCount: Int,
    val updatedCount: Int,
    val failedNames: List<String>
)

data class ScannedSeriesMergeResult(
    val affectedBookIds: Set<String>,
    val importedFileDocIds: Set<String>,
    val mergedGroupCount: Int,
    val failedCount: Int
)

@Singleton
class LocalEpubRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val database: LightNovelReaderDatabase,
    private val bookshelfRepository: BookshelfRepository,
    private val userDataRepository: UserDataRepository,
    private val storageUsageRepository: StorageUsageRepository
) {
    companion object {
        const val BOOK_ID_PREFIX = "local_epub_"
        private const val ASSETS_DIR_NAME = "local_epub"
        private const val FOLDER_URI_KEY = "local_epub.folder_uri"
        private const val IMPORTED_INDEX_KEY = "local_epub.imported_index"
        private const val SUPPRESS_MERGE_PROMPT_KEY = "local_epub.suppress_merge_prompt"
        private const val MAX_SCAN_DEPTH = 4
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")

        fun isLocalEpubId(bookId: String): Boolean = bookId.startsWith(BOOK_ID_PREFIX)
    }

    private val folderUriUserData = userDataRepository.uriUserData(FOLDER_URI_KEY)
    private val importedIndexUserData = userDataRepository.stringUserData(IMPORTED_INDEX_KEY)
    private val suppressMergePromptUserData = userDataRepository.booleanUserData(SUPPRESS_MERGE_PROMPT_KEY)
    private val readingBooksUserData = userDataRepository.stringListUserData(UserDataPath.ReadingBooks.path)
    private val json = Json { ignoreUnknownKeys = true }

    fun assetsDirFor(bookId: String): File = File(File(context.filesDir, ASSETS_DIR_NAME), bookId)

    suspend fun getSavedFolderUri(): Uri? = withContext(Dispatchers.IO) {
        val uri = folderUriUserData.get()?.takeIf { it != Uri.EMPTY } ?: return@withContext null
        val persisted = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        if (persisted) uri else null
    }

    suspend fun saveFolderUri(treeUri: Uri) = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        folderUriUserData.set(treeUri)
    }

    fun getFolderDisplayName(treeUri: Uri): String {
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        if (!treeDocId.isNullOrBlank()) {
            val cleaned = treeDocId.substringAfter(':', treeDocId)
            if (cleaned.isNotBlank()) return cleaned
        }
        return treeUri.lastPathSegment ?: treeUri.toString()
    }

    suspend fun scanFolder(treeUri: Uri): List<ScannedEpubFile> = withContext(Dispatchers.IO) {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val existingBookIds = database.bookInformationDao().getAllEntities()
            .asSequence()
            .map { it.id }
            .filter(::isLocalEpubId)
            .toHashSet()
        val importedIndex = loadImportedIndex()
        val results = mutableListOf<ScannedEpubFile>()

        fun traverse(dirDocId: String, depth: Int) {
            if (depth > MAX_SCAN_DEPTH) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )

            data class RawEntry(
                val docId: String,
                val name: String,
                val mime: String,
                val size: Long,
                val modified: Long
            )

            val entries = mutableListOf<RawEntry>()
            runCatching {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    while (cursor.moveToNext()) {
                        val docId = if (idIdx >= 0) cursor.getString(idIdx) else null
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                        if (docId.isNullOrBlank() || name.isNullOrBlank() || name.startsWith(".")) continue
                        entries.add(
                            RawEntry(
                                docId = docId,
                                name = name,
                                mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else "",
                                size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L,
                                modified = if (modIdx >= 0) cursor.getLong(modIdx) else 0L
                            )
                        )
                    }
                }
            }

            // Index sibling cover images (same base filename as EPUB) in current directory
            val siblingImages = entries
                .filter { entry ->
                    entry.mime != DocumentsContract.Document.MIME_TYPE_DIR &&
                        entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in IMAGE_EXTENSIONS
                }
                .associateBy { it.name.substringBeforeLast('.').lowercase(Locale.ROOT) }

            for (entry in entries) {
                if (entry.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    traverse(entry.docId, depth + 1)
                } else if (entry.name.endsWith(".epub", ignoreCase = true) ||
                    entry.mime.equals("application/epub+zip", ignoreCase = true)
                ) {
                    val baseName = entry.name.substringBeforeLast('.').lowercase(Locale.ROOT)
                    val siblingCover = siblingImages[baseName]
                    val fingerprint = "${entry.docId}|${entry.size}|${entry.modified}"
                    val mappedBookId = importedIndex[fingerprint]
                    val imported = mappedBookId != null && mappedBookId in existingBookIds
                    results.add(
                        ScannedEpubFile(
                            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.docId),
                            documentId = entry.docId,
                            displayName = entry.name,
                            sizeBytes = entry.size,
                            lastModified = entry.modified,
                            siblingCoverUri = siblingCover?.let {
                                DocumentsContract.buildDocumentUriUsingTree(treeUri, it.docId)
                            },
                            siblingCoverName = siblingCover?.name,
                            isImported = imported
                        )
                    )
                }
            }
        }

        traverse(rootDocId, 0)
        results.sortedWith(compareBy<ScannedEpubFile> { it.isImported }.thenBy { it.displayName.lowercase(Locale.ROOT) })
    }

    suspend fun importEpubFiles(
        files: List<ScannedEpubFile>,
        targetBookshelfId: Int?,
        onProgress: (current: Int, total: Int, name: String) -> Unit = { _, _, _ -> }
    ): EpubBatchImportResult = withContext(Dispatchers.IO) {
        var imported = 0
        var updated = 0
        val failed = mutableListOf<String>()
        val importedIndex = loadImportedIndex().toMutableMap()

        files.forEachIndexed { idx, file ->
            onProgress(idx + 1, files.size, file.titleHint)
            runCatching {
                val (info, existed) = importSingleInternal(
                    uri = file.uri,
                    displayName = file.displayName,
                    targetBookshelfId = targetBookshelfId,
                    siblingCoverUri = file.siblingCoverUri,
                    siblingCoverName = file.siblingCoverName
                )
                importedIndex[file.fingerprint] = info.id
                if (existed) updated++ else imported++
            }.onFailure {
                failed.add(file.titleHint)
            }
        }

        saveImportedIndex(importedIndex)
        storageUsageRepository.invalidateSnapshot()
        EpubBatchImportResult(importedCount = imported, updatedCount = updated, failedNames = failed)
    }

    suspend fun importSingleUri(
        uri: Uri,
        targetBookshelfId: Int?
    ): Result<Pair<BookInformation, Boolean>> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = resolveDisplayName(uri) ?: "book.epub"
            val result = importSingleInternal(
                uri = uri,
                displayName = displayName,
                targetBookshelfId = targetBookshelfId
            )
            storageUsageRepository.invalidateSnapshot()
            result
        }
    }

    private suspend fun importSingleInternal(
        uri: Uri,
        displayName: String,
        targetBookshelfId: Int?,
        siblingCoverUri: Uri? = null,
        siblingCoverName: String? = null
    ): Pair<BookInformation, Boolean> {
        val tempFile = File.createTempFile("lnr_epub_", ".epub", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        digest.update(buf, 0, read)
                        output.write(buf, 0, read)
                    }
                }
            } ?: error("Cannot open EPUB stream")

            val hashHex = digest.digest().take(8).joinToString("") { "%02x".format(it) }
            val bookId = "$BOOK_ID_PREFIX$hashHex"
            val existed = database.bookInformationDao().has(bookId)

            val externalCoverBytes = siblingCoverUri?.let { coverUri ->
                runCatching { context.contentResolver.openInputStream(coverUri)?.use { it.readBytes() } }.getOrNull()
            }

            val parsed = EpubParser.parse(
                epubFile = tempFile,
                bookId = bookId,
                fallbackTitle = displayName.removeSuffix(".epub").removeSuffix(".EPUB"),
                assetsDir = assetsDirFor(bookId),
                externalCoverBytes = externalCoverBytes,
                externalCoverName = siblingCoverName
            )

            // Replace old volumes/chapters of this same book atomically while keeping reading progress
            val oldChapterIds = database.bookVolumesDao()
                .getVolumeEntitiesByBookId(bookId)
                .flatMap { it.chapterIds }
                .distinct()

            database.runInTransaction {
                if (oldChapterIds.isNotEmpty()) {
                    database.bookVolumesDao().deleteChapterInformationByIds(oldChapterIds)
                    database.chapterContentDao().deleteByIds(oldChapterIds)
                }
                database.bookVolumesDao().deleteByBookIds(listOf(bookId))
                database.bookInformationDao().insert(parsed.bookInformation)
                database.bookVolumesDao().insertVolume(bookId, parsed.bookVolumes)
                parsed.chapters.forEach { chapter ->
                    database.chapterContentDao().update(chapter)
                }
            }

            val shelfId = targetBookshelfId?.takeIf { it >= 0 }
                ?: bookshelfRepository.getAllBookshelfIds().firstOrNull()
            if (shelfId != null) {
                bookshelfRepository.addBookIntoBookShelf(shelfId, parsed.bookInformation)
            }

            return parsed.bookInformation to existed
        } finally {
            tempFile.delete()
        }
    }

    suspend fun deleteLocalEpub(bookId: String) = withContext(Dispatchers.IO) {
        if (!isLocalEpubId(bookId)) return@withContext
        val chapterIds = database.bookVolumesDao()
            .getVolumeEntitiesByBookId(bookId)
            .flatMap { it.chapterIds }
            .distinct()

        bookshelfRepository.getAllBookshelfIds().forEach { shelfId ->
            bookshelfRepository.deleteBookFromBookshelf(shelfId, bookId)
        }
        readingBooksUserData.update { list -> list.filterNot { it == bookId } }

        database.runInTransaction {
            if (chapterIds.isNotEmpty()) {
                database.bookVolumesDao().deleteChapterInformationByIds(chapterIds)
                database.chapterContentDao().deleteByIds(chapterIds)
            }
            database.bookVolumesDao().deleteByBookIds(listOf(bookId))
            database.bookInformationDao().deleteByIds(listOf(bookId))
            database.userReadingDataDao().deleteByIds(listOf(bookId))
        }

        deleteLocalEpubAssets(bookId)
        storageUsageRepository.invalidateSnapshot()
    }

    fun deleteLocalEpubAssets(bookId: String) {
        if (!isLocalEpubId(bookId)) return
        val dir = assetsDirFor(bookId)
        if (dir.exists()) dir.deleteRecursively()
    }

    suspend fun isMergePromptSuppressed(): Boolean = withContext(Dispatchers.IO) {
        suppressMergePromptUserData.getOrDefault(false)
    }

    suspend fun setMergePromptSuppressed(suppressed: Boolean) = withContext(Dispatchers.IO) {
        suppressMergePromptUserData.set(suppressed)
    }

    suspend fun detectMergeableGroups(): List<MergeableEpubGroup> = withContext(Dispatchers.IO) {
        val localBooks = database.bookInformationDao().getAllEntities()
            .filter { isLocalEpubId(it.id) }
            .map { entity ->
                MutableBookInformation(
                    id = entity.id,
                    title = entity.title,
                    subtitle = entity.subtitle,
                    coverUrl = entity.coverUri,
                    author = entity.author,
                    description = entity.description,
                    tags = entity.tags,
                    publishingHouse = entity.publishingHouse,
                    wordCount = entity.wordCount,
                    lastUpdated = entity.lastUpdated,
                    isComplete = entity.isComplete
                )
            }
        EpubSeriesMerger.detectMergeableGroups(localBooks)
    }

    suspend fun detectScannedMergeableGroups(files: List<ScannedEpubFile>): List<ScannedMergeGroup> =
        withContext(Dispatchers.IO) {
            if (files.isEmpty()) return@withContext emptyList()
            val existingMergedKeys = database.bookInformationDao().getAllEntities()
                .filter { EpubSeriesMerger.isMergedSeriesId(it.id) }
                .associate { entity ->
                    EpubSeriesMerger.parseSeriesTitle(entity.title).seriesKey to entity.id
                }
            EpubSeriesMerger.detectScannedMergeableGroups(files, existingMergedKeys)
        }

    suspend fun importScannedSeriesGroups(
        groups: List<ScannedMergeGroup>,
        targetBookshelfId: Int?,
        onProgress: (current: Int, total: Int, title: String) -> Unit = { _, _, _ -> }
    ): ScannedSeriesMergeResult = withContext(Dispatchers.IO) {
        val totalFiles = groups.sumOf { it.items.size }.coerceAtLeast(1)
        var processedFiles = 0
        val affectedBookIds = linkedSetOf<String>()
        val importedDocIds = linkedSetOf<String>()
        var mergedGroupCount = 0
        var failedCount = 0
        val importedIndex = loadImportedIndex().toMutableMap()

        for (group in groups) {
            val result = importSingleScannedGroup(
                group = group,
                targetBookshelfId = targetBookshelfId,
                importedIndex = importedIndex,
                onItemStart = { label ->
                    processedFiles++
                    onProgress(processedFiles, totalFiles, "${group.displayTitle} · $label")
                }
            )
            if (result != null) {
                val (bookId, docIds, groupFailed) = result
                affectedBookIds.add(bookId)
                importedDocIds.addAll(docIds)
                if (docIds.isNotEmpty()) mergedGroupCount++
                failedCount += groupFailed
            } else {
                failedCount += group.items.size
            }
        }

        saveImportedIndex(importedIndex)
        storageUsageRepository.invalidateSnapshot()
        ScannedSeriesMergeResult(
            affectedBookIds = affectedBookIds,
            importedFileDocIds = importedDocIds,
            mergedGroupCount = mergedGroupCount,
            failedCount = failedCount
        )
    }

    private suspend fun importSingleScannedGroup(
        group: ScannedMergeGroup,
        targetBookshelfId: Int?,
        importedIndex: MutableMap<String, String>,
        onItemStart: (volumeLabel: String) -> Unit
    ): Triple<String, Set<String>, Int>? {
        if (group.items.isEmpty()) return null

        val mergedBookId = group.existingMergedBookId ?: run {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(group.seriesKey.toByteArray(Charsets.UTF_8))
            val hashHex = digest.take(8).joinToString("") { "%02x".format(it) }
            "${EpubSeriesMerger.SERIES_BOOK_ID_PREFIX}$hashHex"
        }

        val existingInfo = database.bookInformationDao().get(mergedBookId)
        val existingVolumes = database.bookVolumesDao().getBookVolumes(mergedBookId)
        val existingVolumeList = existingVolumes?.volumes.orEmpty()
        val lastExistingChapterId = existingVolumeList.lastOrNull()?.chapters?.lastOrNull()?.id

        val mergedAssetsDir = assetsDirFor(mergedBookId).apply { mkdirs() }
        val stamp = System.currentTimeMillis().toString(36)
        var assetSeq = 0

        fun copyAssetToMerged(uri: Uri, prefix: String): Uri {
            if (uri == Uri.EMPTY || !uri.scheme.equals("file", ignoreCase = true)) return uri
            val path = uri.path ?: return uri
            val src = File(path)
            if (!src.exists() || !src.isFile) return uri
            val ext = src.extension.ifBlank { "jpg" }
            val dst = File(mergedAssetsDir, "${prefix}_${stamp}_${assetSeq++}.$ext")
            src.copyTo(dst, overwrite = true)
            return Uri.fromFile(dst)
        }

        data class BuiltChapter(
            val id: String,
            val title: String,
            val content: JsonObject
        )

        val newVolumes = mutableListOf<Volume>()
        val newFlatChapters = mutableListOf<BuiltChapter>()
        val importedDocIds = linkedSetOf<String>()
        var failedInGroup = 0
        var chapterSeq = 0
        var volumeSeq = 0

        var coverUri: Uri = existingInfo?.coverUri ?: Uri.EMPTY
        var author: String = existingInfo?.author.orEmpty()
        var description: String = existingInfo?.description.orEmpty()
        val tags = linkedSetOf<String>().apply { existingInfo?.tags?.let(::addAll) }
        var publishingHouse: String = existingInfo?.publishingHouse.orEmpty()
        var totalWords = existingInfo?.wordCount?.count?.coerceAtLeast(0) ?: 0
        var latestUpdated: LocalDateTime = existingInfo?.lastUpdated ?: LocalDateTime.MIN
        var allComplete = existingInfo?.isComplete ?: true

        group.items.forEachIndexed { itemIdx, item ->
            onItemStart(item.volumeLabel)
            val tempEpub = File.createTempFile("lnr_series_", ".epub", context.cacheDir)
            val scratchAssets = File(context.cacheDir, "lnr_series_assets_${stamp}_$itemIdx")
            try {
                context.contentResolver.openInputStream(item.file.uri)?.use { input ->
                    tempEpub.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 16 * 1024)
                    }
                } ?: error("Cannot open EPUB stream")

                val externalCoverBytes = item.file.siblingCoverUri?.let { cUri ->
                    runCatching { context.contentResolver.openInputStream(cUri)?.use { it.readBytes() } }.getOrNull()
                }

                val parsed = EpubParser.parse(
                    epubFile = tempEpub,
                    bookId = "${mergedBookId}_tmp_$itemIdx",
                    fallbackTitle = item.file.titleHint,
                    assetsDir = scratchAssets,
                    externalCoverBytes = externalCoverBytes,
                    externalCoverName = item.file.siblingCoverName
                )

                val info = parsed.bookInformation
                if (coverUri == Uri.EMPTY && info.coverUri != Uri.EMPTY) {
                    coverUri = copyAssetToMerged(info.coverUri, "cover")
                }
                if (author.isBlank() && info.author.isNotBlank()) author = info.author
                if (description.isBlank() && info.description.isNotBlank()) description = info.description
                tags.addAll(info.tags)
                if (publishingHouse.isBlank() && info.publishingHouse.isNotBlank()) publishingHouse = info.publishingHouse
                totalWords += info.wordCount.count.coerceAtLeast(0)
                if (info.lastUpdated.isAfter(latestUpdated)) latestUpdated = info.lastUpdated
                if (!info.isComplete) allComplete = false

                val chapterMap = parsed.chapters.associateBy { it.id }
                val singleVolume = parsed.bookVolumes.volumes.size == 1
                var itemAddedChapter = false

                for (vol in parsed.bookVolumes.volumes) {
                    val volChapters = mutableListOf<ChapterInformation>()
                    for (ch in vol.chapters) {
                        val contentObj = chapterMap[ch.id] ?: continue
                        val newChId = if (existingVolumeList.isEmpty()) {
                            "${mergedBookId}_c${chapterSeq++}"
                        } else {
                            "${mergedBookId}_${stamp}_c${chapterSeq++}"
                        }
                        val rewrittenContent = rewriteContentAssetUris(contentObj.content) { uri ->
                            copyAssetToMerged(uri, "v${itemIdx}_img")
                        }
                        volChapters.add(ChapterInformation(id = newChId, title = ch.title))
                        newFlatChapters.add(
                            BuiltChapter(
                                id = newChId,
                                title = contentObj.title.ifBlank { ch.title },
                                content = rewrittenContent
                            )
                        )
                        itemAddedChapter = true
                    }
                    if (volChapters.isNotEmpty()) {
                        val volTitle = if (singleVolume) {
                            item.volumeLabel.ifBlank { info.title }
                        } else {
                            "${item.volumeLabel} · ${vol.volumeTitle}"
                        }
                        val newVolId = if (existingVolumeList.isEmpty()) {
                            "${mergedBookId}_v${volumeSeq++}"
                        } else {
                            "${mergedBookId}_${stamp}_v${volumeSeq++}"
                        }
                        newVolumes.add(
                            Volume(
                                volumeId = newVolId,
                                volumeTitle = volTitle,
                                chapters = volChapters
                            )
                        )
                    }
                }

                if (itemAddedChapter) {
                    importedDocIds.add(item.file.documentId)
                    importedIndex[item.file.fingerprint] = mergedBookId
                } else {
                    failedInGroup++
                }
            } catch (_: Throwable) {
                failedInGroup++
            } finally {
                tempEpub.delete()
                if (scratchAssets.exists()) scratchAssets.deleteRecursively()
            }
        }

        if (newVolumes.isEmpty() || newFlatChapters.isEmpty()) return null

        val linkedNewChapters: List<ChapterContent> = newFlatChapters.mapIndexed { idx, ch ->
            MutableChapterContent(
                id = ch.id,
                title = ch.title,
                content = ch.content,
                lastChapter = if (idx == 0) lastExistingChapterId.orEmpty() else newFlatChapters[idx - 1].id,
                nextChapter = newFlatChapters.getOrNull(idx + 1)?.id.orEmpty()
            )
        }

        val updatedLastExisting: ChapterContent? = lastExistingChapterId?.let { prevId ->
            database.chapterContentDao().get(prevId)?.let { prevEntity ->
                MutableChapterContent(
                    id = prevEntity.id,
                    title = prevEntity.title,
                    content = prevEntity.content,
                    lastChapter = prevEntity.lastChapter,
                    nextChapter = linkedNewChapters.first().id
                )
            }
        }

        val allVolumes = existingVolumeList + newVolumes
        val mergedInfo = MutableBookInformation(
            id = mergedBookId,
            title = existingInfo?.title?.takeIf { it.isNotBlank() } ?: group.displayTitle,
            subtitle = "",
            coverUrl = coverUri,
            author = author,
            description = description,
            tags = tags.toList(),
            publishingHouse = publishingHouse,
            wordCount = WordCount(totalWords),
            lastUpdated = if (latestUpdated == LocalDateTime.MIN) LocalDateTime.now() else latestUpdated,
            isComplete = allComplete
        )

        database.runInTransaction {
            database.bookVolumesDao().deleteByBookIds(listOf(mergedBookId))
            database.bookInformationDao().insert(mergedInfo)
            database.bookVolumesDao().insertVolume(mergedBookId, BookVolumes(mergedBookId, allVolumes))
            updatedLastExisting?.let { database.chapterContentDao().update(it) }
            linkedNewChapters.forEach { database.chapterContentDao().update(it) }
        }

        val shelfId = targetBookshelfId?.takeIf { it >= 0 }
            ?: bookshelfRepository.getAllBookshelfIds().firstOrNull()
        if (shelfId != null) {
            bookshelfRepository.addBookIntoBookShelf(shelfId, mergedInfo)
        }

        return Triple(mergedBookId, importedDocIds, failedInGroup)
    }

    suspend fun mergeSeriesGroups(
        groups: List<MergeableEpubGroup>,
        onProgress: (current: Int, total: Int, title: String) -> Unit = { _, _, _ -> }
    ): Set<String> = withContext(Dispatchers.IO) {
        val affectedIds = linkedSetOf<String>()
        groups.forEachIndexed { idx, group ->
            onProgress(idx + 1, groups.size, group.displayTitle)
            runCatching {
                affectedIds.addAll(mergeSingleGroup(group))
            }
        }
        storageUsageRepository.invalidateSnapshot()
        affectedIds
    }

    private suspend fun mergeSingleGroup(group: MergeableEpubGroup): Set<String> {
        val candidates = group.candidates
        if (candidates.size < 2) return emptySet()

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(group.seriesKey.toByteArray(Charsets.UTF_8))
        val hashHex = digest.take(8).joinToString("") { "%02x".format(it) }
        val mergedBookId = candidates.firstOrNull { it.isAlreadyMerged }?.bookId
            ?: "${EpubSeriesMerger.SERIES_BOOK_ID_PREFIX}$hashHex"

        val mergedAssetsDir = assetsDirFor(mergedBookId).apply { mkdirs() }
        val migratedAssetsCache = mutableMapOf<String, Uri>()
        var assetSeq = 0
        val stamp = System.currentTimeMillis().toString(36)

        fun migrateAssetUri(uri: Uri, prefix: String): Uri {
            if (uri == Uri.EMPTY || !uri.scheme.equals("file", ignoreCase = true)) return uri
            val path = uri.path ?: return uri
            migratedAssetsCache[path]?.let { return it }
            val src = File(path)
            if (!src.exists() || !src.isFile) return uri
            val targetCanonical = runCatching { mergedAssetsDir.canonicalPath }.getOrDefault(mergedAssetsDir.absolutePath)
            val srcCanonical = runCatching { src.canonicalPath }.getOrDefault(src.absolutePath)
            if (srcCanonical.startsWith("$targetCanonical/")) {
                return uri.also { migratedAssetsCache[path] = it }
            }
            val ext = src.extension.ifBlank { "jpg" }
            val dst = File(mergedAssetsDir, "${prefix}_${stamp}_${assetSeq++}.$ext")
            src.copyTo(dst, overwrite = true)
            return Uri.fromFile(dst).also { migratedAssetsCache[path] = it }
        }

        val bookInfos = candidates.mapNotNull { cand ->
            database.bookInformationDao().get(cand.bookId)?.let { cand to it }
        }
        if (bookInfos.size < 2) return emptySet()

        val oldIds = bookInfos.map { it.first.bookId }
        val oldIdsToRemove = oldIds.filterNot { it == mergedBookId }
        val allOldChapterIds = mutableListOf<String>()

        data class BuiltChapter(
            val id: String,
            val title: String,
            val content: JsonObject
        )

        val mergedVolumes = mutableListOf<Volume>()
        val flatChapters = mutableListOf<BuiltChapter>()
        val oldToNewChapterId = mutableMapOf<String, String>()
        var chapterSeq = 0
        var volumeSeq = 0

        bookInfos.forEachIndexed { bookIdx, (cand, _) ->
            val oldVolumes = database.bookVolumesDao().getBookVolumes(cand.bookId) ?: return@forEachIndexed
            val singleVolume = oldVolumes.volumes.size == 1
            for (vol in oldVolumes.volumes) {
                val volChapters = mutableListOf<ChapterInformation>()
                for (ch in vol.chapters) {
                    allOldChapterIds.add(ch.id)
                    val chEntity = database.chapterContentDao().get(ch.id) ?: continue
                    val newChapterId = "${mergedBookId}_c${chapterSeq++}"
                    oldToNewChapterId[ch.id] = newChapterId
                    val rewrittenContent = rewriteContentAssetUris(chEntity.content) { uri ->
                        migrateAssetUri(uri, "v${bookIdx}_img")
                    }
                    volChapters.add(ChapterInformation(id = newChapterId, title = ch.title))
                    flatChapters.add(
                        BuiltChapter(
                            id = newChapterId,
                            title = chEntity.title.ifBlank { ch.title },
                            content = rewrittenContent
                        )
                    )
                }
                if (volChapters.isNotEmpty()) {
                    val mergedVolTitle = when {
                        cand.isAlreadyMerged -> vol.volumeTitle
                        singleVolume -> cand.volumeLabel.ifBlank { cand.title }
                        else -> "${cand.volumeLabel} · ${vol.volumeTitle}"
                    }
                    mergedVolumes.add(
                        Volume(
                            volumeId = "${mergedBookId}_v${volumeSeq++}",
                            volumeTitle = mergedVolTitle,
                            chapters = volChapters
                        )
                    )
                }
            }
        }

        if (flatChapters.isEmpty() || mergedVolumes.isEmpty()) return emptySet()

        val linkedChapters: List<ChapterContent> = flatChapters.mapIndexed { idx, ch ->
            MutableChapterContent(
                id = ch.id,
                title = ch.title,
                content = ch.content,
                lastChapter = flatChapters.getOrNull(idx - 1)?.id.orEmpty(),
                nextChapter = flatChapters.getOrNull(idx + 1)?.id.orEmpty()
            )
        }

        val firstCover = bookInfos
            .map { it.second.coverUri }
            .firstOrNull { it != Uri.EMPTY }
            ?.let { migrateAssetUri(it, "cover") }
            ?: Uri.EMPTY
        val mergedInfo = MutableBookInformation(
            id = mergedBookId,
            title = group.displayTitle,
            subtitle = "",
            coverUrl = firstCover,
            author = group.author.ifBlank { bookInfos.firstNotNullOfOrNull { it.second.author.ifBlank { null } }.orEmpty() },
            description = bookInfos.firstNotNullOfOrNull { it.second.description.ifBlank { null } }.orEmpty(),
            tags = bookInfos.flatMap { it.second.tags }.distinct(),
            publishingHouse = bookInfos.firstNotNullOfOrNull { it.second.publishingHouse.ifBlank { null } }.orEmpty(),
            wordCount = WordCount(bookInfos.sumOf { it.second.wordCount.count.coerceAtLeast(0) }),
            lastUpdated = bookInfos.maxOfOrNull { it.second.lastUpdated } ?: LocalDateTime.now(),
            isComplete = bookInfos.all { it.second.isComplete }
        )

        // Merge reading progress across all source volumes
        val oldReadingEntities = oldIds.mapNotNull { database.userReadingDataDao().getEntityWithoutFlow(it) }
        val mergedCurrentMap = mutableMapOf<String, Float>()
        val mergedMaxMap = mutableMapOf<String, Float>()
        var totalReadTime = 0
        var latestReadTime = LocalDateTime.MIN
        var latestChapterId = ""
        var latestChapterTitle = ""

        for (rd in oldReadingEntities) {
            totalReadTime += rd.totalReadTime
            rd.currentChapterReadingProgressMap.forEach { (oldChId, prog) ->
                val mapped = oldToNewChapterId[oldChId] ?: return@forEach
                mergedCurrentMap[mapped] = maxOf(mergedCurrentMap[mapped] ?: 0f, prog)
            }
            rd.maxChapterReadingProgressMap.forEach { (oldChId, prog) ->
                val mapped = oldToNewChapterId[oldChId] ?: return@forEach
                mergedMaxMap[mapped] = maxOf(mergedMaxMap[mapped] ?: 0f, prog)
            }
            if (rd.lastReadTime.isAfter(latestReadTime) && rd.lastReadChapterId.isNotBlank()) {
                val mapped = oldToNewChapterId[rd.lastReadChapterId]
                if (mapped != null) {
                    latestReadTime = rd.lastReadTime
                    latestChapterId = mapped
                    latestChapterTitle = rd.lastReadChapterTitle
                }
            }
        }
        val mergedProgress = if (flatChapters.isNotEmpty() && mergedMaxMap.isNotEmpty()) {
            (mergedMaxMap.values.sum() / flatChapters.size.toFloat()).coerceIn(0f, 1f)
        } else 0f

        database.runInTransaction {
            if (allOldChapterIds.isNotEmpty()) {
                database.bookVolumesDao().deleteChapterInformationByIds(allOldChapterIds.distinct())
                database.chapterContentDao().deleteByIds(allOldChapterIds.distinct())
            }
            database.bookVolumesDao().deleteByBookIds(oldIds)
            if (oldIdsToRemove.isNotEmpty()) {
                database.bookInformationDao().deleteByIds(oldIdsToRemove)
                database.userReadingDataDao().deleteByIds(oldIdsToRemove)
            }
            database.bookInformationDao().insert(mergedInfo)
            database.bookVolumesDao().insertVolume(mergedBookId, BookVolumes(mergedBookId, mergedVolumes))
            linkedChapters.forEach { database.chapterContentDao().update(it) }
            if (oldReadingEntities.isNotEmpty() && latestChapterId.isNotBlank()) {
                database.userReadingDataDao().insert(
                    id = mergedBookId,
                    lastReadTime = latestReadTime,
                    totalReadTime = totalReadTime,
                    readingProgress = mergedProgress,
                    lastReadChapterId = latestChapterId,
                    lastReadChapterTitle = latestChapterTitle,
                    currentChapterReadingProgressMap = mergedCurrentMap,
                    maxChapterReadingProgressMap = mergedMaxMap
                )
            }
        }

        // Update all bookshelves: replace old volume IDs with single mergedBookId preserving position & pin
        val oldIdSet = oldIds.toHashSet()
        val targetShelfIds = mutableListOf<Int>()
        for (shelf in bookshelfRepository.getAllBookshelves()) {
            if (shelf.allBookIds.none(oldIdSet::contains)) continue
            targetShelfIds.add(shelf.id)
            var inserted = false
            val nextAll = buildList {
                for (bid in shelf.allBookIds) {
                    if (bid in oldIdSet) {
                        if (!inserted) {
                            add(mergedBookId)
                            inserted = true
                        }
                    } else {
                        add(bid)
                    }
                }
            }.distinct()
            val wasPinned = shelf.pinnedBookIds.any(oldIdSet::contains)
            val nextPinned = buildList {
                var pinAdded = false
                for (bid in shelf.pinnedBookIds) {
                    if (bid in oldIdSet) {
                        if (wasPinned && !pinAdded) {
                            add(mergedBookId)
                            pinAdded = true
                        }
                    } else {
                        add(bid)
                    }
                }
            }.distinct()
            val nextUpdated = shelf.updatedBookIds.filterNot(oldIdSet::contains)

            bookshelfRepository.updateBookshelf(shelf.id) { b ->
                b.apply {
                    allBookIds = nextAll
                    pinnedBookIds = nextPinned
                    updatedBookIds = nextUpdated
                }
            }
        }
        oldIdsToRemove.forEach { oldId ->
            database.bookshelfDao().deleteBookshelfBookMetadata(oldId)
        }
        if (targetShelfIds.isNotEmpty()) {
            database.bookshelfDao().insertBookshelfBookMetadata(
                mergedBookId,
                mergedInfo.lastUpdated,
                ListConverter.intListToString(targetShelfIds.distinct())
            )
        }

        // Update recent reading books list
        readingBooksUserData.update { list ->
            if (list.none(oldIdSet::contains)) list
            else buildList {
                var added = false
                for (bid in list) {
                    if (bid in oldIdSet) {
                        if (!added) {
                            add(mergedBookId)
                            added = true
                        }
                    } else {
                        add(bid)
                    }
                }
            }.distinct()
        }

        // Remap imported folder index fingerprints to mergedBookId so folder scanner still recognizes them as imported
        val currentIdx = loadImportedIndex()
        if (currentIdx.values.any(oldIdSet::contains)) {
            saveImportedIndex(currentIdx.mapValues { (_, v) -> if (v in oldIdSet) mergedBookId else v })
        }

        // Remove old volume asset directories
        oldIdsToRemove.forEach(::deleteLocalEpubAssets)
        return oldIdSet + mergedBookId
    }

    private fun rewriteContentAssetUris(content: JsonObject, mapper: (Uri) -> Uri): JsonObject {
        val comps = content["components"]?.jsonArray ?: return content
        return buildJsonObject {
            put("components", buildJsonArray {
                for (el in comps) {
                    val obj = el.jsonObject
                    val compId = obj["id"]?.jsonPrimitive?.contentOrNull
                    val data = obj["data"]?.jsonObject
                    if (compId == ImageComponentData.ID && data != null) {
                        val rawUri = data["uri"]?.jsonPrimitive?.contentOrNull
                        if (!rawUri.isNullOrBlank()) {
                            val newUri = mapper(rawUri.toUri()).toString()
                            add(buildJsonObject {
                                put("id", compId)
                                put("data", buildJsonObject {
                                    data.forEach { (k, v) ->
                                        if (k == "uri") put(k, JsonPrimitive(newUri)) else put(k, v)
                                    }
                                })
                            })
                            continue
                        }
                    }
                    add(el)
                }
            })
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private suspend fun loadImportedIndex(): Map<String, String> =
        importedIndexUserData.get()
            ?.let { runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull() }
            ?: emptyMap()

    private suspend fun saveImportedIndex(map: Map<String, String>) {
        importedIndexUserData.set(json.encodeToString(map))
    }
}
