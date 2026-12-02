package indi.dmzz_yyhyy.lightnovelreader.utils

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import indi.dmzz_yyhyy.lightnovelreader.R
import io.nightfish.lightnovelreader.api.book.BookInformation

@Composable
fun rememberEpubPickerLauncher(
    onPicked: (List<Uri>) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val currentOnPicked by rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val data = result.data ?: return@rememberLauncherForActivityResult
        val uris = buildList {
            data.clipData?.let { clip ->
                for (index in 0 until clip.itemCount) {
                    clip.getItemAt(index).uri?.let(::add)
                }
            }
            if (isEmpty()) {
                data.data?.let(::add)
            }
        }
        if (uris.isNotEmpty()) {
            currentOnPicked(uris)
        }
    }

    return {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val initUri = DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents",
                    "primary:Documents"
                )
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, initUri)
            }
        }
        launcher.launch(
            Intent.createChooser(intent, context.getString(R.string.local_epub_select_file))
        )
    }
}

fun formatEpubImportResultMessage(
    context: Context,
    imported: List<BookInformation>,
    failedCount: Int,
): String = when {
    imported.size == 1 && failedCount == 0 ->
        context.getString(R.string.local_epub_import_success_single, imported.first().title)

    imported.isNotEmpty() && failedCount == 0 ->
        context.getString(R.string.local_epub_import_success_multiple, imported.size)

    imported.isNotEmpty() && failedCount > 0 ->
        context.getString(R.string.local_epub_import_partial, imported.size, failedCount)

    else ->
        context.getString(R.string.local_epub_import_failed)
}
