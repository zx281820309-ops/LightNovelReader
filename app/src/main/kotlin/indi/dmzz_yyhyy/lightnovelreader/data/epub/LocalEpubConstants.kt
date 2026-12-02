package indi.dmzz_yyhyy.lightnovelreader.data.epub

import android.content.Context
import io.nightfish.lightnovelreader.api.identifier.Identifier
import java.io.File

object LocalEpubConstants {
    const val DATA_SOURCE_ID_VALUE = "local_epub"
    const val SOURCE_NAMESPACE = "${Identifier.HOST_NAMESPACE}.$DATA_SOURCE_ID_VALUE"
    const val STORAGE_DIR_NAME = "local_epub"

    val DATA_SOURCE_ID: Identifier.DataSource =
        Identifier.DataSource(Identifier.HOST_NAMESPACE, DATA_SOURCE_ID_VALUE)

    fun bookId(bookKey: String): Identifier.Book =
        DATA_SOURCE_ID.child(Identifier::Book, bookKey)

    fun volumeId(bookKey: String, volumeIndex: Int): Identifier.Volume =
        DATA_SOURCE_ID.child(Identifier::Volume, "${bookKey}_v$volumeIndex")

    fun chapterId(bookKey: String, chapterIndex: Int): Identifier.Chapter =
        DATA_SOURCE_ID.child(Identifier::Chapter, "${bookKey}_c$chapterIndex")

    fun rootDir(context: Context): File =
        File(context.filesDir, STORAGE_DIR_NAME)

    fun bookAssetsDir(context: Context, bookKey: String): File =
        File(rootDir(context), bookKey)

    fun deleteBookAssets(context: Context, bookId: Identifier.Book) {
        if (!bookId.isLocalEpub()) return
        val dir = bookAssetsDir(context, bookId.id)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }
}

fun Identifier.isLocalEpub(): Boolean =
    namespace == LocalEpubConstants.SOURCE_NAMESPACE
