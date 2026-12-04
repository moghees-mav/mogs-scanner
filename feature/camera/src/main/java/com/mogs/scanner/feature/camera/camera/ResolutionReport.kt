package com.mogs.scanner.feature.camera.camera

import com.mogs.scanner.feature.camera.coords.RectD
import com.mogs.scanner.feature.camera.coords.SizePx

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
}

/**
 * Requested-versus-actual resolutions for the capture session.
 *
 * Spec 2.4: "never trust the requested size: read the actual `ImageProxy` width/height/crop and the
 * `ImageCapture` result size at runtime, and log them". Debug builds print this and show it on
 * screen; release builds do not (see `CameraDebugOverlay`).
 */
data class ResolutionReport(val requested: String, val useCases: List<UseCaseResolution>) {

    fun logLines(): List<String> = useCases.map { it.describe() }

    fun overlayLines(): List<String> = listOf(requested) + useCases.map { it.describe() }
}
