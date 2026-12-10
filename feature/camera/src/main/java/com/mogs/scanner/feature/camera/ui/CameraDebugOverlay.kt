package com.mogs.scanner.feature.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mogs.scanner.feature.camera.BuildConfig

/** The debug overlay's text colour: a pale green that reads as "diagnostics" on a black box. */
private const val DEBUG_TEXT_ARGB = 0xFFB0FFB0

/** How opaque the overlay's black background is, so the preview stays visible behind the text. */
private const val OVERLAY_ALPHA = 0.55f

/** The overlay's maximum height, so even a long dump cannot cover the viewfinder. */
private const val MAX_OVERLAY_HEIGHT_DP = 240

/** The overlay's height cap; it scrolls instead of growing past this. */
private val maxOverlayHeight = MAX_OVERLAY_HEIGHT_DP.dp

/**
 * The small toggle for the debug overlay. Debug builds only, and collapsed by default: the overlay
 * is where the requested-versus-actual geometry, the analysis line and the capture's status/path
 * lines live, so the preview itself stays free of variable-length text.
 */
@Composable
fun DebugOverlayToggle(expanded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val description = if (expanded) HIDE_OVERLAY_DESCRIPTION else SHOW_OVERLAY_DESCRIPTION
    TextButton(
        onClick = onToggle,
        modifier = modifier
            .testTag(DEBUG_TOGGLE_TEST_TAG)
            .semantics { contentDescription = description },
    ) {
        Text(text = DEBUG_LABEL, color = Color.White, fontSize = 11.sp)
    }
}

/**
 * The expanded debug panel: capped at [maxOverlayHeight] and vertically scrollable.
 *
 * It is not composed at all while collapsed, so it cannot intercept a tap or a focus tap on the
 * preview. Gated by `BuildConfig.DEBUG` (not by a debug-only source set) so release builds never
 * render it and the call site stays identical in both variants.
 */
@Composable
fun CameraDebugOverlay(lines: List<String>, modifier: Modifier = Modifier) {
    if (!BuildConfig.DEBUG || lines.isEmpty()) return
    Column(
        modifier = modifier
            .heightIn(max = maxOverlayHeight)
            .background(Color.Black.copy(alpha = OVERLAY_ALPHA), RoundedCornerShape(4.dp))
            .verticalScroll(rememberScrollState())
            .padding(6.dp)
            .testTag(DEBUG_PANEL_TEST_TAG),
    ) {
        for (line in lines) {
            Text(text = line, color = Color(DEBUG_TEXT_ARGB), fontSize = 9.sp)
        }
    }
}

private const val DEBUG_LABEL = "Debug"
private const val SHOW_OVERLAY_DESCRIPTION = "Show debug overlay"
private const val HIDE_OVERLAY_DESCRIPTION = "Hide debug overlay"
