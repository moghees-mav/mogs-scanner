package com.mogs.scanner.feature.camera.coords

import kotlin.math.abs

/**
 * Row-major 3x3 matrix for homographies between the mapper's spaces.
 *
 * A full 3x3 (rather than a 2x3 affine form) because `ImageInfo.sensorToBufferTransformMatrix` is
 * an [android.graphics.Matrix], which may carry a perspective row, and because keeping the same
 * type for every step makes the composition order obvious (ADR 007 section 3.5).
 *
 * The element indices are named (`M00`..`M22`) rather than spelled as array offsets, so every
 * expression below reads as the matrix algebra it is: `M<row><column>` at `row * COLUMNS + column`.
 */
class Mat3 private constructor(private val values: DoubleArray) {

    init {
        require(values.size == ELEMENT_COUNT) {
            "a 3x3 matrix needs $ELEMENT_COUNT values, got ${values.size}"
        }
    }

    /** Applies this matrix to [point], dividing by the homogeneous coordinate. */
    fun map(point: Point2): Point2 {
        val w = values[M20] * point.x + values[M21] * point.y + values[M22]
        require(abs(w) > SINGULAR_EPSILON) { "point maps to infinity: homogeneous weight $w" }
        return Point2(
            (values[M00] * point.x + values[M01] * point.y + values[M02]) / w,
            (values[M10] * point.x + values[M11] * point.y + values[M12]) / w,
        )
    }

    /** Row-major composition: `this * other`, i.e. [other] is applied first. */
    fun times(other: Mat3): Mat3 {
        val a = values
        val b = other.values
        val out = DoubleArray(ELEMENT_COUNT)
        for (row in 0 until ROWS) {
            for (col in 0 until COLUMNS) {
                val base = row * COLUMNS
                out[base + col] =
                    a[base] * b[col] +
                        a[base + 1] * b[COLUMNS + col] +
                        a[base + 2] * b[2 * COLUMNS + col]
            }
        }
        return Mat3(out)
    }

    fun inverse(): Mat3 {
        val m = values
        val c00 = m[M11] * m[M22] - m[M12] * m[M21]
        val c01 = m[M12] * m[M20] - m[M10] * m[M22]
        val c02 = m[M10] * m[M21] - m[M11] * m[M20]
        val det = m[M00] * c00 + m[M01] * c01 + m[M02] * c02
        require(abs(det) > SINGULAR_EPSILON) {
            "matrix is singular (determinant $det) and cannot be inverted"
        }
        val inv = DoubleArray(ELEMENT_COUNT)
        inv[M00] = c00 / det
        inv[M01] = (m[M02] * m[M21] - m[M01] * m[M22]) / det
        inv[M02] = (m[M01] * m[M12] - m[M02] * m[M11]) / det
        inv[M10] = c01 / det
        inv[M11] = (m[M00] * m[M22] - m[M02] * m[M20]) / det
        inv[M12] = (m[M02] * m[M10] - m[M00] * m[M12]) / det
        inv[M20] = c02 / det
        inv[M21] = (m[M01] * m[M20] - m[M00] * m[M21]) / det
        inv[M22] = (m[M00] * m[M11] - m[M01] * m[M10]) / det
        return Mat3(inv)
    }

    val determinant: Double
        get() = values[M00] * (values[M11] * values[M22] - values[M12] * values[M21]) -
            values[M01] * (values[M10] * values[M22] - values[M12] * values[M20]) +
            values[M02] * (values[M10] * values[M21] - values[M11] * values[M20])

    fun toRowMajor(): DoubleArray = values.copyOf()

    override fun toString(): String = "Mat3(${values.joinToString()})"

    companion object {
        private const val ROWS = 3
        private const val COLUMNS = 3
        private const val ELEMENT_COUNT = ROWS * COLUMNS

        /** Below this a homogeneous weight or a determinant is treated as zero. */
        private const val SINGULAR_EPSILON = 1e-12

        // Row-major element indices: M<row><column>.
        private const val M00 = 0
        private const val M01 = 1
        private const val M02 = 2
        private const val M10 = 3
        private const val M11 = 4
        private const val M12 = 5
        private const val M20 = 6
        private const val M21 = 7
        private const val M22 = 8

        fun identity(): Mat3 = Mat3(
            doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0),
        )

        fun scale(sx: Double, sy: Double): Mat3 = Mat3(
            doubleArrayOf(sx, 0.0, 0.0, 0.0, sy, 0.0, 0.0, 0.0, 1.0),
        )

        fun translation(tx: Double, ty: Double): Mat3 = Mat3(
            doubleArrayOf(1.0, 0.0, tx, 0.0, 1.0, ty, 0.0, 0.0, 1.0),
        )

        fun of(values: DoubleArray): Mat3 = Mat3(values.copyOf())
    }
}
