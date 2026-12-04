package com.mogs.scanner.feature.camera.camera

import android.content.Context
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.Preview
import androidx.camera.core.ResolutionInfo
import androidx.camera.core.TorchState
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.mogs.scanner.feature.camera.BuildConfig
import com.mogs.scanner.feature.camera.capture.PageCaptureStore
import com.mogs.scanner.feature.camera.capture.YPlaneAnalyzer
import com.mogs.scanner.feature.camera.coords.RectD
import com.mogs.scanner.feature.camera.coords.SizePx
import com.mogs.scanner.feature.camera.exif.ExifOrientation
import com.mogs.scanner.feature.camera.exif.JpegDimensions
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Everything the screen needs to know that originates from CameraX. */
sealed interface CameraSessionEvent {
    /** The provider is up and the use case group is bound: the preview is live. */
    data class Ready(val report: ResolutionReport, val torchAvailable: Boolean) : CameraSessionEvent

    /** Binding failed (no camera, no permission, or an OEM rejection). */
    data class Failed(val message: String) : CameraSessionEvent

    /** One analysis frame's geometry; the first frames of a session are the interesting ones. */
    data class AnalysisFrame(
        val size: SizePx,
        val crop: RectD,
        val rotationDegrees: Int,
        val meanLuma: Double,
    ) : CameraSessionEvent

    /** The camera wrote a JPEG; [storedSize] and [orientation] were read back from that file. */
    data class CaptureSaved(
        val file: File,
        val storedSize: SizePx,
        val orientation: ExifOrientation,
        val captureResolution: SizePx?,
    ) : CameraSessionEvent

    data class CaptureFailed(val message: String) : CameraSessionEvent

    data class TorchChanged(val on: Boolean) : CameraSessionEvent

    data class FocusFinished(val focused: Boolean) : CameraSessionEvent
}

/**
 * Owns the CameraX `UseCaseGroup` for the capture screen: one `Preview`, one `ImageAnalysis` and
 * one `ImageCapture` sharing a single `ViewPort` whose aspect follows the display orientation
 * (3:4 on a portrait display, 4:3 on a landscape one), bound to the caller's lifecycle (spec 2.4,
 * T-05 AC, ADR 007 amendment 6).
 *
 * The instance is deliberately *not* kept in the ViewModel: it holds a surface provider and a
 * `LifecycleOwner`, neither of which may outlive the screen (AGENT_RULES 7). The composable creates
 * it, the ViewModel only ever sees the resulting [CameraSessionEvent]s.
 *
 * It also never takes a `PreviewView`: the screen passes `PreviewView.getSurfaceProvider()` and
 * `getMeteringPointFactory()`, which keeps the session headless-testable on an emulator without a
 * window.
 */
