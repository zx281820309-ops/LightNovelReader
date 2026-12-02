package indi.dmzz_yyhyy.lightnovelreader.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import com.github.michaelbull.result.Result
import dagger.hilt.android.lifecycle.HiltViewModel
import indi.dmzz_yyhyy.lightnovelreader.data.epub.LocalEpubRepository
import io.nightfish.lightnovelreader.api.book.BookInformation
import javax.inject.Inject

@HiltViewModel
class LocalEpubImportViewModel @Inject constructor(
    private val localEpubRepository: LocalEpubRepository,
) : ViewModel() {
    fun isEpubUri(uri: Uri, mimeType: String?): Boolean =
        localEpubRepository.isEpubUri(uri, mimeType)

    suspend fun importEpub(uri: Uri): Result<BookInformation, Throwable> =
        localEpubRepository.importEpub(uri)
}
