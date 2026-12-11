package com.mogs.scanner.feature.editor.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContourEditorTest {
    private fun editor() = ContourEditor(pairLock = false)

    @Test
    fun dragKeepsIncreasingOrderAndMinimumSpacing() {
        val editor = editor()
        val handle = EditorHandle(EditorEdge.TOP, 1)
        assertTrue(editor.beginDrag(handle))

        // Far past the next point: the move must clamp, not reorder.
        assertTrue(editor.dragTo(EditorPoint(0.95, 0.7)))
        val top = editor.contour.top
        assertTrue(top.zipWithNext().all { (a, b) -> b.x > a.x })
        val chord = top.last().x - top.first().x
        assertTrue(
            top.zipWithNext().all { (a, b) -> b.x - a.x >= 0.01 * chord - 1e-9 },
        )
        assertTrue(editor.endDrag())
        assertTrue(editor.canUndo)
    }

    @Test
    fun oneGestureIsOneUndoStepNotOnePerFrame() {
        val editor = editor()
        val handle = EditorHandle(EditorEdge.TOP, 2)
        editor.beginDrag(handle)
        repeat(20) { step ->
            editor.dragTo(EditorPoint(0.5 + step * 0.005, 0.12))
        }
        assertTrue(editor.endDrag())
        val after = editor.contour
        assertTrue(editor.undo())
        assertEquals(ContourEditor.defaultContour(), editor.contour)
        assertTrue(editor.redo())
        assertEquals(after, editor.contour)
    }

    @Test
    fun pairLockMovesMatchingTopAndBottomX() {
        val editor = ContourEditor(pairLock = true)
        editor.beginDrag(EditorHandle(EditorEdge.TOP, 2))
        editor.dragTo(EditorPoint(0.60, 0.15))
        editor.endDrag()
        assertEquals(editor.contour.top[2].x, editor.contour.bottom[2].x, 1e-9)
        assertEquals(ContourEditor.defaultContour().bottom[2].y, editor.contour.bottom[2].y, 1e-9)
    }

    @Test
    fun pairLockOffMovesOnlyTheDraggedEdge() {
        val editor = editor()
        val originalBottom = editor.contour.bottom
        editor.beginDrag(EditorHandle(EditorEdge.TOP, 2))
        editor.dragTo(EditorPoint(0.60, 0.15))
        editor.endDrag()
        assertEquals(originalBottom, editor.contour.bottom)
    }

    @Test
    fun insertAndDeleteRespectTheFourPointMinimum() {
        val editor = editor()
        assertNotNull(editor.insert(EditorEdge.TOP, EditorPoint(0.4, 0.08)))
        assertEquals(6, editor.contour.top.size)

        var deleted = 0
        while (editor.contour.top.size > ContourEditor.MIN_POINTS) {
            if (editor.delete(EditorHandle(EditorEdge.TOP, 1))) deleted++ else break
        }
        assertEquals(ContourEditor.MIN_POINTS, editor.contour.top.size)
        assertFalse(editor.delete(EditorHandle(EditorEdge.TOP, 1)))
        assertEquals(2, deleted)
    }

    @Test
    fun insertionIsRejectedAtTheMaximum() {
        val points = (0 until ContourEditor.MAX_POINTS).map { index ->
            EditorPoint(0.05 + 0.9 * index / (ContourEditor.MAX_POINTS - 1), 0.1)
        }
        val editor = ContourEditor(
            EditorContour(
                top = points,
                bottom = ContourEditor.defaultContour().bottom,
            ),
        )
        assertNull(editor.insert(EditorEdge.TOP, EditorPoint(0.5, 0.1)))
    }

    @Test
    fun pointsAreClampedToMinusTenToPlusOneHundredTenPercent() {
        val editor = editor()
        editor.beginDrag(EditorHandle(EditorEdge.BOTTOM, 2))
        editor.dragTo(EditorPoint(-2.0, 2.0))
        editor.endDrag()
        val point = editor.contour.bottom[2]
        assertTrue(point.x in ContourEditor.MIN_COORDINATE..ContourEditor.MAX_COORDINATE)
        assertTrue(point.y in ContourEditor.MIN_COORDINATE..ContourEditor.MAX_COORDINATE)
    }

    @Test
    fun resetAndCopyOutlineAreSingleUndoableSteps() {
        val editor = editor()
        val copied = EditorContour(
            top = ContourEditor.defaultContour().top.map { it.copy(y = 0.2) },
            bottom = ContourEditor.defaultContour().bottom.map { it.copy(y = 0.8) },
        )
        editor.replace(copied)
        assertEquals(copied, editor.contour)
        editor.reset()
        assertEquals(ContourEditor.defaultContour(), editor.contour)
        assertTrue(editor.undo())
        assertEquals(copied, editor.contour)
    }

    @Test
    fun historyIsBoundedAtFiftySteps() {
        val editor = editor()
        repeat(80) { index ->
            editor.beginDrag(EditorHandle(EditorEdge.TOP, 2))
            editor.dragTo(EditorPoint(0.45 + (index % 5) * 0.01, 0.08 + (index % 3) * 0.002))
            editor.endDrag()
        }
        var undone = 0
        while (editor.undo()) undone++
        assertEquals(ContourEditor.MAX_HISTORY, undone)
    }

    @Test
    fun nudgeIsOneStepAndRejectsAnInvalidMove() {
        val editor = editor()
        val handle = EditorHandle(EditorEdge.TOP, 2)
        assertTrue(editor.nudge(handle, 0.001, 0.0))
        assertTrue(editor.undo())
        assertEquals(ContourEditor.defaultContour(), editor.contour)

        // Far past the neighbour is invalid and must not change the contour.
        val before = editor.contour
        assertFalse(editor.nudge(handle, 0.9, 0.0))
        assertEquals(before, editor.contour)
    }
}
