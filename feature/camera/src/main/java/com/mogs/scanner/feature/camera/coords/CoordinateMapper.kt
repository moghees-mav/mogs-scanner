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
 * the JVM. [analysis] and [fullRes] are each described by the geometry the runtime reported; the
 * per-frame arithmetic lives in [FrameNormalizer], the cross-space compositions in
 * `CoordinateMapperConversions.kt`.
 */
class CoordinateMapper(
    val analysis: FrameSpec,
    val fullRes: FrameSpec,
    val view: ViewSpec,
) {
    private val analysisSpace = FrameNormalizer(analysis)
    private val fullResSpace = FrameNormalizer(fullRes)

    /** The analysis crop in whole pixels, after the runtime crop rect was applied. */
    val analysisCropSize: SizePx = SizePx(
        analysis.cropRect.width.roundToInt(),
        analysis.cropRect.height.roundToInt(),
    )

    /** Aspect ratio of the upright analysis content: 4:3 stays 4:3, 4:3 rotated by 90 becomes 3:4. */
    val contentAspectRatio: Double = analysisSpace.uprightWidth / analysisSpace.uprightHeight

    /** The `FILL_CENTER` cover scale from upright-normalized units to view pixels. */
    val viewScale: Double = max(
        view.widthPx / analysisSpace.uprightWidth,
        view.heightPx / analysisSpace.uprightHeight,
    )

    private val scaledWidth: Double = analysisSpace.uprightWidth * viewScale
    private val scaledHeight: Double = analysisSpace.uprightHeight * viewScale
    private val offsetX: Double = (scaledWidth - view.widthPx) / 2.0
    private val offsetY: Double = (scaledHeight - view.heightPx) / 2.0

    /**
     * The region of the sensor the analysis frame covers, in sensor pixels (ADR 007 section 3.5).
     * Comparing this with the capture frame's sensor region is how a shared field of view is proven
     * rather than assumed.
     */
    val analysisCropInSensor: RectD = analysisSpace.cropInSensor()

    /** True when the sensor-to-buffer transform reflects (negative determinant). */
    val sensorToBufferHasReflection: Boolean = analysis.sensorToBuffer.determinant < 0.0

    fun analysisToNormalized(point: Point2): Point2 = analysisSpace.toNormalized(point)

    fun normalizedToAnalysis(point: Point2): Point2 = analysisSpace.fromNormalized(point)

    fun fullResToNormalized(point: Point2): Point2 = fullResSpace.toNormalized(point)

    fun normalizedToFullRes(point: Point2): Point2 = fullResSpace.fromNormalized(point)

    fun normalizedToView(point: Point2): Point2 = Point2(
        point.x * scaledWidth - offsetX,
        point.y * scaledHeight - offsetY,
    )

    fun viewToNormalized(point: Point2): Point2 = Point2(
        (point.x + offsetX) / scaledWidth,
        (point.y + offsetY) / scaledHeight,
    )

    /**
     * Analysis pixel to full-resolution pixel the way CameraX documents cross-use-case mapping
     * (ADR 007 section 3.5): through sensor pixels via the two `sensorToBuffer` matrices. Used by
     * the tests to prove the analytic chain and the matrix chain agree; production code uses
     * [analysisToFullRes].
     */
    fun analysisToFullResViaSensor(point: Point2): Point2 {
        val sensor = analysis.sensorToBuffer.inverse().map(point)
        val captureBuffer = fullRes.sensorToBuffer.map(sensor)
        return fullResSpace.fromNormalized(fullResSpace.toNormalized(captureBuffer))
    }
}
