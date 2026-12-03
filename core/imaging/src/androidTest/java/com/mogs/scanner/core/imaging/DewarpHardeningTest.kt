package com.mogs.scanner.core.imaging

import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mogs.scanner.core.model.PageContour
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * T-04b hardening: validation changes (ADR 005 amendment C1), mesh-interpolation error (B1), and
 * JNI exception safety (D1).
 */
@RunWith(AndroidJUnit4::class)
class DewarpHardeningTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val assets = instrumentation.context.assets

    // -- contour helpers ---------------------------------------------------------------------

    private fun bowedContour(): PageContour {
        val n = 9
        val top = (0 until n).map { index ->
            val t = index.toDouble() / (n - 1)
            PointF(
                (0.10 + 0.80 * t).toFloat(),
                (0.15 + 0.05 * sin(PI * t)).toFloat(),
            )
        }
        val bottom = (0 until n).map { index ->
            val t = index.toDouble() / (n - 1)
            PointF(
                (0.10 + 0.80 * t).toFloat(),
                (0.85 + 0.03 * sin(PI * t)).toFloat(),
            )
        }
        return PageContour(top = top, bottom = bottom)
    }

    private fun flatten(points: List<PointF>): FloatArray {
        val values = FloatArray(points.size * 2)
        points.forEachIndexed { index, point ->
            values[index * 2] = point.x
            values[index * 2 + 1] = point.y
        }
        return values
    }

    private fun rotatedRectangle(angleDegrees: Double): PageContour {
        val angle = angleDegrees * PI / 180.0
        val c = cos(angle)
        val s = sin(angle)
        val half = 0.18
        val n = 6
        fun rotate(x: Double, y: Double) = PointF(
            (0.5 + c * x - s * y).toFloat(),
            (0.5 + s * x + c * y).toFloat(),
        )
        val top = (0 until n).map { index ->
            val x = -half + 2.0 * half * index / (n - 1)
            rotate(x, -half)
        }
        val bottom = (0 until n).map { index ->
            val x = -half + 2.0 * half * index / (n - 1)
            rotate(x, half)
        }
        return PageContour(top = top, bottom = bottom)
    }

    private fun jsonPoints(array: JSONArray): List<PointF> = (0 until array.length()).map { index ->
        val pair = array.getJSONArray(index)
        PointF(pair.getDouble(0).toFloat(), pair.getDouble(1).toFloat())
    }

    private fun fixtureContour(name: String): PageContour {
        val json = JSONObject(
            assets.open("dewarp/$name.json").use { it.readBytes() }.toString(Charsets.UTF_8),
        )
        val contour = json.getJSONObject("contour")
        return PageContour(
            top = jsonPoints(contour.getJSONArray("top")),
            bottom = jsonPoints(contour.getJSONArray("bottom")),
            left = contour.optJSONArray("left")?.let(::jsonPoints),
            right = contour.optJSONArray("right")?.let(::jsonPoints),
        )
    }

    private fun fixtureImageSize(name: String): Pair<Int, Int> {
        val json = JSONObject(
            assets.open("dewarp/$name.json").use { it.readBytes() }.toString(Charsets.UTF_8),
        )
        val size = json.getJSONArray("imageSize")
        return size.getInt(0) to size.getInt(1)
    }

    // -- C1: chord-projection validation -----------------------------------------------------

    @Test
    fun acceptsContoursRotatedPast45Degrees() {
        for (angle in listOf(60.0, 90.0)) {
            val contour = rotatedRectangle(angle)
            DewarpEngine.create(contour, 800, 1000).use { session ->
                assertTrue("$angle deg output width", session.outputWidth > 1)
                assertTrue("$angle deg output height", session.outputHeight > 1)
            }
        }
    }

    @Test
    fun rejectsSelfLoopingEdge() {
        val top = floatArrayOf(
            0.10f, 0.20f, 0.30f, 0.20f, 0.70f, 0.22f, 0.40f, 0.24f, 0.90f, 0.20f,
        )
        val bottom = floatArrayOf(
            0.10f, 0.80f, 0.40f, 0.80f, 0.70f, 0.80f, 0.90f, 0.80f,
        )

        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(100, 100, top, bottom, null, null, 0, 0)
        }
    }

    @Test
    fun rejectsFoldedContourAndReportsCellRatioForValidPage() {
        val foldedTop = floatArrayOf(0.10f, 0.50f, 0.40f, 0.50f, 0.70f, 0.50f, 0.90f, 0.50f)
        val foldedBottom = floatArrayOf(0.10f, 0.80f, 0.40f, 0.62f, 0.70f, 0.42f, 0.90f, 0.25f)
        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(800, 1000, foldedTop, foldedBottom, null, null, 0, 0)
        }

        DewarpEngine.create(bowedContour(), 800, 1000).use { session ->
            val ratio = session.minCellAreaRatio()
            assertTrue("min cell area ratio $ratio should be in (0, 1]", ratio > 0.0 && ratio <= 1.0)
        }
    }

    @Test
    fun sideEndpointsAreSnappedOrRejected() {
        val base = bowedContour()
        val left = listOf(
            base.top.first(),
            PointF(base.top.first().x, (base.top.first().y + base.bottom.first().y) / 2f),
            base.bottom.first(),
        )
        val right = listOf(
            base.top.last(),
            PointF(base.top.last().x, (base.top.last().y + base.bottom.last().y) / 2f),
            base.bottom.last(),
        )
        val within = left.toMutableList().also { it[0] = PointF(it[0].x + 5e-4f, it[0].y) }
        DewarpEngine.create(
            PageContour(base.top, base.bottom, within, right),
            800,
            1000,
        ).close()

        val outside = left.toMutableList().also { it[0] = PointF(it[0].x + 2e-3f, it[0].y) }
        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(
                800,
                1000,
                flatten(base.top),
                flatten(base.bottom),
                flatten(outside),
                flatten(right),
                0,
                0,
            )
        }
    }

    // -- B1: bilinear coarse-mesh vs exact Map::eval -----------------------------------------

    @Test
    fun bilinearMeshMatchesExactMapOnFiveFixtures() {
        for (name in FIXTURES) {
            val (width, height) = fixtureImageSize(name)
            DewarpEngine.create(fixtureContour(name), width, height).use { session ->
                val stats = session.meshInterpolationError()
                println(
                    "mesh interpolation $name AUTO: max=${stats[0]} p99.9=${stats[1]} px " +
                        "output=${session.outputWidth}x${session.outputHeight}",
                )
                assertTrue(
                    "$name p99.9 ${stats[1]} px exceeds the 0.25 px target",
                    stats[1] < 0.25,
                )
            }
        }
    }

    @Test
    fun bilinearMeshMatchesExactMapAtA4At200ForHeavyFixtures() {
        for (name in listOf("heavy_clean", "heavy_jitter")) {
            val (width, height) = fixtureImageSize(name)
            DewarpEngine.create(
                fixtureContour(name),
                width,
                height,
                aspect = DewarpAspect.A4,
                targetDpi = 200,
            ).use { session ->
                val stats = session.meshInterpolationError()
                println(
                    "mesh interpolation $name A4@200: max=${stats[0]} p99.9=${stats[1]} px " +
                        "output=${session.outputWidth}x${session.outputHeight}",
                )
                assertTrue(
                    "$name A4@200 p99.9 ${stats[1]} px exceeds the 0.25 px target",
                    stats[1] < 0.25,
                )
            }
        }
    }

    private companion object {
        val FIXTURES = listOf(
            "mild_clean",
            "moderate_clean",
            "heavy_clean",
            "moderate_jitter",
            "heavy_jitter",
        )
    }

    // -- D1: JNI exception safety ------------------------------------------------------------

    @Test
    fun invalidContoursThrowJavaExceptionsAndTheProcessSurvives() {
        val validTop = floatArrayOf(
            0.1f, 0.1f, 0.4f, 0.1f, 0.7f, 0.1f, 0.9f, 0.1f,
        )
        val validBottom = floatArrayOf(
            0.1f, 0.9f, 0.4f, 0.9f, 0.7f, 0.9f, 0.9f, 0.9f,
        )

        val tooFew = floatArrayOf(0.1f, 0.1f, 0.5f, 0.1f, 0.9f, 0.1f)
        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(100, 100, tooFew, validBottom, null, null, 0, 0)
        }

        val nonFinite = floatArrayOf(0.1f, 0.1f, 0.4f, Float.NaN, 0.7f, 0.1f, 0.9f, 0.1f)
        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(100, 100, nonFinite, validBottom, null, null, 0, 0)
        }

        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(1, 1, validTop, validBottom, null, null, 0, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeDewarp.nativeCreate(100, 100, validTop, validBottom, null, null, 99, 0)
        }

        // A subsequent native call must still work: no exception escaped into the JVM.
        assertEquals(5, NativeImaging.nativeAdd(2, 3))
        DewarpEngine.create(bowedContour(), 800, 1000).close()
    }

    @Test
    fun nativeImagingMapsExceptionsAndTheProcessSurvives() {
        assertThrows(IllegalArgumentException::class.java) {
            NativeImaging.nativeSmokeBuffer(width = 0, height = 3, channels = 3)
        }
        assertEquals(5, NativeImaging.nativeAdd(2, 3))
    }

    @Test
    fun nonInvalidArgumentCppExceptionMapsToRuntimeException() {
        DewarpEngine.create(bowedContour(), 800, 1000).use { session ->
            val error = runCatching {
                // A size_t allocation far beyond max_size throws std::length_error (a
                // std::exception that is NOT std::invalid_argument).
                session.sampleMap(Int.MAX_VALUE, Int.MAX_VALUE)
            }.exceptionOrNull()

            assertTrue("expected an exception, got none", error != null)
            assertTrue("expected RuntimeException, got $error", error is RuntimeException)
            assertNotEquals(
                "std::length_error must not map to IllegalArgumentException",
                IllegalArgumentException::class.java,
                error!!.javaClass,
            )
        }
        assertEquals(5, NativeImaging.nativeAdd(2, 3))
    }

    @Test
    fun closedSessionThrowsIllegalState() {
        val session = DewarpEngine.create(bowedContour(), 800, 1000)
        session.close()
        assertThrows(IllegalStateException::class.java) {
            session.sampleMap(4, 4)
        }
        assertThrows(IllegalStateException::class.java) {
            NativeDewarp.nativeSampleMap(0L, 4, 4)
        }
    }
}
