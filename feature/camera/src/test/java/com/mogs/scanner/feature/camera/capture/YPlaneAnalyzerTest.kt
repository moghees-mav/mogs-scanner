package com.mogs.scanner.feature.camera.capture

import com.mogs.scanner.feature.camera.coords.RectD
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-05 AC: "`ImageProxy` always closed". The analyzer closes in a `finally`, so this asserts the
 * close contract on the seam it actually closes, including the path where the callback throws.
 */
class YPlaneAnalyzerTest {

    private class FakeSource(
        override val width: Int = 640,
        override val height: Int = 480,
        override val crop: RectD = RectD(8.0, 6.0, 632.0, 474.0),
        override val rotationDegrees: Int = 90,
        override val rowStride: Int = 640,
        override val pixelStride: Int = 1,
        private val luma: Int = 128,
    ) : AnalysisFrameSource {
        var closeCount: Int = 0
            private set

        override val y: ByteBuffer = ByteBuffer.wrap(ByteArray(width * height) { luma.toByte() })

        override fun close() {
            closeCount++
        }
    }

    @Test
    fun closesTheSourceAfterAHealthyFrame() {
        val source = FakeSource()
        var frames = 0
        val analyzer = YPlaneAnalyzer { frames++ }

        analyzer.analyzeSource(source)

        assertEquals(1, frames)
        assertEquals(1, source.closeCount)
    }

    @Test
    fun closesTheSourceWhenTheCallbackThrows() {
        val source = FakeSource()
        val analyzer = YPlaneAnalyzer { throw IllegalStateException("callback blew up") }

        assertThrows(IllegalStateException::class.java) { analyzer.analyzeSource(source) }

        assertEquals(1, source.closeCount)
    }

    @Test
    fun passesTheRuntimeGeometryNotTheRequestedOne() {
        val source = FakeSource(width = 960, height = 720, crop = RectD(0.0, 60.0, 960.0, 660.0), rotationDegrees = 270)
        var seen: YPlaneFrame? = null
        val analyzer = YPlaneAnalyzer { seen = it }

        analyzer.analyzeSource(source)

        val frame = requireNotNull(seen)
        assertEquals(960, frame.width)
        assertEquals(720, frame.height)
        assertEquals(60.0, frame.crop.top, 0.0)
        assertEquals(270, frame.rotationDegrees)
    }

    @Test
    fun readsOnlyTheYPlaneAndComputesItsMean() {
        val source = FakeSource(luma = 200)
        var seen: YPlaneFrame? = null
        val analyzer = YPlaneAnalyzer { seen = it }

        analyzer.analyzeSource(source)

        val frame = requireNotNull(seen)
        assertEquals(200.0, frame.meanLumaInCrop(), 0.5)
        assertTrue("luma is 8-bit", frame.meanLumaInCrop() <= 255.0)
    }
}
