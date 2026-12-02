package indi.dmzz_yyhyy.lightnovelreader.data.epub

import android.content.Context
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import indi.dmzz_yyhyy.lightnovelreader.R
import io.nightfish.lightnovelreader.api.book.BookInformation
import io.nightfish.lightnovelreader.api.book.BookVolumes
import io.nightfish.lightnovelreader.api.book.ChapterContent
import io.nightfish.lightnovelreader.api.book.LocalBookDataSourceApi
import io.nightfish.lightnovelreader.api.error.WebRequestError
import io.nightfish.lightnovelreader.api.explore.ExploreBooksRow
import io.nightfish.lightnovelreader.api.explore.ExploreDisplayBook
import io.nightfish.lightnovelreader.api.identifier.Identifier
import io.nightfish.lightnovelreader.api.userdata.UserDataPath
import io.nightfish.lightnovelreader.api.userdata.UserDataRepositoryApi
import io.nightfish.lightnovelreader.api.web.BookPageResult
import io.nightfish.lightnovelreader.api.web.OptionValues
import io.nightfish.lightnovelreader.api.web.PageBook
import io.nightfish.lightnovelreader.api.web.WebBookDataSource
import io.nightfish.lightnovelreader.api.web.WebDataSource
import io.nightfish.lightnovelreader.api.web.explore.AbstractDefaultExplorePageProvider
import io.nightfish.lightnovelreader.api.web.explore.ExploreExpandedPageDataSource
import io.nightfish.lightnovelreader.api.web.explore.ExplorePageProvider
import io.nightfish.lightnovelreader.api.web.explore.ExploreTapPageDataSource
import io.nightfish.lightnovelreader.api.web.search.SearchProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

@WebDataSource(
    "Local EPUB",
    "LightNovelReader Local EPUB"
)
class LocalEpubDataSource(
    private val context: Context,
    private val localBookDataSource: LocalBookDataSourceApi,
    private val userDataRepository: UserDataRepositoryApi,
) : WebBookDataSource {
    override val id: Identifier.DataSource = LocalEpubConstants.DATA_SOURCE_ID

    override val offLine: Boolean = false

    override val isOffLineFlow: StateFlow<Boolean> = MutableStateFlow(false)

    override suspend fun isOffLine(): Boolean = false

    override suspend fun getBookInformation(id: Identifier.Book): Result<BookInformation, WebRequestError> =
        localBookDataSource.getBookInformation(id)?.let(::Ok)
            ?: Err(
                WebRequestError(
                    context.getString(R.string.local_epub_not_found_title),
                    context.getString(R.string.local_epub_not_found_book)
                )
            )

    override suspend fun getBookVolumes(id: Identifier.Book): Result<BookVolumes, WebRequestError> =
        localBookDataSource.getBookVolumes(id)?.let(::Ok)
            ?: Err(
                WebRequestError(
                    context.getString(R.string.local_epub_not_found_title),
                    context.getString(R.string.local_epub_not_found_volumes)
                )
            )

    override suspend fun getChapterContent(
        chapterId: Identifier.Chapter,
        bookId: Identifier.Book
    ): Result<ChapterContent, WebRequestError> =
        localBookDataSource.getChapterContent(chapterId)?.let(::Ok)
            ?: Err(
                WebRequestError(
                    context.getString(R.string.local_epub_not_found_title),
                    context.getString(R.string.local_epub_not_found_chapter)
                )
            )

    override val explorePageProvider: ExplorePageProvider =
        object : AbstractDefaultExplorePageProvider() {
            init {
                registerTapPage(
                    id = "local_epub_home",
                    page = object : ExploreTapPageDataSource {
                        override val title: String
                            get() = context.getString(R.string.local_epub_library_title)

                        override fun getRowsFlow(): Flow<List<ExploreBooksRow>> =
                            userDataRepository.userData(UserDataPath.LocalBook.LocalBookIds)
                                .getFlowWithDefault(emptyList())
                                .map { ids ->
                                    val books = ids
                                        .reversed()
                                        .filter { it.isLocalEpub() }
                                        .mapNotNull { localBookDataSource.getBookInformation(it) }
                                    if (books.isEmpty()) {
                                        emptyList()
                                    } else {
                                        listOf(
                                            ExploreBooksRow(
                                                title = context.getString(R.string.local_epub_all_books),
                                                bookList = books.map { info ->
                                                    ExploreDisplayBook(
                                                        id = info.id,
                                                        title = info.title,
                                                        author = info.author,
                                                        coverUri = info.coverUri,
                                                    )
                                                },
                                                expandable = true,
                                                expandedPageDataSourceId = "all_local_epub",
                                            )
                                        )
                                    }
                                }
                    }
                )
                registerExpandedPage(
                    id = "all_local_epub",
                    page = object : ExploreExpandedPageDataSource {
                        override val title: String
                            get() = context.getString(R.string.local_epub_all_books)

                        override suspend fun loadPage(
                            cursor: String?,
                            filters: OptionValues
                        ): Result<BookPageResult.Page, WebRequestError> {
                            if (cursor != null) return Ok(BookPageResult.Page(emptyList(), null))
                            val ids = userDataRepository.userData(UserDataPath.LocalBook.LocalBookIds)
                                .getOrDefault(emptyList())
                                .reversed()
                                .filter { it.isLocalEpub() }
                            val books = ids.mapNotNull { bookId ->
                                localBookDataSource.getBookInformation(bookId)?.let { info ->
                                    PageBook(id = bookId, information = Ok(info))
                                }
                            }
                            return Ok(BookPageResult.Page(books, null))
                        }
                    }
                )
            }
        }

    override val searchProvider: SearchProvider = object : SearchProvider {
        override suspend fun loadPage(
            keyword: String,
            settings: OptionValues,
            filters: OptionValues,
            cursor: String?
        ): Result<BookPageResult, WebRequestError> {
            if (cursor != null) return Ok(BookPageResult.Page(emptyList(), null))
            val query = keyword.trim()
            val ids = userDataRepository.userData(UserDataPath.LocalBook.LocalBookIds)
                .getOrDefault(emptyList())
                .reversed()
                .filter { it.isLocalEpub() }
            val matched = ids.mapNotNull { bookId ->
                localBookDataSource.getBookInformation(bookId)
            }.filter { info ->
                query.isEmpty() ||
                    info.title.contains(query, ignoreCase = true) ||
                    info.subtitle.contains(query, ignoreCase = true) ||
                    info.author.contains(query, ignoreCase = true) ||
                    info.description.contains(query, ignoreCase = true) ||
                    info.publishingHouse.contains(query, ignoreCase = true)
            }.map { info ->
                PageBook(id = info.id, information = Ok(info))
            }
            return Ok(BookPageResult.Page(matched, null))
        }
    }
}
