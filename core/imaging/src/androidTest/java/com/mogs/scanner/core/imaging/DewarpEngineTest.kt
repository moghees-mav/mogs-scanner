package com.mogs.scanner.core.imaging

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mogs.scanner.core.model.PageContour
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Instrumented tests for the T-04 dewarp: the required unit tests plus parity with the Python
 * reference fixtures (`tools/dewarp_ref/make_fixtures.py`).
 *
 * The fixtures are small committed test assets generated from the T-03 dataset, not `testdata/`.
 */
@RunWith(AndroidJUnit4::class)
class DewarpEngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val assets = instrumentation.context.assets
    private val cacheDir: File = instrumentation.targetContext.cacheDir

    // -- contour helpers ---------------------------------------------------------------------

    /** Page-like contour with bowed top and bottom edges, normalized. */
    private fun bowedContour(withStraightSides: Boolean = true): PageContour {
        val n = 9
        val top = (0 until n).map { index ->
            val t = index.toDouble() / (n - 1)
            PointF(
                (0.10 + 0.80 * t).toFloat(),
                (0.15 + 0.05 * kotlin.math.sin(Math.PI * t)).toFloat(),
            )
        }
        val bottom = (0 until n).map { index ->
            val t = index.toDouble() / (n - 1)
            PointF(
                (0.10 + 0.80 * t).toFloat(),
                (0.85 + 0.03 * kotlin.math.sin(Math.PI * t)).toFloat(),
            )
        }
        if (!withStraightSides) {
            return PageContour(top = top, bottom = bottom)
        }
        val left = listOf(top.first(), PointF(top.first().x, (top.first().y + bottom.first().y) / 2f), bottom.first())
        val right = listOf(top.last(), PointF(top.last().x, (top.last().y + bottom.last().y) / 2f), bottom.last())
        return PageContour(top = top, bottom = bottom, left = left, right = right)
    }

    private fun rectangleContour(
        width: Int,
        height: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ): PageContour {
        val xs = floatArrayOf(left, left + (right - left) / 3f, left + 2f * (right - left) / 3f, right)
        val topPoints = xs.map { PointF(it / width, top / height) }
        val bottomPoints = xs.map { PointF(it / width, bottom / height) }
        return PageContour(top = topPoints, bottom = bottomPoints)
    }

    // -- asset helpers -----------------------------------------------------------------------

    private fun readAsset(name: String): ByteArray = assets.open(name).use { it.readBytes() }

    private fun assetToFile(name: String, file: File) {
        file.outputStream().use { output -> assets.open(name).use { input -> input.copyTo(output) } }
    }

    private fun jsonPoints(array: JSONArray): List<PointF> = (0 until array.length()).map { index ->
        val pair = array.getJSONArray(index)
        PointF(pair.getDouble(0).toFloat(), pair.getDouble(1).toFloat())
    }

    private fun contourFromJson(json: JSONObject): PageContour {
        val contour = json.getJSONObject("contour")
        return PageContour(
            top = jsonPoints(contour.getJSONArray("top")),
            bottom = jsonPoints(contour.getJSONArray("bottom")),
            left = contour.optJSONArray("left")?.let(::jsonPoints),
            right = contour.optJSONArray("right")?.let(::jsonPoints),
        )
    }

    // -- required unit tests ----------------------------------------------------------------

    @Test
    fun boundaryArcLengthSpacingIsUniformWithinOnePercent() {
        DewarpEngine.create(bowedContour(), 800, 1000).use { session ->
            for (edge in ContourEdge.entries) {
                val values = session.sampleBoundary(edge, 129)
                val steps = DoubleArray(128) { index ->
                    hypot(
                        (values[2 * (index + 1)] - values[2 * index]).toDouble(),
                        (values[2 * (index + 1) + 1] - values[2 * index + 1]).toDouble(),
                    )
                }
                val mean = steps.average()
                val variance = steps.sumOf { (it - mean) * (it - mean) } / steps.size
                val coefficient = sqrt(variance) / mean
                assertTrue(
                    "$edge spacing is not uniform: cv=$coefficient (mean step $mean px)",
                    coefficient < 0.01,
                )
            }
        }
    }

    @Test
    fun flatUndistortedPageIsReturnedUnchanged() {
        val width = 200
        val height = 260
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                pixels[y * width + x] = Color.rgb(
                    (30 + x * 0.6).toInt().coerceIn(0, 255),
                    (40 + y * 0.5).toInt().coerceIn(0, 255),
                    (200 - x * 0.3).toInt().coerceIn(0, 255),
                )
            }
        }
        val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        source.setPixels(pixels, 0, width, 0, 0, width, height)
        val sourceFile = File(cacheDir, "dewarp_flat_source.png")
        sourceFile.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val contour = rectangleContour(width, height, 10f, 20f, 190f, 240f)
        val outputFile = File(cacheDir, "dewarp_flat_output.png")
        DewarpEngine.create(contour, width, height).use { session ->
            assertEquals(181, session.outputWidth)
            assertEquals(221, session.outputHeight)
            session.dewarpFile(sourceFile.absolutePath, outputFile.absolutePath)
        }

        val output = BitmapFactory.decodeFile(outputFile.absolutePath)
        assertEquals(181, output.width)
        assertEquals(221, output.height)
        val outputPixels = IntArray(output.width * output.height)
        output.getPixels(outputPixels, 0, output.width, 0, 0, output.width, output.height)

        var maxDifference = 0
        for (y in 0 until output.height) {
            for (x in 0 until output.width) {
                val expected = source.getPixel(10 + x, 20 + y)
                val actual = outputPixels[y * output.width + x]
                for (shift in intArrayOf(16, 8, 0)) {
                    val difference = abs(((expected shr shift) and 0xFF) - ((actual shr shift) and 0xFF))
                    if (difference > maxDifference) {
                        maxDifference = difference
                    }
                }
            }
        }
        assertTrue("flat page changed by $maxDifference grey levels", maxDifference <= 1)
    }

    @Test
    fun straightSidePointsGiveTheSameMapAsRuledOnlyMode() {
        DewarpEngine.create(bowedContour(withStraightSides = true), 800, 1000).use { withSides ->
            DewarpEngine.create(bowedContour(withStraightSides = false), 800, 1000).use { ruled ->
                val columns = 21
                val rows = 29
                val a = withSides.sampleMap(columns, rows)
                val b = ruled.sampleMap(columns, rows)
                assertArrayEquals("Coons with straight sides must equal ruled-only", b, a, 1e-4f)
            }
        }
    }

    @Test
    fun rejectsFewerThanFourTopOrBottomPoints() {
        val validBottom = floatArrayOf(0.1f, 0.9f, 0.4f, 0.9f, 0.7f, 0.9f, 0.9f, 0.9f)
        val shortTop = floatArrayOf(0.1f, 0.1f, 0.5f, 0.1f, 0.9f, 0.1f)

        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(100, 100, shortTop, validBottom, null, null, 0, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(100, 100, validBottom, shortTop, null, null, 0, 0)
        }
    }

    @Test
    fun rejectsNonMonotonicOrdering() {
        val nonMonotonic = floatArrayOf(0.1f, 0.1f, 0.3f, 0.1f, 0.25f, 0.1f, 0.9f, 0.1f)
        val validBottom = floatArrayOf(0.1f, 0.9f, 0.4f, 0.9f, 0.7f, 0.9f, 0.9f, 0.9f)

        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(100, 100, nonMonotonic, validBottom, null, null, 0, 0)
        }
    }

    // -- Python parity ----------------------------------------------------------------------

    @Test
    fun nativeOutputMatchesPythonReferenceOnFiveFixtures() {
        val fixtures = listOf(
            "mild_clean",
            "moderate_clean",
            "heavy_clean",
            "moderate_jitter",
            "heavy_jitter",
        )
        for (name in fixtures) {
            val json = JSONObject(String(readAsset("dewarp/$name.json"), Charsets.UTF_8))
            val imageSize = json.getJSONArray("imageSize")
            val width = imageSize.getInt(0)
            val height = imageSize.getInt(1)
            val expectedOutput = json.getJSONArray("outputSize")
            val contour = contourFromJson(json)

            DewarpEngine.create(contour, width, height).use { session ->
                assertEquals("$name output width", expectedOutput.getInt(0), session.outputWidth)
                assertEquals("$name output height", expectedOutput.getInt(1), session.outputHeight)

                val columns = json.getInt("mapColumns")
                val rows = json.getInt("mapRows")
                val actualMap = session.sampleMap(columns, rows)
                val expectedMap = json.getJSONArray("mapPixels")
                var maxMapDifference = 0.0
                for (index in 0 until expectedMap.length()) {
                    val pair = expectedMap.getJSONArray(index)
                    val dx = abs(actualMap[index * 2] - pair.getDouble(0))
                    val dy = abs(actualMap[index * 2 + 1] - pair.getDouble(1))
                    maxMapDifference = maxOf(maxMapDifference, dx, dy)
                }
                assertTrue(
                    "$name map differs from Python by $maxMapDifference px (limit 1e-3)",
                    maxMapDifference <= 1e-3,
                )

                val inputFile = File(cacheDir, "dewarp_fixture_$name.png")
                val outputFile = File(cacheDir, "dewarp_fixture_${name}_out.png")
                assetToFile("dewarp/$name.png", inputFile)
                session.dewarpFile(inputFile.absolutePath, outputFile.absolutePath)

                val expectedBytes = readAsset("dewarp/${name}_expected.png")
                val expectedBitmap = BitmapFactory.decodeByteArray(
                    expectedBytes, 0, expectedBytes.size,
                )
                val actualBitmap = BitmapFactory.decodeFile(outputFile.absolutePath)
                val stats = compareBitmaps(expectedBitmap, actualBitmap, name)
                println(
                    "dewarp parity $name: mean=${stats.mean} p99.9=${stats.percentile999} " +
                        "above8=${stats.fractionAbove8} map=$maxMapDifference",
                )
                assertTrue("$name mean diff ${stats.mean} > 1.0", stats.mean <= 1.0)
                assertTrue("$name p99.9 diff ${stats.percentile999} > 8", stats.percentile999 <= 8)
                assertTrue(
                    "$name fraction above 8 grey levels ${stats.fractionAbove8} > 0.0005",
                    stats.fractionAbove8 <= 0.0005,
                )
            }
        }
    }

    private data class ImageDiff(val mean: Double, val percentile999: Int, val fractionAbove8: Double)

    private fun compareBitmaps(expected: Bitmap, actual: Bitmap, name: String): ImageDiff {
        assertEquals("$name width", expected.width, actual.width)
        assertEquals("$name height", expected.height, actual.height)
        val expectedPixels = IntArray(expected.width * expected.height)
        val actualPixels = IntArray(actual.width * actual.height)
        expected.getPixels(expectedPixels, 0, expected.width, 0, 0, expected.width, expected.height)
        actual.getPixels(actualPixels, 0, actual.width, 0, 0, actual.width, actual.height)

        val histogram = IntArray(256)
        var total = 0L
        var sum = 0L
        for (index in expectedPixels.indices) {
            val a = expectedPixels[index]
            val b = actualPixels[index]
            for (shift in intArrayOf(16, 8, 0)) {
                val difference = abs(((a shr shift) and 0xFF) - ((b shr shift) and 0xFF))
                histogram[difference]++
                sum += difference
                total++
            }
        }
        var cumulative = 0L
        var percentile = 255
        val threshold = (total * 0.999).toLong()
        for (value in 0..255) {
            cumulative += histogram[value]
            if (cumulative >= threshold) {
                percentile = value
                break
            }
        }
        var above = 0L
        for (value in 9..255) {
            above += histogram[value]
        }
        return ImageDiff(
            mean = sum.toDouble() / total,
            percentile999 = percentile,
            fractionAbove8 = above.toDouble() / total,
        )
    }
}
