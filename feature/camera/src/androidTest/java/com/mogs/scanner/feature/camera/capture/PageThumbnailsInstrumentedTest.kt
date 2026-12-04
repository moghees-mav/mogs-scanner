package com.mogs.scanner.feature.camera.capture

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mogs.scanner.core.imaging.diag.ImreadProbe
import com.mogs.scanner.feature.camera.exif.ExifOrientation
import com.mogs.scanner.feature.camera.exif.TestJpegs
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-05: the thumbnail the user sees must be the page the right way up, whatever the stored JPEG's
 * EXIF orientation is (ADR 007 amendment 6.4). The capture is never rewritten, so the thumbnail
 * decoder is the only thing standing between a sideways buffer and an upright page.
 *
 * The oracle is `cv::imread`, the same one the editor and contour pipeline will use: a marker
 * JPEG's red block must land in the same quadrant of the thumbnail as it does in `imread`'s output,
 * for all eight orientation values. A mismatch for orientation 5 or 7 is the mirror-order bug this
 * test was written to catch.
 */
@RunWith(AndroidJUnit4::class)
class PageThumbnailsInstrumentedTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun thumbnailsAreUprightForEveryExifOrientation() {
        val cacheDir = File(context.cacheDir, "t05-thumbnails")

        for (value in 1..8) {
            val file = TestJpegs.markerJpeg(File(cacheDir, "thumbnail_$value.jpg"), value)
            val orientation = ExifOrientation.fromOrientationValue(value)
            val thumbnail = requireNotNull(PageThumbnails.decode(file, THUMBNAIL_MAX_EDGE)) {
                "orientation $value: no thumbnail decoded from $file"
            }
            try {
                // The thumbnail keeps the EXIF-upright shape at the downsampled size.
                val sample = PageThumbnails.sampleSizeFor(
                    TestJpegs.STORED_WIDTH,
                    TestJpegs.STORED_HEIGHT,
                    THUMBNAIL_MAX_EDGE,
                )
                val upright = orientation.normalizeSize(TestJpegs.STORED_WIDTH, TestJpegs.STORED_HEIGHT)
                assertEquals(
                    "orientation $value: thumbnail width",
                    upright.width / sample,
                    thumbnail.width,
                )
                assertEquals(
                    "orientation $value: thumbnail height",
                    upright.height / sample,
                    thumbnail.height,
                )

                // The marker quadrant must match cv::imread's, cell for cell.
                val expected = quadrantOf(reddestCellInProbe(file))
                val actual = quadrantOf(reddestCell(thumbnail))
                assertEquals(
                    "orientation $value: the thumbnail puts the stored top-left marker in the " +
                        "$actual quadrant, cv::imread puts it in the $expected one",
                    expected,
                    actual,
                )
            } finally {
                thumbnail.recycle()
            }
        }
    }

    @Test
    fun aStoredPortraitPageGetsAPortraitThumbnail() {
        // The emulator/phone capture case: a 4:3 buffer with EXIF 6 must come out 3:4 portrait.
        val file = TestJpegs.markerJpeg(
            File(context.cacheDir, "t05-thumbnails/portrait.jpg"),
            6,
        )

        val thumbnail = requireNotNull(PageThumbnails.decode(file, THUMBNAIL_MAX_EDGE))

        try {
            assertTrue(
                "thumbnail is ${thumbnail.width}x${thumbnail.height}, not portrait",
                thumbnail.height > thumbnail.width,
            )
            assertEquals(
                "3:4 within one pixel of downsampling",
                3.0 / 4.0,
                thumbnail.width.toDouble() / thumbnail.height.toDouble(),
                0.01,
            )
        } finally {
            thumbnail.recycle()
        }
    }

    /** Row-major 3x3 cell index of the strongest red in [bitmap]. */
    private fun reddestCell(bitmap: Bitmap): Int {
        var best = 0
        var bestScore = Int.MIN_VALUE
        for (row in 0 until CELLS) {
            for (column in 0 until CELLS) {
                val left = column * bitmap.width / CELLS
                val right = (column + 1) * bitmap.width / CELLS
                val top = row * bitmap.height / CELLS
                val bottom = (row + 1) * bitmap.height / CELLS
                var redSum = 0L
                var greenSum = 0L
                var blueSum = 0L
                var count = 0
                for (y in top until bottom) {
                    for (x in left until right) {
                        val pixel = bitmap.getPixel(x, y)
                        redSum += (pixel shr 16) and 0xFF
                        greenSum += (pixel shr 8) and 0xFF
                        blueSum += pixel and 0xFF
                        count++
                    }
                }
                if (count == 0) continue
                val score = (redSum - (greenSum + blueSum) / 2) / count
                if (score.toInt() > bestScore) {
                    bestScore = score.toInt()
                    best = row * CELLS + column
                }
            }
        }
        return best
    }

    /**
     * Cell index (row-major, 3x3) with the strongest "redness" `R - (G + B) / 2` in the
     * `cv::imread` probe. The probe returns B, G, R per cell after the three header values.
     */
    private fun reddestCellInProbe(file: File): Int {
        val probe = ImreadProbe.nativeProbe(file.absolutePath)
        var best = 0
        var bestScore = Int.MIN_VALUE
        for (cell in 0 until CELLS * CELLS) {
            val base = 3 + cell * 3
            val blue = probe[base]
            val green = probe[base + 1]
            val red = probe[base + 2]
            val score = red - (green + blue) / 2
            if (score > bestScore) {
                bestScore = score
                best = cell
            }
        }
        return best
    }

    /** "TL", "TR", "BL" or "BR" for a row-major 3x3 corner cell index. */
    private fun quadrantOf(cell: Int): String {
        val row = cell / CELLS
        val column = cell % CELLS
        return when {
            row == 0 && column == 0 -> "TL"
            row == 0 && column == CELLS - 1 -> "TR"
            row == CELLS - 1 && column == 0 -> "BL"
            row == CELLS - 1 && column == CELLS - 1 -> "BR"
            else -> error("cell $cell is not a corner cell")
        }
    }

    private companion object {
        const val CELLS = 3
        const val THUMBNAIL_MAX_EDGE = 256
    }
}
