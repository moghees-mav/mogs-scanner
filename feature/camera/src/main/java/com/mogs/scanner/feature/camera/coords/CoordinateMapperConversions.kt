package com.mogs.scanner.feature.camera.coords

/**
 * The cross-space shortcuts on top of [CoordinateMapper]'s base conversions.
 *
 * Each one is a single composition of two public conversions, so it adds no state and no geometry of
 * its own; keeping them out of the class keeps the mapper below the size where a reader has to hold
 * three spaces and ten combinations in their head at once. Same package, same call sites:
 * `mapper.analysisToView(point)` still reads exactly as before.
 */

fun CoordinateMapper.analysisToFullRes(point: Point2): Point2 =
    normalizedToFullRes(analysisToNormalized(point))

fun CoordinateMapper.fullResToAnalysis(point: Point2): Point2 =
    normalizedToAnalysis(fullResToNormalized(point))

fun CoordinateMapper.analysisToView(point: Point2): Point2 =
    normalizedToView(analysisToNormalized(point))

fun CoordinateMapper.viewToAnalysis(point: Point2): Point2 =
    normalizedToAnalysis(viewToNormalized(point))

fun CoordinateMapper.fullResToView(point: Point2): Point2 =
    normalizedToView(fullResToNormalized(point))

fun CoordinateMapper.viewToFullRes(point: Point2): Point2 =
    normalizedToFullRes(viewToNormalized(point))
