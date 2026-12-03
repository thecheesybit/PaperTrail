package com.resyst.qscan.data.imaging

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max
import kotlin.math.roundToInt

/** Outcome of a single image compression. */
data class CompressionResult(
    val originalBytes: Long,
    val compressedBytes: Long,
    val width: Int,
    val height: Int
)

/** Pure sizing/quality math used by [ImageCompressor]; kept free of Android types for JVM tests. */
object ImageCompressorMath {
    const val DEFAULT_MAX_LONG_EDGE = 2400
    const val TARGET_MAX_BYTES = 600 * 1024
    val QUALITY_LADDER: List<Int> = listOf(85, 78, 70, 62, 60)
    val LONG_EDGE_FALLBACKS: List<Int> = listOf(DEFAULT_MAX_LONG_EDGE, 2000, 1600)

    /** Returns (width, height) scaled so the long edge is at most [maxLongEdge]; never upscales. */
    fun targetDimensions(width: Int, height: Int, maxLongEdge: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 1 to 1
        val longEdge = max(width, height)
        if (longEdge <= maxLongEdge) return width to height
        val scale = maxLongEdge.toDouble() / longEdge.toDouble()
        return (width * scale).roundToInt().coerceAtLeast(1) to
            (height * scale).roundToInt().coerceAtLeast(1)
    }

    /** Largest power-of-two sample size whose decoded long edge is still >= [maxLongEdge]. */
    fun sampleSize(width: Int, height: Int, maxLongEdge: Int): Int {
        val longEdge = max(width, height)
        var sample = 1
        while (longEdge / (sample * 2) >= maxLongEdge) sample *= 2
        return sample
    }

    /** True when the EXIF orientation swaps width and height (transpose/rotate 90/transverse/rotate 270). */
    fun swapsAxes(exifOrientation: Int): Boolean = exifOrientation in 5..8

    /** Returns the pixel size after applying EXIF orientation. */
    fun orientedSize(width: Int, height: Int, exifOrientation: Int): Pair<Int, Int> =
        if (swapsAxes(exifOrientation)) height to width else width to height

    /** Returns the quality to try after [current] (null when the floor has been reached). */
    fun nextQuality(current: Int): Int? =
        QUALITY_LADDER.firstOrNull { it < current }
}

/**
 * Downscales, orientation-bakes and JPEG re-encodes images so stored pages stay small while
 * keeping enough resolution (2400 px long edge) for the OCR pipeline.
 */
class ImageCompressor {

    /** Compresses [source] into [target] (may be the same file). */
    @Throws(IOException::class)
    fun compress(source: File, target: File): CompressionResult =
        compressInternal(
            open = { source.inputStream() },
            originalBytes = { source.length() },
            target = target
        )

    /** Compresses the content at [uri] into [target]. */
    @Throws(IOException::class)
    fun compress(resolver: ContentResolver, uri: Uri, target: File): CompressionResult =
        compressInternal(
            open = { resolver.openInputStream(uri) },
            originalBytes = { sizeOf(resolver, uri) },
            target = target
        )

    private fun sizeOf(resolver: ContentResolver, uri: Uri): Long {
        val declared = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull()
        if (declared != null && declared >= 0) return declared
        return runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    total += n
                }
                total
            }
        }.getOrNull() ?: 0L
    }

    private fun compressInternal(
        open: () -> InputStream?,
        originalBytes: () -> Long,
        target: File
    ): CompressionResult {
        val original = originalBytes()
        var lastError: Throwable? = null
        for (maxEdge in ImageCompressorMath.LONG_EDGE_FALLBACKS) {
            try {
                return encodeOnce(open, original, target, maxEdge)
            } catch (oom: OutOfMemoryError) {
                Log.w(TAG, "OOM compressing at $maxEdge px; retrying smaller", oom)
                lastError = oom
            }
        }
        throw IOException("Out of memory while compressing image", lastError)
    }

    private fun encodeOnce(
        open: () -> InputStream?,
        originalBytes: Long,
        target: File,
        maxLongEdge: Int
    ): CompressionResult {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        requireStream(open).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Unreadable image")
        }

        val orientation = runCatching {
            requireStream(open).use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = ImageCompressorMath.sampleSize(bounds.outWidth, bounds.outHeight, maxLongEdge)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = requireStream(open).use { BitmapFactory.decodeStream(it, null, decodeOpts) }
            ?: throw IOException("Unable to decode image")

        var final: Bitmap? = null
        try {
            final = orientAndScale(decoded, orientation, bounds.outWidth, bounds.outHeight, maxLongEdge)
            val bytes = encodeWithinBudget(final)
            writeAtomically(bytes, target)
            return CompressionResult(
                originalBytes = originalBytes,
                compressedBytes = bytes.size.toLong(),
                width = final.width,
                height = final.height
            )
        } finally {
            if (final != null && final !== decoded && !final.isRecycled) final.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    private fun orientAndScale(
        decoded: Bitmap,
        orientation: Int,
        fullWidth: Int,
        fullHeight: Int,
        maxLongEdge: Int
    ): Bitmap {
        val (orientedW, orientedH) =
            ImageCompressorMath.orientedSize(fullWidth, fullHeight, orientation)
        val (targetW, targetH) =
            ImageCompressorMath.targetDimensions(orientedW, orientedH, maxLongEdge)
        val (decOrientedW, decOrientedH) =
            ImageCompressorMath.orientedSize(decoded.width, decoded.height, orientation)

        val matrix = exifMatrix(orientation)
        val sx = targetW.toFloat() / decOrientedW.toFloat()
        val sy = targetH.toFloat() / decOrientedH.toFloat()
        val needsScale = abs1(sx) || abs1(sy)
        if (needsScale) matrix.postScale(sx, sy)
        if (matrix.isIdentity) return decoded
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    }

    private fun abs1(scale: Float): Boolean = kotlin.math.abs(scale - 1f) > 0.0005f

    private fun encodeWithinBudget(bitmap: Bitmap): ByteArray {
        var quality: Int? = ImageCompressorMath.QUALITY_LADDER.first()
        var best = ByteArray(0)
        while (quality != null) {
            val out = ByteArrayOutputStream(512 * 1024)
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                throw IOException("JPEG encoding failed")
            }
            best = out.toByteArray()
            if (best.size <= ImageCompressorMath.TARGET_MAX_BYTES) break
            quality = ImageCompressorMath.nextQuality(quality)
        }
        return best
    }

    private fun writeAtomically(bytes: ByteArray, target: File) {
        val parent = target.absoluteFile.parentFile
        parent?.mkdirs()
        val temp = File(parent, "${target.name}.tmp")
        try {
            temp.outputStream().use { it.write(bytes) }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun requireStream(open: () -> InputStream?): InputStream =
        open() ?: throw IOException("Unable to open image stream")

    private fun exifMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                postRotate(270f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
        }
    }

    private companion object {
        const val TAG = "ImageCompressor"
    }
}
