package com.mogs.scanner.feature.camera.coords

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The single converter between the three spaces of spec 2.4: the analysis frame, the preview
 * (`ViewPort`/`PreviewView`) and the EXIF-normalized full-resolution image (ADR 007 section 3).
 *
 * Every conversion goes through *display-normalized* space, `[0,1]²` over the upright picture,
 * which is also the contour convention of `:core:model` (spec 3.1). Feature code must call this
 * class instead of re-deriving rotation, crop or aspect maths (AGENT_RULES 7).
 *
 * The class is Android-free on purpose: it is the high-risk geometry of this slice and is tested on
 * the JVM. [analysis] and [fullRes] are each described by the geometry the runtime reported.
 */
class CoordinateMapper(
    val analysis: FrameSpec,
    val fullRes: FrameSpec,
    val view: ViewSpec,
) {
    /** The analysis crop in whole pixels, after the runtime crop rect was applied. */
    val analysisCropSize: SizePx = SizePx(
        analysis.cropRect.width.roundToInt(),
        analysis.cropRect.height.roundToInt(),
    )

    /** Aspect ratio of the upright analysis content: 4:3 stays 4:3, 4:3 rotated by 90 becomes 3:4. */
    val contentAspectRatio: Double = uprightSize(analysis).let { it.first / it.second }

    private val uprightWidth: Double = uprightSize(analysis).first
    private val uprightHeight: Double = uprightSize(analysis).second

    /** The `FILL_CENTER` cover scale from upright-normalized units to view pixels. */
    val viewScale: Double = max(
        view.widthPx / uprightWidth,
        view.heightPx / uprightHeight,
    )

    private val scaledWidth: Double = uprightWidth * viewScale
    private val scaledHeight: Double = uprightHeight * viewScale
    private val offsetX: Double = (scaledWidth - view.widthPx) / 2.0
    private val offsetY: Double = (scaledHeight - view.heightPx) / 2.0

    /**
     * The region of the sensor the analysis frame covers, in sensor pixels (ADR 007 section 3.5).
     * Comparing this with the capture frame's sensor region is how a shared field of view is proven
     * rather than assumed; the bounding box of the mapped corners is used because a reflecting
     * sensor transform is not axis-aligned in general.
     */
    val analysisCropInSensor: RectD = cropInSensor(analysis)

    /** True when the sensor-to-buffer transform reflects (negative determinant). */
    val sensorToBufferHasReflection: Boolean = analysis.sensorToBuffer.determinant < 0.0

    fun analysisToNormalized(point: Point2): Point2 = toNormalized(analysis, point)

    fun normalizedToAnalysis(point: Point2): Point2 = fromNormalized(analysis, point)

    fun fullResToNormalized(point: Point2): Point2 = toNormalized(fullRes, point)

    fun normalizedToFullRes(point: Point2): Point2 = fromNormalized(fullRes, point)

    fun analysisToFullRes(point: Point2): Point2 = normalizedToFullRes(analysisToNormalized(point))

    fun fullResToAnalysis(point: Point2): Point2 = normalizedToAnalysis(fullResToNormalized(point))

    fun normalizedToView(point: Point2): Point2 = Point2(
        point.x * scaledWidth - offsetX,
        point.y * scaledHeight - offsetY,
    )

    fun viewToNormalized(point: Point2): Point2 = Point2(
        (point.x + offsetX) / scaledWidth,
        (point.y + offsetY) / scaledHeight,
    )

    fun analysisToView(point: Point2): Point2 = normalizedToView(analysisToNormalized(point))

    fun viewToAnalysis(point: Point2): Point2 = normalizedToAnalysis(viewToNormalized(point))

    fun fullResToView(point: Point2): Point2 = normalizedToView(fullResToNormalized(point))

    fun viewToFullRes(point: Point2): Point2 = normalizedToFullRes(viewToNormalized(point))

    /**
     * Analysis pixel to full-resolution pixel the way CameraX documents cross-use-case mapping
     * (ADR 007 section 3.5): through sensor pixels via the two `sensorToBuffer` matrices. Used by
     * the tests to prove the analytic chain and the matrix chain agree; production code uses
     * [analysisToFullRes].
     */
    fun analysisToFullResViaSensor(point: Point2): Point2 {
        val sensor = analysis.sensorToBuffer.inverse().map(point)
        val captureBuffer = fullRes.sensorToBuffer.map(sensor)
        return normalizedToFullRes(toNormalized(fullRes, captureBuffer))
    }

    private fun toNormalized(frame: FrameSpec, point: Point2): Point2 {
        val u = (point.x - frame.cropRect.left) / frame.cropRect.width
        val v = (point.y - frame.cropRect.top) / frame.cropRect.height
        val rotated = rotateForward(frame.rotationDegrees, u, v)
        return if (frame.mirrored) Point2(1.0 - rotated.x, rotated.y) else rotated
    }

    private fun fromNormalized(frame: FrameSpec, point: Point2): Point2 {
        val unmirrored = if (frame.mirrored) Point2(1.0 - point.x, point.y) else point
        val rotated = rotateInverse(frame.rotationDegrees, unmirrored.x, unmirrored.y)
        return Point2(
            frame.cropRect.left + rotated.x * frame.cropRect.width,
            frame.cropRect.top + rotated.y * frame.cropRect.height,
        )
    }

    private fun uprightSize(frame: FrameSpec): Pair<Double, Double> =
        if (frame.rotationDegrees == 90 || frame.rotationDegrees == 270) {
            frame.cropRect.height to frame.cropRect.width
        } else {
            frame.cropRect.width to frame.cropRect.height
        }

    private fun cropInSensor(frame: FrameSpec): RectD {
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
        0 -> Point2(u, v)
        90 -> Point2(1.0 - v, u)
        180 -> Point2(1.0 - u, 1.0 - v)
        270 -> Point2(v, 1.0 - u)
        else -> error("unreachable: FrameSpec validates the rotation, was $degrees")
    }

    private fun rotateInverse(degrees: Int, u: Double, v: Double): Point2 = when (degrees) {
        0 -> Point2(u, v)
        90 -> Point2(v, 1.0 - u)
        180 -> Point2(1.0 - u, 1.0 - v)
        270 -> Point2(1.0 - v, u)
        else -> error("unreachable: FrameSpec validates the rotation, was $degrees")
    }
}
