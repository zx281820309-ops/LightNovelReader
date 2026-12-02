package indi.dmzz_yyhyy.lightnovelreader.data.epub

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.room.withTransaction
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import dagger.hilt.android.qualifiers.ApplicationContext
import indi.dmzz_yyhyy.lightnovelreader.R
import indi.dmzz_yyhyy.lightnovelreader.data.bookshelf.BookshelfRepository
import indi.dmzz_yyhyy.lightnovelreader.data.local.room.LightNovelReaderDatabase
import indi.dmzz_yyhyy.lightnovelreader.data.local.room.entity.DataSourceEntity
import indi.dmzz_yyhyy.lightnovelreader.data.storage.StorageUsageRepository
import indi.dmzz_yyhyy.lightnovelreader.data.userdata.UserDataRepository
import io.nightfish.lightnovelreader.api.book.BookInformation
import io.nightfish.lightnovelreader.api.bookshelf.BookshelfSortType
import io.nightfish.lightnovelreader.api.identifier.Identifier
import io.nightfish.lightnovelreader.api.userdata.UserDataPath
import io.nightfish.lightnovelreader.api.userdata.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalEpubRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val database: LightNovelReaderDatabase,
    private val bookshelfRepository: BookshelfRepository,
    private val userDataRepository: UserDataRepository,
    private val storageUsageRepository: StorageUsageRepository,
) {
    companion object {
        private const val TAG = "LocalEpubRepository"
    }

    private val localBookIdsUserData =
        userDataRepository.userData(UserDataPath.LocalBook.LocalBookIds)

    suspend fun importEpub(
        uri: Uri,
        targetBookshelfId: Identifier.Bookshelf? = null,
    ): Result<BookInformation, Throwable> = withContext(Dispatchers.IO) {
        val tempFile = File(context.cacheDir, "epub_import_${UUID.randomUUID()}.epub")
        try {
            val displayName = resolveDisplayName(uri)
            val fallbackTitle = displayName
                ?.substringBeforeLast('.')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: context.getString(R.string.local_epub_untitled)

            context.contentResolver.openInputStream(uri)?.buffered()?.use { input ->
                tempFile.outputStream().buffered().use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext Err(IllegalStateException("Unable to open selected EPUB file"))

            if (tempFile.length() == 0L) {
                return@withContext Err(IllegalStateException("Selected EPUB file is empty"))
            }

            val bookKey = EpubParser.computeBookKey(tempFile)
            val assetsDir = LocalEpubConstants.bookAssetsDir(context, bookKey)
            val parsed = EpubParser.parse(
                epubFile = tempFile,
                bookKey = bookKey,
                assetsDir = assetsDir,
                fallbackTitle = fallbackTitle,
                defaultAuthor = context.getString(R.string.local_epub_unknown_author),
                defaultVolumeTitle = context.getString(R.string.local_epub_default_volume),
                chapterTitleFormatter = { index ->
                    context.getString(R.string.local_epub_chapter_fallback, index)
                },
            )

            val bookId = parsed.bookInformation.id
            database.dataSourceDao().register(DataSourceEntity(LocalEpubConstants.DATA_SOURCE_ID))

            val existingChapterIds = database.bookVolumesDao()
                .getVolumeEntitiesByBookId(bookId)
                .flatMap { it.chapterIds }
                .distinct()

            database.withTransaction {
                if (existingChapterIds.isNotEmpty()) {
                    database.chapterContentDao().deleteByIds(existingChapterIds)
                    database.bookVolumesDao().deleteChapterInformationByIds(existingChapterIds)
                }
                database.bookVolumesDao().deleteByBookIds(listOf(bookId))
                database.bookInformationDao().insert(parsed.bookInformation)
                database.bookVolumesDao().insertVolume(bookId, parsed.bookVolumes)
                parsed.chapters.forEach { chapter ->
                    database.chapterContentDao().update(chapter)
                }
            }

            localBookIdsUserData.update { current ->
                (current.filterNot { it == bookId } + bookId)
            }

            addToBookshelf(parsed.bookInformation, targetBookshelfId)
            storageUsageRepository.invalidateSnapshot()
            Ok(parsed.bookInformation)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Log.e(TAG, "Failed to import EPUB from $uri", error)
            Err(error)
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    suspend fun getAllLocalEpubBooks(): List<BookInformation> = withContext(Dispatchers.IO) {
        val entities = database.bookInformationDao().getAllEntities(LocalEpubConstants.SOURCE_NAMESPACE)
        entities.map { entity ->
            BookInformation(
                id = entity.id,
                title = entity.title,
                subtitle = entity.subtitle,
                coverUri = entity.coverUri,
                author = entity.author,
                description = entity.description,
                tags = entity.tags,
                publishingHouse = entity.publishingHouse,
                wordCount = entity.wordCount,
                lastUpdated = entity.lastUpdated,
                isComplete = entity.isComplete,
            )
        }
    }

    suspend fun deleteLocalEpubBook(bookId: Identifier.Book) = withContext(Dispatchers.IO) {
        if (!bookId.isLocalEpub()) return@withContext

        val volumeEntities = database.bookVolumesDao().getVolumeEntitiesByBookId(bookId)
        val chapterIds = volumeEntities.flatMap { it.chapterIds }.distinct()

        // 先从所有包含该书籍的书架中移除引用
        val metadata = database.bookshelfDao().getBookshelfBookMetadata(bookId)
        metadata?.bookShelfIds?.forEach { bookshelfId ->
            bookshelfRepository.deleteBookFromBookshelf(bookshelfId, bookId)
        }

        database.withTransaction {
            if (chapterIds.isNotEmpty()) {
                database.chapterContentDao().deleteByIds(chapterIds)
                database.bookVolumesDao().deleteChapterInformationByIds(chapterIds)
            }
            database.bookVolumesDao().deleteByBookIds(listOf(bookId))
            database.bookInformationDao().deleteByIds(listOf(bookId))
            database.userReadingDataDao().deleteByIds(listOf(bookId))
            database.bookshelfDao().deleteBookshelfBookMetadata(bookId)
        }

        localBookIdsUserData.update { current ->
            current.filterNot { it == bookId }
        }
        runCatching {
            userDataRepository.userData(UserDataPath.ReadingBooks).update { current ->
                current.filterNot { it == bookId }
            }
        }
        runCatching {
            userDataRepository.userData(
                UserDataPath.ReadingBooks,
                LocalEpubConstants.DATA_SOURCE_ID,
            ).update { current ->
                current.filterNot { it == bookId }
            }
        }

        LocalEpubConstants.deleteBookAssets(context, bookId)
        storageUsageRepository.invalidateSnapshot()
    }

    fun isEpubUri(uri: Uri, mimeType: String?): Boolean {
        if (mimeType.equals("application/epub+zip", ignoreCase = true)) return true
        val displayName = resolveDisplayName(uri)
        if (displayName?.endsWith(".epub", ignoreCase = true) == true) return true
        return uri.lastPathSegment?.endsWith(".epub", ignoreCase = true) == true ||
            uri.path?.endsWith(".epub", ignoreCase = true) == true
    }

    private suspend fun addToBookshelf(
        bookInformation: BookInformation,
        targetBookshelfId: Identifier.Bookshelf?,
    ) {
        val bookshelfId = targetBookshelfId
            ?.takeIf { bookshelfRepository.getBookshelf(it) != null }
            ?: bookshelfRepository.getAllBookshelfIds().firstOrNull()
            ?: run {
                val created = bookshelfRepository.newBookshelf("1145140721").copy(
                    name = context.getString(R.string.local_epub_default_bookshelf_name),
                    sortType = BookshelfSortType.Default,
                    sortReversed = false,
                    autoCache = false,
                    systemUpdateReminder = false,
                )
                bookshelfRepository.addBookshelf(created)
                created.id
            }
        bookshelfRepository.addBookIntoBookShelf(bookshelfId, bookInformation)
    }

    private fun resolveDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
