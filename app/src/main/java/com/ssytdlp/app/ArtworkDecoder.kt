package com.ssytdlp.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import org.aomedia.avif.android.AvifDecoder

internal fun decodePhotoBitmap(bytes: ByteArray): Bitmap? {
    if (bytes.isEmpty() || bytes.size > 32 * 1024 * 1024) return null
    // BitmapFactory does not apply the camera's EXIF orientation.
    val exif = ExifInterface(ByteArrayInputStream(bytes))
    val transform = Matrix().apply {
        if (exif.isFlipped) postScale(-1f, 1f)
        postRotate(exif.rotationDegrees.toFloat())
    }
    val bitmap = decodeArtworkBitmap(bytes, maxBytes = 32 * 1024 * 1024) ?: return null
    if (transform.isIdentity) return bitmap
    return try {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
    } finally { bitmap.recycle() }
}

internal fun decodeArtworkBitmap(bytes: ByteArray, thumbnail: Boolean = false, targetPixels: Int = 1024,
    maxBytes: Int = if (thumbnail) 64 * 1024 else 2 * 1024 * 1024): Bitmap? {
    if (bytes.isEmpty() || bytes.size > maxBytes) return null
    val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
    if (dimensions.outWidth > 0 && dimensions.outHeight > 0) {
        val sample = artworkSampleSize(dimensions.outWidth, dimensions.outHeight, thumbnail, targetPixels) ?: return null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample })?.let { return it }
    }
    // AVIF decoding is not guaranteed by the platform on older supported Android versions.
    return try {
        val encoded = ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); rewind() }
        if (!AvifDecoder.isAvifImage(encoded)) return null
        val info = AvifDecoder.Info()
        if (!AvifDecoder.getInfo(encoded, bytes.size, info)) return null
        val sample = artworkSampleSize(info.width, info.height, thumbnail, targetPixels) ?: return null
        // libavif decodes the source before scaling; bound that allocation as well.
        if (!avifSourceFitsMemoryBudget(info.width, info.height, info.depth)) return null
        val bitmap = Bitmap.createBitmap((info.width / sample).coerceAtLeast(1),
            (info.height / sample).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        var decoded = false
        try {
            decoded = AvifDecoder.decode(encoded, bytes.size, bitmap, 1)
            if (decoded) bitmap else null
        } finally {
            if (!decoded) bitmap.recycle()
        }
    } catch (_: UnsatisfiedLinkError) {
        null
    }
}

internal fun avifSourceFitsMemoryBudget(width: Int, height: Int, depth: Int): Boolean {
    if (width <= 0 || height <= 0 || depth !in setOf(8, 10, 12)) return false
    // Allow at most 32 MiB of source planes, conservatively assuming YUV444 plus alpha.
    val bytesPerPixel = if (depth == 8) 4 else 8
    return width.toLong() * height <= (32L * 1024 * 1024) / bytesPerPixel
}

private fun artworkSampleSize(width: Int, height: Int, thumbnail: Boolean, targetPixels: Int): Int? {
    if (width <= 0 || height <= 0) return null
    if (thumbnail) return if (width <= 192 && height <= 192) 1 else null
    val target = targetPixels.coerceIn(1, 1024)
    var sample = 1
    while (width / sample > 1024 || height / sample > 1024) sample *= 2
    while (maxOf(width, height) / (sample * 2) >= target) sample *= 2
    return sample
}
