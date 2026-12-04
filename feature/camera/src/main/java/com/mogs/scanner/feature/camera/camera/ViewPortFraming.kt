package com.mogs.scanner.feature.camera.camera

import com.mogs.scanner.feature.camera.coords.SizePx
import kotlin.math.abs

/**
 * The one shared `ViewPort`'s aspect ratio, expressed **relative to the display rotation** so an
 * upright phone produces an upright frame (ADR 007 amendment, section 6).
 *
 * The aspect alone is ambiguous: `ViewPort` reads it in the display frame, so the same 4:3 means a
 * landscape upright frame at display rotation 0 and a landscape upright frame at rotation 90, but
 * the crop it produces in the sensor buffer differs. This type therefore carries the display
 * rotation with the aspect, and every "is the frame portrait?" question in the debug overlay and in
 * the instrumented tests is answered here instead of by hand.
 *
 * Deliberately Android-free (plain ints, no `android.util.Rational`) so the framing rules are
 * JVM-tested; `Surface.ROTATION_*` values are the same integers as [DisplayRotation].
 *
 * @param aspectWidth the `ViewPort` width, in the display frame.
 * @param aspectHeight the `ViewPort` height, in the display frame.
 * @param displayRotation the target/display rotation: one of [DisplayRotation].
 */
data class ViewPortFraming(
    val aspectWidth: Int,
    val aspectHeight: Int,
    val displayRotation: Int,
) {
    init {
        require(aspectWidth > 0 && aspectHeight > 0) {
            "viewport aspect must be positive, was $aspectWidth:$aspectHeight"
        }
        require(displayRotation in DisplayRotation.ALL) {
            "display rotation must be 0..3 (Surface.ROTATION_*), was $displayRotation"
        }
    }

    /** True when the upright frame is taller than it is wide (portrait display). */
    val isPortrait: Boolean get() = aspectHeight > aspectWidth

    /** The display rotation in degrees, for messages and for humans reading the debug overlay. */
    val displayRotationDegrees: Int
        get() = when (displayRotation) {
            DisplayRotation.ROTATION_0 -> 0
            DisplayRotation.ROTATION_90 -> 90
            DisplayRotation.ROTATION_180 -> 180
            else -> 270
        }

    /**
     * One pixel of integer rounding on each dimension, expressed in the units of
     * `width * aspectHeight - height * aspectWidth`: a rounded crop of an exact
     * `aspectWidth:aspectHeight` frame can be off by one pixel in width and one in height, i.e.
     * `aspectHeight + aspectWidth` units. No more than that is allowed.
     */
    val roundingTolerance: Int get() = aspectWidth + aspectHeight

    /** True when [upright]'s height/width orientation matches the display's. */
    fun matchesOrientation(upright: SizePx): Boolean =
        if (isPortrait) upright.height > upright.width else upright.width > upright.height

    /** True when [upright] is [aspectWidth]:[aspectHeight] within [roundingTolerance] units. */
    fun matchesAspect(upright: SizePx): Boolean =
        abs(upright.width * aspectHeight - upright.height * aspectWidth) <= roundingTolerance

    /** True when [upright] both follows the display orientation and has the viewport aspect. */
    fun matches(upright: SizePx): Boolean =
        matchesOrientation(upright) && matchesAspect(upright)

    fun describe(): String =
        "viewport $aspectWidth:$aspectHeight at display rotation $displayRotationDegrees " +
            "(${if (isPortrait) "portrait" else "landscape"} frame)"

    /**
     * One use case's upright crop next to what the viewport promises, with a verdict word that is
     * visible on screen in debug builds: a framing bug must not need a logcat read to notice.
     */
    fun describeUpright(useCase: String, upright: SizePx): String {
        val observed = if (upright.height > upright.width) "portrait" else "landscape"
        val verdict = if (matches(upright)) "matches" else "MISMATCH"
        return "$useCase upright crop ${upright.width}x${upright.height} " +
            "($observed; expected $aspectWidth:$aspectHeight ${if (isPortrait) "portrait" else "landscape"}: " +
            "$verdict)"
    }

    companion object {
        /** Portrait-display aspect, width:height. */
        const val PORTRAIT_WIDTH = 3
        const val PORTRAIT_HEIGHT = 4

        /** Landscape-display aspect, width:height. */
        const val LANDSCAPE_WIDTH = 4
        const val LANDSCAPE_HEIGHT = 3

        /**
         * The viewport aspect for a display rotation: portrait (0, 180) is 3:4, landscape (90, 270)
         * is 4:3. Because the sensor buffer stays 4:3, this makes the crop the full sensor frame in
         * both orientations and only changes how it is presented (ADR 007 amendment 6.3).
         */
        fun forDisplayRotation(displayRotation: Int): ViewPortFraming = when (displayRotation) {
            DisplayRotation.ROTATION_0,
            DisplayRotation.ROTATION_180,
            -> ViewPortFraming(PORTRAIT_WIDTH, PORTRAIT_HEIGHT, displayRotation)

            DisplayRotation.ROTATION_90,
            DisplayRotation.ROTATION_270,
            -> ViewPortFraming(LANDSCAPE_WIDTH, LANDSCAPE_HEIGHT, displayRotation)

            else -> throw IllegalArgumentException(
                "display rotation must be 0..3 (Surface.ROTATION_*), was $displayRotation",
            )
        }
    }
}

/**
 * Display-rotation values, identical to `android.view.Surface.ROTATION_*`, declared here so the
 * framing logic stays JVM-testable (AGENT_RULES: `CoordinateMapper`-class geometry is unit-tested).
 */
object DisplayRotation {
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3

    val ALL = ROTATION_0..ROTATION_270
}
