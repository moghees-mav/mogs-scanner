package com.mogs.scanner.feature.editor.proxy

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.mogs.scanner.core.model.Page
import com.mogs.scanner.data.cache.ArtifactKey
import com.mogs.scanner.data.cache.ArtifactKind
import com.mogs.scanner.data.cache.DerivedArtifactCache
import com.mogs.scanner.feature.camera.capture.PageThumbnails
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The editor's ~2048 px long-side source (T-07a, ADR 009 section 3.2).
 *
 * It is decoded through the existing `PageThumbnails` path (bounds + `inSampleSize` + EXIF), never
 * at full resolution, then re-encoded as a JPEG and cached as `ArtifactKind.PROXY` under
 * `(pageId, revision)`. A cache miss, an evicted row, or an OS-deleted file just regenerates it.
 */
class PageProxy(
    private val cache: DerivedArtifactCache,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /** Loads the proxy for [page]; null when the original cannot be decoded. */
    suspend fun load(page: Page): Bitmap? = withContext(ioDispatcher) {
        val key = keyOf(page)
        val cached = cache.get(key)
        if (cached != null && isDecodable(cached)) {
            BitmapFactory.decodeFile(cached.absolutePath)
        } else {
            produce(page, key)
        }
    }

    private suspend fun produce(page: Page, key: ArtifactKey): Bitmap? {
        var bitmap: Bitmap? = null
        val decoded = PageThumbnails.decode(File(page.originalPath), MAX_EDGE)
        if (decoded != null) {
            val bytes = ByteArrayOutputStream().use { output ->
                decoded.compress(Bitmap.CompressFormat.JPEG, PROXY_QUALITY, output)
                output.toByteArray()
            }
            decoded.recycle()
            if (bytes.isNotEmpty()) {
                val file = cache.put(key, bytes)
                // Decode the published file so this load and later opens read the same artifact.
                bitmap = BitmapFactory.decodeFile(file.absolutePath)
            }
        }
        return bitmap
    }

    private fun keyOf(page: Page): ArtifactKey = ArtifactKey(
        pageId = page.id,
        revision = page.revision,
        filterHash = ORIGINAL_FILTER_HASH,
        kind = ArtifactKind.PROXY,
    )

    private fun isDecodable(file: File): Boolean {
        if (!file.isFile) return false
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return options.outWidth > 0 && options.outHeight > 0
    }

    companion object {
        const val MAX_EDGE: Int = 2048
        const val PROXY_QUALITY: Int = 90
        const val ORIGINAL_FILTER_HASH: String = "original"
    }
}
