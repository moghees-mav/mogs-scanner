package com.mogs.scanner.feature.camera.camera

import com.mogs.scanner.feature.camera.coords.RectD
import com.mogs.scanner.feature.camera.coords.SizePx
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-05 / ADR 007 amendment 6: the shared `ViewPort` follows the display orientation, so a portrait
 * display must frame a portrait page.
 *
 * The aspect arithmetic is checked here on the JVM; the crops the device actually chose are checked
 * by the instrumented `CameraSessionInstrumentedTest` and by the debug overlay, which both use these
 * same functions (so the on-screen verdict and the test cannot disagree).
 */
class ViewPortFramingTest {

    @Test
    fun portraitDisplaysGetThreeByFourAndLandscapeDisplaysGetFourByThree() {
        for (rotation in listOf(DisplayRotation.ROTATION_0, DisplayRotation.ROTATION_180)) {
            val framing = ViewPortFraming.forDisplayRotation(rotation)
            assertEquals("width at rotation $rotation", 3, framing.aspectWidth)
            assertEquals("height at rotation $rotation", 4, framing.aspectHeight)
            assertTrue("rotation $rotation must be a portrait frame", framing.isPortrait)
        }
        for (rotation in listOf(DisplayRotation.ROTATION_90, DisplayRotation.ROTATION_270)) {
            val framing = ViewPortFraming.forDisplayRotation(rotation)
            assertEquals("width at rotation $rotation", 4, framing.aspectWidth)
            assertEquals("height at rotation $rotation", 3, framing.aspectHeight)
            assertFalse("rotation $rotation must be a landscape frame", framing.isPortrait)
        }
    }

    @Test
    fun theAspectMatchesItsOwnShape() {
        // Every rotation's viewport aspect has the orientation its display implies, which is the
        // property open issue 1 was about: 3:4 on a portrait display, not 4:3.
        for (rotation in DisplayRotation.ALL) {
            val framing = ViewPortFraming.forDisplayRotation(rotation)
            assertEquals(
                "rotation $rotation",
                framing.isPortrait,
                framing.aspectHeight > framing.aspectWidth,
            )
        }
    }

    @Test
    fun aPortraitCropMatchesTheThreeByFourAspect() {
        val portrait = ViewPortFraming.forDisplayRotation(DisplayRotation.ROTATION_0)

        assertTrue(portrait.matchesOrientation(SizePx(1200, 1600)))
        assertTrue(portrait.matchesAspect(SizePx(1200, 1600)))
        assertTrue(portrait.matches(SizePx(1200, 1600)))
        // The real emulator capture: 960*4 - 1280*3 = 3840 - 3840 = 0.
        assertTrue(portrait.matches(SizePx(960, 1280)))
        // The real phone capture: 2448*4 - 3264*3 = 9792 - 9792 = 0.
        assertTrue(portrait.matches(SizePx(2448, 3264)))
        // A landscape-shaped upright crop is exactly the old bug.
        assertFalse(portrait.matches(SizePx(1600, 1200)))
        assertFalse(portrait.matchesOrientation(SizePx(1600, 1200)))
    }

    @Test
    fun onePixelOfCropRoundingIsAllowedAndNoMore() {
        // 1200x1600 is exact. A crop rounded by one pixel is still "3:4 within rounding":
        //   1201x1600: |1201*4 - 1600*3| = |4804 - 4800| = 4  <= 7
        //   1200x1601: |1200*4 - 1601*3| = |4800 - 4803| = 3  <= 7
        //   1202x1600: |1202*4 - 1600*3| = |4808 - 4800| = 8  >  7
        //   1200x1603: |1200*4 - 1603*3| = |4800 - 4809| = 9  >  7
        val portrait = ViewPortFraming.forDisplayRotation(DisplayRotation.ROTATION_0)

        assertEquals(7, portrait.roundingTolerance)
        assertTrue(portrait.matchesAspect(SizePx(1201, 1600)))
        assertTrue(portrait.matchesAspect(SizePx(1200, 1601)))
        assertFalse(portrait.matchesAspect(SizePx(1202, 1600)))
        assertFalse(portrait.matchesAspect(SizePx(1200, 1603)))

        // The same bound in the landscape direction: 1600x1200 exact, one pixel off passes.
        val landscape = ViewPortFraming.forDisplayRotation(DisplayRotation.ROTATION_90)
        assertEquals(7, landscape.roundingTolerance)
        assertTrue(landscape.matchesAspect(SizePx(1601, 1200)))
        assertFalse(landscape.matchesAspect(SizePx(1604, 1200)))
    }

