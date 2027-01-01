package com.zoomcam.app

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MODE_PHOTO = 0
private const val MODE_VIDEO = 1

private val ZOOM_PRESETS = listOf(0.5f, 1f, 2f, 3f, 5f)
private val TIMER_OPTIONS = listOf(0, 3, 5, 10)

/**
 * Camera screen with:
 *  - pinch-to-zoom + zoom slider + zoom presets (front and back cameras)
 *  - photo and video recording (saved to the gallery)
 *  - grid lines, self-timer, mirrored selfies, flash control
 *  - front/back camera switching
 */
@OptIn(ExperimentalCamera2Interop::class)
@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // --- UI state ---
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var minZoom by remember { mutableFloatStateOf(1f) }
    var maxZoom by remember { mutableFloatStateOf(10f) }
    var isCapturing by remember { mutableStateOf(false) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var mode by remember { mutableIntStateOf(MODE_PHOTO) }
    var gridOn by remember { mutableStateOf(false) }
    var mirrorOn by remember { mutableStateOf(true) }
    var timerSeconds by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var isRecording by remember { mutableStateOf(false) }
    var recordingElapsed by remember { mutableLongStateOf(0L) }

    // Tap-to-focus / exposure / lock state
    var focusLocked by remember { mutableStateOf(false) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var exposureVisible by remember { mutableStateOf(false) }
    var exposureIndex by remember { mutableIntStateOf(0) }
    var exposureMin by remember { mutableIntStateOf(0) }
    var exposureMax by remember { mutableIntStateOf(0) }
    var exposureSupported by remember { mutableStateOf(false) }

    // --- CameraX objects (stable across recompositions) ---
    val preview = remember { Preview.Builder().build() }

    // Maximum photo quality: full-resolution capture at the highest JPEG quality.
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(100)
            .build()
    }

    // Video: best resolution the camera supports (4K when available) at a high bitrate.
    val recorder = remember {
        Recorder.Builder()
            .setQualitySelector(
                QualitySelector.from(
                    Quality.UHD,
                    FallbackStrategy.higherQualityOrLowerThan(Quality.SD)
                )
            )
            .setTargetVideoEncodingBitRate(20_000_000)
            .build()
    }
    val videoCapture = remember { VideoCapture.withOutput(recorder) }
    val cameraRef = remember { mutableStateOf<Camera?>(null) }
    val providerRef = remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val recordingRef = remember { mutableStateOf<Recording?>(null) }
    val ioExecutor = remember { Executors.newSingleThreadExecutor() }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    // (Re)bind the camera whenever the facing camera changes.
    LaunchedEffect(lensFacing) {
        val provider = ProcessCameraProvider.getInstance(context).get()
        providerRef.value = provider
        provider.unbindAll()

        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val camera = try {
            provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture, videoCapture)
        } catch (e: IllegalArgumentException) {
            // No such camera on this device (e.g. no front camera) -> fall back.
            if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                lensFacing = CameraSelector.LENS_FACING_BACK
            } else {
                Toast.makeText(context, "No usable camera found", Toast.LENGTH_LONG).show()
            }
            return@LaunchedEffect
        }

        cameraRef.value = camera
        preview.setSurfaceProvider(previewView.surfaceProvider)

        // Face detection helps metering pick the right subject (iPhone-style).
        runCatching {
            Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(
                        CaptureRequest.STATISTICS_FACE_DETECT_MODE,
                        CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
                    )
                    .build()
            )
        }

        // Exposure compensation range for the brightness slider.
        val expState = camera.cameraInfo.exposureState
        exposureSupported = expState.isExposureCompensationSupported &&
            expState.exposureCompensationRange.upper > expState.exposureCompensationRange.lower
        if (expState.isExposureCompensationSupported) {
            exposureMin = expState.exposureCompensationRange.lower
            exposureMax = expState.exposureCompensationRange.upper
            exposureIndex = expState.exposureCompensationIndex
        }

        // Keep zoom state in sync with the camera's actual (clamped) values.
        val observer = Observer<ZoomState> { state ->
            minZoom = state.minZoomRatio
            maxZoom = state.maxZoomRatio
            zoomRatio = state.zoomRatio
        }
        camera.cameraInfo.zoomState.observeForever(observer)
        camera.cameraInfo.zoomState.value?.let {
            minZoom = it.minZoomRatio
            maxZoom = it.maxZoomRatio
            zoomRatio = it.zoomRatio
        } ?: run {
            minZoom = 1f; maxZoom = 1f; zoomRatio = 1f
        }

        try {
            kotlinx.coroutines.awaitCancellation()
        } catch (e: CancellationException) {
            camera.cameraInfo.zoomState.removeObserver(observer)
            throw e
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            providerRef.value?.unbindAll()
            ioExecutor.shutdown()
        }
    }

    // Mirrored preview for selfies.
    LaunchedEffect(lensFacing, mirrorOn) {
        previewView.scaleX =
            if (lensFacing == CameraSelector.LENS_FACING_FRONT && mirrorOn) -1f else 1f
    }

    // Focus indicator fades away after a moment.
    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(1300)
            focusPoint = null
        }
    }

    // Exposure slider auto-hides a few seconds after the last change.
    LaunchedEffect(exposureVisible, exposureIndex) {
        if (exposureVisible) {
            delay(5000)
            exposureVisible = false
        }
    }

    fun applyZoom(target: Float) {
        val camera = cameraRef.value ?: return
        val state = camera.cameraInfo.zoomState.value ?: return
        val clamped = target.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        camera.cameraControl.setZoomRatio(clamped)
        zoomRatio = clamped
    }

    fun applyTorch() {
        val cam = cameraRef.value ?: return
        cam.cameraControl.enableTorch(mode == MODE_VIDEO && flashMode == ImageCapture.FLASH_MODE_ON)
    }

    fun performCapture() {
        val name = "ZoomCam_${System.currentTimeMillis()}"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ZoomCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val output = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).build()

        val shouldMirror =
            lensFacing == CameraSelector.LENS_FACING_FRONT && mirrorOn

        imageCapture.takePicture(
            output,
            ioExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    val uri = result.savedUri
                    // Mirror the saved selfie to match the preview.
                    if (shouldMirror) runCatching { flipSavedImage(context, uri) }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri != null) {
                        runCatching {
                            context.contentResolver.update(
                                uri,
                                ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                                null, null
                            )
                        }
                    }
                    isCapturing = false
                    Toast.makeText(context, "Photo saved to gallery", Toast.LENGTH_SHORT).show()
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturing = false
                    Toast.makeText(context, "Capture failed: ${exception.message}", Toast.LENGTH_LONG)
                        .show()
                }
            }
        )
    }

    fun takePhoto() {
        if (isCapturing) return
        isCapturing = true
        performCapture()
    }

    fun startRecording() {
        val audioGranted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "ZoomCam_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ZoomCam")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val outputOptions = MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        val listener = androidx.core.util.Consumer<VideoRecordEvent> { event ->
            when (event) {
                is VideoRecordEvent.Status -> {
                    recordingElapsed = event.recordingStats.recordedDurationNanos / 1_000_000
                }
                is VideoRecordEvent.Finalize -> {
                    isRecording = false
                    recordingRef.value = null
                    recordingElapsed = 0L
                    val uri = event.outputResults?.outputUri
                    if (!event.hasError()) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri != null) {
                            runCatching {
                                context.contentResolver.update(
                                    uri,
                                    ContentValues().apply {
                                        put(MediaStore.Video.Media.IS_PENDING, 0)
                                    },
                                    null, null
                                )
                            }
                        }
                        Toast.makeText(context, "Video saved to gallery", Toast.LENGTH_SHORT)
                            .show()
                    } else {
                        Toast.makeText(context, "Video failed (code ${event.error})",
                            Toast.LENGTH_LONG).show()
                    }
                    applyTorch()
                }
                else -> Unit
            }
        }

        val pending = recorder.prepareRecording(context, outputOptions)
        recordingRef.value = if (audioGranted) {
            pending.withAudioEnabled().start(ioExecutor, listener)
        } else {
            pending.start(ioExecutor, listener)
        }
        isRecording = true
        recordingElapsed = 0L
        if (flashMode == ImageCapture.FLASH_MODE_ON) {
            cameraRef.value?.cameraControl?.enableTorch(true)
        }
    }

    fun stopRecording() {
        recordingRef.value?.stop()
        recordingRef.value = null
        isRecording = false
        cameraRef.value?.cameraControl?.enableTorch(false)
    }

    fun onShutterPressed() {
        if (mode == MODE_VIDEO) {
            if (isRecording) stopRecording() else startRecording()
            return
        }
        if (isCapturing) return
        if (timerSeconds == 0) {
            takePhoto()
            return
        }
        // Self-timer countdown, then capture.
        isCapturing = true
        scope.launch {
            for (i in timerSeconds downTo 1) {
                countdown = i
                delay(1000)
            }
            countdown = 0
            if (mode == MODE_PHOTO) performCapture() else isCapturing = false
        }
    }

    fun switchMode(newMode: Int) {
        if (mode == newMode) return
        if (isRecording) stopRecording()
        mode = newMode
        applyTorch()
    }

    fun openLastPhoto() {
        val uri = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID),
            null, null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC LIMIT 1"
        )?.use { c ->
            if (c.moveToFirst()) {
                ContentUris.withAppendedId(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)
                )
            } else null
        }
        if (uri == null) {
            Toast.makeText(context, "No photos yet", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(intent) }
            .onFailure {
                Toast.makeText(context, "No app found to open photos", Toast.LENGTH_SHORT).show()
            }
    }

    // Presets that this camera's hardware actually supports.
    val presets = remember(minZoom, maxZoom) {
        ZOOM_PRESETS.filter { it >= minZoom - 0.01f && it <= maxZoom + 0.01f }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {

        // Live camera preview + pinch-to-zoom.
        AndroidView(
            factory = { previewView },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(lensFacing) {
                    detectTransformGestures { _, _, zoom, _ ->
                        val camera = cameraRef.value ?: return@detectTransformGestures
                        val state = camera.cameraInfo.zoomState.value
                            ?: return@detectTransformGestures
                        applyZoom(state.zoomRatio * zoom)
                    }
                }
                .pointerInput(lensFacing) {
                    detectTapGestures(
                        onTap = { pos ->
                            val camera = cameraRef.value ?: return@detectTapGestures
                            val point =
                                previewView.meteringPointFactory.createPoint(pos.x, pos.y)
                            camera.cameraControl.startFocusAndMetering(
                                FocusMeteringAction.Builder(
                                    point,
                                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                ).build()
                            )
                            focusLocked = false
                            focusPoint = pos
                            exposureVisible = exposureSupported
                        },
                        onLongPress = { pos ->
                            // Long-press = iPhone-style AE/AF lock.
                            val camera = cameraRef.value ?: return@detectTapGestures
                            val point =
                                previewView.meteringPointFactory.createPoint(pos.x, pos.y)
                            camera.cameraControl.startFocusAndMetering(
                                FocusMeteringAction.Builder(
                                    point,
                                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                ).disableAutoCancel().build()
                            )
                            focusLocked = true
                            focusPoint = pos
                        }
                    )
                }
        )

        // Rule-of-thirds grid.
        if (gridOn) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 1.5.dp.toPx()
                val color = Color.White.copy(alpha = 0.45f)
                val thirdW = size.width / 3f
                val thirdH = size.height / 3f
                for (i in 1..2) {
                    drawLine(color, Offset(thirdW * i, 0f),
                        Offset(thirdW * i, size.height), stroke)
                    drawLine(color, Offset(0f, thirdH * i),
                        Offset(size.width, thirdH * i), stroke)
                }
            }
        }

        // Focus indicator (yellow square, fades automatically).
        focusPoint?.let { p ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset {
                        IntOffset(
                            (p.x - 36.dp.toPx()).roundToInt(),
                            (p.y - 36.dp.toPx()).roundToInt()
                        )
                    }
                    .size(72.dp)
                    .border(2.dp, Color.Yellow, RoundedCornerShape(6.dp))
            )
        }

        // Top overlay: zoom badge, option pills, recording indicator.
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(String.format("%.1fx", zoomRatio), color = Color.White, fontSize = 16.sp)
            }

            // AE/AF lock badge (after a long-press).
            if (focusLocked) {
                Box(
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(50))
                        .padding(horizontal = 14.dp, vertical = 5.dp)
                ) {
                    Text("🔒 AE/AF Lock", color = Color.Yellow, fontSize = 13.sp)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(
                    label = "⚡ " + when (flashMode) {
                        ImageCapture.FLASH_MODE_ON -> "On"
                        ImageCapture.FLASH_MODE_AUTO -> "Auto"
                        else -> "Off"
                    },
                    active = flashMode != ImageCapture.FLASH_MODE_OFF
                ) {
                    flashMode = when (flashMode) {
                        ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                        ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                        else -> ImageCapture.FLASH_MODE_OFF
                    }
                    imageCapture.flashMode = flashMode
                    applyTorch()
                }

                if (mode == MODE_PHOTO) {
                    Pill(
                        label = if (timerSeconds == 0) "⏱ Off" else "⏱ ${timerSeconds}s",
                        active = timerSeconds != 0
                    ) {
                        val idx = TIMER_OPTIONS.indexOf(timerSeconds)
                        timerSeconds = TIMER_OPTIONS[(idx + 1) % TIMER_OPTIONS.size]
                    }
                }

                Pill(label = if (gridOn) "▦ Grid On" else "▦ Grid Off", active = gridOn) {
                    gridOn = !gridOn
                }

                if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                    Pill(
                        label = if (mirrorOn) "🪞 Mirror On" else "🪞 Mirror Off",
                        active = mirrorOn
                    ) { mirrorOn = !mirrorOn }
                }
            }

            if (isRecording) {
                Text(
                    text = "● REC " + formatElapsed(recordingElapsed),
                    color = Color.Red,
                    fontSize = 15.sp
                )
            }
        }

        // Self-timer countdown.
        if (countdown > 0) {
            Text(
                text = "$countdown",
                color = Color.White,
                fontSize = 96.sp,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Bottom controls.
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 28.dp, start = 20.dp, end = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Exposure (brightness) slider — appears after tapping to focus.
            if (exposureVisible && exposureSupported) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("☀", color = Color.White, fontSize = 18.sp)
                    Slider(
                        value = exposureIndex.toFloat(),
                        onValueChange = { v ->
                            val idx = v.toInt()
                            exposureIndex = idx
                            cameraRef.value?.cameraControl?.setExposureCompensationIndex(idx)
                        },
                        valueRange = exposureMin.toFloat()..exposureMax.toFloat(),
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Photo / Video mode selector.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModePill("Photo", mode == MODE_PHOTO) { switchMode(MODE_PHOTO) }
                ModePill("Video", mode == MODE_VIDEO) { switchMode(MODE_VIDEO) }
            }

            // Zoom presets (only ranges supported by this camera).
            if (presets.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { p ->
                        val active = abs(zoomRatio - p) < 0.06f
                        Pill(
                            label = formatPreset(p) + "x",
                            active = active
                        ) { applyZoom(p) }
                    }
                }
            }

            // Zoom slider: works on both front and back cameras.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(formatPreset(minZoom) + "x", color = Color.White, fontSize = 12.sp)
                Slider(
                    value = zoomRatio.coerceIn(minZoom, maxZoom),
                    onValueChange = { applyZoom(it) },
                    valueRange = minZoom..maxZoom,
                    modifier = Modifier.weight(1f)
                )
                Text(formatPreset(maxZoom) + "x", color = Color.White, fontSize = 12.sp)
            }

            // Recent photo / Shutter / Switch camera.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(36.dp)
            ) {
                ControlButton(label = "🖼") { openLastPhoto() }

                Button(
                    onClick = { onShutterPressed() },
                    enabled = !isCapturing,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = when {
                            isCapturing -> Color.Gray
                            mode == MODE_VIDEO -> Color.Red
                            else -> Color.White
                        },
                        disabledContainerColor = Color.Gray
                    ),
                    modifier = Modifier.size(74.dp),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(
                        when {
                            isCapturing -> "…"
                            mode == MODE_VIDEO && isRecording -> "⏹"
                            else -> "📸"
                        },
                        fontSize = 26.sp
                    )
                }

                ControlButton(label = "🔄") {
                    if (isRecording) stopRecording()
                    lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                        CameraSelector.LENS_FACING_FRONT
                    } else {
                        CameraSelector.LENS_FACING_BACK
                    }
                }
            }
        }
    }
}

