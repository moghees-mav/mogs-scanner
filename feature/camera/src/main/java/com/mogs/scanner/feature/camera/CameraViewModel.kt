package com.mogs.scanner.feature.camera

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mogs.scanner.feature.camera.camera.CameraSessionEvent
import com.mogs.scanner.feature.camera.capture.PageCaptureStore
import com.mogs.scanner.feature.camera.capture.PageThumbnails
import com.mogs.scanner.feature.camera.coords.SizePx
import com.mogs.scanner.feature.camera.exif.ExifOrientation
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Runtime camera permission, as the screen needs to render it. */
enum class CameraPermissionState {
    /** Not checked yet, or a request is in flight. */
    UNKNOWN,
    GRANTED,

    /** Denied, and the OS will still show a prompt: asking again is allowed and rational. */
    DENIED,

    /** Denied with "don't ask again", or denied twice: only the system settings can change it. */
    DENIED_PERMANENTLY,
}

/** How the last tap-to-focus ended, for the on-screen indicator. */
enum class FocusResult { NONE, FOCUSING, FOCUSED, FAILED }

/** A captured page, as the UI is allowed to see it: a thumbnail and, in debug, the path. */
data class CaptureSummary(
    val filePath: String,
    val storedSize: SizePx,
    val orientation: ExifOrientation,
    val normalizedSize: SizePx,
    val thumbnail: Bitmap?,
    val debugLines: List<String>,
)

/** Everything the capture screen renders (spec 2.4, AGENT_RULES 7: unidirectional state). */
data class CameraUiState(
    val permission: CameraPermissionState = CameraPermissionState.UNKNOWN,
    val cameraReady: Boolean = false,
    val binding: Boolean = false,
    val cameraError: String? = null,
    val torchAvailable: Boolean = false,
    val torchOn: Boolean = false,
    val capturing: Boolean = false,
    val captureError: String? = null,
    val focusTapView: Pair<Float, Float>? = null,
    val focusResult: FocusResult = FocusResult.NONE,
    val lastCapture: CaptureSummary? = null,
    val resolutionLines: List<String> = emptyList(),
    val analysisLine: String? = null,
)

/**
 * Holds the capture screen's state across rotation and process-level recreation.
 *
 * It never touches an `Activity`, a `View` or the camera itself: the composable owns the
 * `CameraSession`, and everything that reaches this class arrives as a [CameraSessionEvent] or a
 * plain value (AGENT_RULES 7).
 */
class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val store = PageCaptureStore.forFilesDir(application.filesDir)
    private val _state = MutableStateFlow(CameraUiState())
    private val thumbnailExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    val state: StateFlow<CameraUiState> = _state.asStateFlow()

    /** Where the next capture will be written; exposed for tests and for the debug text. */
    val pagesDir: File get() = store.pagesDir

    fun onPermissionStateChanged(permission: CameraPermissionState) {
        _state.update { it.copy(permission = permission) }
    }

    fun onSessionEvent(event: CameraSessionEvent) {
        when (event) {
            is CameraSessionEvent.Ready -> _state.update {
                it.copy(
                    binding = false,
                    cameraReady = true,
                    cameraError = null,
                    torchAvailable = event.torchAvailable,
                    resolutionLines = event.report.logLines(),
                )
            }

            is CameraSessionEvent.Failed -> _state.update {
                it.copy(binding = false, cameraReady = false, cameraError = event.message)
            }

            is CameraSessionEvent.AnalysisFrame -> _state.update {
                it.copy(
                    analysisLine = "analysis ${event.size.width}x${event.size.height} " +
                        "crop ${event.crop.width.toInt()}x${event.crop.height.toInt()} " +
                        "rot ${event.rotationDegrees} luma ${"%.1f".format(event.meanLuma)}",
                )
            }

            is CameraSessionEvent.CaptureSaved -> onCaptureSaved(event)

            is CameraSessionEvent.CaptureFailed -> _state.update {
                it.copy(capturing = false, captureError = event.message)
            }

            is CameraSessionEvent.TorchChanged -> _state.update { it.copy(torchOn = event.on) }

            is CameraSessionEvent.FocusFinished -> _state.update {
                it.copy(
                    focusResult = if (event.focused) FocusResult.FOCUSED else FocusResult.FAILED,
                )
            }
        }
    }

    fun onCaptureRequested() {
        _state.update { it.copy(capturing = true, captureError = null) }
    }

    fun onCaptureRejected(reason: String) {
        _state.update { it.copy(capturing = false, captureError = reason) }
    }

    fun onFocusTap(x: Float, y: Float) {
        _state.update {
            it.copy(focusTapView = x to y, focusResult = FocusResult.FOCUSING)
        }
    }

    private fun onCaptureSaved(event: CameraSessionEvent.CaptureSaved) {
        val normalizedSize = event.orientation.normalizeSize(event.storedSize.width, event.storedSize.height)
        val uprightShape = if (normalizedSize.height > normalizedSize.width) "portrait" else "landscape"
        val debugLines = buildList {
            add(
                "capture stored ${event.storedSize.width}x${event.storedSize.height}, " +
                    "EXIF ${event.orientation.value} -> ${normalizedSize.width}x${normalizedSize.height} " +
                    "upright $uprightShape",
            )
            event.captureResolution?.let { add("ImageCapture resolved ${it.width}x${it.height}") }
            add("file ${event.file.absolutePath}")
        }
        _state.update {
            it.copy(
                capturing = false,
                captureError = null,
                lastCapture = CaptureSummary(
                    filePath = event.file.absolutePath,
                    storedSize = event.storedSize,
                    orientation = event.orientation,
                    normalizedSize = normalizedSize,
                    thumbnail = null,
                    debugLines = debugLines,
                ),
            )
        }
        // Thumbnail decoding is a bounds decode plus one subsampled decode; it stays off the main
        // thread so a slow device cannot jank the shutter animation.
        thumbnailExecutor.execute {
            val bitmap = PageThumbnails.decode(event.file, THUMBNAIL_MAX_EDGE)
            _state.update { state ->
                val summary = state.lastCapture
                if (summary?.filePath == event.file.absolutePath) {
                    state.copy(lastCapture = summary.copy(thumbnail = bitmap))
                } else {
                    state
                }
            }
        }
    }

    override fun onCleared() {
        thumbnailExecutor.shutdown()
    }

    companion object {
        /** Thumbnail long edge; the capture itself is never decoded at full resolution. */
        const val THUMBNAIL_MAX_EDGE: Int = 256

        /**
         * The factory :app uses with `Activity.viewModels()`. The ViewModel needs only the
         * Application, which keeps the module Hilt-free and the screen testable.
         */
        fun factory(application: Application): ViewModelProvider.Factory = viewModelFactory {
            initializer { CameraViewModel(application) }
        }
    }
}
