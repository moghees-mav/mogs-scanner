package com.mogs.scanner.feature.camera.coords

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * T-05 acceptance criterion for the coordinate mapping (spec 2.4, ADR 007 section 4).
 *
 * The mapper is deliberately Android-free so the rotation/crop/aspect maths is tested on the JVM
 * instead of through an emulator. Every expectation below is derived by hand from ADR 007
 * sections 3.1-3.5, not by re-running the implementation.
 */
class CoordinateMapperTest {

    /** 4:3 analysis buffer, as requested from CameraX at 640x480. */
    private val analysisBuffer = SizePx(640, 480)

    /** 12 MP-class 4:3 capture buffer. */
    private val captureBuffer = SizePx(4000, 3000)

    private val fullCrop = RectD(0.0, 0.0, 640.0, 480.0)

    private fun frame(
        buffer: SizePx = analysisBuffer,
        crop: RectD? = null,
        rotation: Int = 0,
        mirrored: Boolean = false,
        sensorToBuffer: Mat3 = Mat3.identity(),
    ) = FrameSpec(
        bufferSize = buffer,
        cropRect = crop ?: RectD(0.0, 0.0, buffer.width.toDouble(), buffer.height.toDouble()),
        rotationDegrees = rotation,
        mirrored = mirrored,
        sensorToBuffer = sensorToBuffer,
    )

    private fun mapper(
        analysis: FrameSpec = frame(),
        fullRes: FrameSpec = frame(buffer = captureBuffer),
        view: ViewSpec = ViewSpec(1080, 1440),
    ) = CoordinateMapper(analysis = analysis, fullRes = fullRes, view = view)

    private fun assertPointNear(expected: Point2, actual: Point2, tolerance: Double = 1e-9) {
        assertEquals("x", expected.x, actual.x, tolerance)
        assertEquals("y", expected.y, actual.y, tolerance)
    }

    // --- 3.2 rotation, one test per quarter turn ------------------------------------------------

    @Test
    fun rotation0MapsCornersUnchanged() {
        val m = mapper(analysis = frame(rotation = 0))

        assertPointNear(Point2(0.0, 0.0), m.analysisToNormalized(Point2(0.0, 0.0)))
        assertPointNear(Point2(1.0, 1.0), m.analysisToNormalized(Point2(640.0, 480.0)))
        assertPointNear(Point2(2000.0, 1500.0), m.analysisToFullRes(Point2(320.0, 240.0)))
    }

    @Test
    fun rotation90MapsTopLeftToTopRight() {
        val m = mapper(analysis = frame(rotation = 90))

        // A clockwise quarter turn moves the crop's top-left corner to the upright top-right.
        assertPointNear(Point2(1.0, 0.0), m.analysisToNormalized(Point2(0.0, 0.0)))
        assertPointNear(Point2(0.0, 1.0), m.analysisToNormalized(Point2(640.0, 480.0)))
        assertPointNear(Point2(4000.0, 0.0), m.analysisToFullRes(Point2(0.0, 0.0)))
        assertPointNear(Point2(0.0, 3000.0), m.analysisToFullRes(Point2(640.0, 480.0)))
        assertPointNear(Point2(0.5, 0.5), m.analysisToNormalized(Point2(320.0, 240.0)))
    }

    @Test
    fun rotation180MapsTopLeftToBottomRight() {
        val m = mapper(analysis = frame(rotation = 180))

        assertPointNear(Point2(1.0, 1.0), m.analysisToNormalized(Point2(0.0, 0.0)))
        assertPointNear(Point2(0.0, 0.0), m.analysisToNormalized(Point2(640.0, 480.0)))
        assertPointNear(Point2(4000.0, 3000.0), m.analysisToFullRes(Point2(0.0, 0.0)))
        assertPointNear(Point2(0.5, 0.5), m.analysisToNormalized(Point2(320.0, 240.0)))
    }

