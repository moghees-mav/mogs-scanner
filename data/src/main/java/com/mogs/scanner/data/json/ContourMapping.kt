package com.mogs.scanner.data.json

import android.graphics.PointF
import com.mogs.scanner.core.model.Interp
import com.mogs.scanner.core.model.PageContour

/**
 * The only place `PageContour`'s `PointF` meets the pure JSON DTO (ADR 008 section 4.1).
 *
 * The DTO has already been validated by [ContourJson] on both the write and read paths; the
 * `PageContour` constructor re-checks its own minimum point counts as a second gate.
 */
fun ContourDto.toPageContour(): PageContour {
    require(ContourJson.isValid(this)) { "refusing to build a PageContour from an invalid contour" }
    return PageContour(
        top = top.map { PointF(it.x, it.y) },
        bottom = bottom.map { PointF(it.x, it.y) },
        left = left?.map { PointF(it.x, it.y) },
        right = right?.map { PointF(it.x, it.y) },
        interp = toInterp(interp),
    )
}

/** Encodes the validated model into the storage DTO. */
fun PageContour.toContourDto(): ContourDto = ContourDto(
    top = top.map { ContourPointDto(it.x, it.y) },
    bottom = bottom.map { ContourPointDto(it.x, it.y) },
    left = left?.map { ContourPointDto(it.x, it.y) },
    right = right?.map { ContourPointDto(it.x, it.y) },
    interp = interp.name,
)

private fun toInterp(name: String): Interp = when (name) {
    ContourJson.INTERP_CENTRIPETAL_CATMULL_ROM -> Interp.CENTRIPETAL_CATMULL_ROM
    else -> throw IllegalArgumentException("unsupported interpolation: $name")
}
