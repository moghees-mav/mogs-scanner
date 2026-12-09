package com.mogs.scanner.feature.camera.camera

import android.util.Rational
import android.util.Size
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import com.mogs.scanner.feature.camera.capture.YPlaneAnalyzer
import java.util.concurrent.Executor

/** Analysis is bounded at 960x720: enough for contour detection, cheap enough to keep up. */
internal const val ANALYSIS_BOUND_WIDTH = 960
internal const val ANALYSIS_BOUND_HEIGHT = 720

/** Capture is capped at 4000x3000 = 12 MP, with the closest-lower fallback rule. */
internal const val CAPTURE_BOUND_WIDTH = 4000
internal const val CAPTURE_BOUND_HEIGHT = 3000

/**
 * Builds the three use cases and the shared `ViewPort` for one display rotation (spec 2.4).
 *
 * Every use case is configured with the *runtime* rotation rather than the requested one, and the
 * viewport's aspect follows the display orientation: a 3:4 rect on a portrait display, 4:3 on a
 * landscape one (ADR 007 amendment 6). Kept out of `CameraSession` so the session owns the lifecycle
 * and the events, not the CameraX builder chains.
 */
internal class CameraUseCases(private val rotation: Int) {

    /** The preview: 4:3 at whatever size the device prefers for that aspect. */
    fun preview(): Preview = Preview.Builder()
        .setResolutionSelector(previewSelector())
        .setTargetRotation(rotation)
        .build()

    /** YUV analysis, keeping only the latest frame so a slow consumer cannot queue frames. */
    fun analysis(analyzer: YPlaneAnalyzer, executor: Executor): ImageAnalysis =
        ImageAnalysis.Builder()
            .setResolutionSelector(analysisSelector())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .setTargetRotation(rotation)
            .build()
            .also { it.setAnalyzer(executor, analyzer) }

    /** Capture, minimising latency and capped at [CAPTURE_BOUND_WIDTH] x [CAPTURE_BOUND_HEIGHT]. */
    fun capture(): ImageCapture = ImageCapture.Builder()
        .setResolutionSelector(captureSelector())
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .setTargetRotation(rotation)
        .build()

    /** The one viewport all three use cases share, filled to the display. */
    fun viewPort(): ViewPort {
        val framing = ViewPortFraming.forDisplayRotation(rotation)
        return ViewPort.Builder(Rational(framing.aspectWidth, framing.aspectHeight), rotation)
            .setScaleType(ViewPort.FILL_CENTER)
            .build()
    }

    private fun previewSelector(): ResolutionSelector = baseSelector().build()

    private fun analysisSelector(): ResolutionSelector = baseSelector()
        .setResolutionStrategy(
            ResolutionStrategy(
                Size(ANALYSIS_BOUND_WIDTH, ANALYSIS_BOUND_HEIGHT),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
            ),
        )
        .build()

    private fun captureSelector(): ResolutionSelector = baseSelector()
        .setResolutionStrategy(
            ResolutionStrategy(
                Size(CAPTURE_BOUND_WIDTH, CAPTURE_BOUND_HEIGHT),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER,
            ),
        )
        .build()

    private fun baseSelector(): ResolutionSelector.Builder =
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
}
