package com.mogs.scanner.feature.editor.model

import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundaryCurveTest {
    private val points = listOf(
        EditorPoint(0.1, 0.2),
        EditorPoint(0.3, 0.16),
        EditorPoint(0.5, 0.24),
        EditorPoint(0.7, 0.18),
        EditorPoint(0.9, 0.2),
    )

    @Test
    fun endpointsAreInterpolatedHandles() {
        val curve = BoundaryCurve(points)
        val first = curve.eval(0.0)
        val last = curve.eval(1.0)
        assertEquals(points.first().x, first.x, 1e-12)
        assertEquals(points.last().x, last.x, 1e-12)
        assertEquals(points.first().y, first.y, 1e-12)
        assertEquals(points.last().y, last.y, 1e-12)
    }

    @Test
    fun arcLengthSamplesAreUniformWithinOnePercent() {
        val curve = BoundaryCurve(points)
        val samples = curve.sample(129)
        val steps = samples.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }
        val mean = steps.average()
        val cv = Math.sqrt(steps.sumOf { (it - mean) * (it - mean) } / steps.size) / mean
        assertTrue("spacing CV was $cv", cv < 0.01)
    }

    @Test
    fun evaluationClampsOutsideTheCurve() {
        val curve = BoundaryCurve(points)
        assertEquals(curve.eval(0.0), curve.eval(-1.0))
        assertEquals(curve.eval(1.0), curve.eval(2.0))
    }

    @Test
    fun samplingCountIncludesBothEndpoints() {
        val samples = BoundaryCurve(points).sample(64)
        assertEquals(64, samples.size)
        assertEquals(points.first().x, samples.first().x, 1e-12)
        assertEquals(points.first().y, samples.first().y, 1e-12)
        assertEquals(points.last().x, samples.last().x, 1e-12)
        assertEquals(points.last().y, samples.last().y, 1e-12)
    }
}
