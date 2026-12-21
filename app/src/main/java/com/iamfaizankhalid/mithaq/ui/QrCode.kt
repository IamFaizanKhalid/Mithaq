package com.iamfaizankhalid.mithaq.ui

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import java.util.concurrent.Executors

/** Full-screen QR scanner. Calls [onResult] once with the decoded text. */
@Composable
fun QrScannerDialog(onResult: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val executor = remember { Executors.newSingleThreadExecutor() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            DisposableEffect(Unit) {
                var provider: ProcessCameraProvider? = null
                val future = ProcessCameraProvider.getInstance(context)
                future.addListener({
                    val cameraProvider = runCatching { future.get() }.getOrNull() ?: return@addListener
                    provider = cameraProvider
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(executor, QrAnalyzer(onResult))
                    runCatching {
                        cameraProvider.unbindAll()
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis,
                        )
                    }
                }, ContextCompat.getMainExecutor(context))
                onDispose {
                    runCatching { provider?.unbindAll() }
                    executor.shutdown()
                }
            }
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            ScanningFrame()
            Text(
                "Scan a Mithaq QR code",
                color = Color.White,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp),
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp),
            ) { Text("Cancel") }
        }
    }
}

/** Dims the preview everywhere except a centered square guide. */
@Composable
private fun ScanningFrame() {
    Canvas(Modifier.fillMaxSize()) {
        val side = minOf(size.width, size.height) * 0.62f
        val left = (size.width - side) / 2f
        val top = (size.height - side) / 2f
        val dim = Color.Black.copy(alpha = 0.55f)
        drawRect(dim, size = Size(size.width, top))
        drawRect(dim, topLeft = Offset(0f, top + side), size = Size(size.width, size.height - top - side))
        drawRect(dim, topLeft = Offset(0f, top), size = Size(left, side))
        drawRect(dim, topLeft = Offset(left + side, top), size = Size(size.width - left - side, side))
        drawRect(
            color = Color.White.copy(alpha = 0.9f),
            topLeft = Offset(left, top),
            size = Size(side, side),
            style = Stroke(width = 3.dp.toPx()),
        )
    }
}

/** Whether [content] fits in a QR code at the default error correction level. */
fun qrFits(content: String): Boolean =
    runCatching { QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 64, 64) }.isSuccess

/** Renders text as a QR bitmap. */
@Composable
fun QrCodeImage(content: String, size: Dp = 260.dp) {
    val bitmap = remember(content) {
        runCatching {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 512, 512)
            val pixels = IntArray(matrix.width * matrix.height)
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    pixels[y * matrix.width + x] = if (matrix[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                }
            }
            android.graphics.Bitmap.createBitmap(
                pixels,
                matrix.width,
                matrix.height,
                android.graphics.Bitmap.Config.ARGB_8888,
            )
        }.getOrNull()
    } ?: return
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = "Mithaq QR code",
        modifier = Modifier.size(size),
    )
}

private class QrAnalyzer(private val onResult: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
    }
    private var reported = false

    override fun analyze(image: ImageProxy) {
        try {
            val frame = image.image ?: return
            if (reported) return
            val plane = frame.planes[0]
            val rowStride = plane.rowStride
            val data = ByteArray(rowStride * frame.height)
            plane.buffer.get(data, 0, minOf(plane.buffer.remaining(), data.size))
            val source = PlanarYUVLuminanceSource(
                data,
                rowStride,
                frame.height,
                0,
                0,
                frame.width,
                frame.height,
                false,
            )
            val text = try {
                reader.decode(BinaryBitmap(HybridBinarizer(source))).text
            } catch (_: NotFoundException) {
                null
            }
            if (text != null) {
                reported = true
                onResult(text)
            }
        } finally {
            image.close()
        }
    }
}

/** Small QR glyph for toolbar actions. */
@Composable
fun QrGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val unit = size.minDimension / 7f
        fun finder(x: Int, y: Int) {
            drawRect(
                tint,
                topLeft = Offset(x * unit + unit * 0.25f, y * unit + unit * 0.25f),
                size = Size(unit * 2.5f, unit * 2.5f),
                style = Stroke(width = unit * 0.55f),
            )
            drawRect(
                tint,
                topLeft = Offset((x + 1) * unit + unit * 0.15f, (y + 1) * unit + unit * 0.15f),
                size = Size(unit * 0.7f, unit * 0.7f),
            )
        }
        finder(0, 0); finder(4, 0); finder(0, 4)
        drawRect(tint, topLeft = Offset(4 * unit, 4 * unit), size = Size(unit, unit))
        drawRect(tint, topLeft = Offset(6 * unit, 4 * unit), size = Size(unit, unit))
        drawRect(tint, topLeft = Offset(5 * unit, 5 * unit), size = Size(unit, unit))
        drawRect(tint, topLeft = Offset(4 * unit, 6 * unit), size = Size(unit, unit))
        drawRect(tint, topLeft = Offset(6 * unit, 6 * unit), size = Size(unit, unit))
    }
}