    @Test
    fun rotation270MapsTopLeftToBottomLeft() {
        val m = mapper(analysis = frame(rotation = 270))

        assertPointNear(Point2(0.0, 1.0), m.analysisToNormalized(Point2(0.0, 0.0)))
        assertPointNear(Point2(1.0, 0.0), m.analysisToNormalized(Point2(640.0, 480.0)))
        assertPointNear(Point2(0.0, 3000.0), m.analysisToFullRes(Point2(0.0, 0.0)))
        assertPointNear(Point2(4000.0, 0.0), m.analysisToFullRes(Point2(640.0, 480.0)))
    }

    @Test
    fun rotationSwapsTheContentAspectRatio() {
        assertEquals(4.0 / 3.0, mapper(analysis = frame(rotation = 0)).contentAspectRatio, 1e-12)
        assertEquals(3.0 / 4.0, mapper(analysis = frame(rotation = 90)).contentAspectRatio, 1e-12)
        assertEquals(4.0 / 3.0, mapper(analysis = frame(rotation = 180)).contentAspectRatio, 1e-12)
        assertEquals(3.0 / 4.0, mapper(analysis = frame(rotation = 270)).contentAspectRatio, 1e-12)
    }

    // --- 3.1 crop rect differences -------------------------------------------------------------

    @Test
    fun cropRectShiftsTheAnalysisOrigin() {
        // 480x360 crop inset by (80, 60): a 4:3 crop of a 4:3 buffer, as a ViewPort crop would be.
        val crop = RectD(80.0, 60.0, 560.0, 420.0)
        val m = mapper(analysis = frame(crop = crop))

        assertPointNear(Point2(0.0, 0.0), m.analysisToNormalized(Point2(80.0, 60.0)))
        assertPointNear(Point2(1.0, 1.0), m.analysisToNormalized(Point2(560.0, 420.0)))
        assertPointNear(Point2(0.5, 0.5), m.analysisToNormalized(Point2(320.0, 240.0)))
        assertEquals(480, m.analysisCropSize.width)
        assertEquals(360, m.analysisCropSize.height)
    }

    @Test
    fun cropDifferenceMovesTheSameBufferPixelByExactlyTheCropTranslation() {
        // Two 320x360 crops of the same buffer, offset horizontally by 160 px.
        val left = mapper(analysis = frame(crop = RectD(0.0, 60.0, 320.0, 420.0)))
        val right = mapper(analysis = frame(crop = RectD(160.0, 60.0, 480.0, 420.0)))

        val leftPixel = left.normalizedToAnalysis(Point2(0.25, 0.25))
        val rightPixel = right.normalizedToAnalysis(Point2(0.25, 0.25))
        assertPointNear(Point2(80.0, 150.0), leftPixel)
        assertPointNear(Point2(240.0, 150.0), rightPixel)
        // The same normalized point differs by exactly the crop translation.
        assertPointNear(Point2(-160.0, 0.0), Point2(leftPixel.x - rightPixel.x, leftPixel.y - rightPixel.y))
    }

    @Test
    fun cropComposesWithRotation() {
        val m = mapper(analysis = frame(crop = RectD(80.0, 60.0, 560.0, 420.0), rotation = 90))

        assertPointNear(Point2(1.0, 0.0), m.analysisToNormalized(Point2(80.0, 60.0)))
        assertPointNear(Point2(0.0, 1.0), m.analysisToNormalized(Point2(560.0, 420.0)))
    }

    // --- 3.4 aspect mismatch between content and view ------------------------------------------

