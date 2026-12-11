package com.mogs.scanner.feature.editor.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.mogs.scanner.feature.editor.EditorUiState
import com.mogs.scanner.feature.editor.model.BoundaryCurve
import com.mogs.scanner.feature.editor.model.EditorContour
import com.mogs.scanner.feature.editor.model.EditorEdge
import com.mogs.scanner.feature.editor.model.EditorHandle
import com.mogs.scanner.feature.editor.model.EditorPoint
import com.mogs.scanner.feature.editor.model.EditorTransform
import com.mogs.scanner.feature.editor.model.ScreenPoint
import com.mogs.scanner.feature.editor.model.distanceToPolyline

internal fun DrawScope.drawContour(state: EditorUiState, transform: EditorTransform) {
    for (edge in listOf(EditorEdge.TOP, EditorEdge.BOTTOM)) {
        val points = if (edge == EditorEdge.TOP) state.contour.top else state.contour.bottom
        val screen = BoundaryCurve(points).sample(CURVE_SAMPLES).map {
            val mapped = transform.imageToScreen(it.x, it.y)
            Offset(mapped.x, mapped.y)
        }
        val path = Path().apply {
            moveTo(screen.first().x, screen.first().y)
            screen.drop(1).forEach { lineTo(it.x, it.y) }
        }
        drawPath(path, OUTLINE_COLOR, style = Stroke(width = OUTLINE_STROKE_DP.dp.toPx()))
    }
    val topLeft = transform.imageToScreen(state.contour.top.first().x, state.contour.top.first().y)
    val topRight = transform.imageToScreen(state.contour.top.last().x, state.contour.top.last().y)
    val bottomLeft = transform.imageToScreen(state.contour.bottom.first().x, state.contour.bottom.first().y)
    val bottomRight = transform.imageToScreen(state.contour.bottom.last().x, state.contour.bottom.last().y)
    drawLine(
        OUTLINE_COLOR,
        Offset(topLeft.x, topLeft.y),
        Offset(bottomLeft.x, bottomLeft.y),
        strokeWidth = OUTLINE_STROKE_DP.dp.toPx(),
    )
    drawLine(
        OUTLINE_COLOR,
        Offset(topRight.x, topRight.y),
        Offset(bottomRight.x, bottomRight.y),
        strokeWidth = OUTLINE_STROKE_DP.dp.toPx(),
    )
    drawHandles(EditorEdge.TOP, state, transform)
    drawHandles(EditorEdge.BOTTOM, state, transform)
}

private fun DrawScope.drawHandles(
    edge: EditorEdge,
    state: EditorUiState,
    transform: EditorTransform,
) {
    val points = if (edge == EditorEdge.TOP) state.contour.top else state.contour.bottom
    points.forEachIndexed { index, point ->
        drawHandle(
            point,
            transform,
            square = index == 0 || index == points.lastIndex,
            selected = state.selected == EditorHandle(edge, index),
        )
    }
}

private fun DrawScope.drawHandle(
    point: EditorPoint,
    transform: EditorTransform,
    square: Boolean,
    selected: Boolean,
) {
    val screen = transform.imageToScreen(point.x, point.y)
    val radius = HANDLE_RADIUS_DP.dp.toPx()
    val diameter = radius * HANDLE_DIAMETER_FACTOR
    val fill = if (selected) HANDLE_SELECTED_COLOR else HANDLE_FILL_COLOR
    val stroke = Stroke(width = HANDLE_STROKE_DP.dp.toPx())
    if (square) {
        val topLeft = Offset(screen.x - radius, screen.y - radius)
        val size = androidx.compose.ui.geometry.Size(diameter, diameter)
        drawRect(color = fill, topLeft = topLeft, size = size)
        drawRect(color = OUTLINE_COLOR, topLeft = topLeft, size = size, style = stroke)
    } else {
        drawCircle(fill, radius, Offset(screen.x, screen.y))
        drawCircle(OUTLINE_COLOR, radius, Offset(screen.x, screen.y), style = stroke)
    }
}

internal fun nearestEdge(
    tap: Offset,
    contour: EditorContour,
    transform: EditorTransform,
    threshold: Float,
): Pair<EditorEdge, ScreenPoint>? {
    var bestEdge: EditorEdge? = null
    var bestPoint: ScreenPoint? = null
    var bestDistance = threshold
    for (edge in listOf(EditorEdge.TOP, EditorEdge.BOTTOM)) {
        val points = if (edge == EditorEdge.TOP) contour.top else contour.bottom
        val samples = BoundaryCurve(points).sample(CURVE_SAMPLES).map {
            val mapped = transform.imageToScreen(it.x, it.y)
            ScreenPoint(mapped.x, mapped.y)
        }
        val distance = distanceToPolyline(ScreenPoint(tap.x, tap.y), samples)
        if (distance < bestDistance) {
            bestDistance = distance
            val nearest = samples.minByOrNull {
                (it.x - tap.x) * (it.x - tap.x) + (it.y - tap.y) * (it.y - tap.y)
            }
            bestEdge = edge
            bestPoint = nearest
        }
    }
    val edge = bestEdge
    val point = bestPoint
    return if (edge != null && point != null) edge to point else null
}

private const val CURVE_SAMPLES = 64
private const val HANDLE_RADIUS_DP = 7
private const val HANDLE_STROKE_DP = 2
private const val OUTLINE_STROKE_DP = 2
private const val HANDLE_DIAMETER_FACTOR = 2f
private val OUTLINE_COLOR = Color(0xFF1565C0)
private val HANDLE_FILL_COLOR = Color.White
private val HANDLE_SELECTED_COLOR = Color(0xFFFFC107)
