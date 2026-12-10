package com.mogs.scanner.feature.camera.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mogs.scanner.feature.camera.CameraPermissionState
import com.mogs.scanner.feature.camera.CameraUiState
import com.mogs.scanner.feature.camera.CaptureSummary
import com.mogs.scanner.feature.camera.coords.SizePx
import com.mogs.scanner.feature.camera.exif.ExifOrientation
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression tests for the phone bug "the shutter disappears after the first capture" (T-06b,
 * `docs/DEBUG_LOG.md` 2026-12-09).
 *
 * The shutter used to share a `Row` with the thumbnail and four lines of debug text. The text is an
 * unweighted child measured with the Row's whole remaining width, so after a capture the shutter was
 * measured with ~0 px and laid out at 0x0 - still present, still clickable, invisible and untappable.
 * Nothing applied window insets either, so the top row and the shutter sat inside the status and
 * navigation bars.
 *
 * Every test asserts the same contract: the shutter is displayed, enabled, at least 72 dp, and fully
 * inside the system-bar-safe area, no matter what the text or the debug overlay does. The host
 * activity is edge-to-edge like `:app`'s `MainActivity`, because the inset half of the bug only
 * exists then.
 */
@RunWith(AndroidJUnit4::class)
class CameraControlsLayoutTest {

    @get:Rule
    val rule: AndroidComposeTestRule<*, CameraLayoutTestActivity> =
        createAndroidComposeRule<CameraLayoutTestActivity>()

    private val state = mutableStateOf(initialState())
    private var contentSet = false

    @Test
    fun shutterIsDisplayedEnabledAndInsideTheSafeAreaInitially() {
        show(initialState())

        assertShutterIsUsable()
        assertInsideSafeArea(rule.onNodeWithText(PAGES_LABEL), "\"$PAGES_LABEL\"")
        assertInsideSafeArea(
            rule.onNodeWithContentDescription(TORCH_OFF_DESCRIPTION),
            "the torch control",
        )
        assertTrue(
            "the test must run in portrait to be the reported case",
            safeArea().height > safeArea().width,
        )
    }

    @Test
    fun shutterStaysInsideTheSafeAreaAfterACaptureWithLongStatusLines() {
        show(capturedState(UUID_FIRST))

        assertShutterIsUsable()
        // The status lines are debug information: with the overlay collapsed they must not be drawn
        // over the preview at all, let alone next to the shutter.
        rule.onNodeWithText(FIRST_PATH, substring = true).assertDoesNotExist()
    }

    @Test
    fun shutterStaysInsideTheSafeAreaWithTheDebugOverlayExpanded() {
        show(capturedState(UUID_FIRST))
        rule.onNodeWithTag(DEBUG_TOGGLE_TEST_TAG).assertExists().performClick()
        rule.waitForIdle()

        assertShutterIsUsable()
        val panel = rule.onNodeWithTag(DEBUG_PANEL_TEST_TAG)
        panel.assertIsDisplayed()
        panel.assert(hasScrollAction())
        assertInsideSafeArea(panel, "the expanded debug overlay")
        val panelBounds = panel.fetchSemanticsNode().boundsInWindow
        assertTrue(
            "the expanded overlay is ${panelBounds.height} px tall; it must stay under half of the " +
                "safe height so it cannot cover the preview",
            panelBounds.height <= safeArea().height * MAX_OVERLAY_HEIGHT_FRACTION,
        )
    }

    @Test
    fun shutterStaysInsideTheSafeAreaAfterASecondCaptureInARow() {
        show(capturedState(UUID_FIRST))
        assertShutterIsUsable()

        show(capturedState(UUID_SECOND))
        assertShutterIsUsable()
    }

    @Test
    fun shutterStaysInsideTheSafeAreaInLandscape() {
        show(initialState())
        try {
            rotateTo(Configuration.ORIENTATION_LANDSCAPE)
            assertShutterIsUsable()
            assertTrue(
                "the test must be laid out in landscape",
                safeArea().width > safeArea().height,
            )
        } finally {
            rotateTo(Configuration.ORIENTATION_PORTRAIT)
        }
    }

    @Test
    fun shutterIsACircularCaptureTargetWithADescription() {
        show(initialState())

        val shutter = rule.onNodeWithTag(SHUTTER_TEST_TAG)
        shutter.assertExists()
        shutter.assertIsEnabled()
        val described = rule.onNodeWithContentDescription(SHUTTER_DESCRIPTION)
        described.assertExists()
        assertTrue(
            "the shutter and its contentDescription must be the same node",
            described.fetchSemanticsNode().boundsInWindow == shutter.fetchSemanticsNode().boundsInWindow,
        )
        // A ring-and-dot graphic cannot wrap: no text may remain inside the shutter.
        rule.onNodeWithText(CAPTURE_LABEL, substring = true).assertDoesNotExist()
    }

    private fun show(next: CameraUiState) {
        state.value = next
        if (!contentSet) {
            rule.setContent {
                MaterialTheme {
                    CameraContent(
                        state = state.value,
                        preview = { Box(Modifier.fillMaxSize().background(Color.Black)) },
                        onShutter = {},
                        onTorch = {},
                        onTapToFocus = { _, _ -> },
                        onOpenPages = {},
                    )
                }
            }
            contentSet = true
        }
        rule.waitForIdle()
    }

