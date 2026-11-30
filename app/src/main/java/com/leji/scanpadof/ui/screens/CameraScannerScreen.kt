package com.leji.scanpadof.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.leji.scanpadof.data.CapturedPageInput
import com.leji.scanpadof.engine.DocumentDetector
import com.leji.scanpadof.engine.NormalizedQuad
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

@Composable
fun CameraScannerScreen(
    onCancel: () -> Unit,
    onPickGallery: () -> Unit,
    onConfirmCaptures: (List<CapturedPageInput>) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    if (!hasCameraPermission) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Camera permission needed",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Allow camera access to scan documents with edge detection and perspective cleanup, or import a photo from Gallery.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onPickGallery) {
                            Text("Import Photo")
                        }
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text("Allow Camera")
                        }
                    }
                    FilledTonalButton(onClick = onCancel) {
                        Text("Back")
                    }
                }
            }
        }
        return
    }

    var flashMode by rememberSaveable { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var autoCapture by rememberSaveable { mutableStateOf(false) }
    var isCapturing by remember { mutableStateOf(false) }
    var captureError by remember { mutableStateOf<String?>(null) }
    var liveQuad by remember { mutableStateOf<NormalizedQuad?>(null) }
    var lastAutoCaptureMs by remember { mutableLongStateOf(0L) }

    val savedPaths = rememberSaveable { mutableStateListOf<String>() }
    val savedQuads = rememberSaveable { mutableStateListOf<String>() }

    val smoother = remember { DocumentDetector.QuadSmoother() }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    val previewView = remember(context) {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .build()
    }

    LaunchedEffect(flashMode) {
        imageCapture.flashMode = flashMode
    }

    fun triggerCapture() {
        if (isCapturing) return
        isCapturing = true
        captureError = null
        val outFile = File(context.cacheDir, "cam_${UUID.randomUUID()}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
        val capturedQuad = liveQuad
        imageCapture.takePicture(
            outputOptions,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    savedPaths += outFile.absolutePath
                    savedQuads += capturedQuad?.toJson().orEmpty()
                    smoother.reset()
                    isCapturing = false
                }

                override fun onError(exception: ImageCaptureException) {
                    outFile.delete()
                    captureError = exception.message ?: "Capture failed"
                    isCapturing = false
                }
            },
        )
    }

    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val analyzer = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()

        analyzer.setAnalyzer(analysisExecutor) { imageProxy ->
            try {
                val (luma, w, h) = extractDownsampledLuma(imageProxy)
                val detected = DocumentDetector.detectQuad(luma, w, h)
                val smoothed = smoother.update(detected)
                val readyAuto = autoCapture && smoother.isReadyForAutoCapture(8)
                mainExecutor.execute {
                    liveQuad = smoothed
                    if (readyAuto && !isCapturing) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastAutoCaptureMs > 1800L) {
                            lastAutoCaptureMs = now
                            triggerCapture()
                        }
                    }
                }
            } finally {
                imageProxy.close()
            }
        }

        providerFuture.addListener(
            {
                runCatching {
                    val provider = providerFuture.get()
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        imageCapture,
                        analyzer,
                    )
                }.onFailure { err ->
                    captureError = err.message ?: "Camera initialization failed"
                }
            },
            mainExecutor,
        )

        onDispose {
            runCatching { providerFuture.get().unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize(),
        )

        Canvas(modifier = Modifier.fillMaxSize()) {
            val q = liveQuad ?: return@Canvas
            val pts = q.toPointsArray(size.width, size.height)
            val path = Path().apply {
                moveTo(pts[0], pts[1])
                lineTo(pts[2], pts[3])
                lineTo(pts[4], pts[5])
                lineTo(pts[6], pts[7])
                close()
            }
            drawPath(path, color = Color(0x2810B981))
            drawPath(
                path,
                color = Color(0xFF10B981),
                style = Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            for (i in 0 until 4) {
                drawCircle(
                    color = Color(0xFF10B981),
                    radius = 12f,
                    center = Offset(pts[i * 2], pts[i * 2 + 1]),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.55f),
            ) {
                IconButton(onClick = onCancel) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close", tint = Color.White)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    onClick = { autoCapture = !autoCapture },
                    shape = RoundedCornerShape(20.dp),
                    color = if (autoCapture) Color(0xFF10B981) else Color.Black.copy(alpha = 0.55f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            Icons.Outlined.AutoAwesome,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (autoCapture) "Auto On" else "Manual",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f),
                ) {
                    IconButton(
                        onClick = {
                            flashMode = when (flashMode) {
                                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                                else -> ImageCapture.FLASH_MODE_AUTO
                            }
                        },
                    ) {
                        val icon = when (flashMode) {
                            ImageCapture.FLASH_MODE_ON -> Icons.Outlined.FlashOn
                            ImageCapture.FLASH_MODE_OFF -> Icons.Outlined.FlashOff
                            else -> Icons.Outlined.FlashAuto
                        }
                        Icon(icon, contentDescription = "Flash mode", tint = Color.White)
                    }
                }
            }
        }

        captureError?.let { msg ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 68.dp, start = 16.dp, end = 16.dp),
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        Surface(
            color = Color.Black.copy(alpha = 0.7f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = onPickGallery,
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.14f),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = "Gallery", tint = Color.White)
                        Text("Gallery", style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                }

                Surface(
                    onClick = { triggerCapture() },
                    enabled = !isCapturing,
                    shape = CircleShape,
                    color = Color.Transparent,
                    border = BorderStroke(4.dp, Color.White),
                    modifier = Modifier.size(74.dp),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(6.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                                .background(if (isCapturing) Color.Gray else Color.White),
                        )
                    }
                }

                if (savedPaths.isNotEmpty()) {
                    Button(
                        onClick = {
                            val inputs = savedPaths.mapIndexed { idx, path ->
                                val q = savedQuads.getOrNull(idx)?.let(NormalizedQuad::fromJson)
                                CapturedPageInput(rawFile = File(path), quad = q)
                            }
                            onConfirmCaptures(inputs)
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        AsyncImage(
                            model = File(savedPaths.last()),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Done (${savedPaths.size})", fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Spacer(Modifier.width(72.dp))
                }
            }
        }
    }
}

