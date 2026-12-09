package com.mogs.scanner.feature.camera.camera

import com.mogs.scanner.feature.camera.coords.RectD
import com.mogs.scanner.feature.camera.coords.SizePx
import com.mogs.scanner.feature.camera.coords.uprightSizeOf
import kotlin.math.roundToInt

/** Where a reported number came from, so the debug text never implies more than was measured. */
enum class ResolutionSource {
    /** `UseCase.getResolutionInfo()` after binding. */
    RESOLUTION_INFO,

    /** The live `ImageProxy`'s width/height and crop rect. */
    IMAGE_PROXY,

    /** The saved JPEG's SOF header plus its EXIF orientation. */
    JPEG_FILE,
}

/** One use case's requested size next to the size the device actually chose (spec 2.4). */
data class UseCaseResolution(
    val useCase: String,
    val requested: String,
    val actual: SizePx?,
    val crop: RectD?,
    val rotationDegrees: Int?,
    val source: ResolutionSource,
) {
    fun describe(): String {
        val size = actual?.let { "${it.width}x${it.height}" } ?: "unknown"
        val cropText = crop?.let { " crop ${it.width.toInt()}x${it.height.toInt()}" } ?: ""
        val rotationText = rotationDegrees?.let { " rot $it" } ?: ""
        return "$useCase: requested $requested -> actual $size$cropText$rotationText (${source.name})"
    }

    /**
     * The crop as the user sees it: the buffer crop turned upright by the rotation the runtime
     * reported. Null when the device did not report a crop or a rotation (the line is then omitted
     * rather than guessed).
     */
    fun uprightCropSize(): SizePx? {
        val rect = crop
        val rotation = rotationDegrees
        return if (rect == null || rotation == null) {
            null
        } else {
            val (width, height) = uprightSizeOf(rect.width, rect.height, rotation)
            SizePx(width.roundToInt(), height.roundToInt())
        }
    }
}

/**
 * Requested-versus-actual resolutions for the capture session.
 *
 * Spec 2.4: "never trust the requested size: read the actual `ImageProxy` width/height/crop and the
 * `ImageCapture` result size at runtime, and log them". Debug builds print this and show it on
 * screen; release builds do not (see `CameraDebugOverlay`).
 *
 * [viewport] is part of the report, not a comment in the code, because the framing decision
 * (ADR 007 amendment 6) is only observable through the crop rects: the same requested 4:3 buffers
 * produce a portrait or landscape upright frame depending on the display rotation, and the debug
 * text has to say which one was actually configured.
 */
data class ResolutionReport(
    val requested: String,
    val viewport: ViewPortFraming,
    val useCases: List<UseCaseResolution>,
) {

    /** One line per fact: what was asked, what the viewport is, then each use case and its shape. */
    fun logLines(): List<String> = buildList {
        add(requested)
        add(viewport.describe())
        for (useCase in useCases) {
            add(useCase.describe())
            useCase.uprightCropSize()?.let { upright ->
                add(viewport.describeUpright(useCase.useCase, upright))
            }
        }
    }
}
