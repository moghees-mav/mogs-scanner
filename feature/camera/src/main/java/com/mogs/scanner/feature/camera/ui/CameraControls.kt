package com.mogs.scanner.feature.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mogs.scanner.feature.camera.BuildConfig
import com.mogs.scanner.feature.camera.CameraUiState
import com.mogs.scanner.feature.camera.CaptureSummary

/**
 * The capture screen's fixed controls (T-06b).
 *
 * Each control is laid out in its own slot by `CameraContent`; nothing here is in the same flow as
 * variable-length text, and [shutterBarHeight] is the only number that ties the error messages to the
 * shutter bar. Positions therefore cannot be changed by a capture result, a long file path or the
 * debug overlay.
 */

private const val EDGE_PADDING_DP = 12
private const val SHUTTER_DIAMETER_DP = 80
private const val SHUTTER_RING_WIDTH_DP = 4
private const val THUMBNAIL_SLOT_DP = 56

/** The shutter's diameter; comfortably above the 72 dp minimum touch target. */
private val shutterDiameter = SHUTTER_DIAMETER_DP.dp

/** Ring thickness of the shutter graphic. */
private val shutterRingWidth = SHUTTER_RING_WIDTH_DP.dp

/** The white dot's radius as a fraction of the ring's radius, idle and while a capture is running. */
private const val READY_DOT_FRACTION = 0.62f
private const val CAPTURING_DOT_FRACTION = 0.42f

/** How opaque the shutter graphic is when the camera is not ready or a capture is running. */
private const val DISABLED_ALPHA = 0.4f

/** Side padding of the top row and the status messages. */
internal val edgePadding = EDGE_PADDING_DP.dp

/** The fixed-size thumbnail slot in the bottom-left corner. */
internal val thumbnailSlotSize = THUMBNAIL_SLOT_DP.dp

/** The shutter bar's height: the shutter plus its padding above and below. */
internal val shutterBarHeight = (SHUTTER_DIAMETER_DP + EDGE_PADDING_DP * 2).dp

/** "Pages" and the torch control, with the debug toggle, in one row below the status bar. */
@Composable
internal fun CameraTopArea(
    state: CameraUiState,
    debugExpanded: Boolean,
    onToggleDebug: () -> Unit,
    onTorch: () -> Unit,
    onOpenPages: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        CameraTopBar(
            state = state,
            debugExpanded = debugExpanded,
            onToggleDebug = onToggleDebug,
            onTorch = onTorch,
            onOpenPages = onOpenPages,
        )
        if (BuildConfig.DEBUG && debugExpanded) {
            CameraDebugOverlay(
                lines = debugLinesOf(state),
                modifier = Modifier.fillMaxWidth().padding(horizontal = edgePadding),
            )
        }
    }
}

/** One row: "Pages" on the start side, the debug toggle and the torch on the end side. */
@Composable
private fun CameraTopBar(
    state: CameraUiState,
    debugExpanded: Boolean,
    onToggleDebug: () -> Unit,
    onTorch: () -> Unit,
    onOpenPages: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = edgePadding, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onOpenPages) {
            Text(text = PAGES_LABEL, color = Color.White)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (BuildConfig.DEBUG) {
                DebugOverlayToggle(expanded = debugExpanded, onToggle = onToggleDebug)
            }
            if (state.torchAvailable) {
                TorchControl(on = state.torchOn, onClick = onTorch)
            }
        }
    }
}

/**
 * The torch toggle. The label and the content description both state the current state, and the
 * behaviour is unchanged: the screen calls `CameraSession.setTorch` and the shown state still comes
 * from `CameraInfo.getTorchState()`, not from the tap.
 */
@Composable
private fun TorchControl(on: Boolean, onClick: () -> Unit) {
    val label = if (on) TORCH_ON_LABEL else TORCH_OFF_LABEL
    TextButton(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = label },
    ) {
        Text(text = label, color = Color.White, fontSize = 12.sp)
    }
}

