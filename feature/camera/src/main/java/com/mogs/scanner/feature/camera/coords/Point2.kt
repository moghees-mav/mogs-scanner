package com.mogs.scanner.feature.camera.coords

/**
 * A point in any of the mapper's spaces (analysis pixels, view pixels, full-resolution pixels or
 * display-normalized [0,1]). Doubles because the mapper composes several affine steps and rounding
 * at an intermediate step would show up as overlay drift (ADR 007 section 3).
 */
data class Point2(val x: Double, val y: Double)
