package com.mogs.scanner.feature.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mogs.scanner.feature.camera.BuildConfig

/** The debug overlay's text colour: a pale green that reads as "diagnostics" on a black box. */
private const val DEBUG_TEXT_ARGB = 0xFFB0FFB0

/** How opaque the overlay's black background is, so the preview stays visible behind the text. */
private const val OVERLAY_ALPHA = 0.55f

/**
 * Requested-versus-actual resolutions, on screen in debug builds only (spec 2.4, T-05 AC).
 *
 * Gated by `BuildConfig.DEBUG` rather than by a debug-only source set so the call site is identical
 * in both variants and release code cannot accidentally keep a debug overlay; release builds render
 * nothing and never populate the lines (see `CameraSession`, which logs and records only in debug).
 */
@Composable
fun CameraDebugOverlay(lines: List<String>, modifier: Modifier = Modifier) {
    if (!BuildConfig.DEBUG || lines.isEmpty()) return
    Column(
        modifier = modifier
            .background(Color.Black.copy(alpha = OVERLAY_ALPHA), RoundedCornerShape(4.dp))
            .padding(6.dp),
    ) {
        for (line in lines) {
            Text(text = line, color = Color(DEBUG_TEXT_ARGB), fontSize = 9.sp)
        }
    }
}