    @Test
    fun describeNamesTheFramingAndFlagsAMismatch() {
        val portrait = ViewPortFraming.forDisplayRotation(DisplayRotation.ROTATION_0)
        val landscape = ViewPortFraming.forDisplayRotation(DisplayRotation.ROTATION_90)

        assertEquals("viewport 3:4 at display rotation 0 (portrait frame)", portrait.describe())
        assertEquals("viewport 4:3 at display rotation 90 (landscape frame)", landscape.describe())
        assertEquals(0, portrait.displayRotationDegrees)
        assertEquals(90, landscape.displayRotationDegrees)
        assertTrue(
            portrait.describeUpright("ImageCapture", SizePx(960, 1280)).contains("matches"),
        )
        assertTrue(
            portrait.describeUpright("ImageCapture", SizePx(1280, 960)).contains("MISMATCH"),
        )
    }

    @Test
    fun rejectsDisplayRotationsOutsideThePlatformValues() {
        assertThrows(IllegalArgumentException::class.java) {
            ViewPortFraming.forDisplayRotation(4)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ViewPortFraming(3, 4, -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ViewPortFraming(0, 4, DisplayRotation.ROTATION_0)
        }
    }

    @Test
    fun useCaseCropIsTurnedUprightByItsReportedRotation() {
        // The portrait production numbers: a 4:3 buffer (1280x960) cropped to its full frame and
        // reported with rotation 90 -> the upright crop is 960x1280, i.e. 3:4 portrait.
        val portrait = ViewPortFraming.forDisplayRotation(DisplayRotation.ROTATION_0)
        val capture = UseCaseResolution(
            useCase = "ImageCapture",
            requested = "4:3",
            actual = SizePx(1280, 960),
            crop = RectD(0.0, 0.0, 1280.0, 960.0),
            rotationDegrees = 90,
            source = ResolutionSource.RESOLUTION_INFO,
        )
        val upright = requireNotNull(capture.uprightCropSize()) { "crop and rotation were reported" }

        assertEquals(SizePx(960, 1280), upright)
        assertTrue(portrait.describeUpright(capture.useCase, upright).contains("matches"))
        // Rotating the same crop by 90 and 270 gives the same size; 0 and 180 give the buffer size.
        assertEquals(
            SizePx(1280, 960),
            requireNotNull(capture.copy(rotationDegrees = 0).uprightCropSize()),
        )
        assertEquals(
            SizePx(1280, 960),
            requireNotNull(capture.copy(rotationDegrees = 180).uprightCropSize()),
        )
        assertEquals(
            SizePx(960, 1280),
            requireNotNull(capture.copy(rotationDegrees = 270).uprightCropSize()),
        )
    }

    @Test
    fun missingCropOrRotationIsOmittedRatherThanGuessed() {
        val noCrop = UseCaseResolution(
            useCase = "Preview",
            requested = "4:3",
            actual = SizePx(1280, 960),
            crop = null,
            rotationDegrees = 90,
            source = ResolutionSource.RESOLUTION_INFO,
        )
        val noRotation = noCrop.copy(crop = RectD(0.0, 0.0, 1280.0, 960.0), rotationDegrees = null)

        assertNull(noCrop.uprightCropSize())
        assertNull(noRotation.uprightCropSize())
    }

    @Test
    fun framingLinesReportEveryUseCaseAndTheViewport() {
        val framing = ViewPortFraming.forDisplayRotation(DisplayRotation.ROTATION_0)
        val report = ResolutionReport(
            requested = "requested: 4:3 sensor buffers for all three, capture <= 12 MP",
            viewport = framing,
            useCases = listOf(
                entry("Preview", 1280, 960),
                entry("ImageAnalysis", 640, 480),
                entry("ImageCapture", 1280, 960),
            ),
        )

        val lines = report.logLines()

        assertEquals("requested: 4:3 sensor buffers for all three, capture <= 12 MP", lines[0])
        assertEquals("viewport 3:4 at display rotation 0 (portrait frame)", lines[1])
        assertTrue(lines.any { it == "Preview upright crop 960x1280 (portrait; expected 3:4 portrait: matches)" })
        assertTrue(lines.any { it.startsWith("ImageAnalysis upright crop 480x640") })
        assertTrue(lines.any { it.startsWith("ImageCapture upright crop 960x1280") })
        // Every description carries the verdict word, so a framing bug is visible on screen.
        assertEquals(3, lines.count { it.contains("matches") })
        assertEquals(0, lines.count { it.contains("MISMATCH") })
        assertTrue(abs(960.0 / 1280.0 - 3.0 / 4.0) < 1e-12)
    }

    /** A use case that reported a full-buffer crop, as both target devices do at rotation 90. */
    private fun entry(name: String, width: Int, height: Int) = UseCaseResolution(
        useCase = name,
        requested = "4:3",
        actual = SizePx(width, height),
        crop = RectD(0.0, 0.0, width.toDouble(), height.toDouble()),
        rotationDegrees = 90,
        source = ResolutionSource.RESOLUTION_INFO,
    )
}