class CameraSession(
    context: Context,
    private val onEvent: (CameraSessionEvent) -> Unit,
) {
    private val appContext: Context = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val captureStore = PageCaptureStore.forFilesDir(appContext.filesDir)

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var imageCapture: ImageCapture? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var surfaceProvider: Preview.SurfaceProvider? = null
    private var meteringPointFactory: MeteringPointFactory? = null
    private var surfaceRotation: Int = Surface.ROTATION_0
    private var attached: Boolean = false
    private var analysisFrameCount: Int = 0

    /** The metering factory for tap-to-focus; in production `PreviewView.getMeteringPointFactory()`. */
    fun setMeteringPointFactory(factory: MeteringPointFactory) {
        meteringPointFactory = factory
    }

    /** Binds the use case group once the provider future completes. Safe to call again on rotation. */
    fun attach(owner: LifecycleOwner, provider: Preview.SurfaceProvider, rotation: Int) {
        lifecycleOwner = owner
        surfaceProvider = provider
        surfaceRotation = rotation
        attached = true
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener(
            {
                val resolved = try {
                    future.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    onEvent(CameraSessionEvent.Failed(e.cause?.message ?: "camera provider unavailable"))
                    return@addListener
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    onEvent(CameraSessionEvent.Failed("camera provider request was interrupted"))
                    return@addListener
                }
                onProviderReady(resolved)
            },
            mainExecutor,
        )
    }

    /** Unbinds everything and releases the analysis thread. The preview stops immediately. */
    fun detach() {
        attached = false
        runCatching { provider?.unbindAll() }
        preview?.let { runCatching { it.setSurfaceProvider(null) } }
        analysis?.clearAnalyzer()
        camera = null
        preview = null
        analysis = null
        imageCapture = null
        surfaceProvider = null
        meteringPointFactory = null
        lifecycleOwner = null
        analysisExecutor.shutdown()
    }

    /**
     * Applies a display rotation to every use case, then rebinds: `ViewPort` rotation is fixed at
     * bind time, so a rotation change is a rebind rather than a field update (T-05 AC: handle
     * rotation and `targetRotation` updates). The shared viewport's aspect is derived from the new
     * rotation inside [bindUseCases], so the rebind is what turns a portrait frame into a landscape
     * one and back (ADR 007 amendment 6.4).
     */
    fun updateTargetRotation(rotation: Int) {
        if (rotation == surfaceRotation) return
        ViewPortFraming.forDisplayRotation(rotation) // validates before mutating any state
        surfaceRotation = rotation
        preview?.targetRotation = rotation
        analysis?.targetRotation = rotation
        imageCapture?.targetRotation = rotation
        rebind()
    }

    /** Captures into a fresh `filesDir/pages/<uuid>/original.jpg`. */
    fun capture() {
        val useCase = imageCapture
        if (useCase == null) {
            onEvent(CameraSessionEvent.CaptureFailed("camera is not ready"))
            return
        }
        val destination = try {
            captureStore.createCaptureFile()
        } catch (e: IllegalStateException) {
            onEvent(CameraSessionEvent.CaptureFailed(e.message ?: "cannot create the page directory"))
            return
        }
        val options = ImageCapture.OutputFileOptions.Builder(destination).build()
        useCase.takePicture(
            options,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    onEvent(readBackCapture(destination, useCase))
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.w(TAG, "capture failed: ${exception.message}", exception)
                    onEvent(
                        CameraSessionEvent.CaptureFailed(
                            exception.message ?: "capture failed (${exception.imageCaptureError})",
                        ),
                    )
                }
            },
        )
    }

    /**
     * Tap-to-focus and tap-to-meter at a point in `PreviewView` coordinates. The factory comes from
     * the view itself, so the point is in the view's own coordinate system, not the analysis frame's.
     */
    fun focus(viewX: Float, viewY: Float) {
        val control = camera?.cameraControl ?: return
        val factory = meteringPointFactory ?: return
        val point = factory.createPoint(viewX, viewY)
        val action = FocusMeteringAction
            .Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(FOCUS_AUTO_CANCEL_SECONDS, TimeUnit.SECONDS)
            .build()
        val future = control.startFocusAndMetering(action)
        future.addListener(
            {
                val focused = runCatching { future.get().isFocusSuccessful }.getOrDefault(false)
                onEvent(CameraSessionEvent.FocusFinished(focused))
            },
            mainExecutor,
        )
    }

    /** Torch is unavailable on some cameras; the screen hides the toggle from [Ready]. */
    fun setTorch(enabled: Boolean) {
        val control = camera?.cameraControl ?: return
        if (camera?.cameraInfo?.hasFlashUnit() != true) return
        val future = control.enableTorch(enabled)
        future.addListener(
            { if (!future.isCancelled) runCatching { future.get() } },
            mainExecutor,
        )
    }

    private fun onProviderReady(provider: ProcessCameraProvider) {
        if (!attached) return
        this.provider = provider
        if (!provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
            onEvent(CameraSessionEvent.Failed("no back camera on this device"))
            return
        }
        bindUseCases(provider)
    }

    private fun rebind() {
        val provider = provider ?: return
        if (!attached) return
        bindUseCases(provider)
    }

    private fun bindUseCases(provider: ProcessCameraProvider) {
        val owner = lifecycleOwner ?: return
        val providerSurface = surfaceProvider ?: return
        try {
            provider.unbindAll()

            val previewUseCase = Preview.Builder()
                .setResolutionSelector(previewResolutionSelector())
                .setTargetRotation(surfaceRotation)
                .build()
            previewUseCase.setSurfaceProvider(providerSurface)

            val analyzer = YPlaneAnalyzer { frame ->
                analysisFrameCount++
                // The first frames are the ones a human compares against the log (spec 2.4).
                if (BuildConfig.DEBUG && analysisFrameCount <= ANALYSIS_FRAME_LOG_LIMIT) {
                    onEvent(
                        CameraSessionEvent.AnalysisFrame(
                            size = SizePx(frame.width, frame.height),
                            crop = frame.crop,
                            rotationDegrees = frame.rotationDegrees,
                            meanLuma = frame.meanLumaInCrop(),
                        ),
                    )
                }
            }
            val analysisUseCase = ImageAnalysis.Builder()
                .setResolutionSelector(analysisResolutionSelector())
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setTargetRotation(surfaceRotation)
                .build()
            analysisUseCase.setAnalyzer(analysisExecutor, analyzer)

            val captureUseCase = ImageCapture.Builder()
                .setResolutionSelector(captureResolutionSelector())
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetRotation(surfaceRotation)
                .build()

            val framing = ViewPortFraming.forDisplayRotation(surfaceRotation)
            val viewPort = ViewPort.Builder(
                Rational(framing.aspectWidth, framing.aspectHeight),
                surfaceRotation,
            )
                .setScaleType(ViewPort.FILL_CENTER)
                .build()
            val group = UseCaseGroup.Builder()
                .addUseCase(previewUseCase)
                .addUseCase(analysisUseCase)
                .addUseCase(captureUseCase)
                .setViewPort(viewPort)
                .build()

            val boundCamera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group)
            camera = boundCamera
            preview = previewUseCase
            analysis = analysisUseCase
            imageCapture = captureUseCase
            analysisFrameCount = 0

            boundCamera.cameraInfo.torchState.observe(owner) { state ->
                onEvent(CameraSessionEvent.TorchChanged(state == TorchState.ON))
            }

            val report = buildResolutionReport(
                previewUseCase,
                analysisUseCase,
                captureUseCase,
                boundCamera,
                framing,
            )
            if (BuildConfig.DEBUG) {
                report.logLines().forEach { Log.d(TAG, "resolution $it") }
            }
            onEvent(
                CameraSessionEvent.Ready(
                    report = report,
                    torchAvailable = boundCamera.cameraInfo.hasFlashUnit(),
                ),
            )
        } catch (e: IllegalArgumentException) {
            // No camera matched the selector, or the combination is unsupported on this OEM.
            Log.w(TAG, "binding failed", e)
            onEvent(CameraSessionEvent.Failed(e.message ?: "camera binding failed"))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "binding failed", e)
            onEvent(CameraSessionEvent.Failed(e.message ?: "camera binding failed: illegal state"))
        }
    }

    private fun buildResolutionReport(
        previewUseCase: Preview,
        analysisUseCase: ImageAnalysis,
        captureUseCase: ImageCapture,
        boundCamera: Camera,
        framing: ViewPortFraming,
    ): ResolutionReport {
        // `getResolutionInfo()` exists on each concrete use case, not on the `UseCase` base class,
        // so the three entries are built explicitly rather than in a loop.
        val entries = listOf(
            resolutionEntry("Preview", REQUESTED_DESCRIPTIONS[0], previewUseCase.resolutionInfo),
            resolutionEntry("ImageAnalysis", REQUESTED_DESCRIPTIONS[1], analysisUseCase.resolutionInfo),
            resolutionEntry("ImageCapture", REQUESTED_DESCRIPTIONS[2], captureUseCase.resolutionInfo),
        )
        val sensorRotation = boundCamera.cameraInfo.sensorRotationDegrees
        return ResolutionReport(
            requested = "requested: 4:3 sensor buffers for all three, capture <= " +
                "$MAX_CAPTURE_MEGAPIXELS MP; sensor rotation $sensorRotation",
            viewport = framing,
            useCases = entries,
        )
    }

    private fun resolutionEntry(
        name: String,
        requested: String,
        info: ResolutionInfo?,
    ): UseCaseResolution = UseCaseResolution(
        useCase = name,
        requested = requested,
        actual = info?.resolution?.let { SizePx(it.width, it.height) },
        crop = info?.cropRect?.let {
            RectD(it.left.toDouble(), it.top.toDouble(), it.right.toDouble(), it.bottom.toDouble())
        },
        rotationDegrees = info?.rotationDegrees,
        source = ResolutionSource.RESOLUTION_INFO,
    )

    /**
     * Reads the stored file back: its own SOF size and its EXIF orientation are the actual capture
     * geometry (spec 2.4: never the requested size), and they are what the mapper assumes.
     */
    private fun readBackCapture(file: File, useCase: ImageCapture): CameraSessionEvent {
        val storedSize = JpegDimensions.read(file)
            ?: return CameraSessionEvent.CaptureFailed("captured file has no readable JPEG frame header")
        val orientation = ExifOrientation.fromJpeg(file)
        val captureResolution = useCase.resolutionInfo?.resolution?.let { SizePx(it.width, it.height) }
        return CameraSessionEvent.CaptureSaved(
            file = file,
            storedSize = storedSize,
            orientation = orientation,
            captureResolution = captureResolution,
        )
    }

    private fun baseSelector(): ResolutionSelector.Builder =
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)

    private fun previewResolutionSelector(): ResolutionSelector = baseSelector().build()

    private fun analysisResolutionSelector(): ResolutionSelector = baseSelector()
        .setResolutionStrategy(
            ResolutionStrategy(
                Size(ANALYSIS_BOUND_WIDTH, ANALYSIS_BOUND_HEIGHT),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
            ),
        )
        .build()

    private fun captureResolutionSelector(): ResolutionSelector = baseSelector()
        .setResolutionStrategy(
            ResolutionStrategy(
                Size(CAPTURE_BOUND_WIDTH, CAPTURE_BOUND_HEIGHT),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER,
            ),
        )
        .build()

    companion object {
        private const val TAG = "MogsCamera"
        private const val ANALYSIS_BOUND_WIDTH = 960
        private const val ANALYSIS_BOUND_HEIGHT = 720
        private const val CAPTURE_BOUND_WIDTH = 4000
        private const val CAPTURE_BOUND_HEIGHT = 3000
        private const val MAX_CAPTURE_MEGAPIXELS = 12
        private const val FOCUS_AUTO_CANCEL_SECONDS = 3L
        private const val ANALYSIS_FRAME_LOG_LIMIT = 3

        private val REQUESTED_DESCRIPTIONS = listOf(
            "4:3 (device default)",
            "4:3 <= ${ANALYSIS_BOUND_WIDTH}x$ANALYSIS_BOUND_HEIGHT",
            "4:3 <= ${CAPTURE_BOUND_WIDTH}x$CAPTURE_BOUND_HEIGHT",
        )
    }
}
