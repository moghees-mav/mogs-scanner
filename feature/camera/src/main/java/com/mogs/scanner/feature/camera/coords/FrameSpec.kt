package com.mogs.scanner.feature.camera.coords

/**
 * The geometry of one image frame: an analysis buffer, or a stored JPEG.
 *
 * All values come from the runtime, never from what was requested (spec 2.4: OEMs sometimes ignore
 * `ResolutionSelector`, so the actual buffer size and crop rect are what matters).
 *
 * @param bufferSize the buffer's pixel size, before any rotation.
 * @param cropRect the field of view within the buffer, in buffer pixels. For an `ImageProxy` this
 *   is `getCropRect()`, which a shared `ViewPort` narrows to the preview's field of view.
 * @param rotationDegrees clockwise rotation that makes the buffer upright: `ImageInfo.rotationDegrees`
 *   for an analysis frame, the EXIF orientation for a *stored* JPEG, and 0 for a frame that has
 *   already been EXIF-normalized (the full-resolution space of ADR 007 section 3).
 * @param sensorToBuffer `ImageInfo.sensorToBufferTransformMatrix`: sensor pixels to buffer pixels.
 * @param mirrored whether the buffer is presented mirrored (front camera preview).
 */
data class FrameSpec(
    val bufferSize: SizePx,
    val cropRect: RectD = RectD(
        0.0,
        0.0,
        bufferSize.width.toDouble(),
        bufferSize.height.toDouble(),
    ),
    val rotationDegrees: Int = 0,
    val sensorToBuffer: Mat3 = Mat3.identity(),
    val mirrored: Boolean = false,
) {
    init {
        require(rotationDegrees in RotationDegrees.SUPPORTED) {
            "rotationDegrees must be one of the supported clockwise rotations, was $rotationDegrees"
        }
        require(cropRect.left >= 0.0 && cropRect.top >= 0.0) {
            "cropRect starts outside the buffer: $cropRect"
        }
        require(cropRect.right <= bufferSize.width && cropRect.bottom <= bufferSize.height) {
            "cropRect $cropRect exceeds the buffer ${bufferSize.width}x${bufferSize.height}"
        }
    }
}

/**
 * The size of a [width]x[height] rectangle after the clockwise rotation that makes it upright
 * (ADR 007 section 3.2): 90 and 270 exchange width and height, 0 and 180 do not.
 *
 * This is the one definition used by `CoordinateMapper` and by the requested-versus-actual
 * framing report, so "upright size" cannot mean two different things (ADR 007 amendment 6).
 */
fun uprightSizeOf(width: Double, height: Double, rotationDegrees: Int): Pair<Double, Double> {
    require(rotationDegrees in RotationDegrees.SUPPORTED) {
        "rotationDegrees must be one of the supported clockwise rotations, was $rotationDegrees"
    }
    return if (RotationDegrees.swapsDimensions(rotationDegrees)) {
        height to width
    } else {
        width to height
    }
}

/**
 * The preview surface the mapper draws into: the `PreviewView` bounds in view pixels.
 *
 * Only `FILL_CENTER` is modelled, which is `PreviewView`'s default and the only scale type this
 * slice uses; the mapper's cover-fit maths is ADR 007 section 3.4.
 */
data class ViewSpec(val widthPx: Int, val heightPx: Int) {
    init {
        require(widthPx > 0) { "view width must be positive, was $widthPx" }
        require(heightPx > 0) { "view height must be positive, was $heightPx" }
    }
}
