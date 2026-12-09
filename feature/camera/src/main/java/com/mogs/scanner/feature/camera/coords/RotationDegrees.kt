package com.mogs.scanner.feature.camera.coords

/**
 * The clockwise rotations this pipeline supports, named once.
 *
 * The four values come from two places that must agree: the EXIF orientation tag (`ExifOrientation`)
 * and `ImageInfo.rotationDegrees` (spec 2.4, ADR 007 section 3.2). Before this type existed the same
 * `0`/`90`/`180`/`270` literals were repeated in the frame validation, the upright-size rule and the
 * mapper's forward and inverse rotation `when` branches; naming them is what keeps "upright" from
 * meaning two different things (ADR 007 amendment 6).
 */
object RotationDegrees {
    /** No rotation: the buffer is already upright. */
    const val NONE = 0

    /** A quarter turn clockwise, the usual portrait capture of a landscape sensor. */
    const val QUARTER_TURN = 90

    /** A half turn: upside down. */
    const val HALF_TURN = 180

    /** Three quarters of a turn clockwise, the other orientation that exchanges the edges. */
    const val THREE_QUARTER_TURN = 270

    /** The four values a `FrameSpec` accepts; anything else is a programming error. */
    val SUPPORTED: Set<Int> = setOf(NONE, QUARTER_TURN, HALF_TURN, THREE_QUARTER_TURN)

    /** True for the rotations that exchange width and height ([QUARTER_TURN], [THREE_QUARTER_TURN]). */
    fun swapsDimensions(degrees: Int): Boolean =
        degrees == QUARTER_TURN || degrees == THREE_QUARTER_TURN
}
