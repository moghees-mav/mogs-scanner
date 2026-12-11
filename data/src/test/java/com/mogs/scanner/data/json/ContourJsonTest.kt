package com.mogs.scanner.data.json

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-06 contour-JSON tests, written before the codec was relied on by the repository. They cover
 * the default contour, the write/read round trip, corruption fallback and validation.
 */
class ContourJsonTest {

    @Test
    fun defaultContourIsAnEightPercentInsetWithFiveEvenlySpacedPointsPerEdge() {
        val contour = ContourJson.default()

        assertEquals(5, contour.top.size)
        assertEquals(5, contour.bottom.size)
        assertNull(contour.left)
        assertNull(contour.right)

        val top = contour.top
        assertEquals(0.08f, top.first().x, TOLERANCE)
        assertEquals(0.08f, top.first().y, TOLERANCE)
        assertEquals(0.92f, top.last().x, TOLERANCE)
        assertEquals(0.08f, top.last().y, TOLERANCE)
        assertEvenlySpaced(top.map { it.x })

        val bottom = contour.bottom
        assertEquals(0.08f, bottom.first().x, TOLERANCE)
        assertEquals(0.92f, bottom.first().y, TOLERANCE)
        assertEquals(0.92f, bottom.last().y, TOLERANCE)
        assertEvenlySpaced(bottom.map { it.x })
    }

    @Test
    fun roundTripPreservesEveryCoordinate() {
        val original = ContourDto(
            top = listOf(
                ContourPointDto(0.1f, 0.2f),
                ContourPointDto(0.35f, 0.21f),
                ContourPointDto(0.6f, 0.22f),
                ContourPointDto(0.9f, 0.2f),
            ),
            bottom = listOf(
                ContourPointDto(0.12f, 0.8f),
                ContourPointDto(0.4f, 0.79f),
                ContourPointDto(0.65f, 0.78f),
                ContourPointDto(0.88f, 0.8f),
            ),
            left = listOf(ContourPointDto(0.1f, 0.2f), ContourPointDto(0.11f, 0.5f)),
            right = listOf(ContourPointDto(0.9f, 0.2f), ContourPointDto(0.88f, 0.5f)),
        )

        val encoded = ContourJson.encode(original)
        val decoded = ContourJson.decode(encoded)

        assertFalse(decoded.needsReview)
        assertEquals(original, decoded.contour)
    }

    @Test
    fun encodingIsDeterministic() {
        val first = ContourJson.encode(ContourJson.default())
        val second = ContourJson.encode(ContourJson.default())

        assertEquals(first, second)
        assertTrue(first.contains("\"top\""))
        assertTrue(first.contains("\"version\":1"))
    }

    @Test
    fun decodeFallsBackToTheDefaultForEveryKindOfCorruption() {
        val default = ContourJson.default()
        val corruptInputs = listOf(
            null,
            "",
            "   ",
            "not json at all",
            "{}",
            """{"version":1,"top":[],"bottom":[]}""",
            validJsonWithTopCount(3),
            validJsonWithX(1.5f),
            validJsonWithInterp("UNKNOWN"),
            validJsonWithVersion(2),
            "x".repeat(MAX_JSON_CHARS + 1),
        )

        corruptInputs.forEach { input ->
            val decoded = ContourJson.decode(input)
            assertTrue("expected a review flag for: ${input?.take(24)}", decoded.needsReview)
            assertEquals(default, decoded.contour)
        }
    }

    @Test
    fun unknownJsonFieldsAreIgnored() {
        val valid = ContourJson.encode(ContourJson.default())
        val withExtra = valid.replaceFirst("{", """{"futureField":{"nested":true},""")

        val decoded = ContourJson.decode(withExtra)

        assertFalse(decoded.needsReview)
        assertEquals(ContourJson.default(), decoded.contour)
    }

    @Test
    fun fourPointsPerEdgeIsAccepted() {
        val fourPoints = ContourDto(
            top = listOf(
                ContourPointDto(0f, 0f),
                ContourPointDto(0.3f, 0f),
                ContourPointDto(0.7f, 0f),
                ContourPointDto(1f, 0f),
            ),
            bottom = listOf(
                ContourPointDto(0f, 1f),
                ContourPointDto(0.3f, 1f),
                ContourPointDto(0.7f, 1f),
                ContourPointDto(1f, 1f),
            ),
        )

        assertTrue(ContourJson.isValid(fourPoints))
        val decoded = ContourJson.decode(ContourJson.encode(fourPoints))
        assertFalse(decoded.needsReview)
        assertEquals(fourPoints, decoded.contour)
    }

    @Test
    fun acceptsEditorPointsSlightlyOutsideTheImage() {
        val outside = ContourJson.default().copy(
            top = ContourJson.default().top.map { ContourPointDto(-0.10f, it.y) },
        )
        assertTrue(ContourJson.isValid(outside))
        assertFalse(ContourJson.decode(ContourJson.encode(outside)).needsReview)
    }

    @Test
    fun acceptsAtMostSixtyFourPointsPerEdge() {
        val xs = (0 until 64).map { 0.05f + 0.9f * it / 63f }
        val edge = xs.map { ContourPointDto(it, 0.1f) }
        val atLimit = ContourDto(top = edge, bottom = ContourJson.default().bottom)
        assertTrue(ContourJson.isValid(atLimit))

        val overLimit = ContourDto(
            top = edge + ContourPointDto(0.99f, 0.1f),
            bottom = ContourJson.default().bottom,
        )
        assertFalse(ContourJson.isValid(overLimit))
        assertTrue(runCatching { ContourJson.encode(overLimit) }.isFailure)
    }

    @Test
    fun encodeRejectsInvalidContours() {
        val tooFewPoints = ContourDto(
            top = listOf(ContourPointDto(0f, 0f)),
            bottom = ContourJson.default().bottom,
        )
        val outsideRange = ContourJson.default().copy(top = ContourJson.default().top.map {
            ContourPointDto(-0.11f, it.y)
        })
        val nonFinite = ContourJson.default().copy(top = ContourJson.default().top.map {
            ContourPointDto(Float.NaN, it.y)
        })

        listOf(tooFewPoints, outsideRange, nonFinite).forEach { invalid ->
            val failed = runCatching { ContourJson.encode(invalid) }.isFailure
            assertTrue("expected encode to reject $invalid", failed)
        }
    }

    private fun validJsonWithTopCount(count: Int): String {
        val points = (0 until count).joinToString(",") { index ->
            """{"x":${index.toFloat() / count},"y":0.1}"""
        }
        return """{"version":1,"top":[$points],"bottom":[$points]}"""
    }

    private fun validJsonWithX(x: Float): String {
        val points = """{"x":$x,"y":0.1},{"x":0.2,"y":0.1},{"x":0.3,"y":0.1},{"x":0.4,"y":0.1}"""
        return """{"version":1,"top":[$points],"bottom":[$points]}"""
    }

    private fun validJsonWithInterp(interp: String): String {
        val valid = ContourJson.encode(ContourJson.default())
        return valid.replace(ContourJson.INTERP_CENTRIPETAL_CATMULL_ROM, interp)
    }

    private fun validJsonWithVersion(version: Int): String {
        val valid = ContourJson.encode(ContourJson.default())
        return valid.replace("\"version\":1", "\"version\":$version")
    }

    private fun assertEvenlySpaced(values: List<Float>) {
        val steps = values.zipWithNext { left, right -> right - left }
        steps.forEach { assertEquals(steps.first(), it, TOLERANCE) }
    }

    private companion object {
        const val TOLERANCE = 1e-5f
        const val MAX_JSON_CHARS = 256 * 1024
    }
}
