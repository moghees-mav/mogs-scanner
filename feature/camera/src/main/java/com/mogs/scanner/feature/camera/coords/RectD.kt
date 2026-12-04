package com.mogs.scanner.feature.camera.coords

/**
 * A rectangle in pixel space, edges exclusive. Analogous to [android.graphics.RectF] but without
 * the Android dependency, so the mapper can be unit-tested on the JVM (ADR 007 section 3).
 */
data class RectD(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    init {
        require(right > left) { "empty width: left=$left right=$right" }
        require(bottom > top) { "empty height: top=$top bottom=$bottom" }
    }

    val width: Double get() = right - left
    val height: Double get() = bottom - top
}
