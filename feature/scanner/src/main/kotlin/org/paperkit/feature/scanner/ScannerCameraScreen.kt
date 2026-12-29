package org.paperkit.feature.scanner

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.SharedFlow
import org.paperkit.core.designsystem.components.OfflinePrivacyBadge
import org.paperkit.core.designsystem.theme.PaperKitColors
import org.paperkit.core.imaging.DocumentQuad
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

@Composable
internal fun ScannerCameraScreen(
    uiState: ScannerUiState,
    autoCaptureEvents: SharedFlow<Unit>,
    onBack: () -> Unit,
    onCreateCaptureFile: () -> File,
    onPhotoCaptured: (File) -> Unit,
    onCaptureFailed: (String) -> Unit,
    onSetCapturing: (Boolean) -> Unit,
    onAnalyzeFrame: (Bitmap) -> Unit,
    onCycleFlash: () -> Unit,
    onToggleAutoCapture: () -> Unit,
    onImportGallery: (List<Uri>) -> Unit,
    onDoneToReview: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasRequestedPermission by rememberSaveable { mutableStateOf(false) }

    val activity = remember(context) { context.findActivity() }
    val isPermanentlyDenied = !hasCameraPermission &&
        hasRequestedPermission &&
        activity != null &&
        !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasCameraPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA,
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasRequestedPermission = true
        hasCameraPermission = granted
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 25),
    ) { uris ->
        if (uris.isNotEmpty()) {
            onImportGallery(uris)
        }
    }

    val launchGallery = {
        runCatching {
            galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }.onFailure { err ->
            onCaptureFailed(err.message ?: "Unable to open photo picker")
        }
        Unit
    }

    val openAppSettings = {
        runCatching {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
        Unit
    }

    if (!hasCameraPermission) {
        CameraPermissionRationale(
            pageCount = uiState.pages.size,
            isPermanentlyDenied = isPermanentlyDenied,
            onBack = onBack,
            onRequestPermission = {
                hasRequestedPermission = true
                permissionLauncher.launch(Manifest.permission.CAMERA)
            },
            onOpenSettings = openAppSettings,
            onImportGallery = launchGallery,
            onDoneToReview = onDoneToReview,
        )
        return
    }

    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    var hasFlashUnit by remember { mutableStateOf(true) }
    var analyzerFrameWidth by remember { mutableIntStateOf(0) }
    var analyzerFrameHeight by remember { mutableIntStateOf(0) }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setFlashMode(uiState.flashMode.cameraXMode)
            .build()
    }

    LaunchedEffect(uiState.flashMode, hasFlashUnit) {
        imageCapture.flashMode = if (hasFlashUnit) {
            uiState.flashMode.cameraXMode
        } else {
            ImageCapture.FLASH_MODE_OFF
        }
    }

    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    val latestUiState by rememberUpdatedState(uiState)
    val latestOnCreateCaptureFile by rememberUpdatedState(onCreateCaptureFile)
    val latestOnPhotoCaptured by rememberUpdatedState(onPhotoCaptured)
    val latestOnCaptureFailed by rememberUpdatedState(onCaptureFailed)
    val latestOnSetCapturing by rememberUpdatedState(onSetCapturing)
    val latestOnAnalyzeFrame by rememberUpdatedState(onAnalyzeFrame)

    val triggerCapture: () -> Unit = remember(imageCapture, mainExecutor) {
        {
            val currentState = latestUiState
            if (!currentState.isCapturing && !currentState.isProcessing) {
                latestOnSetCapturing(true)
                val outFile = latestOnCreateCaptureFile()
                try {
                    val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
                    imageCapture.takePicture(
                        outputOptions,
                        mainExecutor,
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                latestOnPhotoCaptured(outFile)
                            }

                            override fun onError(exception: ImageCaptureException) {
                                runCatching { outFile.delete() }
                                latestOnCaptureFailed(exception.message ?: "Unknown camera error")
                            }
                        },
                    )
                } catch (t: Throwable) {
                    runCatching { outFile.delete() }
                    latestOnCaptureFailed(t.message ?: "Failed to trigger camera capture")
                }
            }
        }
    }

    // Listen for auto-capture stability trigger from ViewModel
    LaunchedEffect(autoCaptureEvents, triggerCapture) {
        autoCaptureEvents.collect {
            triggerCapture()
        }
    }

    DisposableEffect(lifecycleOwner, previewView) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val analysisExecutor = Executors.newSingleThreadExecutor()
        var cameraProvider: ProcessCameraProvider? = null
        var boundUseCases: List<UseCase> = emptyList()
        var disposed = false

        val listener = Runnable {
            if (disposed) return@Runnable
            runCatching {
                val provider = providerFuture.get()
                if (disposed) return@Runnable
                cameraProvider = provider

                val preview = Preview.Builder()
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(720, 960),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build()

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(resolutionSelector)
                    .build()

                analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                    try {
                        if (disposed) return@setAnalyzer
                        val upright = ScannerBitmapUtils.imageProxyToUprightBitmap(imageProxy, maxDimensionPx = 420)
                        if (upright != null) {
                            val w = upright.width
                            val h = upright.height
                            mainExecutor.execute {
                                if (!disposed) {
                                    analyzerFrameWidth = w
                                    analyzerFrameHeight = h
                                }
                            }
                            try {
                                latestOnAnalyzeFrame(upright)
                            } finally {
                                upright.recycle()
                            }
                        }
                    } finally {
                        imageProxy.close()
                    }
                }

                val useCases = listOf<UseCase>(preview, imageCapture, analysis)
                if (disposed) return@Runnable
                provider.unbind(*useCases.toTypedArray())
                val camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                    analysis,
                )
                boundUseCases = useCases
                hasFlashUnit = camera.cameraInfo.hasFlashUnit()
            }.onFailure { err ->
                if (!disposed) {
                    latestOnCaptureFailed(err.message ?: "Unable to start camera")
                }
            }
        }

        providerFuture.addListener(listener, mainExecutor)

        onDispose {
            disposed = true
            runCatching {
                if (boundUseCases.isNotEmpty()) {
                    cameraProvider?.unbind(*boundUseCases.toTypedArray())
                }
            }
            analysisExecutor.shutdown()
        }
    }

    val animatedProgress by animateFloatAsState(
        targetValue = if (uiState.autoCaptureEnabled) uiState.autoCaptureProgress else 0f,
        label = "autoCaptureRing",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // CameraX Preview
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize(),
        )

        // Real-time document quad overlay
        val liveQuad = uiState.liveQuad
        if (liveQuad != null && uiState.liveQuadDetected) {
            LiveQuadOverlay(
                normalizedQuad = liveQuad,
                frameWidth = analyzerFrameWidth,
                frameHeight = analyzerFrameHeight,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Top controls bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .background(Color.Black.copy(alpha = 0.42f))
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Flash mode toggle (only shown when device reports a flash unit)
                if (hasFlashUnit) {
                    val flashActive = uiState.flashMode != ScannerFlashMode.OFF
                    val flashContentColor = if (flashActive) PaperKitColors.DeepOceanIndigo else Color.White
                    Surface(
                        onClick = onCycleFlash,
                        shape = RoundedCornerShape(999.dp),
                        color = if (flashActive) {
                            PaperKitColors.WarmAmber
                        } else {
                            Color.White.copy(alpha = 0.18f)
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = when (uiState.flashMode) {
                                    ScannerFlashMode.OFF -> Icons.Rounded.FlashOff
                                    ScannerFlashMode.AUTO -> Icons.Rounded.FlashAuto
                                    ScannerFlashMode.ON -> Icons.Rounded.FlashOn
                                },
                                contentDescription = "Flash ${uiState.flashMode.label}",
                                tint = flashContentColor,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = uiState.flashMode.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = flashContentColor,
                            )
                        }
                    }
                }

                // Auto-capture toggle
                Surface(
                    onClick = onToggleAutoCapture,
                    shape = RoundedCornerShape(999.dp),
                    color = if (uiState.autoCaptureEnabled) {
                        PaperKitColors.RoyalTeal
                    } else {
                        Color.White.copy(alpha = 0.18f)
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = "Auto-capture",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (uiState.autoCaptureEnabled) "Auto ON" else "Auto",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }
            }
        }

        // Subtle live guidance pill above bottom controls
        val hintText = when {
            uiState.replacingPageIndex != null -> "Retaking page ${uiState.replacingPageIndex + 1}"
            uiState.liveQuadDetected && uiState.autoCaptureEnabled -> "Hold steady — auto-capturing…"
            uiState.liveQuadDetected -> "Document detected — tap shutter"
            else -> "Align document inside frame"
        }
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 128.dp),
            shape = RoundedCornerShape(999.dp),
            color = if (uiState.liveQuadDetected) {
                PaperKitColors.RoyalTeal.copy(alpha = 0.88f)
            } else {
                Color.Black.copy(alpha = 0.56f)
            },
        ) {
            Text(
                text = hintText,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }

        // Bottom capture controls
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Gallery import + page counter pill
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    onClick = launchGallery,
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.18f),
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = "Import from Gallery",
                            tint = Color.White,
                        )
                    }
                }
                Text(
                    text = "Import",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.9f),
                )
            }

            // Shutter button with auto-capture stability arc
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(82.dp)
                    .semantics {
                        contentDescription = if (uiState.isCapturing) "Capturing photo" else "Capture document photo"
                        role = Role.Button
                    }
                    .clickable(enabled = !uiState.isCapturing && !uiState.isProcessing) { triggerCapture() },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.35f),
                        style = Stroke(width = 4.dp.toPx()),
                    )
                    if (animatedProgress > 0.01f) {
                        drawArc(
                            color = PaperKitColors.CyanAccent,
                            startAngle = -90f,
                            sweepAngle = animatedProgress * 360f,
                            useCenter = false,
                            style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = Color.White,
                    modifier = Modifier.size(64.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (uiState.isCapturing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                color = PaperKitColors.RoyalTeal,
                                strokeWidth = 3.dp,
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(CircleShape)
                                    .background(PaperKitColors.PaperWhite),
                            )
                        }
                    }
                }
            }

            // Page counter pill + Done -> Review button
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (uiState.pages.isNotEmpty()) {
                    Surface(
                        onClick = onDoneToReview,
                        shape = RoundedCornerShape(16.dp),
                        color = PaperKitColors.RoyalTeal,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = Color.White,
                            ) {
                                Text(
                                    text = "${uiState.pages.size}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = PaperKitColors.RoyalTeal,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = "Done",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = "Done to Review",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                    ) {
                        Text(
                            text = "0 pages",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveQuadOverlay(
    normalizedQuad: DocumentQuad,
    frameWidth: Int,
    frameHeight: Int,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val viewW = size.width
        val viewH = size.height

        // Map analyzer frame coordinates into PreviewView FILL_CENTER coordinates.
        val (scaledW, scaledH, offsetX, offsetY) = if (frameWidth > 0 && frameHeight > 0) {
            val scale = max(viewW / frameWidth.toFloat(), viewH / frameHeight.toFloat())
            val sw = frameWidth * scale
            val sh = frameHeight * scale
            val ox = (viewW - sw) * 0.5f
            val oy = (viewH - sh) * 0.5f
            QuadBounds(sw, sh, ox, oy)
        } else {
            QuadBounds(viewW, viewH, 0f, 0f)
        }

        fun map(x: Float, y: Float): Offset = Offset(
            x = offsetX + x * scaledW,
            y = offsetY + y * scaledH,
        )

        val tl = map(normalizedQuad.topLeft.x, normalizedQuad.topLeft.y)
        val tr = map(normalizedQuad.topRight.x, normalizedQuad.topRight.y)
        val br = map(normalizedQuad.bottomRight.x, normalizedQuad.bottomRight.y)
        val bl = map(normalizedQuad.bottomLeft.x, normalizedQuad.bottomLeft.y)

        val path = Path().apply {
            moveTo(tl.x, tl.y)
            lineTo(tr.x, tr.y)
            lineTo(br.x, br.y)
            lineTo(bl.x, bl.y)
            close()
        }

        drawPath(
            path = path,
            color = PaperKitColors.TealBright.copy(alpha = 0.20f),
        )
        drawPath(
            path = path,
            color = PaperKitColors.TealBright,
            style = Stroke(width = 3.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round),
        )
        listOf(tl, tr, br, bl).forEach { corner ->
            drawCircle(color = PaperKitColors.CyanAccent, radius = 6.dp.toPx(), center = corner)
            drawCircle(color = Color.White, radius = 3.dp.toPx(), center = corner)
        }
    }
}

private data class QuadBounds(
    val width: Float,
    val height: Float,
    val offsetX: Float,
    val offsetY: Float,
)

@Composable
private fun CameraPermissionRationale(
    pageCount: Int,
    isPermanentlyDenied: Boolean,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onImportGallery: () -> Unit,
    onDoneToReview: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            OfflinePrivacyBadge()
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(68.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }
                Text(
                    text = "Camera Access for Document Scanning",
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = if (isPermanentlyDenied) {
                        "Camera permission was permanently denied. Enable Camera access in App Settings to scan directly, or import existing photos from your gallery."
                    } else {
                        "PaperKit scans documents 100% locally on your device. Camera frames never leave your phone and no internet permission exists in this app."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(6.dp))
                if (isPermanentlyDenied) {
                    Button(
                        onClick = onOpenSettings,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Open App Settings")
                    }
                } else {
                    Button(
                        onClick = onRequestPermission,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Grant Camera Permission")
                    }
                }
                OutlinedButton(
                    onClick = onImportGallery,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Import Photos from Gallery")
                }
                if (pageCount > 0) {
                    Button(
                        onClick = onDoneToReview,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PaperKitColors.RoyalTeal,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Go to Review ($pageCount pages)")
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
