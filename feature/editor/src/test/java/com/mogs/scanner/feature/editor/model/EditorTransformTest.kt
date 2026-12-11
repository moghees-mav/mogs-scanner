package com.mogs.scanner.feature.editor.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorTransformTest {
    private val transform = EditorTransform(1080f, 2400f, 0.75f)

    @Test
    fun roundTripsNormalizedPointsThroughTheScreen() {
        val points = listOf(
            EditorPoint(0.0, 0.0),
            EditorPoint(0.5, 0.5),
            EditorPoint(1.0, 1.0),
            EditorPoint(-0.1, 1.1),
        )
        points.forEach { point ->
            val screen = transform.imageToScreen(point.x, point.y)
            val roundTrip = transform.screenToImage(screen.x, screen.y)
            assertEquals(point.x, roundTrip.x, 1e-6)
            assertEquals(point.y, roundTrip.y, 1e-6)
        }
    }

    @Test
    fun zoomIsClampedAndFocalPointStaysUnderTheFinger() {
        val focusX = 500f
        val focusY = 900f
        val before = transform.screenToImage(focusX, focusY)
        val zoomed = transform.withZoom(3f, focusX, focusY)
        val after = zoomed.screenToImage(focusX, focusY)
        assertEquals(before.x, after.x, 1e-5)
        assertEquals(before.y, after.y, 1e-5)

        assertEquals(EditorTransform.MIN_ZOOM, transform.withZoom(0.2f, focusX, focusY).zoom)
        assertEquals(EditorTransform.MAX_ZOOM, transform.withZoom(99f, focusX, focusY).zoom)
    }

    @Test
    fun panIsClampedSoTheContentCannotLeaveTheViewport() {
        val zoomed = transform.withZoom(4f, 540f, 1200f)
        val panned = zoomed.withPanBy(100_000f, -100_000f)
        assertEquals(zoomed.maxPanX, panned.panX, 1e-3f)
        assertEquals(-zoomed.maxPanY, panned.panY, 1e-3f)
        assertTrue(panned.maxPanX >= 0f)
    }

    @Test
    fun atFitThereIsNoPanAndZoomToFitResets() {
        assertEquals(0f, transform.maxPanX, 0f)
        assertEquals(0f, transform.maxPanY, 0f)
        val zoomedAndPanned = transform.withZoom(2f, 0f, 0f).withPanBy(10f, 10f)
        val reset = zoomedAndPanned.zoomToFit()
        assertEquals(1f, reset.zoom, 0f)
        assertEquals(0f, reset.panX, 0f)
        assertEquals(0f, reset.panY, 0f)
    }

    @Test
    fun rejectsInvalidViewportAndAspect() {
        assertThrows(IllegalArgumentException::class.java) {
            EditorTransform(0f, 100f, 1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EditorTransform(100f, 100f, 0f)
        }
    }
}