    @Test
    fun coverFitCropsTheWiderAxisAndKeepsTheCentreCentred() {
        // The production portrait frame (ADR 007 amendment 6): the shared `ViewPort` is 3:4 in the
        // display frame, the analysis buffer is still 4:3 (640x480), so the runtime crop is the full
        // buffer and the runtime reports rotation 90. The upright content is therefore 480x640.
        //   cover scale    = max(1080/480, 2400/640) = max(2.25, 3.75) = 3.75
        //   scaled content = 480*3.75 x 640*3.75 = 1800x2400
        //   offsetX        = (1800 - 1080)/2 = 360
        //   offsetY        = (2400 - 2400)/2 = 0
        val m = CoordinateMapper(
            analysis = frame(rotation = 90),
            fullRes = frame(buffer = captureBuffer, rotation = 90),
            view = ViewSpec(1080, 2400),
        )

        assertEquals(3.75, m.viewScale, 1e-12)
        assertPointNear(Point2(540.0, 1200.0), m.normalizedToView(Point2(0.5, 0.5)))
        // The content is wider than the view, so the left edge lands left of the view.
        assertPointNear(Point2(-360.0, 0.0), m.normalizedToView(Point2(0.0, 0.0)))
        assertPointNear(Point2(1440.0, 2400.0), m.normalizedToView(Point2(1.0, 1.0)))
        assertTrue(m.normalizedToView(Point2(0.0, 0.0)).x < 0.0)
        assertTrue(m.normalizedToView(Point2(1.0, 1.0)).x > 1080.0)
        // The vertical axis is not cropped at all: the page's full height is on screen (offsetY 0).
        assertEquals(0.0, m.normalizedToView(Point2(0.0, 0.0)).y, 1e-12)
        assertEquals(2400.0, m.normalizedToView(Point2(1.0, 1.0)).y, 1e-12)
    }

    @Test
    fun portraitViewPortCropIsTheFullFourThreeBufferAndPortraitUpright() {
        // ADR 007 amendment 6.3 on the phone: the capture buffer is 3264x2448 and the portrait
        // viewport's crop is the whole buffer (rotation 90 turns the 3:4 display aspect into a 4:3
        // buffer crop). The upright content is 2448x3264: 3:4 portrait, 100% of the sensor area.
        val capture = frame(
            buffer = SizePx(3264, 2448),
            crop = RectD(0.0, 0.0, 3264.0, 2448.0),
            rotation = 90,
        )
        val m = mapper(analysis = capture, fullRes = capture, view = ViewSpec(1080, 2400))

        assertEquals(3.0 / 4.0, m.contentAspectRatio, 1e-12)
        assertEquals(SizePx(3264, 2448), m.analysisCropSize)
        assertPointNear(Point2(1.0, 0.0), m.analysisToNormalized(Point2(0.0, 0.0)))
        assertPointNear(Point2(0.0, 1.0), m.analysisToNormalized(Point2(3264.0, 2448.0)))
    }

    @Test
    fun coverFitCropsTheTallerAxisWhenTheViewIsWide() {
        val m = CoordinateMapper(
            analysis = frame(rotation = 0),
            fullRes = frame(buffer = captureBuffer),
            view = ViewSpec(2000, 1000),
        )

        assertEquals(3.125, m.viewScale, 1e-12)
        assertPointNear(Point2(1000.0, 500.0), m.normalizedToView(Point2(0.5, 0.5)))
        assertPointNear(Point2(0.0, -250.0), m.normalizedToView(Point2(0.0, 0.0)))
        assertPointNear(Point2(2000.0, 1250.0), m.normalizedToView(Point2(1.0, 1.0)))
    }

    @Test
    fun viewRectIsAlwaysContainedInTheMappedContentRect() {
        val content = listOf(
            ViewSpec(1080, 1440),
            ViewSpec(1080, 2400),
            ViewSpec(2000, 1000),
            ViewSpec(1, 1),
        )
        for (view in content) {
            for (rotation in listOf(0, 90, 180, 270)) {
                val m = CoordinateMapper(frame(rotation = rotation), frame(buffer = captureBuffer), view)
                val topLeft = m.normalizedToView(Point2(0.0, 0.0))
                val bottomRight = m.normalizedToView(Point2(1.0, 1.0))
                assertTrue(
                    "content must cover the view for $view at $rotation",
                    topLeft.x <= 0.0 + 1e-9 &&
                        topLeft.y <= 0.0 + 1e-9 &&
                        bottomRight.x >= view.widthPx - 1e-9 &&
                        bottomRight.y >= view.heightPx - 1e-9,
                )
            }
        }
    }

