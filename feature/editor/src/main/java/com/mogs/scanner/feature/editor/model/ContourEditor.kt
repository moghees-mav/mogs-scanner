package com.mogs.scanner.feature.editor.model

import kotlin.math.hypot

/**
 * Pure editor state and drag rules (T-07a). Ordering/spacing, pair-lock, insert/delete, history and
 * reset are top-level extensions in `ContourEditorOperations.kt`, which keeps this state holder
 * small. No Android type appears anywhere in the editor model, so every rule is JVM-tested.
 *
 * Coordinates are normalized over the EXIF-corrected original and may sit slightly outside the
 * image ([MIN_COORDINATE]..[MAX_COORDINATE]).
 */
class ContourEditor(
    initial: EditorContour = defaultContour(),
    pairLock: Boolean = false,
) {

    var contour: EditorContour = initial
        internal set

    var pairLock: Boolean = pairLock
        internal set

    var selected: EditorHandle? = null
        internal set

    internal val undoStack = ArrayDeque<EditorContour>()
    internal val redoStack = ArrayDeque<EditorContour>()
    private var dragging: EditorHandle? = null
    private var gestureStart: EditorContour? = null
    private var gestureChanged = false

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun beginDrag(handle: EditorHandle): Boolean {
        var started = false
        if (dragging == null && handle.index in contour.edge(handle.edge).indices) {
            dragging = handle
            gestureStart = contour
            gestureChanged = false
            selected = handle
            started = true
        }
        return started
    }

    /** Absolute target for the dragged handle. Returns true when the candidate was accepted. */
    fun dragTo(target: EditorPoint): Boolean {
        val handle = dragging
        val start = gestureStart
        var accepted = false
        if (handle != null && start != null) {
            val clamped = target.coerceToBounds()
            val original = start.edge(handle.edge)[handle.index]
            if (hypot(clamped.x - original.x, clamped.y - original.y) >= EPSILON) {
                val fraction = searchValidMove(start, handle, original, clamped)
                accepted = fraction > 0.0
                if (accepted) {
                    contour = start.moved(handle, blend(original, clamped, fraction), pairLock)
                    gestureChanged = true
                }
            }
        }
        return accepted
    }

    /** Finishes the gesture; returns true when the contour changed and one undo step was added. */
    fun endDrag(): Boolean {
        val start = gestureStart
        var step = false
        if (start != null && gestureChanged && start != contour) {
            pushUndo(start)
            step = true
        }
        dragging = null
        gestureStart = null
        gestureChanged = false
        return step
    }

    fun cancelDrag() {
        gestureStart?.let { contour = it }
        dragging = null
        gestureStart = null
        gestureChanged = false
    }

    internal fun pushUndo(previous: EditorContour) {
        undoStack.addLast(previous)
        while (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        redoStack.clear()
    }

    /** Fraction along the original->target path that satisfies both edges' ordering rules. */
    private fun searchValidMove(
        start: EditorContour,
        handle: EditorHandle,
        original: EditorPoint,
        target: EditorPoint,
    ): Double {
        var low = 0.0
        var high = 1.0
        var accepted = false
        repeat(SEARCH_STEPS) {
            val middle = (low + high) / 2
            val candidate = start.moved(handle, blend(original, target, middle), pairLock)
            if (candidate.valid()) {
                low = middle
                accepted = true
            } else {
                high = middle
            }
        }
        return if (accepted) low else 0.0
    }

    companion object {
        const val MIN_POINTS: Int = 4
        const val MAX_POINTS: Int = 64
        const val MAX_HISTORY: Int = 50
        const val MIN_COORDINATE: Double = -0.10
        const val MAX_COORDINATE: Double = 1.10
        const val MIN_SPACING_FRACTION: Double = 0.01
        private const val EPSILON = 1e-9
        private const val SEARCH_STEPS = 24
        private const val DEFAULT_INSET = 0.08
        private const val DEFAULT_POINTS = 5

        /** The storage default: 5 points per top/bottom edge at 8% insets. */
        fun defaultContour(): EditorContour {
            val xs = List(DEFAULT_POINTS) { index ->
                DEFAULT_INSET + (1.0 - 2 * DEFAULT_INSET) * index / (DEFAULT_POINTS - 1)
            }
            return EditorContour(
                top = xs.map { EditorPoint(it, DEFAULT_INSET) },
                bottom = xs.map { EditorPoint(it, 1.0 - DEFAULT_INSET) },
            )
        }
    }
}

/** The exact set of points both drag and nudge must keep valid. */
internal fun EditorContour.valid(): Boolean = top.validEdge() && bottom.validEdge()

private fun List<EditorPoint>.validEdge(): Boolean {
    val chord = chordOf(this)
    val length = hypot(chord.x, chord.y)
    var valid = size in ContourEditor.MIN_POINTS..ContourEditor.MAX_POINTS &&
        length > EPSILON &&
        none { !it.inBounds() }
    if (valid) {
        var previous = project(this[0], chord)
        valid = drop(1).all { point ->
            val current = project(point, chord)
            val ordered = current - previous >= ContourEditor.MIN_SPACING_FRACTION * length
            previous = current
            ordered
        }
    }
    return valid
}

internal fun EditorPoint.inBounds(): Boolean = x.isFinite() && y.isFinite() &&
    x >= ContourEditor.MIN_COORDINATE && x <= ContourEditor.MAX_COORDINATE &&
    y >= ContourEditor.MIN_COORDINATE && y <= ContourEditor.MAX_COORDINATE

internal fun EditorPoint.coerceToBounds(): EditorPoint = EditorPoint(
    x.coerceIn(ContourEditor.MIN_COORDINATE, ContourEditor.MAX_COORDINATE),
    y.coerceIn(ContourEditor.MIN_COORDINATE, ContourEditor.MAX_COORDINATE),
)

internal fun EditorContour.withEdge(edge: EditorEdge, points: List<EditorPoint>): EditorContour =
    if (edge == EditorEdge.TOP) copy(top = points) else copy(bottom = points)

internal fun EditorContour.moved(
    handle: EditorHandle,
    target: EditorPoint,
    pairLock: Boolean,
): EditorContour {
    val movedPoint = target.coerceToBounds()
    val own = edge(handle.edge).toMutableList().apply { this[handle.index] = movedPoint }
    val paired = if (pairLockFor(handle, pairLock)) {
        if (handle.edge == EditorEdge.TOP) {
            bottom.toMutableList().apply { this[handle.index] = this[handle.index].copy(x = movedPoint.x) }
        } else {
            top.toMutableList().apply { this[handle.index] = this[handle.index].copy(x = movedPoint.x) }
        }
    } else {
        null
    }
    return if (handle.edge == EditorEdge.TOP) {
        copy(top = own, bottom = paired ?: bottom)
    } else {
        copy(top = paired ?: top, bottom = own)
    }
}

private fun EditorContour.pairLockFor(handle: EditorHandle, pairLock: Boolean): Boolean =
    pairLock && top.size == bottom.size && handle.index in top.indices

internal fun chordOf(points: List<EditorPoint>): EditorPoint {
    val first = points.first()
    val last = points.last()
    return EditorPoint(last.x - first.x, last.y - first.y)
}

internal fun project(point: EditorPoint, chord: EditorPoint): Double {
    val length = hypot(chord.x, chord.y)
    return if (length <= EPSILON) 0.0 else (point.x * chord.x + point.y * chord.y) / length
}

internal fun blend(from: EditorPoint, to: EditorPoint, fraction: Double): EditorPoint =
    EditorPoint(
        from.x + (to.x - from.x) * fraction,
        from.y + (to.y - from.y) * fraction,
    )

private const val EPSILON = 1e-9
