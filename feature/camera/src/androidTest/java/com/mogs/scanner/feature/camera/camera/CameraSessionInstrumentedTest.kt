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
import com.mogs.scanner.feature.camera.exif.ExifOrientation
import com.mogs.scanner.feature.camera.exif.JpegDimensions
import com.mogs.scanner.feature.camera.permissions.hasCameraPermission
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The end-to-end capture check on a real camera (emulator or device): the production
 * [CameraSession] must bind all three use cases through one shared `ViewPort`, report the sizes the
 * device actually chose, deliver analysis frames, and write a JPEG at
 * `filesDir/pages/<uuid>/original.jpg` whose EXIF orientation the mapper can use.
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
    fun bindsOneSharedViewPortCapturesAJpegAndReportsActualSizes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val events = CopyOnWriteArrayList<CameraSessionEvent>()
        val owner = TestLifecycleOwner()
        // LifecycleRegistry enforces the main thread, exactly as it would for a real screen.
        instrumentation.runOnMainSync { owner.start() }
        val surfaceTexture = SurfaceTexture(0).apply { setDefaultBufferSize(1280, 960) }
        val surface = Surface(surfaceTexture)
        val executor = ContextCompat.getMainExecutor(context)
        val surfaceProvider = Preview.SurfaceProvider { request ->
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

            val analysisFrame = awaitFirst<CameraSessionEvent.AnalysisFrame>(events, FRAME_TIMEOUT_MS)
            val cropAspect = analysisFrame.crop.width / analysisFrame.crop.height
            assertTrue(
                "analysis crop is ${cropAspect}, not 4:3",
                abs(cropAspect - 4.0 / 3.0) < 0.05 || abs(cropAspect - 3.0 / 4.0) < 0.05,
            )
            assertTrue(
                "rotation ${analysisFrame.rotationDegrees} is not a quarter turn",
                analysisFrame.rotationDegrees in listOf(0, 90, 180, 270),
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

            val storedAspect = largerOverSmaller(saved.storedSize)
            assertTrue(
                "stored capture is ${saved.storedSize.width}x${saved.storedSize.height}, not 4:3",
                abs(storedAspect - 4.0 / 3.0) < 0.08,
            )
            // The analysis crop and the capture must describe the same field of view: that is the
            // assumption the mapper relies on for "a point in the overlay is the point captured".
            // Long-over-short is compared because the crop is in buffer orientation while the
            // capture is in EXIF-upright orientation; a 4:3 field of view is 4/3 either way.
            val analysisLongShort = maxOf(analysisFrame.crop.width, analysisFrame.crop.height) /
                minOf(analysisFrame.crop.width, analysisFrame.crop.height)
            val uprightLongShort = largerOverSmaller(upright)
            assertTrue(
                "analysis crop aspect $analysisLongShort vs capture aspect $uprightLongShort " +
                    "differ too much",
                abs(analysisLongShort - uprightLongShort) < 0.1,
            )

            android.util.Log.i(
                TAG,
                "REPORT ${ready.report.logLines().joinToString(" | ")}; " +
                    "analysis crop ${analysisFrame.crop.width}x${analysisFrame.crop.height} " +
                    "rot ${analysisFrame.rotationDegrees}; capture stored " +
                    "${saved.storedSize.width}x${saved.storedSize.height} EXIF ${orientation.value} " +
                    "-> ${upright.width}x${upright.height}",
            )
        } finally {
            instrumentation.runOnMainSync { session.detach() }
            surface.release()
            surfaceTexture.release()
        }
    }

    private fun largerOverSmaller(size: SizePx): Double =
        maxOf(size.width, size.height).toDouble() / minOf(size.width, size.height)

    private inline fun <reified T : CameraSessionEvent> awaitFirst(
        events: List<CameraSessionEvent>,
        timeoutMs: Long,
    ): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val failure = events.filterIsInstance<CameraSessionEvent.Failed>().firstOrNull()
            if (failure != null) {
                throw AssertionError("camera session failed: ${failure.message}")
            }
            events.filterIsInstance<T>().firstOrNull()?.let { return it }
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

        // Generous on purpose: the emulator has taken 30 s to complete a capture while its launcher
        // was ANR-ing, and a slow device is exactly what these bounds are for. A timeout here is a
        // real failure, so it must not be tight enough to fire on a loaded machine.
        const val READY_TIMEOUT_MS = 30_000L
        const val FRAME_TIMEOUT_MS = 20_000L
        const val CAPTURE_TIMEOUT_MS = 90_000L
        const val POLL_INTERVAL_MS = 50L
    }
}