    private fun assertShutterIsUsable() {
        val shutter = rule.onNodeWithTag(SHUTTER_TEST_TAG)
        shutter.assertExists()
        shutter.assertIsDisplayed()
        shutter.assertIsEnabled()
        val bounds = shutter.fetchSemanticsNode().boundsInWindow
        val density = rule.activity.resources.displayMetrics.density
        assertTrue(
            "the shutter is ${bounds.width} x ${bounds.height} px, which is below the " +
                "$MIN_TOUCH_TARGET_DP dp touch target",
            bounds.width / density >= MIN_TOUCH_TARGET_DP &&
                bounds.height / density >= MIN_TOUCH_TARGET_DP,
        )
        assertInsideSafeArea(shutter, "the shutter")
    }

    private fun assertInsideSafeArea(node: SemanticsNodeInteraction, label: String) {
        val bounds = node.fetchSemanticsNode().boundsInWindow
        val safe = safeArea()
        assertTrue(
            "$label must be fully inside the system-bar-safe area $safe but is $bounds " +
                "(window ${rule.onRoot().fetchSemanticsNode().boundsInWindow})",
            bounds.left >= safe.left &&
                bounds.top >= safe.top &&
                bounds.right <= safe.right &&
                bounds.bottom <= safe.bottom,
        )
    }

    /** The window bounds minus the status/navigation bars and any display cutout. */
    private fun safeArea(): Rect {
        val windowInsets = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)
            ?: error("the test window must have root window insets")
        val bars = windowInsets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val root = rule.onRoot().fetchSemanticsNode().boundsInWindow
        return Rect(
            left = root.left + bars.left,
            top = root.top + bars.top,
            right = root.right - bars.right,
            bottom = root.bottom - bars.bottom,
        )
    }

    private fun rotateTo(orientation: Int) {
        rule.activity.requestedOrientation = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        rule.waitUntil(timeoutMillis = ROTATION_TIMEOUT_MS) {
            rule.activity.resources.configuration.orientation == orientation
        }
        rule.waitForIdle()
    }

    private companion object {
        const val PAGES_LABEL = "Pages"
        const val CAPTURE_LABEL = "Capture"
        const val SHUTTER_DESCRIPTION = "Capture photo"
        const val TORCH_OFF_DESCRIPTION = "Torch: off"
        const val MIN_TOUCH_TARGET_DP = 72f
        const val MAX_OVERLAY_HEIGHT_FRACTION = 0.5f
        const val THUMBNAIL_PIXELS = 8
        const val ROTATION_TIMEOUT_MS = 15_000L
        const val UUID_FIRST = "2f1c7b9e-6a5d-4f2b-9c8e-1d3a5b7c9e0f"
        const val UUID_SECOND = "8d4e6a1c-3b7f-4c9d-8e2a-5f6b7c8d9e0a"
        const val FIRST_PATH =
            "/data/user/0/com.mogs.scanner/files/pages/$UUID_FIRST/original.jpg"

        val RESOLUTION_LINES = listOf(
            "requested: 4:3 sensor buffers for all three, capture <= 12 MP; sensor rotation 90",
            "viewport 3:4 at display rotation 0 (portrait frame)",
            "Preview: requested 4:3 (device default) -> actual 1280x960 crop 1280x960 rot 90 " +
                "(RESOLUTION_INFO)",
            "Preview upright crop 960x1280 (portrait; expected 3:4 portrait: matches)",
            "ImageAnalysis: requested 4:3 <= 960x720 -> actual 640x480 crop 640x480 rot 90 " +
                "(RESOLUTION_INFO)",
            "ImageAnalysis upright crop 480x640 (portrait; expected 3:4 portrait: matches)",
            "ImageCapture: requested 4:3 <= 4000x3000 -> actual 1280x960 crop 1280x960 rot 90 " +
                "(RESOLUTION_INFO)",
            "ImageCapture upright crop 960x1280 (portrait; expected 3:4 portrait: matches)",
        )
        const val ANALYSIS_LINE = "analysis 640x480 crop 640x480 rot 90 luma 102.3"

        fun initialState(): CameraUiState = CameraUiState(
            permission = CameraPermissionState.GRANTED,
            cameraReady = true,
            torchAvailable = true,
            resolutionLines = RESOLUTION_LINES,
            analysisLine = ANALYSIS_LINE,
        )

        fun capturedState(uuid: String): CameraUiState {
            val path = "/data/user/0/com.mogs.scanner/files/pages/$uuid/original.jpg"
            return initialState().copy(
                lastCapture = CaptureSummary(
                    filePath = path,
                    storedSize = SizePx(3264, 2448),
                    orientation = ExifOrientation.ROTATE_90,
                    normalizedSize = SizePx(2448, 3264),
                    thumbnail = Bitmap.createBitmap(
                        THUMBNAIL_PIXELS,
                        THUMBNAIL_PIXELS,
                        Bitmap.Config.ARGB_8888,
                    ),
                    debugLines = listOf(
                        "capture stored 3264x2448, EXIF 6 -> 2448x3264 upright portrait",
                        "ImageCapture resolved 3264x2448",
                        "file $path",
                        "page $uuid saved at revision 1",
                    ),
                ),
            )
        }
    }
}
