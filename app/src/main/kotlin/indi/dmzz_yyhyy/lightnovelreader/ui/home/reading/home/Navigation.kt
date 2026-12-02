package indi.dmzz_yyhyy.lightnovelreader.ui.home.reading.home

import android.widget.Toast
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import indi.dmzz_yyhyy.lightnovelreader.R
import indi.dmzz_yyhyy.lightnovelreader.ui.navigation.NavEntryScope
import com.github.michaelbull.result.get
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.getErrorOr
import indi.dmzz_yyhyy.lightnovelreader.ui.LocalNavigator
import indi.dmzz_yyhyy.lightnovelreader.ui.book.detail.navigateToBookDetailDestination
import indi.dmzz_yyhyy.lightnovelreader.ui.book.reader.ChapterSelectionBottomSheet
import indi.dmzz_yyhyy.lightnovelreader.ui.book.reader.navigateToBookReaderDestination
import indi.dmzz_yyhyy.lightnovelreader.ui.bookmanager.navigateToDownloadManager
import indi.dmzz_yyhyy.lightnovelreader.ui.home.reading.stats.navigateToReadingStatsDestination
import indi.dmzz_yyhyy.lightnovelreader.utils.activityHiltViewModel
import indi.dmzz_yyhyy.lightnovelreader.utils.formatEpubImportResultMessage
import indi.dmzz_yyhyy.lightnovelreader.utils.rememberEpubPickerLauncher
import io.nightfish.lightnovelreader.api.Route

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
fun NavEntryScope.readingHomeDestination(sharedTransitionScope: SharedTransitionScope) {
    entry<Route.Main.Reading.Home> {
        val navigator = LocalNavigator.current
        val context = LocalContext.current
        val viewModel = activityHiltViewModel<ReadingHomeViewModel>()
        val chapterSheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
        val openEpubPicker = rememberEpubPickerLauncher { uris ->
            Toast.makeText(
                context,
                context.getString(R.string.local_epub_importing),
                Toast.LENGTH_SHORT
            ).show()
            viewModel.importEpubUris(uris) { imported, failedCount ->
                Toast.makeText(
                    context,
                    formatEpubImportResultMessage(context, imported, failedCount),
                    Toast.LENGTH_SHORT
                ).show()
                if (imported.size == 1 && failedCount == 0) {
                    navigator.navigateToBookDetailDestination(imported.first().id)
                }
            }
        }

        ReadingScreen(
            recentReadingBooks = viewModel.recentReadingBooks,
            onClickDownloadManager = navigator::navigateToDownloadManager,
            onClickBook = navigator::navigateToBookDetailDestination,
            onClickContinueReading = { bookId, chapterId ->
                navigator.navigateToBookDetailDestination(bookId)
                navigator.navigateToBookReaderDestination(bookId, chapterId)
            },
            sharedTransitionScope = sharedTransitionScope,
            onClickStats = navigator::navigateToReadingStatsDestination,
            onRemoveBook = viewModel::removeFromReadingList,
            onClickOpenChapters = viewModel::openChapters,
            onAddBook = viewModel::addToReadingList,
            onClickImportEpub = openEpubPicker,
        )

        viewModel.chapterSheetUiState?.let { chapterSheetUi ->
            val result by chapterSheetUi.bookVolumeFlow.collectAsStateWithLifecycle(null)
            ChapterSelectionBottomSheet(
                sheetState = chapterSheetState,
                selectedVolumeId = chapterSheetUi.selectedVolumeId,
                bookVolumes = result?.get(),
                error = result?.getError(),
                readingChapterId = chapterSheetUi.readingChapterId,
                onDismissRequest = viewModel::closeContents,
                onClickChapter = { chapterId ->
                    navigator.navigateToBookDetailDestination(chapterSheetUi.bookId)
                    navigator.navigateToBookReaderDestination(
                        chapterSheetUi.bookId,
                        chapterId,
                    )
                    viewModel.closeContents()
                },
                onChangeSelectedVolumeId = viewModel::setVolume
            )
        }
    }
}
