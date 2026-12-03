package io.nightfish.lightnovelreader.api.plugin

import android.view.View

/**
 * Callback interface provided by the Reader host to external overlay plugins.
 */
interface ReaderOverlayCallback {
    fun requestContentShake()
}

/**
 * Controller returned by a plugin that renders an interactive native Android overlay
 * above the reader content.
 */
interface ReaderOverlayController {
    val view: View
    fun onReadingStateChanged(chapterId: String, readingProgress: Float, sessionSeconds: Int) {}
    fun onDispose() {}
}
