package com.mogs.scanner.core.model

import android.graphics.PointF

/** Interpolation used for the contour edge splines (spec 3.1). */
enum class Interp {
    CENTRIPETAL_CATMULL_ROM,
}

/**
 * Page contour in normalized [0,1] coordinates relative to the EXIF-corrected original.
 *
 * [top] and [bottom] run left to right; [left]/[right] run top to bottom and are optional
 * interior side points. Corner points are shared between the touching edges: `top[0]` and
 * `left[0]` are the same physical corner.
 *
 * The minimum of four points per top/bottom edge is enforced here, in the data model, as spec
 * 3.1 requires. The native dewarp validates it again so JNI callers cannot bypass it.
 */
data class PageContour(
    val top: List<PointF>,
    val bottom: List<PointF>,
    val left: List<PointF>? = null,
    val right: List<PointF>? = null,
    val interp: Interp = Interp.CENTRIPETAL_CATMULL_ROM,
) {
    init {
        require(top.size >= MIN_EDGE_POINTS) {
            "top: needs at least $MIN_EDGE_POINTS points, got ${top.size}"
        }
        require(bottom.size >= MIN_EDGE_POINTS) {
            "bottom: needs at least $MIN_EDGE_POINTS points, got ${bottom.size}"
        }
        left?.let { require(it.size >= MIN_SIDE_POINTS) { "left: needs at least $MIN_SIDE_POINTS points" } }
        right?.let { require(it.size >= MIN_SIDE_POINTS) { "right: needs at least $MIN_SIDE_POINTS points" } }
    }

    private companion object {
        const val MIN_EDGE_POINTS = 4
        const val MIN_SIDE_POINTS = 2
    }
}
