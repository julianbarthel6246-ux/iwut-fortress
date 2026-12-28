package dev.iwut.fortress.qr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.camera.core.ImageProxy
import androidx.core.graphics.createBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Pure offline ZXing QR code encoder & decoder.
 * Zero MLKit, Play Services, or network dependencies.
 */
object QrCodec {
    private val DECODE_HINTS: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    fun generateQrBitmap(content: String, sizePx: Int = 720): Bitmap {
        require(content.isNotEmpty()) { "QR content must not be empty" }
        require(sizePx > 0) { "QR sizePx must be positive" }
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 2,
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return createBitmap(width, height).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    fun decodeQrFromBitmap(bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val source = RGBLuminanceSource(width, height, pixels)
        return decodeSource(source)
    }

    /**
     * Decodes a QR code directly from a packed CameraX `YUV_420_888` Y-plane byte array.
     * Supports arbitrary `rotationDegrees` multiples of 90 (0, 90, 180, 270).
     */
    fun decodeQrFromYuv(data: ByteArray, width: Int, height: Int, rotationDegrees: Int): String? {
        if (width <= 0 || height <= 0 || data.size < width * height) return null
        val normalized = ((rotationDegrees % 360) + 360) % 360
        val (rotated, rWidth, rHeight) = when (normalized) {
            90 -> Triple(rotateY90(data, width, height), height, width)
            180 -> Triple(rotateY180(data, width, height), width, height)
            270 -> Triple(rotateY270(data, width, height), height, width)
            else -> Triple(data, width, height)
        }
        val source = PlanarYUVLuminanceSource(
            rotated,
            rWidth,
            rHeight,
            0,
            0,
            rWidth,
            rHeight,
            false,
        )
        return decodeSource(source)
    }

    /** Extracts a tightly packed Y-plane buffer respecting `rowStride` and `pixelStride`. */
    fun extractYPlaneBytes(image: ImageProxy): ByteArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val out = ByteArray(width * height)
        val rowBuffer = ByteArray(rowStride)
        val savedPos = buffer.position()
        try {
            buffer.rewind()
            for (y in 0 until height) {
                val toRead = minOf(rowStride, buffer.remaining())
                if (toRead <= 0) break
                buffer.get(rowBuffer, 0, toRead)
                val outRowOffset = y * width
                if (pixelStride == 1) {
                    System.arraycopy(rowBuffer, 0, out, outRowOffset, minOf(width, toRead))
                } else {
                    for (x in 0 until width) {
                        val srcIdx = x * pixelStride
                        if (srcIdx < toRead) {
                            out[outRowOffset + x] = rowBuffer[srcIdx]
                        }
                    }
                }
            }
        } finally {
            buffer.position(savedPos)
        }
        return out
    }

    private fun decodeSource(source: LuminanceSource): String? {
        val reader = MultiFormatReader().apply { setHints(DECODE_HINTS) }
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: ReaderException) {
            reader.reset()
            try {
                reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source))).text
            } catch (_: ReaderException) {
                null
            }
        }
    }

    private fun rotateY90(src: ByteArray, width: Int, height: Int): ByteArray {
        val dst = ByteArray(width * height)
        var outIdx = 0
        for (x in 0 until width) {
            for (y in height - 1 downTo 0) {
                dst[outIdx++] = src[y * width + x]
            }
        }
        return dst
    }

    private fun rotateY180(src: ByteArray, width: Int, height: Int): ByteArray {
        val size = width * height
        val dst = ByteArray(size)
        for (i in 0 until size) {
            dst[i] = src[size - 1 - i]
        }
        return dst
    }

    private fun rotateY270(src: ByteArray, width: Int, height: Int): ByteArray {
        val dst = ByteArray(width * height)
        var outIdx = 0
        for (x in width - 1 downTo 0) {
            for (y in 0 until height) {
                dst[outIdx++] = src[y * width + x]
            }
        }
        return dst
    }
}
