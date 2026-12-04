package com.mogs.scanner.feature.camera.coords

import com.mogs.scanner.feature.camera.exif.ExifOrientation
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T-05: the `(rotationDegreesClockwise, isMirrored)` pair [ExifOrientation] exposes must compose,
 * through [CoordinateMapper], to exactly the transform `cv::imread` applies to a stored JPEG.
 *
 * This is the JVM half of the check; `ExifImreadConsistencyTest` is the on-device half, against
 * `cv::imread` itself. It exists because the pair is order-sensitive for the two transposing values:
 * the mapper applies "rotate clockwise, then mirror", so EXIF 5 (transpose) is 90 + mirror and
 * EXIF 7 (transverse) is 270 + mirror. Getting that backwards maps 5 to 7 and 7 to 5 silently.
 */
class ExifOrientationMappingTest {

    @Test
    fun everyExifOrientationMapsTheStoredTopLeftQuadrantToItsUprightQuadrant() {
        // The marker occupies the stored top-left quarter of a 320x240 buffer, so its centre is
        // (80, 60). cv::imread (independently probed, and asserted by ExifImreadConsistencyTest)
        // puts that point in:
        //   1 TL, 2 TR, 3 BR, 4 BL, 5 TL, 6 TR, 7 BR, 8 BL
        val expected = mapOf(
            1 to "TL", 2 to "TR", 3 to "BR", 4 to "BL",
            5 to "TL", 6 to "TR", 7 to "BR", 8 to "BL",
        )
        val stored = SizePx(320, 240)

        for ((value, quadrant) in expected) {
            val orientation = ExifOrientation.fromOrientationValue(value)
            val mapper = CoordinateMapper(
                analysis = FrameSpec(bufferSize = stored),
                fullRes = FrameSpec(
                    bufferSize = stored,
                    rotationDegrees = orientation.rotationDegreesClockwise,
                    mirrored = orientation.isMirrored,
                ),
                view = ViewSpec(100, 100),
            )

            val upright = mapper.fullResToNormalized(Point2(80.0, 60.0))

            assertEquals("orientation $value -> $upright", quadrant, quadrantOf(upright))
        }
    }

    @Test
    fun mirroredOrientationsAreTheOnesThatSwapTransposeAndTransverse() {
        // 5 and 7 are the two values whose rotation+mirror order matters; 2 and 4 (the other
        // mirrored values) are a plain flip and a half turn plus flip, and are order-insensitive.
        assertEquals(90, ExifOrientation.TRANSPOSE.rotationDegreesClockwise)
        assertEquals(270, ExifOrientation.TRANSVERSE.rotationDegreesClockwise)
        assertEquals(true, ExifOrientation.TRANSPOSE.isMirrored)
        assertEquals(true, ExifOrientation.TRANSVERSE.isMirrored)
        // Both are quarter turns, so both exchange the stored dimensions.
        assertEquals(SizePx(240, 320), ExifOrientation.TRANSPOSE.normalizeSize(320, 240))
        assertEquals(SizePx(240, 320), ExifOrientation.TRANSVERSE.normalizeSize(320, 240))
    }

    private fun quadrantOf(point: Point2): String = when {
        point.x < 0.5 && point.y < 0.5 -> "TL"
        point.y < 0.5 -> "TR"
        point.x < 0.5 -> "BL"
        else -> "BR"
    }
}
