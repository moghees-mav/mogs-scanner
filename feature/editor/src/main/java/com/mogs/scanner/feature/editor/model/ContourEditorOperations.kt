package com.mogs.scanner.feature.editor.model

import kotlin.math.hypot

/**
 * Editor operations that change the contour or its history. They are top-level extensions so the
 * state holder stays small enough for the project's detekt rules without suppressing anything.
 */

fun ContourEditor.setPairLock(enabled: Boolean) {
    pairLock = enabled
}

fun ContourEditor.select(handle: EditorHandle?) {
    selected = handle
}

/** Inserts a point on [edge], keeping the edge's order. Returns the new handle or null. */
fun ContourEditor.insert(edge: EditorEdge, point: EditorPoint): EditorHandle? {
    val points = contour.edge(edge)
    var handle: EditorHandle? = null
    if (points.size < ContourEditor.MAX_POINTS) {
        val clamped = point.coerceToBounds()
        val chord = chordOf(points)
        val projection = project(clamped, chord)
        val index = points.indexOfFirst { project(it, chord) > projection }.let {
            if (it == -1) points.size else it
        }
        if (index in 1 until points.size) {
            val updated = points.toMutableList().apply { add(index, clamped) }
            val candidate = contour.withEdge(edge, updated)
            if (candidate.valid()) {
                pushUndo(contour)
                contour = candidate
                handle = EditorHandle(edge, index)
                selected = handle
            }
        }
    }
    return handle
}

/** Deletes a handle if the edge stays at or above the 4-point minimum. */
fun ContourEditor.delete(handle: EditorHandle): Boolean {
    val points = contour.edge(handle.edge)
    var deleted = false
    if (points.size > ContourEditor.MIN_POINTS && handle.index in points.indices) {
        val updated = points.toMutableList().apply { removeAt(handle.index) }
        val candidate = contour.withEdge(handle.edge, updated)
        if (candidate.valid()) {
            pushUndo(contour)
            contour = candidate
            selected = null
            deleted = true
        }
    }
    return deleted
}

/** Nudges by a normalized delta; the ViewModel converts 1 px to normalized units. */
fun ContourEditor.nudge(handle: EditorHandle, deltaX: Double, deltaY: Double): Boolean {
    var nudged = false
    if (handle.index in contour.edge(handle.edge).indices) {
        val original = contour.edge(handle.edge)[handle.index]
        val target = EditorPoint(original.x + deltaX, original.y + deltaY)
        val candidate = contour.moved(handle, target, pairLock)
        if (candidate.valid()) {
            pushUndo(contour)
            contour = candidate
            selected = handle
            nudged = true
        }
    }
    return nudged
}

fun ContourEditor.undo(): Boolean {
    val previous = undoStack.removeLastOrNull()
    var undone = false
    if (previous != null) {
        redoStack.addLast(contour)
        while (redoStack.size > ContourEditor.MAX_HISTORY) redoStack.removeFirst()
        contour = previous
        selected = null
        undone = true
    }
    return undone
}

fun ContourEditor.redo(): Boolean {
    val next = redoStack.removeLastOrNull()
    var redone = false
    if (next != null) {
        undoStack.addLast(contour)
        while (undoStack.size > ContourEditor.MAX_HISTORY) undoStack.removeFirst()
        contour = next
        selected = null
        redone = true
    }
    return redone
}

fun ContourEditor.reset() {
    if (contour != ContourEditor.defaultContour()) {
        pushUndo(contour)
        contour = ContourEditor.defaultContour()
        selected = null
    }
}

/** Replaces the contour (copy-outline) as one undoable step. */
fun ContourEditor.replace(next: EditorContour) {
    if (next != contour) {
        pushUndo(contour)
        contour = next
        selected = null
    }
}

/** Screen-space distance between two normalized points. */
fun editorDistance(a: EditorPoint, b: EditorPoint): Double = hypot(b.x - a.x, b.y - a.y)
