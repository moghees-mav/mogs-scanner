package com.mogs.scanner.feature.camera.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.camera.core.Preview
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mogs.scanner.feature.camera.coords.SizePx
import com.mogs.scanner.feature.camera.coords.uprightSizeOf
import com.mogs.scanner.feature.camera.exif.ExifOrientation
import com.mogs.scanner.feature.camera.exif.JpegDimensions
import com.mogs.scanner.feature.camera.permissions.hasCameraPermission
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The end-to-end capture check on a real camera (emulator or device): the production
 * [CameraSession] must bind all three use cases through one shared `ViewPort`, report the sizes the
 * device actually chose, frame a portrait page portrait on a portrait display, rebind with the
 * landscape aspect when the display turns, and write a JPEG at `filesDir/pages/<uuid>/original.jpg`
 * whose EXIF orientation the mapper can use (ADR 007 amendment 6).
 *
 * No window and no `Activity` are involved: the preview surface is a `SurfaceTexture`, which is the
 * same surface contract `PreviewView` implements, so the binding path under test is the production
 * one (ADR 007).
 */
@RunWith(AndroidJUnit4::class)
class CameraSessionInstrumentedTest {

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun grantCameraPermission() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val packageName = context.packageName
        instrumentation.uiAutomation
            .executeShellCommand("pm grant $packageName android.permission.CAMERA")
            .close()
        assumeTrue(
            "camera permission could not be granted on this device; check the human queue",
            context.hasCameraPermission(),
        )
    }

    @Test
    fun portraitViewPortCapturesAPortraitPageAndRebindsWithTheLandscapeAspect() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<CameraSessionEvent>()
        val owner = TestLifecycleOwner()
        // LifecycleRegistry enforces the main thread, exactly as it would for a real screen.
        instrumentation.runOnMainSync { owner.start() }
        val surfaces = mutableListOf<Surface>()
        val surfaceTextures = mutableListOf<SurfaceTexture>()
        val executor = ContextCompat.getMainExecutor(context)
        // A fresh SurfaceTexture per request: a rotation rebind asks the provider for a surface
        // again, and re-providing the released one is not what a real PreviewView does either.
        val surfaceProvider = Preview.SurfaceProvider { request ->
            val texture = SurfaceTexture(0).apply { setDefaultBufferSize(1280, 960) }
            val surface = Surface(texture)
            surfaceTextures.add(texture)
            surfaces.add(surface)
            request.provideSurface(surface, executor) { }
        }
        val session = CameraSession(context) { events.add(it) }

        instrumentation.runOnMainSync { session.attach(owner, surfaceProvider, Surface.ROTATION_0) }
        try {
            val ready = awaitFirst<CameraSessionEvent.Ready>(events, READY_TIMEOUT_MS)
            assertEquals("three use cases share the group", 3, ready.report.useCases.size)
            ready.report.useCases.forEach { useCase ->
                assertNotNull("${useCase.useCase} reported no resolution", useCase.actual)
            }
            val analysisActual = ready.report.useCases.first { it.useCase == "ImageAnalysis" }.actual
            val captureActual = ready.report.useCases.first { it.useCase == "ImageCapture" }.actual
            // The 12 MP cap: a 4:3 capture must not exceed 12.1 MP even when the sensor is larger.
            assertTrue(
                "capture ${captureActual?.width}x${captureActual?.height} exceeds the 12 MP cap",
                (captureActual?.width ?: 0) * (captureActual?.height ?: 0) <= 12_100_000,
            )
            // The analysis request was <= 960x720 at 4:3.
            assertTrue(
                "analysis ${analysisActual?.width}x${analysisActual?.height} exceeds the requested bound",
                (analysisActual?.width ?: 0) * (analysisActual?.height ?: 0) <= 960 * 720,
            )

            // ADR 007 amendment 6: the shared viewport is display-relative, so a portrait display
            // gets a 3:4 viewport and every use case must frame the page portrait.
            val portrait = ready.report.viewport
            assertEquals("viewport width", 3, portrait.aspectWidth)
            assertEquals("viewport height", 4, portrait.aspectHeight)
            assertEquals("viewport rotation", Surface.ROTATION_0, portrait.displayRotation)
            assertTrue("the ROTATION_0 viewport must be portrait", portrait.isPortrait)
            assertUprightFraming(portrait, ready.report, "portrait")

            // The debug overlay lines carry the same verdict, so a framing bug is visible on screen.
            val overlay = ready.report.logLines()
            assertTrue(
                "overlay has no ImageCapture upright crop line: $overlay",
                overlay.any { it.startsWith("ImageCapture upright crop") },
            )
            assertFalse("overlay reports a framing mismatch: $overlay", overlay.any { it.contains("MISMATCH") })

            val analysisFrame = awaitFirst<CameraSessionEvent.AnalysisFrame>(events, FRAME_TIMEOUT_MS)
            val analysisUpright = uprightCropOf(analysisFrame)
            assertTrue(
                "analysis frame ${analysisFrame.size.width}x${analysisFrame.size.height} crop " +
                    "${analysisFrame.crop.width}x${analysisFrame.crop.height} rot " +
                    "${analysisFrame.rotationDegrees} is upright " +
                    "${analysisUpright.width}x${analysisUpright.height}, not 3:4 portrait",
                portrait.matches(analysisUpright),
            )

            instrumentation.runOnMainSync { session.capture() }
            val saved = awaitFirst<CameraSessionEvent.CaptureSaved>(events, CAPTURE_TIMEOUT_MS)

            assertTrue("captured file is missing: ${saved.file}", saved.file.isFile)
            assertTrue(
                "capture was not written under filesDir/pages: ${saved.file}",
                saved.file.absolutePath.startsWith(context.filesDir.absolutePath + "/pages/"),
            )
            assertTrue("capture is not named original.jpg", saved.file.name == "original.jpg")

            val fromFile = JpegDimensions.read(saved.file)
            assertNotNull("captured JPEG has no readable frame header", fromFile)
            assertEquals("stored size reported to the session", saved.storedSize, fromFile)

            val orientation = ExifOrientation.fromJpeg(saved.file)
            assertEquals("orientation reported to the session", saved.orientation, orientation)
            val upright = orientation.normalizeSize(saved.storedSize.width, saved.storedSize.height)
            assertTrue("upright size is empty", upright.width > 0 && upright.height > 0)

            // The stored buffer stays 4:3; EXIF normalization makes it the portrait page.
            assertTrue(
                "stored capture ${saved.storedSize.width}x${saved.storedSize.height} is not a 4:3 buffer",
                abs(saved.storedSize.width * 3 - saved.storedSize.height * 4) <= ROUNDING_UNITS,
            )
            assertTrue(
                "stored ${saved.storedSize.width}x${saved.storedSize.height} EXIF ${orientation.value} " +
                    "-> upright ${upright.width}x${upright.height} is not portrait",
                upright.height > upright.width,
            )
            assertTrue(
                "upright capture ${upright.width}x${upright.height} is not 3:4 within rounding",
                portrait.matchesAspect(upright),
            )
            // The analysis crop and the capture must describe the same field of view: that is the
            // assumption the mapper relies on for "a point in the overlay is the point captured".
            // Long-over-short is compared because one is a buffer crop and the other is upright.
            val analysisLongShort = maxOf(analysisFrame.crop.width, analysisFrame.crop.height) /
                minOf(analysisFrame.crop.width, analysisFrame.crop.height)
            val uprightLongShort = largerOverSmaller(upright)
            assertTrue(
                "analysis crop aspect $analysisLongShort vs capture aspect $uprightLongShort " +
                    "differ too much",
                abs(analysisLongShort - uprightLongShort) < 0.1,
            )

            // A display rotation must rebind with the landscape aspect (ADR 007 amendment 6.4).
            val landscapeStart = events.size
            instrumentation.runOnMainSync { session.updateTargetRotation(Surface.ROTATION_90) }
            val landscape = awaitFirst<CameraSessionEvent.Ready>(events, READY_TIMEOUT_MS, landscapeStart)
            val landscapeFraming = landscape.report.viewport
            assertEquals("landscape viewport width", 4, landscapeFraming.aspectWidth)
            assertEquals("landscape viewport height", 3, landscapeFraming.aspectHeight)
            assertEquals("landscape viewport rotation", Surface.ROTATION_90, landscapeFraming.displayRotation)
            assertFalse("the ROTATION_90 viewport must not be portrait", landscapeFraming.isPortrait)
            assertUprightFraming(landscapeFraming, landscape.report, "landscape")

            android.util.Log.i(
                TAG,
                "PORTRAIT ${ready.report.logLines().joinToString(" | ")}; " +
                    "analysis crop ${analysisFrame.crop.width}x${analysisFrame.crop.height} " +
                    "rot ${analysisFrame.rotationDegrees} -> ${analysisUpright.width}x${analysisUpright.height}; " +
                    "capture stored ${saved.storedSize.width}x${saved.storedSize.height} " +
                    "EXIF ${orientation.value} -> ${upright.width}x${upright.height}; " +
                    "LANDSCAPE ${landscape.report.logLines().joinToString(" | ")}",
            )
        } finally {
            instrumentation.runOnMainSync { session.detach() }
            surfaces.forEach { it.release() }
            surfaceTextures.forEach { it.release() }
        }
    }

    /**
     * Every use case must frame an upright crop of the viewport's aspect in the viewport's
     * orientation, within one pixel of crop rounding per dimension.
     */
    private fun assertUprightFraming(
        framing: ViewPortFraming,
        report: ResolutionReport,
        label: String,
    ) {
        for (useCase in report.useCases) {
            val upright = requireNotNull(useCase.uprightCropSize()) {
                "$label: ${useCase.useCase} reported no crop/rotation: ${useCase.describe()}"
            }
            assertTrue(
                "$label: ${useCase.useCase} upright crop ${upright.width}x${upright.height} does not " +
                    "follow the ${framing.aspectWidth}:${framing.aspectHeight} viewport " +
                    "(${useCase.describe()})",
                framing.matches(upright),
            )
        }
    }

    private fun uprightCropOf(frame: CameraSessionEvent.AnalysisFrame): SizePx {
        val (width, height) = uprightSizeOf(
            frame.crop.width,
            frame.crop.height,
            frame.rotationDegrees,
        )
        return SizePx(width.roundToInt(), height.roundToInt())
    }

    private fun largerOverSmaller(size: SizePx): Double =
        maxOf(size.width, size.height).toDouble() / minOf(size.width, size.height)

    private inline fun <reified T : CameraSessionEvent> awaitFirst(
        events: List<CameraSessionEvent>,
        timeoutMs: Long,
        startIndex: Int = 0,
    ): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val failure = events.drop(startIndex)
                .filterIsInstance<CameraSessionEvent.Failed>()
                .firstOrNull()
            if (failure != null) {
                throw AssertionError("camera session failed: ${failure.message}")
            }
            events.drop(startIndex).filterIsInstance<T>().firstOrNull()?.let { return it }
            Thread.sleep(POLL_INTERVAL_MS)
        }
        throw AssertionError(
            "timed out after ${timeoutMs}ms waiting for ${T::class.java.simpleName}; " +
                "events: ${events.map { it::class.java.simpleName }}",
        )
    }

    private class TestLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun start() {
            registry.currentState = Lifecycle.State.RESUMED
        }
    }

    private companion object {
        const val TAG = "MogsCameraTest"

        /**
         * One pixel of integer crop rounding in width and one in height, in the units of
         * `width * 3 - height * 4`.
         */
        const val ROUNDING_UNITS = 7

        // Generous on purpose: the emulator has taken 30 s to complete a capture while its launcher
        // was ANR-ing, and a slow device is exactly what these bounds are for. A timeout here is a
        // real failure, so it must not be tight enough to fire on a loaded machine.
        const val READY_TIMEOUT_MS = 30_000L
        const val FRAME_TIMEOUT_MS = 20_000L
        const val CAPTURE_TIMEOUT_MS = 90_000L
        const val POLL_INTERVAL_MS = 50L
    }
}
