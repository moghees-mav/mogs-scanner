package com.mogs.scanner.feature.editor.model

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** A normalized contour point. Deliberately not `android.graphics.PointF`: editor core is JVM. */
data class EditorPoint(val x: Double, val y: Double)

/** Editable top/bottom contour, normalized over the EXIF-corrected original (ADR 007). */
data class EditorContour(
    val top: List<EditorPoint>,
    val bottom: List<EditorPoint>,
) {
    init {
        require(top.size >= ContourEditor.MIN_POINTS) { "top needs >= ${ContourEditor.MIN_POINTS} points" }
        require(bottom.size >= ContourEditor.MIN_POINTS) {
            "bottom needs >= ${ContourEditor.MIN_POINTS} points"
        }
        require(top.size <= ContourEditor.MAX_POINTS) { "top exceeds ${ContourEditor.MAX_POINTS} points" }
        require(bottom.size <= ContourEditor.MAX_POINTS) {
            "bottom exceeds ${ContourEditor.MAX_POINTS} points"
        }
    }

    fun edge(edge: EditorEdge): List<EditorPoint> = if (edge == EditorEdge.TOP) top else bottom
}

/** Which top/bottom curve a handle or insertion belongs to. */
enum class EditorEdge { TOP, BOTTOM }

/** Identity of one handle, used by the UI and undo/selection. */
data class EditorHandle(val edge: EditorEdge, val index: Int)

/** A pure-Kotlin transform between normalized image space and viewport pixels. */
class EditorTransform(
    val viewportWidth: Float,
    val viewportHeight: Float,
    val imageAspect: Float,
    val zoom: Float = MIN_ZOOM,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    init {
        require(viewportWidth > 0f && viewportHeight > 0f) { "viewport must be positive" }
        require(imageAspect > 0f) { "image aspect must be positive" }
        require(zoom in MIN_ZOOM..MAX_ZOOM) { "zoom must be in [$MIN_ZOOM, $MAX_ZOOM]" }
    }

    /** The fitted, unzoomed image rectangle in screen pixels. */
    val fitWidth: Float
    val fitHeight: Float
    val fitLeft: Float
    val fitTop: Float

    init {
        val viewportAspect = viewportWidth / viewportHeight
        if (imageAspect > viewportAspect) {
            fitWidth = viewportWidth
            fitHeight = viewportWidth / imageAspect
        } else {
            fitHeight = viewportHeight
            fitWidth = viewportHeight * imageAspect
        }
        fitLeft = (viewportWidth - fitWidth) / 2f
        fitTop = (viewportHeight - fitHeight) / 2f
    }

    val contentWidth: Float get() = fitWidth * zoom
    val contentHeight: Float get() = fitHeight * zoom
    val maxPanX: Float get() = max(0f, (contentWidth - viewportWidth) / 2f)
    val maxPanY: Float get() = max(0f, (contentHeight - viewportHeight) / 2f)

    /** Clamped pan, so the content cannot be dragged completely off-screen. */
    fun withPan(newPanX: Float, newPanY: Float): EditorTransform =
        copy(panX = newPanX.coerceIn(-maxPanX, maxPanX), panY = newPanY.coerceIn(-maxPanY, maxPanY))

    /** Zoom about a screen-space focal point, keeping that image point under the finger. */
    fun withZoom(newZoom: Float, focusX: Float, focusY: Float): EditorTransform {
        val clamped = newZoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val before = screenToImage(focusX, focusY)
        val zoomed = copy(zoom = clamped, panX = 0f, panY = 0f)
        val after = zoomed.imageToScreen(before.x, before.y)
        return zoomed.withPan(
            newPanX = focusX - after.x,
            newPanY = focusY - after.y,
        )
    }

    fun withPanBy(deltaX: Float, deltaY: Float): EditorTransform =
        withPan(panX + deltaX, panY + deltaY)

    fun zoomToFit(): EditorTransform = EditorTransform(viewportWidth, viewportHeight, imageAspect)

    /** Normalized image point to screen pixels. Accepts points outside [0,1] (editor -10%/+110%). */
    fun imageToScreen(normalizedX: Double, normalizedY: Double): ScreenPoint {
        val x = fitLeft + panX + (normalizedX.toFloat() * contentWidth)
        val y = fitTop + panY + (normalizedY.toFloat() * contentHeight)
        return ScreenPoint(x, y)
    }

    /** Screen pixels to normalized image coordinates. */
    fun screenToImage(screenX: Float, screenY: Float): EditorPoint {
        val x = (screenX - fitLeft - panX) / contentWidth
        val y = (screenY - fitTop - panY) / contentHeight
        return EditorPoint(x.toDouble(), y.toDouble())
    }

    private fun copy(
        zoom: Float = this.zoom,
        panX: Float = this.panX,
        panY: Float = this.panY,
    ): EditorTransform = EditorTransform(viewportWidth, viewportHeight, imageAspect, zoom, panX, panY)

    companion object {
        const val MIN_ZOOM: Float = 1f
        const val MAX_ZOOM: Float = 8f
    }
}

data class ScreenPoint(val x: Float, val y: Float)

/**
 * Centripetal Catmull-Rom boundary curve with the exact ADR 005 construction: phantom endpoints,
 * alpha = 0.5 knots, Barry-Goldman evaluation, dense cumulative chord lengths, and the native
 * linear inverse table. Used by the editor overlay and checked against the native sampler by an
 * instrumented parity test.
 */
