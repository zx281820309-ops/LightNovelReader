package indi.dmzz_yyhyy.lightnovelreader.data.epub

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import indi.dmzz_yyhyy.lightnovelreader.data.bookshelf.BookshelfRepository
import indi.dmzz_yyhyy.lightnovelreader.data.local.room.LightNovelReaderDatabase
import indi.dmzz_yyhyy.lightnovelreader.data.storage.StorageUsageRepository
import indi.dmzz_yyhyy.lightnovelreader.data.userdata.UserDataRepository
import io.nightfish.lightnovelreader.api.book.BookInformation
import io.nightfish.lightnovelreader.api.userdata.UserDataPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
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
        private const val MAX_SCAN_DEPTH = 4
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")

        fun isLocalEpubId(bookId: String): Boolean = bookId.startsWith(BOOK_ID_PREFIX)
    }

    private val folderUriUserData = userDataRepository.uriUserData(FOLDER_URI_KEY)
    private val importedIndexUserData = userDataRepository.stringUserData(IMPORTED_INDEX_KEY)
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
