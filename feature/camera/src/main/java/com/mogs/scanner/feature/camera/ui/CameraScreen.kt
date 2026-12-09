package com.mogs.scanner.feature.camera.ui

import android.content.Context
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mogs.scanner.feature.camera.BuildConfig
import com.mogs.scanner.feature.camera.CameraPermissionState
import com.mogs.scanner.feature.camera.CameraUiState
import com.mogs.scanner.feature.camera.CameraViewModel
import com.mogs.scanner.feature.camera.FocusResult
import com.mogs.scanner.feature.camera.camera.CameraSession
import com.mogs.scanner.feature.camera.permissions.CAMERA_PERMISSION
import com.mogs.scanner.feature.camera.permissions.findActivity
import com.mogs.scanner.feature.camera.permissions.hasCameraPermission
import com.mogs.scanner.feature.camera.permissions.openAppSettings
import com.mogs.scanner.feature.camera.permissions.rememberCameraPermissionLauncher

/** The focus ring's "locked" green. */
private const val FOCUS_DONE_ARGB = 0xFF7CD992

/** The focus ring's "failed" red. */
private const val FOCUS_FAILED_ARGB = 0xFFE57373

/** The error text colour, used for capture and camera failures and for the denied state. */
private const val ERROR_TEXT_ARGB = 0xFFFFB4AB

/** The muted body-text colour (thumbnail debug lines, permission rationale). */
private const val MUTED_TEXT_ARGB = 0xFFB0B0B0

/** The screen's permission state: whether the camera may be used, and how to ask for it. */
private class CameraPermission(val granted: Boolean, val request: () -> Unit)

/** The live camera binding for the screen: the session plus the view it renders into. */
private class CameraBinding(val session: CameraSession, val previewView: PreviewView)

/**
 * The capture screen: preview, shutter, tap-to-focus, torch, and the runtime camera permission flow
 * (T-05 AC). State comes from [CameraViewModel]; this composable owns the `CameraSession` because a
 * session holds a `PreviewView` and a `LifecycleOwner` and must not outlive the screen.
 */
@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    onOpenPages: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = remember(context) { context.findActivity() }
    val permission = rememberCameraPermission(viewModel, activity, context, lifecycleOwner)

    if (!permission.granted) {
        CameraPermissionGate(
            state = state,
            hasActivity = activity != null,
            onRequest = permission.request,
            onOpenSettings = { context.openAppSettings() },
            modifier = modifier,
        )
        return
    }

    val binding = rememberCameraSession(viewModel, context, lifecycleOwner)
    CameraContent(
        state = state,
        previewView = binding.previewView,
        onShutter = {
            if (!state.capturing) {
                viewModel.onCaptureRequested()
                binding.session.capture()
            }
        },
        onTorch = { binding.session.setTorch(!state.torchOn) },
        onTapToFocus = { x, y ->
            viewModel.onFocusTap(x, y)
            binding.session.focus(x, y)
        },
        onOpenPages = onOpenPages,
        modifier = modifier,
    )
}

/**
 * The camera permission and the launcher that requests it.
 *
 * Re-checked on every resume because the user may grant the permission in system settings while the
 * screen is in the background, and a denial is classified as temporary or permanent so the gate can
 * offer the right action.
 */
@Composable
private fun rememberCameraPermission(
    viewModel: CameraViewModel,
    activity: ComponentActivity?,
    context: Context,
    owner: LifecycleOwner,
): CameraPermission {
    var granted by remember { mutableStateOf(context.hasCameraPermission()) }
    val launcher = rememberCameraPermissionLauncher { result ->
        granted = result
        if (!result) {
            viewModel.onPermissionStateChanged(
                if (activity?.shouldShowRequestPermissionRationale(CAMERA_PERMISSION) == true) {
                    CameraPermissionState.DENIED
                } else {
                    CameraPermissionState.DENIED_PERMANENTLY
                },
            )
        }
    }

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = context.hasCameraPermission()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(granted) {
        if (granted) {
            viewModel.onPermissionStateChanged(CameraPermissionState.GRANTED)
        }
    }

    return CameraPermission(granted) { launcher.launch(CAMERA_PERMISSION) }
}

/**
 * Creates the preview view and the session, attaches the session for as long as the screen is
 * composed, and rebinds when the display rotation changes (ADR 007 amendment 6.4).
 */
@Composable
private fun rememberCameraSession(
    viewModel: CameraViewModel,
    context: Context,
    owner: LifecycleOwner,
): CameraBinding {
    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val session = remember(viewModel, context) {
        CameraSession(context) { viewModel.onSessionEvent(it) }
    }
    val rotation = rememberDisplayRotation()
    DisposableEffect(owner, previewView) {
        session.setMeteringPointFactory(previewView.meteringPointFactory)
        session.attach(owner, previewView.surfaceProvider, rotation)
        onDispose { session.detach() }
    }
    LaunchedEffect(rotation) { session.updateTargetRotation(rotation) }
    return CameraBinding(session, previewView)
}

/**
 * The display rotation, re-read through a `DisplayListener`: the shared viewport follows the display
 * orientation, and a rotation that does not recreate the activity must still rebind the use cases
 * (there is no `configChanges` today, but the session must not depend on that).
 */