    @Test
    fun nonFourThreeCaptureAspectIsAWholeFrameStretchNotACrop() {
        // A 16:9 capture of the same scene: normalized coordinates still span the whole frame.
        val m = CoordinateMapper(
            analysis = frame(rotation = 0),
            fullRes = frame(buffer = SizePx(4000, 2250)),
            view = ViewSpec(1080, 810),
        )

        assertPointNear(Point2(0.0, 0.0), m.fullResToNormalized(Point2(0.0, 0.0)))
        assertPointNear(Point2(1.0, 1.0), m.fullResToNormalized(Point2(4000.0, 2250.0)))
        assertPointNear(Point2(2000.0, 1125.0), m.normalizedToFullRes(Point2(0.5, 0.5)))
    }

    // --- 3.3 mirroring -------------------------------------------------------------------------

    @Test
    fun mirroredFlipIsHorizontalInUprightSpace() {
        val m = mapper(analysis = frame(mirrored = true))

        assertPointNear(Point2(1.0, 0.0), m.analysisToNormalized(Point2(0.0, 0.0)))
        assertPointNear(Point2(0.0, 1.0), m.analysisToNormalized(Point2(640.0, 480.0)))
        assertPointNear(Point2(0.5, 0.5), m.analysisToNormalized(Point2(320.0, 240.0)))
        assertPointNear(Point2(0.75, 0.25), m.analysisToNormalized(Point2(160.0, 120.0)))
    }

    @Test
    fun mirrorComposesWithRotation() {
        // mirror(rotate90(u, v)) = mirror(1 - v, u) = (v, u)
        val m = mapper(analysis = frame(rotation = 90, mirrored = true))

        assertPointNear(Point2(0.0, 0.0), m.analysisToNormalized(Point2(0.0, 0.0)))
        assertPointNear(Point2(1.0, 1.0), m.analysisToNormalized(Point2(640.0, 480.0)))
    }

    // --- round-trip identity within 1e-6 (the AC number) ---------------------------------------

    @Test
    fun everyPairRoundTripsWithinOnePartPerMillion() {
        val crops = listOf(
            null,
            RectD(80.0, 60.0, 560.0, 420.0),
            RectD(0.0, 0.0, 640.0, 360.0),
        )
        val points = listOf(
            Point2(0.0, 0.0),
            Point2(640.0, 480.0),
            Point2(320.0, 240.0),
            Point2(123.5, 400.25),
        )
        for (rotation in listOf(0, 90, 180, 270)) {
            for (mirrored in listOf(false, true)) {
                for (crop in crops) {
                    val v = ViewSpec(1080, 1920)
                    val m = CoordinateMapper(
                        frame(crop = crop, rotation = rotation, mirrored = mirrored),
                        frame(buffer = captureBuffer, rotation = rotation, mirrored = mirrored),
                        v,
                    )
                    for (p in points) {
                        val n = m.analysisToNormalized(p)
                        assertPointNear(p, m.normalizedToAnalysis(n), 1e-6)
                        assertPointNear(p, m.viewToAnalysis(m.analysisToView(p)), 1e-6)
                        assertPointNear(p, m.fullResToAnalysis(m.analysisToFullRes(p)), 1e-6)

                        val full = m.analysisToFullRes(p)
                        assertPointNear(full, m.normalizedToFullRes(m.fullResToNormalized(full)), 1e-6)
                        assertPointNear(full, m.viewToFullRes(m.fullResToView(full)), 1e-6)

                        val viewPoint = m.analysisToView(p)
                        assertPointNear(viewPoint, m.fullResToView(m.viewToFullRes(viewPoint)), 1e-6)
                    }
                }
            }
        }
    }

