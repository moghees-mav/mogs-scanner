package com.mogs.scanner.core.imaging

import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mogs.scanner.core.imaging.diag.ImreadProbe
import com.mogs.scanner.core.imaging.diag.JniProbe
import com.mogs.scanner.core.model.PageContour
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** T-07a native import, plus JNI review follow-ups 1-3. */
@RunWith(AndroidJUnit4::class)
class NormalizeEngineTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val directory: File by lazy {
        File(context.cacheDir, "normalize-test").apply { mkdirs() }
    }

    @Test
    fun normalizesExifOrientedJpegsUpright() {
        val cases = listOf(
            OrientationCase(6, 240, 320, 2),
            OrientationCase(3, 320, 240, 8),
            OrientationCase(8, 240, 320, 6),
        )
        cases.forEach { case ->
            val orientation = case.orientation
            val expectedWidth = case.width
            val expectedHeight = case.height
            val redCell = case.redCell
            val source = OrientationJpegs.markerJpeg(
                File(directory, "exif-$orientation.jpg"),
                orientation,
            )
            val destination = File(directory, "upright-$orientation.jpg")
            NormalizeEngine.normalize(source.absolutePath, destination.absolutePath)

            val probe = ImreadProbe.nativeProbe(destination.absolutePath)
            assertEquals(expectedWidth, probe[0])
            assertEquals(expectedHeight, probe[1])
            assertEquals(3, probe[2])
            val red = probe[3 + redCell * 3 + 2]
            val green = probe[3 + redCell * 3 + 1]
            assertTrue("expected the red marker in cell $redCell, red=$red", red > 200)
            assertTrue("expected a saturated marker in cell $redCell, green=$green", green < 80)
            assertFalse("normalised output must not carry an EXIF orientation", hasExifApp1(destination))
        }
    }

    @Test
    fun normalizesA108MegapixelJpegWithoutOutOfMemory() {
        val source = File(directory, "synthetic-108mp.jpg")
        val destination = File(directory, "synthetic-108mp-upright.jpg")
        JniProbe.nativeWriteSyntheticJpeg(source.absolutePath, 12_000, 9_000)
        assertTrue("synthetic source must be a real file", source.isFile)

        NormalizeEngine.normalize(
            source.absolutePath,
            destination.absolutePath,
            reduced = NormalizeEngine.reducedFlagFor(12_000, 9_000),
        )

        val probe = ImreadProbe.nativeProbe(destination.absolutePath)
        val pixels = probe[0].toLong() * probe[1].toLong()
        println("T-07a 108MP normalised to ${probe[0]}x${probe[1]} = $pixels px")
        assertTrue("normalised 108 MP file must stay under 12 MP, was $pixels", pixels <= 12_000_000L)
        assertTrue("the reduced decode must still produce a useful proxy", pixels > 500_000L)
        assertFalse(hasExifApp1(destination))
    }

    @Test
    fun jniGuardDoesNotClobberAPendingException() {
        assertEquals("java.lang.IllegalStateException", JniProbe.nativeExceptionGuardProbe())
    }

    @Test
    fun rejectsMoreThan64PointsPerEdge() {
        val top = (0 until 65).map { index ->
            PointF(0.1f + 0.8f * index / 64f, 0.2f)
        }
        val bottom = (0 until 4).map { index -> PointF(0.1f + 0.8f * index / 3f, 0.8f) }
        assertThrows(IllegalArgumentException::class.java) {
            DewarpEngine.create(PageContour(top = top, bottom = bottom), 800, 1000)
        }
    }

    @Test
    fun validatesHugeOutputExtentsBeforeTheIntegerCast() {
        val top = (0 until 4).map { index -> PointF(0.1f + 0.8f * index / 3f, 0.2f) }
        val bottom = (0 until 4).map { index -> PointF(0.1f + 0.8f * index / 3f, 0.8f) }
        assertThrows(IllegalArgumentException::class.java) {
            DewarpEngine.create(
                PageContour(top = top, bottom = bottom),
                imageWidth = 2_000_000_000,
                imageHeight = 1000,
            )
        }
    }

    private data class OrientationCase(
        val orientation: Int,
        val width: Int,
        val height: Int,
        val redCell: Int,
    )

    private fun hasExifApp1(file: File): Boolean {
        val bytes = file.readBytes()
        var index = 2
        while (index + 4 <= bytes.size) {
            if (bytes[index] != 0xFF.toByte()) return false
            val marker = bytes[index + 1].toInt() and 0xFF
            if (marker == 0xDA) return false
            val length = ((bytes[index + 2].toInt() and 0xFF) shl 8) or
                (bytes[index + 3].toInt() and 0xFF)
            if (marker == 0xE1 && length >= 8) {
                val prefix = String(bytes, index + 4, 4, Charsets.US_ASCII)
                if (prefix == "Exif") return true
            }
            index += 2 + length
        }
        return false
    }
}
