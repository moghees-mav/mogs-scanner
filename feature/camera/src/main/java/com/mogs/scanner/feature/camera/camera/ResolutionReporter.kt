package com.mogs.scanner.feature.camera.camera

import androidx.camera.core.Camera
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.ResolutionInfo
import com.mogs.scanner.feature.camera.coords.RectD
import com.mogs.scanner.feature.camera.coords.SizePx

/**
 * Builds the requested-versus-actual report from the three use cases that are bound to a camera
 * (spec 2.4: "never trust the requested size").
 *
 * `ResolutionInfo` lives on each concrete use case, not on the `UseCase` base class, which is why
 * the three entries are built explicitly rather than in a loop over a list of use cases.
 */
internal object ResolutionReporter {

    /** The capture selector's cap, stated in the report so the number on screen has a source. */
    const val MAX_CAPTURE_MEGAPIXELS = 12

    /** One report for the bound camera at display [rotation]. */
    fun report(
        rotation: Int,
        preview: Preview,
        analysis: ImageAnalysis,
        capture: ImageCapture,
        camera: Camera,
    ): ResolutionReport = ResolutionReport(
        requested = "requested: 4:3 sensor buffers for all three, capture <= " +
            "$MAX_CAPTURE_MEGAPIXELS MP; sensor rotation ${camera.cameraInfo.sensorRotationDegrees}",
        viewport = ViewPortFraming.forDisplayRotation(rotation),
        useCases = listOf(
            entry("Preview", REQUESTED_DESCRIPTIONS[0], preview.resolutionInfo),
            entry("ImageAnalysis", REQUESTED_DESCRIPTIONS[1], analysis.resolutionInfo),
            entry("ImageCapture", REQUESTED_DESCRIPTIONS[2], capture.resolutionInfo),
        ),
    )

    private fun entry(name: String, requested: String, info: ResolutionInfo?): UseCaseResolution =
        UseCaseResolution(
            useCase = name,
            requested = requested,
            actual = info?.resolution?.let { SizePx(it.width, it.height) },
            crop = info?.cropRect?.let {
                RectD(it.left.toDouble(), it.top.toDouble(), it.right.toDouble(), it.bottom.toDouble())
            },
            rotationDegrees = info?.rotationDegrees,
            source = ResolutionSource.RESOLUTION_INFO,
        )

    /** What each use case was asked for, in the same order as the entries above. */
    private val REQUESTED_DESCRIPTIONS = listOf(
        "4:3 (device default)",
        "4:3 <= ${ANALYSIS_BOUND_WIDTH}x$ANALYSIS_BOUND_HEIGHT",
        "4:3 <= ${CAPTURE_BOUND_WIDTH}x$CAPTURE_BOUND_HEIGHT",
    )
}
