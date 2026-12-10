package com.mogs.scanner.feature.camera.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge

/**
 * Host for the camera layout regression tests.
 *
 * It is edge-to-edge exactly like `:app`'s `MainActivity`, because the bug under test only appears
 * when the screen is laid out behind the system bars (T-05/ADR 007, T-06b). The test sets the
 * content itself through `AndroidComposeTestRule.setContent`.
 */
class CameraLayoutTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
    }
}
