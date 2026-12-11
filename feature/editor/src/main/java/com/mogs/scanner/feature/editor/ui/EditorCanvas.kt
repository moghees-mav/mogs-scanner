package com.mogs.scanner.feature.editor.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mogs.scanner.feature.editor.EditorUiState
import com.mogs.scanner.feature.editor.EditorViewModel
import com.mogs.scanner.feature.editor.beginDrag
import com.mogs.scanner.feature.editor.delete
import com.mogs.scanner.feature.editor.dragTo
import com.mogs.scanner.feature.editor.endDrag
import com.mogs.scanner.feature.editor.insert
import com.mogs.scanner.feature.editor.model.EditorEdge
import com.mogs.scanner.feature.editor.model.EditorHandle
import com.mogs.scanner.feature.editor.model.EditorPoint
import com.mogs.scanner.feature.editor.model.EditorTransform
import com.mogs.scanner.feature.editor.nudge
import com.mogs.scanner.feature.editor.select
import kotlin.math.roundToInt

@Composable
internal fun EditorCanvas(
    state: EditorUiState,
    viewModel: EditorViewModel,
    modifier: Modifier = Modifier,
) {
    val bitmap = state.proxy
    if (state.loading || bitmap == null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            if (state.loading) CircularProgressIndicator()
        }
    } else {
        EditorViewport(state, bitmap, viewModel, modifier)
    }
}

@Composable
private fun EditorViewport(
    state: EditorUiState,
    bitmap: Bitmap,
    viewModel: EditorViewModel,
    modifier: Modifier,
) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember(state.pageNumber) { mutableFloatStateOf(1f) }
    var panX by remember(state.pageNumber) { mutableFloatStateOf(0f) }
    var panY by remember(state.pageNumber) { mutableFloatStateOf(0f) }
    val aspect = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
    val transform = remember(viewport, aspect, zoom, panX, panY) {
        if (viewport.width > 0 && viewport.height > 0) {
            EditorTransform(viewport.width.toFloat(), viewport.height.toFloat(), aspect, zoom, panX, panY)
        } else {
            null
        }
    }
    if (transform == null) {
        Box(modifier = modifier.onSizeChanged { viewport = it })
    } else {
        val density = LocalDensity.current
        val handleTouch = with(density) { HANDLE_TOUCH_DP.dp.toPx() }
        Box(modifier = modifier.onSizeChanged { viewport = it }) {
            ImageAndOverlay(
                state = state,
                transform = transform,
                handleTouch = handleTouch,
                viewModel = viewModel,
                onTransformed = {
                    zoom = it.zoom
                    panX = it.panX
                    panY = it.panY
                },
            )
            HandleOverlay(
                state = state,
                transform = transform,
                touchSize = HANDLE_TOUCH_DP.dp,
                offsetPx = handleTouch,
                viewModel = viewModel,
            )
            ZoomControls(
                zoom = zoom,
                onZoom = { zoom = it },
                onFit = {
                    zoom = EditorTransform.MIN_ZOOM
                    panX = 0f
                    panY = 0f
                },
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
}

@Composable
private fun ImageAndOverlay(
    state: EditorUiState,
    transform: EditorTransform,
    handleTouch: Float,
    viewModel: EditorViewModel,
    onTransformed: (EditorTransform) -> Unit,
) {
    val liveTransform by rememberUpdatedState(transform)
    val liveOnTransformed by rememberUpdatedState(onTransformed)
    Image(
        bitmap = requireNotNull(state.proxy).asImageBitmap(),
        contentDescription = "Page ${state.pageNumber}",
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = liveTransform.zoom
                scaleY = liveTransform.zoom
                translationX = liveTransform.panX
                translationY = liveTransform.panY
            },
    )
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(state.contour, liveTransform) {
                detectTapGestures { offset ->
                    val edge = nearestEdge(offset, state.contour, liveTransform, handleTouch)
                    if (edge != null) {
                        viewModel.insert(
                            edge.first,
                            liveTransform.screenToImage(edge.second.x, edge.second.y),
                        )
                    }
                }
            }
            .pointerInput(state.pageNumber) {
                detectTransformGestures { centroid, pan, gestureZoom, _ ->
                    liveOnTransformed(
                        liveTransform
                            .withZoom(liveTransform.zoom * gestureZoom, centroid.x, centroid.y)
                            .withPanBy(pan.x, pan.y),
                    )
                }
            }
            .semantics { contentDescription = "Contour overlay" },
    ) {
        drawContour(state, transform)
    }
}