class BoundaryCurve(private val points: List<EditorPoint>) {
    init {
        require(points.size >= ContourEditor.MIN_POINTS) { "a boundary needs >= 4 points" }
    }

    private val padded: List<EditorPoint>
    private val knots: List<DoubleArray>
    private val xi: DoubleArray
    private val lengths: DoubleArray
    val length: Double

    init {
        val n = points.size
        val first = points[0]
        val second = points[1]
        val last = points[n - 1]
        val beforeLast = points[n - 2]
        padded = buildList {
            add(EditorPoint(2 * first.x - second.x, 2 * first.y - second.y))
            addAll(points)
            add(EditorPoint(2 * last.x - beforeLast.x, 2 * last.y - beforeLast.y))
        }
        knots = (0 until n - 1).map { index ->
            val t0 = 0.0
            val t1 = t0 + knotChord(padded[index], padded[index + 1])
            val t2 = t1 + knotChord(padded[index + 1], padded[index + 2])
            val t3 = t2 + knotChord(padded[index + 2], padded[index + 3])
            doubleArrayOf(t0, t1, t2, t3)
        }
        val samples = ARC_SAMPLES_PER_SEGMENT * (n - 1) + 1
        xi = DoubleArray(samples) { it.toDouble() / (samples - 1) }
        lengths = DoubleArray(samples)
        var previous = evalParam(xi[0])
        for (index in 1 until samples) {
            val current = evalParam(xi[index])
            lengths[index] = lengths[index - 1] + distance(previous, current)
            previous = current
        }
        length = lengths.last()
        require(length > MIN_CURVE_LENGTH) { "boundary has zero length" }
    }

    /** Arc-length parameterized sample at [u] in [0,1]. */
    fun eval(u: Double): EditorPoint {
        val clamped = u.coerceIn(0.0, 1.0)
        val lambda = clamped * length
        val upper = upperBound(lengths, lambda)
        val index = (upper - 1).coerceIn(0, lengths.size - 2)
        val span = lengths[index + 1] - lengths[index]
        val fraction = if (span > 0.0) (lambda - lengths[index]) / span else 0.0
        val parameter = xi[index] + fraction * (xi[index + 1] - xi[index])
        return evalParam(parameter)
    }

    /** [count] uniform arc-length samples including both endpoints. */
    fun sample(count: Int): List<EditorPoint> {
        require(count >= 2) { "count must be >= 2" }
        return (0 until count).map { index -> eval(index.toDouble() / (count - 1)) }
    }

    /** Segment-uniform spline evaluation before arc-length reparameterization. */
    fun evalParam(xiValue: Double): EditorPoint {
        val n = points.size
        val scaled = xiValue.coerceIn(0.0, 1.0) * (n - 1)
        val segment = scaled.toInt().coerceIn(0, n - 2)
        val local = (scaled - segment).coerceIn(0.0, 1.0)
        val knot = knots[segment]
        val t0 = knot[0]
        val t1 = knot[1]
        val t2 = knot[2]
        val t3 = knot[3]
        val t = t1 + local * (t2 - t1)
        val p0 = padded[segment]
        val p1 = padded[segment + 1]
        val p2 = padded[segment + 2]
        val p3 = padded[segment + 3]
        val a1 = blend(p0, p1, t1 - t, t - t0, t1 - t0)
        val a2 = blend(p1, p2, t2 - t, t - t1, t2 - t1)
        val a3 = blend(p2, p3, t3 - t, t - t2, t3 - t2)
        val b1 = blend(a1, a2, t2 - t, t - t0, t2 - t0)
        val b2 = blend(a2, a3, t3 - t, t - t1, t3 - t1)
        return blend(b1, b2, t2 - t, t - t1, t2 - t1)
    }

    private fun blend(a: EditorPoint, b: EditorPoint, wa: Double, wb: Double, denominator: Double) =
        EditorPoint(
            (wa * a.x + wb * b.x) / denominator,
            (wa * a.y + wb * b.y) / denominator,
        )

    private fun knotChord(a: EditorPoint, b: EditorPoint): Double =
        max(distance(a, b), MIN_CURVE_LENGTH).pow(KNOT_POWER)

    private fun distance(a: EditorPoint, b: EditorPoint): Double = hypot(b.x - a.x, b.y - a.y)

    private fun upperBound(values: DoubleArray, target: Double): Int {
        var low = 0
        var high = values.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (values[mid] <= target) low = mid + 1 else high = mid
        }
        return low
    }

    private companion object {
        const val ARC_SAMPLES_PER_SEGMENT = 32
        const val MIN_CURVE_LENGTH = 1e-9
        const val KNOT_POWER = 0.5
    }
}

/** Screen-space distance from [point] to a sampled curve, used for edge taps. */
fun distanceToPolyline(point: ScreenPoint, polyline: List<ScreenPoint>): Float {
    var best = Float.MAX_VALUE
    for (index in 0 until polyline.size - 1) {
        best = min(best, distanceToSegment(point, polyline[index], polyline[index + 1]))
    }
    return best
}

private fun distanceToSegment(point: ScreenPoint, a: ScreenPoint, b: ScreenPoint): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared <= 0f) return hypot((point.x - a.x).toDouble(), (point.y - a.y).toDouble()).toFloat()
    val t = (((point.x - a.x) * dx + (point.y - a.y) * dy) / lengthSquared).coerceIn(0f, 1f)
    val x = a.x + t * dx
    val y = a.y + t * dy
    return sqrt((point.x - x) * (point.x - x) + (point.y - y) * (point.y - y))
}
