package dev.iwut.fortress.qr

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure offline CameraX + ZXing QR scanner with gallery picker and clipboard paste fallbacks.
 * Emits only the raw scanned string; callers must always route it through `IsolatedShareParserClient.parse`.
 */
@Composable
fun QrScannerScreen(
    onQrScanned: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val currentOnQrScanned by rememberUpdatedState(onQrScanned)

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    val emitted = remember { AtomicBoolean(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            statusMessage = "未授予相机权限，可从相册选择二维码或粘贴分享链接"
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val decoded = withContext(Dispatchers.IO) { decodeFromUri(context, uri) }
            if (decoded != null && emitted.compareAndSet(false, true)) {
                currentOnQrScanned(decoded)
            } else if (decoded == null) {
                statusMessage = "未在所选图片中识别到二维码"
            }
        }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val disposed = remember { AtomicBoolean(false) }
    var boundProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            runCatching { boundProvider?.unbindAll() }
            boundProvider = null
            analysisExecutor.shutdown()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (hasCameraPermission) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    val previewView = PreviewView(viewContext)
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(viewContext)
                    cameraProviderFuture.addListener(
                        {
                            if (disposed.get()) return@addListener
                            runCatching {
                                val provider = cameraProviderFuture.get()
                                if (disposed.get()) {
                                    runCatching { provider.unbindAll() }
                                    return@addListener
                                }
                                boundProvider = provider
                                val preview = Preview.Builder().build().also {
                                    it.surfaceProvider = previewView.surfaceProvider
                                }
                                val analysis = ImageAnalysis.Builder()
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                    .also { useCase ->
                                        useCase.setAnalyzer(analysisExecutor) { image ->
                                            try {
                                                if (!disposed.get() && !emitted.get()) {
                                                    val yBytes = QrCodec.extractYPlaneBytes(image)
                                                    val decoded = QrCodec.decodeQrFromYuv(
                                                        data = yBytes,
                                                        width = image.width,
                                                        height = image.height,
                                                        rotationDegrees = image.imageInfo.rotationDegrees,
                                                    )
                                                    if (decoded != null && !disposed.get() && emitted.compareAndSet(false, true)) {
                                                        previewView.post {
                                                            if (!disposed.get()) {
                                                                currentOnQrScanned(decoded)
                                                            }
                                                        }
                                                    }
                                                }
                                            } finally {
                                                image.close()
                                            }
                                        }
                                    }
                                if (disposed.get()) {
                                    runCatching { provider.unbindAll() }
                                    return@addListener
                                }
                                provider.unbindAll()
                                provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    analysis,
                                )
                            }.onFailure {
                                if (!disposed.get()) {
                                    statusMessage = "无法打开相机预览，请改用相册或剪贴板导入"
                                }
                            }
                        },
                        ContextCompat.getMainExecutor(viewContext),
                    )
                    previewView
                },
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("离线二维码扫描", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "本应用使用本地 ZXing + CameraX 纯离线识别，不依赖 Google 服务，也不会上传任何图像。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) }) {
                    Text("授予相机权限")
                }
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            tonalElevation = 3.dp,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                statusMessage?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            galleryLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                    ) {
                        Text("相册识别")
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val clip = readClipboardText(context)
                            if (clip.isNullOrBlank()) {
                                statusMessage = "剪贴板中没有文本内容"
                            } else if (emitted.compareAndSet(false, true)) {
                                currentOnQrScanned(clip.trim())
                            }
                        },
                    ) {
                        Text("粘贴链接")
                    }
                    Button(onClick = onClose) {
                        Text("关闭")
                    }
                }
            }
        }
    }
}

private fun readClipboardText(context: Context): String? {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

private fun decodeFromUri(context: Context, uri: Uri): String? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, bounds)
    } ?: return@runCatching null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

    var sampleSize = 1
    while (bounds.outWidth / sampleSize > MAX_DECODE_DIM || bounds.outHeight / sampleSize > MAX_DECODE_DIM) {
        sampleSize *= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, opts)
    } ?: return@runCatching null
    try {
        QrCodec.decodeQrFromBitmap(bitmap)
    } finally {
        bitmap.recycle()
    }
}.getOrNull()

private const val MAX_DECODE_DIM = 2048
