package com.mogs.scanner

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.mogs.scanner.feature.camera.CameraViewModel
import com.mogs.scanner.feature.camera.ui.CameraScreen
import com.mogs.scanner.ui.theme.MogsTheme
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Single-activity shell. The launch destination is the T-05 capture screen; later slices add the
 * editor, page management and export around it.
 *
 * The injected [appContext] is still used at startup so the Hilt graph is proven at runtime, not
 * merely at compile time.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    @ApplicationContext
    lateinit var appContext: Context

    private val cameraViewModel: CameraViewModel by viewModels {
        CameraViewModel.factory(application)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d(TAG, "started; package=${appContext.packageName}")
        enableEdgeToEdge()
        setContent {
            MogsTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    CameraScreen(viewModel = cameraViewModel)
                }
            }
        }
    }

    private companion object {
        const val TAG = "Mogs"
    }
}