@Composable
private fun Pill(label: String, active: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (active) Color.White else Color.Black.copy(alpha = 0.5f)
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            label,
            color = if (active) Color.Black else Color.White,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun ModePill(label: String, active: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (active) Color.White.copy(alpha = 0.9f)
            else Color.Black.copy(alpha = 0.5f)
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp)
    ) {
        Text(
            label,
            color = if (active) Color.Black else Color.White,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun ControlButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.15f)),
        modifier = Modifier.size(54.dp),
        contentPadding = PaddingValues(0.dp)
    ) {
        Text(label, fontSize = 20.sp)
    }
}

private fun formatPreset(value: Float): String =
    if (abs(value - value.toInt()) < 0.01f) "${value.toInt()}" else String.format("%.1f", value)

private fun formatElapsed(millis: Long): String {
    val totalSeconds = millis / 1000
    val m = totalSeconds / 60
    val s = totalSeconds % 60
    return String.format("%02d:%02d", m, s)
}

/** Horizontally flips a saved JPEG in place (used for mirrored selfies). */
private fun flipSavedImage(context: Context, uri: Uri?) {
    if (uri == null) return
    val original = context.contentResolver.openInputStream(uri)
        ?.use { BitmapFactory.decodeStream(it) } ?: return
    val matrix = Matrix().apply { preScale(-1f, 1f) }
    val flipped = Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
    context.contentResolver.openOutputStream(uri)?.use { out ->
        flipped.compress(Bitmap.CompressFormat.JPEG, 95, out)
    }
    flipped.recycle()
    original.recycle()
}
