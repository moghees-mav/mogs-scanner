package com.mogs.scanner.feature.camera.coords

/**
 * Converts between one frame's pixels and display-normalized units: `[0,1]²` over the upright
 * picture (ADR 007 section 3.2), which is also the contour convention of `:core:model` (spec 3.1).
 *
 * This is the exact inverse pair the mapper is built on: crop offset first, then the clockwise
 * rotation, then the optional horizontal mirror - and the reverse order on the way back.
 *
 * Extracted from [CoordinateMapper] so the rotation maths has one home and so the mapper is left
 * with the composition of the three spaces rather than with the arithmetic of each one.
 */
internal class FrameNormalizer(private val frame: FrameSpec) {

    /** The frame's upright width in pixels: the crop width unless the rotation swaps the edges. */
    val uprightWidth: Double

    /** The frame's upright height in pixels: the crop height unless the rotation swaps the edges. */
    val uprightHeight: Double

    init {
        val (width, height) = uprightSizeOf(
            frame.cropRect.width,
            frame.cropRect.height,
            frame.rotationDegrees,
        )
        uprightWidth = width
        uprightHeight = height
    }

    /** Frame pixels to display-normalized units. */
    fun toNormalized(point: Point2): Point2 {
        val u = (point.x - frame.cropRect.left) / frame.cropRect.width
        val v = (point.y - frame.cropRect.top) / frame.cropRect.height
        val rotated = rotateForward(frame.rotationDegrees, u, v)
        return if (frame.mirrored) Point2(1.0 - rotated.x, rotated.y) else rotated
    }

    /** Display-normalized units to frame pixels; the exact inverse of [toNormalized]. */
    fun fromNormalized(point: Point2): Point2 {
        val unmirrored = if (frame.mirrored) Point2(1.0 - point.x, point.y) else point
        val rotated = rotateInverse(frame.rotationDegrees, unmirrored.x, unmirrored.y)
        return Point2(
            frame.cropRect.left + rotated.x * frame.cropRect.width,
            frame.cropRect.top + rotated.y * frame.cropRect.height,
        )
    }

    /**
     * The region of the sensor this frame's crop covers, in sensor pixels (ADR 007 section 3.5).
     *
     * The bounding box of the mapped corners is used because a reflecting sensor transform is not
     * axis-aligned in general. A function rather than a property: it inverts the sensor transform,
     * and only the analysis frame needs that to happen.
     */
    fun cropInSensor(): RectD {
        val inverse = frame.sensorToBuffer.inverse()
        val corners = listOf(
            inverse.map(Point2(frame.cropRect.left, frame.cropRect.top)),
            inverse.map(Point2(frame.cropRect.right, frame.cropRect.top)),
            inverse.map(Point2(frame.cropRect.left, frame.cropRect.bottom)),
            inverse.map(Point2(frame.cropRect.right, frame.cropRect.bottom)),
        )
        return RectD(
            left = corners.minOf { it.x },
            top = corners.minOf { it.y },
            right = corners.maxOf { it.x },
            bottom = corners.maxOf { it.y },
        )
    }

    private fun rotateForward(degrees: Int, u: Double, v: Double): Point2 = when (degrees) {
        RotationDegrees.NONE -> Point2(u, v)
        RotationDegrees.QUARTER_TURN -> Point2(1.0 - v, u)
        RotationDegrees.HALF_TURN -> Point2(1.0 - u, 1.0 - v)
        RotationDegrees.THREE_QUARTER_TURN -> Point2(v, 1.0 - u)
        else -> error("unreachable: FrameSpec validates the rotation, was $degrees")
    }

    private fun rotateInverse(degrees: Int, u: Double, v: Double): Point2 = when (degrees) {
        RotationDegrees.NONE -> Point2(u, v)
        RotationDegrees.QUARTER_TURN -> Point2(v, 1.0 - u)
        RotationDegrees.HALF_TURN -> Point2(1.0 - u, 1.0 - v)
        RotationDegrees.THREE_QUARTER_TURN -> Point2(1.0 - v, u)
        else -> error("unreachable: FrameSpec validates the rotation, was $degrees")
    }
}
