package com.wycstudios.runner.android.ui.onboarding

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.PairingLink
import com.wycstudios.runner.android.models.PairingUriError
import com.wycstudios.runner.android.models.PairingUriException
import com.wycstudios.runner.android.models.SecretRedactor
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerPrimaryButton
import com.wycstudios.runner.android.ui.components.RunnerSecondaryButton
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.i18n.LocalValidationMessages
import com.wycstudios.runner.android.ui.i18n.LocalValidationStrings
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun QrScannerScreen(
    onBack: () -> Unit,
    onLinkParsed: (PairingLink) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val resources = LocalResources.current
    val validationStrings = remember(resources) { LocalValidationStrings.fromResources(resources) }
    val hasCameraFeature = remember {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionRequested by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var errorKind by remember { mutableStateOf<PairingUriError?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
    }

    LaunchedEffect(hasCameraFeature) {
        if (hasCameraFeature && !hasPermission && !permissionRequested) {
            permissionRequested = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun submitRawLink(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            errorKind = null
            errorMessage = resources.getString(R.string.qr_paste_empty_error)
            return
        }
        PairingLink.parse(trimmed).fold(
            onSuccess = { link ->
                errorKind = null
                errorMessage = null
                onLinkParsed(link)
            },
            onFailure = { err ->
                val kind = (err as? PairingUriException)?.error
                errorKind = kind
                errorMessage = LocalValidationMessages.resolvePairingError(
                    error = kind,
                    rawMessage = err.message,
                    fallback = resources.getString(R.string.qr_invalid_link_error),
                    strings = validationStrings,
                )
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(
            title = stringResource(R.string.qr_title),
            onBack = onBack,
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (hasCameraFeature && hasPermission && cameraError == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.15f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.sidebar)
                        .border(1.dp, colors.lineStrong, RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    CameraQrPreview(
                        onQrDecoded = { link ->
                            errorKind = null
                            errorMessage = null
                            onLinkParsed(link)
                        },
                        onInvalidQr = { kind, rawMsg ->
                            errorKind = kind
                            errorMessage = rawMsg
                        },
                        onCameraFailure = { msg -> cameraError = msg },
                    )
                    Box(
                        modifier = Modifier
                            .size(190.dp)
                            .border(2.dp, colors.accent, RoundedCornerShape(16.dp)),
                    )
                }
                Text(
                    text = stringResource(R.string.qr_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                RunnerCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = RunnerIcons.QrCode,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(30.dp),
                        )
                        Text(
                            text = when {
                                !hasCameraFeature -> stringResource(R.string.qr_camera_unavailable)
                                cameraError != null -> stringResource(R.string.qr_preview_unavailable)
                                else -> stringResource(R.string.qr_camera_permission_needed)
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                        )
                        Text(
                            text = cameraError ?: stringResource(R.string.qr_camera_fallback_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                            textAlign = TextAlign.Center,
                        )
                        if (hasCameraFeature && !hasPermission) {
                            RunnerSecondaryButton(
                                text = stringResource(R.string.qr_allow_camera),
                                onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                            )
                        }
                    }
                }
            }

            RunnerCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.qr_paste_link_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                        )
                        Text(
                            text = stringResource(R.string.qr_paste_clipboard),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.accent,
                            modifier = Modifier.clickable {
                                val clipped = ExternalLinks.readClipboardText(context)
                                if (clipped != null) {
                                    pasteText = clipped
                                    errorKind = null
                                    errorMessage = null
                                } else {
                                    errorKind = null
                                    errorMessage = resources.getString(R.string.qr_clipboard_empty)
                                }
                            },
                        )
                    }

                    OutlinedTextField(
                        value = pasteText,
                        onValueChange = {
                            pasteText = it
                            errorKind = null
                            errorMessage = null
                        },
                        placeholder = {
                            Text(
                                text = "runner://pair?v=1&fp=...",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = colors.fg3,
                            )
                        },
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            color = colors.fg,
                        ),
                        singleLine = false,
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitRawLink(pasteText) }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.lineStrong,
                            focusedContainerColor = colors.raised,
                            unfocusedContainerColor = colors.raised,
                            cursorColor = colors.accent,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val resolvedError = errorKind?.let {
                        LocalValidationMessages.formatPairingUriError(it, validationStrings)
                    } ?: errorMessage
                    if (resolvedError != null) {
                        Text(
                            text = resolvedError,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.danger,
                        )
                    }

                    RunnerPrimaryButton(
                        text = stringResource(R.string.qr_review_link),
                        enabled = pasteText.isNotBlank(),
                        onClick = { submitRawLink(pasteText) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun CameraQrPreview(
    onQrDecoded: (PairingLink) -> Unit,
    onInvalidQr: (PairingUriError?, String) -> Unit,
    onCameraFailure: (String) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val validationStrings = remember(resources) { LocalValidationStrings.fromResources(resources) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val delivered = remember { AtomicBoolean(false) }
    val disposed = remember { AtomicBoolean(false) }
    val boundProvider = remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val boundPreview = remember { mutableStateOf<Preview?>(null) }
    val boundAnalysis = remember { mutableStateOf<ImageAnalysis?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            boundAnalysis.value?.clearAnalyzer()
            val useCases = listOfNotNull(boundPreview.value, boundAnalysis.value)
            if (useCases.isNotEmpty()) {
                runCatching { boundProvider.value?.unbind(*useCases.toTypedArray()) }
            }
            boundAnalysis.value = null
            boundPreview.value = null
            boundProvider.value = null
            executor.shutdownNow()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val previewView = PreviewView(ctx).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener(
                {
                    if (disposed.get()) return@addListener
                    try {
                        val cameraProvider = cameraProviderFuture.get()
                        if (disposed.get()) return@addListener
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                            .also { imageAnalysis ->
                                val reader = QRCodeReader()
                                val hints = mapOf(
                                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                                )
                                imageAnalysis.setAnalyzer(executor) { imageProxy ->
                                    try {
                                        if (!disposed.get() && !delivered.get()) {
                                            val decoded = decodeQrFromImageProxy(imageProxy, reader, hints)
                                            if (decoded != null && !disposed.get()) {
                                                PairingLink.parse(decoded.trim()).fold(
                                                    onSuccess = { link ->
                                                        if (!disposed.get() && delivered.compareAndSet(false, true)) {
                                                            previewView.post {
                                                                if (!disposed.get()) onQrDecoded(link)
                                                            }
                                                        }
                                                    },
                                                    onFailure = { err ->
                                                        if (!disposed.get()) {
                                                            val kind = (err as? PairingUriException)?.error
                                                            val display = LocalValidationMessages.resolvePairingError(
                                                                error = kind,
                                                                rawMessage = err.message,
                                                                fallback = resources.getString(R.string.qr_invalid_code_error),
                                                                strings = validationStrings,
                                                            )
                                                            previewView.post {
                                                                if (!disposed.get()) onInvalidQr(kind, display)
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    } finally {
                                        imageProxy.close()
                                    }
                                }
                            }
                        if (disposed.get()) {
                            analysis.clearAnalyzer()
                            return@addListener
                        }
                        val selector = when {
                            cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ->
                                CameraSelector.DEFAULT_BACK_CAMERA
                            cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) ->
                                CameraSelector.DEFAULT_FRONT_CAMERA
                            else -> CameraSelector.DEFAULT_BACK_CAMERA
                        }
                        cameraProvider.unbindAll()
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            selector,
                            preview,
                            analysis,
                        )
                        boundProvider.value = cameraProvider
                        boundPreview.value = preview
                        boundAnalysis.value = analysis
                    } catch (err: Exception) {
                        if (!disposed.get()) {
                            previewView.post {
                                if (!disposed.get()) onCameraFailure(err.message ?: resources.getString(R.string.qr_unable_open_camera))
                            }
                        }
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
            previewView
        },
    )
}

private fun decodeQrFromImageProxy(
    image: ImageProxy,
    reader: QRCodeReader,
    hints: Map<DecodeHintType, Any>,
): String? {
    val yPlane = image.planes.firstOrNull() ?: return null
    val buffer = yPlane.buffer
    val data = ByteArray(buffer.remaining())
    buffer.get(data)
    val rowStride = yPlane.rowStride
    val width = image.width
    val height = image.height
    if (width <= 0 || height <= 0 || rowStride < width) return null
    val source = PlanarYUVLuminanceSource(
        data,
        rowStride,
        height,
        0,
        0,
        width,
        height,
        false,
    )
    val bitmap = BinaryBitmap(HybridBinarizer(source))
    return try {
        reader.decode(bitmap, hints).text
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
}