@Composable
private fun HandleOverlay(
    state: EditorUiState,
    transform: EditorTransform,
    touchSize: Dp,
    offsetPx: Float,
    viewModel: EditorViewModel,
) {
    for (edge in listOf(EditorEdge.TOP, EditorEdge.BOTTOM)) {
        val points = if (edge == EditorEdge.TOP) state.contour.top else state.contour.bottom
        points.forEachIndexed { index, point ->
            HandleTarget(
                edge = edge,
                index = index,
                count = points.size,
                point = point,
                transform = transform,
                selected = state.selected == EditorHandle(edge, index),
                touchSize = touchSize,
                offsetPx = offsetPx,
                viewModel = viewModel,
            )
        }
    }
}

@Composable
private fun ZoomControls(
    zoom: Float,
    onZoom: (Float) -> Unit,
    onFit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TextButton(onClick = { onZoom((zoom / ZOOM_STEP).coerceAtLeast(EditorTransform.MIN_ZOOM)) }) {
            Text("-")
        }
        TextButton(onClick = { onZoom((zoom * ZOOM_STEP).coerceAtMost(EditorTransform.MAX_ZOOM)) }) {
            Text("+")
        }
        TextButton(onClick = onFit) { Text("Zoom to fit") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HandleTarget(
    edge: EditorEdge,
    index: Int,
    count: Int,
    point: EditorPoint,
    transform: EditorTransform,
    selected: Boolean,
    touchSize: Dp,
    offsetPx: Float,
    viewModel: EditorViewModel,
) {
    val handle = EditorHandle(edge, index)
    val screen = transform.imageToScreen(point.x, point.y)
    val latestScreen by rememberUpdatedState(screen)
    val latestTransform by rememberUpdatedState(transform)
    val latestPoint by rememberUpdatedState(point)
    val edgeName = if (edge == EditorEdge.TOP) "Top" else "Bottom"
    val description = "$edgeName edge point ${index + 1} of $count"

    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (latestScreen.x - offsetPx / 2f).roundToInt(),
                    (latestScreen.y - offsetPx / 2f).roundToInt(),
                )
            }
            .size(touchSize)
            .semantics {
                contentDescription = description
                this.selected = selected
                customActions = nudgeActions(handle, viewModel)
            }
            .combinedClickable(
                onClick = { viewModel.select(handle) },
                onLongClick = { viewModel.delete(handle) },
            )
            .pointerInput(handle) {
                var accumulated = Offset.Zero
                var grabbed = EditorPoint(0.0, 0.0)
                detectDragGestures(
                    onDragStart = {
                        accumulated = Offset.Zero
                        grabbed = latestPoint
                        viewModel.beginDrag(handle)
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        accumulated += amount
                        val current = latestTransform
                        viewModel.dragTo(
                            EditorPoint(
                                grabbed.x + accumulated.x / current.contentWidth,
                                grabbed.y + accumulated.y / current.contentHeight,
                            ),
                        )
                    },
                    onDragEnd = { viewModel.endDrag() },
                    onDragCancel = { viewModel.endDrag() },
                )
            },
    ) {
        Box(modifier = Modifier.size(touchSize).background(Color.Transparent))
    }
}

private fun nudgeActions(
    handle: EditorHandle,
    viewModel: EditorViewModel,
): List<CustomAccessibilityAction> = listOf(
    CustomAccessibilityAction("Nudge left 1 pixel") { viewModel.nudge(handle, -1.0, 0.0); true },
    CustomAccessibilityAction("Nudge right 1 pixel") { viewModel.nudge(handle, 1.0, 0.0); true },
    CustomAccessibilityAction("Nudge up 1 pixel") { viewModel.nudge(handle, 0.0, -1.0); true },
    CustomAccessibilityAction("Nudge down 1 pixel") { viewModel.nudge(handle, 0.0, 1.0); true },
)

private const val HANDLE_TOUCH_DP = 48
private const val ZOOM_STEP = 1.5f
