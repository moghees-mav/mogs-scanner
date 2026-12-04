package com.mogs.scanner.feature.camera.coords

import kotlin.math.abs

/**
 * Row-major 3x3 matrix for homographies between the mapper's spaces.
 *
 * A full 3x3 (rather than a 2x3 affine form) because `ImageInfo.sensorToBufferTransformMatrix` is
 * an [android.graphics.Matrix], which may carry a perspective row, and because keeping the same
 * type for every step makes the composition order obvious (ADR 007 section 3.5).
 */
class Mat3 private constructor(private val values: DoubleArray) {

    init {
        require(values.size == 9) { "a 3x3 matrix needs 9 values, got ${values.size}" }
    }

    /** Applies this matrix to [point], dividing by the homogeneous coordinate. */
    fun map(point: Point2): Point2 {
        val w = values[6] * point.x + values[7] * point.y + values[8]
        require(abs(w) > 1e-12) { "point maps to infinity: homogeneous weight $w" }
        return Point2(
            (values[0] * point.x + values[1] * point.y + values[2]) / w,
            (values[3] * point.x + values[4] * point.y + values[5]) / w,
        )
    }

    /** Row-major composition: `this * other`, i.e. [other] is applied first. */
    fun times(other: Mat3): Mat3 {
        val a = values
        val b = other.values
        val out = DoubleArray(9)
        for (row in 0..2) {
            for (col in 0..2) {
                out[row * 3 + col] =
                    a[row * 3] * b[col] + a[row * 3 + 1] * b[3 + col] + a[row * 3 + 2] * b[6 + col]
            }
        }
        return Mat3(out)
    }

    fun inverse(): Mat3 {
        val m = values
        val c00 = m[4] * m[8] - m[5] * m[7]
        val c01 = m[5] * m[6] - m[3] * m[8]
        val c02 = m[3] * m[7] - m[4] * m[6]
        val det = m[0] * c00 + m[1] * c01 + m[2] * c02
        require(abs(det) > 1e-12) { "matrix is singular (determinant $det) and cannot be inverted" }
        val inv = DoubleArray(9)
        inv[0] = c00 / det
        inv[1] = (m[2] * m[7] - m[1] * m[8]) / det
        inv[2] = (m[1] * m[5] - m[2] * m[4]) / det
        inv[3] = c01 / det
        inv[4] = (m[0] * m[8] - m[2] * m[6]) / det
        inv[5] = (m[2] * m[3] - m[0] * m[5]) / det
        inv[6] = c02 / det
        inv[7] = (m[1] * m[6] - m[0] * m[7]) / det
        inv[8] = (m[0] * m[4] - m[1] * m[3]) / det
        return Mat3(inv)
    }

    val determinant: Double
        get() = values[0] * (values[4] * values[8] - values[5] * values[7]) -
            values[1] * (values[3] * values[8] - values[5] * values[6]) +
            values[2] * (values[3] * values[7] - values[4] * values[6])

    fun toRowMajor(): DoubleArray = values.copyOf()

    override fun toString(): String = "Mat3(${values.joinToString()})"

    companion object {
        fun identity(): Mat3 = Mat3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))

        fun scale(sx: Double, sy: Double): Mat3 = Mat3(doubleArrayOf(sx, 0.0, 0.0, 0.0, sy, 0.0, 0.0, 0.0, 1.0))

        fun translation(tx: Double, ty: Double): Mat3 =
            Mat3(doubleArrayOf(1.0, 0.0, tx, 0.0, 1.0, ty, 0.0, 0.0, 1.0))

        fun of(values: DoubleArray): Mat3 = Mat3(values.copyOf())
    }
}