@Composable
private fun rememberDisplayRotation(): Int {
    val context = LocalContext.current
    val view = LocalView.current
    val displayManager = remember(context) { context.getSystemService(DisplayManager::class.java) }
    var rotation by remember(view) {
        mutableIntStateOf(view.display?.rotation ?: Surface.ROTATION_0)
    }
    DisposableEffect(displayManager, view) {
        val manager = displayManager
        if (manager == null) {
            onDispose { }
        } else {
            val listener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit

                override fun onDisplayRemoved(displayId: Int) = Unit

                override fun onDisplayChanged(displayId: Int) {
                    val display = view.display ?: return
                    if (display.displayId == displayId) {
                        rotation = display.rotation
                    }
                }
            }
            manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
            onDispose { manager.unregisterDisplayListener(listener) }
        }
    }
    return rotation
}

/** Stateless body of the screen, so rotation and permission logic stay out of the layout code. */
@Composable
private fun CameraContent(
    state: CameraUiState,
    previewView: PreviewView,
    onShutter: () -> Unit,
    onTorch: () -> Unit,
    onTapToFocus: (Float, Float) -> Unit,
    onOpenPages: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset -> onTapToFocus(offset.x, offset.y) }
                },
        ) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        }

        FocusRing(state = state)

        CameraDebugOverlay(
            lines = buildList {
                addAll(state.resolutionLines)
                state.analysisLine?.let { add(it) }
            },
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
        )

        TextButton(
            onClick = onOpenPages,
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
        ) {
            Text(text = "Pages", color = Color.White)
        }

        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            state.captureError?.let {
                Text(text = it, color = Color(ERROR_TEXT_ARGB), fontSize = 13.sp)
            }
            state.pageSaveError?.let {
                Text(text = "Page not saved: $it", color = Color(ERROR_TEXT_ARGB), fontSize = 13.sp)
            }
            state.cameraError?.let {
                Text(text = "Camera unavailable: $it", color = Color(ERROR_TEXT_ARGB), fontSize = 13.sp)
            }
            CaptureControls(state = state, onShutter = onShutter, onTorch = onTorch)
        }
    }
}

/** The tap-to-focus ring at the last tap point, coloured by the focus result. */
@Composable
private fun FocusRing(state: CameraUiState) {
    val tap = state.focusTapView ?: return
    val ringColor = when (state.focusResult) {
        FocusResult.FOCUSED -> Color(FOCUS_DONE_ARGB)
        FocusResult.FAILED -> Color(FOCUS_FAILED_ARGB)
        else -> Color.White
    }
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawCircle(
            color = ringColor,
            radius = 30.dp.toPx(),
            center = Offset(tap.first, tap.second),
            style = Stroke(width = 2.dp.toPx()),
        )
    }
}

/** Thumbnail, shutter and torch toggle, kept on one row so the shutter stays centred. */
@Composable
private fun CaptureControls(state: CameraUiState, onShutter: () -> Unit, onTorch: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CaptureThumbnail(state = state)

        Button(
            onClick = onShutter,
            enabled = state.cameraReady && !state.capturing,
            shape = CircleShape,
            modifier = Modifier.size(76.dp),
        ) {
            Text(text = if (state.capturing) "..." else "Capture", fontSize = 12.sp)
        }

        if (state.torchAvailable) {
            TextButton(onClick = onTorch) {
                Text(text = if (state.torchOn) "Torch off" else "Torch on", color = Color.White)
            }
        } else {
            Box(modifier = Modifier.width(64.dp))
        }
    }
}

/** The last capture: a thumbnail only, never a full-resolution bitmap (spec 2.4). */
@Composable
private fun CaptureThumbnail(state: CameraUiState) {
    val summary = state.lastCapture
    val thumbnail: Bitmap? = summary?.thumbnail
    if (summary == null) {
        Box(modifier = Modifier.size(64.dp))
        return
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // The frame takes the upright capture's shape, so a portrait page reads as portrait here
        // exactly as it does in the preview (ADR 007 amendment 6.4).
        val uprightAspect = if (summary.normalizedSize.height > 0) {
            summary.normalizedSize.width.toFloat() / summary.normalizedSize.height.toFloat()
        } else {
            1f
        }
        Box(
            modifier = Modifier
                .height(64.dp)
                .aspectRatio(uprightAspect)
                .border(1.dp, Color.White, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail.asImageBitmap(),
                    contentDescription = "Last captured page",
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(text = "saving", color = Color.White, fontSize = 10.sp)
            }
        }
        if (BuildConfig.DEBUG) {
            Text(
                text = summary.debugLines.joinToString("\n"),
                color = Color(MUTED_TEXT_ARGB),
                fontSize = 9.sp,
            )
        }
    }
}

/** Rationale and denied states: why the camera is needed, and how to enable it again. */
@Composable
private fun CameraPermissionGate(
    state: CameraUiState,
    hasActivity: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize().background(Color.Black).padding(24.dp)) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Camera access is needed to scan pages",
                color = Color.White,
                fontSize = 18.sp,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "MOGS reads pages through the camera. Photos stay on this device; the app has " +
                    "no storage permission and writes captures to its own private folder.",
                color = Color(MUTED_TEXT_ARGB),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 12.dp),
            )
            if (state.permission == CameraPermissionState.DENIED_PERMANENTLY) {
                Text(
                    text = "Camera access is off. Enable it in Settings > Apps > MOGS > " +
                        "Permissions > Camera, then come back to this screen.",
                    color = Color(ERROR_TEXT_ARGB),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Button(onClick = onOpenSettings, modifier = Modifier.padding(top = 16.dp)) {
                    Text(text = "Open app settings")
                }
            } else {
                Button(
                    onClick = onRequest,
                    enabled = hasActivity,
                    modifier = Modifier.padding(top = 16.dp),
                ) {
                    Text(text = "Allow camera access")
                }
            }
        }
    }
}
