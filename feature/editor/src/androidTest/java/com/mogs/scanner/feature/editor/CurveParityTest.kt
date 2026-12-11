package com.mogs.scanner.feature.editor

import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mogs.scanner.core.imaging.ContourEdge
import com.mogs.scanner.core.imaging.DewarpEngine
import com.mogs.scanner.core.model.PageContour
import com.mogs.scanner.feature.editor.model.BoundaryCurve
import com.mogs.scanner.feature.editor.model.EditorPoint
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-07a parity: the editor's pure-Kotlin boundary curve must agree with the native arc-length
 * sampler (test-only oracle) on the committed T-04 parity fixtures. Tolerance 0.25 px at proxy
 * scale, as ADR 009 section 3.3 specifies.
 */
@RunWith(AndroidJUnit4::class)
class CurveParityTest {
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets

    @Test
    fun kotlinCurveMatchesTheNativeBoundarySampler() {
        val manifest = JSONObject(assets.open("dewarp/manifest.json").bufferedReader().use { it.readText() })
        val fixtures = manifest.getJSONArray("fixtures")
        assertTrue("expected the committed parity fixtures", fixtures.length() > 0)
        var worst = 0.0
        for (fixtureIndex in 0 until fixtures.length()) {
            val name = fixtures.getJSONObject(fixtureIndex).getString("name")
            val payload = JSONObject(
                assets.open("dewarp/$name.json").bufferedReader().use { it.readText() },
            )
            val image = payload.getJSONArray("imageSize")
            val width = image.getInt(0)
            val height = image.getInt(1)
            val contourJson = payload.getJSONObject("contour")
            val topNormalized = points(contourJson.getJSONArray("top"))
            val bottomNormalized = points(contourJson.getJSONArray("bottom"))
            val pageContour = PageContour(top = topNormalized, bottom = bottomNormalized)
            val top = topNormalized.map { EditorPoint(it.x * width.toDouble(), it.y * height.toDouble()) }
            val bottom = bottomNormalized.map { EditorPoint(it.x * width.toDouble(), it.y * height.toDouble()) }

            DewarpEngine.create(pageContour, width, height).use { session ->
                for ((edge, curve) in listOf(
                    ContourEdge.TOP to BoundaryCurve(top),
                    ContourEdge.BOTTOM to BoundaryCurve(bottom),
                )) {
                    val native = session.sampleBoundary(edge, SAMPLE_COUNT)
                    for (index in 0 until SAMPLE_COUNT) {
                        val u = index.toDouble() / (SAMPLE_COUNT - 1)
                        val expected = curve.eval(u)
                        val dx = native[index * 2].toDouble() - expected.x
                        val dy = native[index * 2 + 1].toDouble() - expected.y
                        worst = maxOf(worst, kotlin.math.hypot(dx, dy))
                    }
                }
            }
        }
        println("T-07a curve parity worst=$worst px")
        assertTrue("worst Kotlin/native curve difference was $worst px (limit 0.25)", worst < 0.25)
    }

    private fun points(array: org.json.JSONArray): List<PointF> =
        (0 until array.length()).map { index ->
            val pair = array.getJSONArray(index)
            PointF(pair.getDouble(0).toFloat(), pair.getDouble(1).toFloat())
        }

    private companion object {
        const val SAMPLE_COUNT = 129
    }
}