/** The fixed 56 dp thumbnail slot; an empty slot of the same size is reserved before a capture. */
@Composable
internal fun CaptureThumbnailSlot(summary: CaptureSummary?, modifier: Modifier = Modifier) {
    Box(modifier = modifier.size(thumbnailSlotSize).testTag(THUMBNAIL_TEST_TAG)) {
        if (summary != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(1.dp, Color.White, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                ThumbnailImage(summary = summary)
            }
        }
    }
}

/** The last capture, never a full-resolution bitmap (spec 2.4, AGENT_RULES 7). */
@Composable
private fun ThumbnailImage(summary: CaptureSummary) {
    val bitmap = summary.thumbnail
    if (bitmap == null) {
        Text(text = "saving", color = Color.White, fontSize = 9.sp)
        return
    }
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = LAST_CAPTURE_DESCRIPTION,
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize(),
    )
}

/** Capture and camera errors. They grow upwards from a fixed bottom offset, not into the shutter. */
@Composable
internal fun CameraStatusMessages(state: CameraUiState, modifier: Modifier = Modifier) {
    val messages = buildList {
        state.captureError?.let { add(it) }
        state.pageSaveError?.let { add("Page not saved: $it") }
        state.cameraError?.let { add("Camera unavailable: $it") }
    }
    if (messages.isEmpty()) return
    Column(
        modifier = modifier.padding(horizontal = edgePadding),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        for (message in messages) {
            Text(text = message, color = Color(ERROR_TEXT_ARGB), fontSize = 13.sp)
        }
    }
}

/**
 * The shutter's own fixed bottom container. Nothing else is laid out in it, so its position depends
 * only on the window height and the navigation-bar inset.
 */
@Composable
internal fun CaptureShutterBar(
    state: CameraUiState,
    onShutter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxWidth().height(shutterBarHeight).padding(edgePadding),
        contentAlignment = Alignment.Center,
    ) {
        ShutterButton(
            enabled = state.cameraReady && !state.capturing,
            capturing = state.capturing,
            onClick = onShutter,
        )
    }
}

/**
 * The circular shutter: a ring and a filled dot, no text, so it cannot wrap the way the old "Capture"
 * label did. 80 dp is above the 72 dp minimum touch target, and the node carries both the
 * [SHUTTER_TEST_TAG] and the "Capture photo" content description.
 */
@Composable
private fun ShutterButton(
    enabled: Boolean,
    capturing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(shutterDiameter)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = SHUTTER_DESCRIPTION,
                onClick = onClick,
            )
            .semantics { contentDescription = SHUTTER_DESCRIPTION }
            .testTag(SHUTTER_TEST_TAG),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val ringWidth = shutterRingWidth.toPx()
            val radius = (size.minDimension - ringWidth) / 2f
            val alpha = if (enabled) 1f else DISABLED_ALPHA
            drawCircle(
                color = Color.White.copy(alpha = alpha),
                radius = radius,
                style = Stroke(width = ringWidth),
            )
            drawCircle(
                color = Color.White.copy(alpha = alpha),
                radius = radius * if (capturing) CAPTURING_DOT_FRACTION else READY_DOT_FRACTION,
            )
        }
    }
}

/** The visible labels of the top bar and of the last capture. */
private const val PAGES_LABEL = "Pages"
private const val TORCH_ON_LABEL = "Torch: on"
private const val TORCH_OFF_LABEL = "Torch: off"
private const val LAST_CAPTURE_DESCRIPTION = "Last captured page"

/** Debug lines, in the order they read best: session geometry, analysis, then the last capture. */
private fun debugLinesOf(state: CameraUiState): List<String> = buildList {
    addAll(state.resolutionLines)
    state.analysisLine?.let { add(it) }
    state.lastCapture?.debugLines?.let { addAll(it) }
}