/** Extracts an orientation-corrected ~200px luma buffer directly from CameraX YUV_420_888 plane 0. */
private fun extractDownsampledLuma(imageProxy: ImageProxy): Triple<ByteArray, Int, Int> {
    val plane = imageProxy.planes[0]
    val buf = plane.buffer
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val srcW = imageProxy.width
    val srcH = imageProxy.height
    val step = (maxOf(srcW, srcH) / 200).coerceAtLeast(1)
    val sampleW = (srcW / step).coerceAtLeast(24)
    val sampleH = (srcH / step).coerceAtLeast(24)
    val rot = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360

    val outW = if (rot == 90 || rot == 270) sampleH else sampleW
    val outH = if (rot == 90 || rot == 270) sampleW else sampleH
    val out = ByteArray(outW * outH)

    for (sy in 0 until sampleH) {
        val py = (sy * step).coerceAtMost(srcH - 1)
        val rowOffset = py * rowStride
        for (sx in 0 until sampleW) {
            val px = (sx * step).coerceAtMost(srcW - 1)
            val idx = rowOffset + px * pixelStride
            val value = if (idx < buf.limit()) buf.get(idx) else 0
            val (dx, dy) = when (rot) {
                90 -> (sampleH - 1 - sy) to sx
                180 -> (sampleW - 1 - sx) to (sampleH - 1 - sy)
                270 -> sy to (sampleW - 1 - sx)
                else -> sx to sy
            }
            out[dy * outW + dx] = value
        }
    }
    return Triple(out, outW, outH)
}