    // --- 3.5 sensorToBufferTransformMatrix ------------------------------------------------------

    @Test
    fun sensorToBufferCrossUseCaseMappingAgreesWithTheAnalyticMapping() {
        // Analysis buffer 640x480, capture 4000x3000: both map the same sensor array rect, so the
        // matrices scale the sensor down by 640/4000 and leave the capture buffer alone.
        val analysis = frame(
            buffer = analysisBuffer,
            sensorToBuffer = Mat3.scale(640.0 / 4000.0, 480.0 / 3000.0),
        )
        val fullRes = frame(buffer = captureBuffer, sensorToBuffer = Mat3.identity())
        val m = CoordinateMapper(analysis, fullRes, ViewSpec(1080, 1440))

        for (p in listOf(Point2(0.0, 0.0), Point2(640.0, 480.0), Point2(320.0, 240.0))) {
            assertPointNear(m.analysisToFullRes(p), m.analysisToFullResViaSensor(p), 1e-9)
        }
        // The analysis crop covers the whole sensor array here.
        assertPointNear(Point2(0.0, 0.0), Point2(m.analysisCropInSensor.left, m.analysisCropInSensor.top))
        assertPointNear(
            Point2(4000.0, 3000.0),
            Point2(m.analysisCropInSensor.right, m.analysisCropInSensor.bottom),
        )
        assertFalse(m.sensorToBufferHasReflection)
    }

    @Test
    fun reflectedSensorToBufferIsReported() {
        val m = mapper(analysis = frame(sensorToBuffer = Mat3.scale(-6.25, 6.25)))

        assertTrue(m.sensorToBufferHasReflection)
    }

    // --- validation ----------------------------------------------------------------------------

    @Test
    fun rejectsRotationThatIsNotAQuarterTurn() {
        assertThrows(IllegalArgumentException::class.java) {
            FrameSpec(bufferSize = analysisBuffer, rotationDegrees = 45)
        }
    }

    @Test
    fun rejectsCropOutsideTheBuffer() {
        assertThrows(IllegalArgumentException::class.java) {
            FrameSpec(bufferSize = analysisBuffer, cropRect = RectD(0.0, 0.0, 641.0, 480.0))
        }
    }

    @Test
    fun rejectsEmptyCrop() {
        assertThrows(IllegalArgumentException::class.java) {
            FrameSpec(bufferSize = analysisBuffer, cropRect = fullCrop.let { RectD(10.0, 10.0, 10.0, 100.0) })
        }
    }

    @Test
    fun rejectsEmptyView() {
        assertThrows(IllegalArgumentException::class.java) { ViewSpec(0, 1440) }
    }

    @Test
    fun rejectsSingularMatrixInverse() {
        assertThrows(IllegalArgumentException::class.java) { Mat3.of(DoubleArray(9)).inverse() }
    }

    @Test
    fun defaultCropIsTheWholeBuffer() {
        val spec = FrameSpec(bufferSize = analysisBuffer)

        assertEquals(0.0, spec.cropRect.left, 0.0)
        assertEquals(640.0, spec.cropRect.right, 0.0)
        assertEquals(480.0, spec.cropRect.bottom, 0.0)
    }

    @Test
    fun mapHandlesPerspectiveAndRoundTrips() {
        // android.graphics.Matrix can carry a perspective row; the mapper must survive it.
        val perspective = Mat3.of(
            doubleArrayOf(
                1.0, 0.1, 5.0,
                0.0, 1.0, -3.0,
                0.0002, 0.0, 1.0,
            ),
        )
        val inverse = perspective.inverse()
        val p = Point2(120.0, 340.0)
        val roundTripped = inverse.map(perspective.map(p))

        assertTrue(abs(p.x - roundTripped.x) < 1e-9)
        assertTrue(abs(p.y - roundTripped.y) < 1e-9)
    }
}
