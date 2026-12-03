package com.resyst.qscan.data.imaging

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.RectBox
import com.resyst.qscan.domain.model.RelightFilter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.hypot

/**
 * Memory-safe image post-processor performing EXIF normalization, perspective crop warping,
 * relighting filter passes, and bounded JPEG compression.
 *
 * Pipeline contract: [processToBitmaps] yields an unfiltered bitmap for OCR plus a filtered bitmap
 * for storage (identical dimensions, one coordinate space). Redaction mutates the stored bitmap in
 * memory and [encodeToFile] encodes exactly once afterwards (no decode/re-encode generation loss).
 */
class ImageEnhancer {

    /** Unfiltered [ocrBitmap] and filtered [bitmap] with identical dimensions. They may be the same instance. */
    class ProcessedBitmaps(val ocrBitmap: Bitmap, val bitmap: Bitmap) {
        /** Recycles both bitmaps (safe when they are the same instance). */
        fun recycle() {
            if (!ocrBitmap.isRecycled) ocrBitmap.recycle()
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /** Result of enhancing and compressing a captured page image. */
    data class EnhancedOutput(
        val bitmap: Bitmap,
        val file: File,
        val sizeBytes: Long,
        val ocrBitmap: Bitmap = bitmap
    ) {
        /** Recycles [bitmap] and [ocrBitmap]. */
        fun recycle() {
            if (!ocrBitmap.isRecycled) ocrBitmap.recycle()
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * Decodes [rawFile] safely, applies EXIF orientation, warps [cropQuad] to an upright rectangle,
     * and returns the unfiltered (OCR) and [filter]ed (storage) bitmaps. On [OutOfMemoryError]
     * retries at progressively lower resolution before failing.
     */
    fun processToBitmaps(rawFile: File, cropQuad: CropQuad, filter: RelightFilter): ProcessedBitmaps {
        var lastOom: OutOfMemoryError? = null
        for ((decodeDim, outEdge) in RESOLUTION_LADDER) {
            try {
                return processAtResolution(rawFile, cropQuad, filter, decodeDim, outEdge)
            } catch (oom: OutOfMemoryError) {
                Log.w(TAG, "OOM at decode=$decodeDim out=$outEdge; retrying at lower resolution", oom)
                lastOom = oom
            }
        }
        throw IllegalStateException("Out of memory processing ${rawFile.name} at all resolutions", lastOom)
    }

    private fun processAtResolution(
        rawFile: File,
        cropQuad: CropQuad,
        filter: RelightFilter,
        decodeDim: Int,
        outEdge: Float
    ): ProcessedBitmaps {
        val oriented = decodeAndOrient(rawFile, decodeDim)
        val warped = try {
            warpPerspective(oriented, cropQuad, outEdge)
        } finally {
            if (!oriented.isRecycled) oriented.recycle()
        }
        if (filter == RelightFilter.ORIGINAL) return ProcessedBitmaps(warped, warped)
        val filtered = try {
            applyFilter(warped, filter)
        } catch (t: Throwable) {
            if (!warped.isRecycled) warped.recycle()
            throw t
        }
        return ProcessedBitmaps(warped, filtered)
    }

    /**
     * Convenience wrapper: [processToBitmaps] then encode the filtered bitmap to [outFile].
     * [EnhancedOutput.bitmap] is the filtered bitmap, [EnhancedOutput.ocrBitmap] the unfiltered one.
     */
    fun processAndCompress(
        rawFile: File,
        cropQuad: CropQuad,
        filter: RelightFilter,
        outFile: File,
        maxBytes: Long = DEFAULT_MAX_BYTES
    ): EnhancedOutput {
        val processed = processToBitmaps(rawFile, cropQuad, filter)
        val size = try {
            encodeToFile(processed.bitmap, outFile, maxBytes, filter)
        } catch (t: Throwable) {
            processed.recycle()
            throw t
        }
        return EnhancedOutput(
            bitmap = processed.bitmap,
            file = outFile,
            sizeBytes = size,
            ocrBitmap = processed.ocrBitmap
        )
    }

    /**
     * Encodes [bitmap] once to [outFile] as JPEG (quality ~88 down to ~70, stored copy downscaled to
     * at most 2000px long edge) and returns the byte length. Never recycles [bitmap].
     */
    fun encodeToFile(
        bitmap: Bitmap,
        outFile: File,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        filter: RelightFilter = RelightFilter.DOCUMENT_CRISP
    ): Long {
        val startQuality = if (filter == RelightFilter.HIGH_CONTRAST_BW) 85 else START_JPEG_QUALITY
        val longEdge = maxOf(bitmap.width, bitmap.height)
        val prepared = if (longEdge > STORED_MAX_LONG_EDGE) {
            val s = STORED_MAX_LONG_EDGE.toFloat() / longEdge
            scaleBitmap(
                bitmap,
                (bitmap.width * s).toInt().coerceAtLeast(1),
                (bitmap.height * s).toInt().coerceAtLeast(1)
            )
        } else {
            bitmap
        }
        val bytes = try {
            compressToMaxBytes(prepared, startQuality, maxBytes)
        } finally {
            if (prepared !== bitmap && !prepared.isRecycled) prepared.recycle()
        }
        writeBytesToFile(outFile, bytes)
        return bytes.size.toLong()
    }

    /**
     * Visually redacts assessment chrome [boxes] directly on [bitmap] (must be mutable ARGB_8888)
     * with the median colour of a ring of surrounding samples. Padding is clamped so it never
     * overlaps [neighborBoxes] (other OCR lines that must stay readable). Returns false if skipped.
     */
    fun redactInPlace(
        bitmap: Bitmap,
        boxes: List<RectBox>,
        neighborBoxes: List<RectBox> = emptyList()
    ): Boolean {
        if (boxes.isEmpty() || bitmap.width <= 0 || bitmap.height <= 0) return true
        if (!bitmap.isMutable || bitmap.config != Bitmap.Config.ARGB_8888) {
            Log.w(TAG, "redactInPlace skipped: bitmap not mutable ARGB_8888")
            return false
        }
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val w = bitmap.width
        val h = bitmap.height

        for (box in boxes) {
            var top = box.top - REDACT_PAD_PX
            var bottom = box.bottom + REDACT_PAD_PX
            for (n in neighborBoxes) {
                if (n.right <= box.left || n.left >= box.right) continue
                if (n.bottom <= box.top && n.bottom > top) top = n.bottom
                if (n.top >= box.bottom && n.top < bottom) bottom = n.top
            }
            val l = (box.left - REDACT_PAD_PX).coerceIn(0, w)
            val t = top.coerceIn(0, h)
            val r = (box.right + REDACT_PAD_PX).coerceIn(0, w)
            val b = bottom.coerceIn(0, h)
            if (r <= l || b <= t) continue

            paint.color = sampleSurroundingBackground(bitmap, l, t, r, b)
            canvas.drawRect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat(), paint)
        }
        return true
    }

    /**
     * Redacts [boxes] on [bitmap] and re-encodes to [outFile]. Prefer [redactInPlace] followed by a
     * single [encodeToFile] to avoid generation loss.
     */
    fun redactChromeRegions(
        outFile: File,
        bitmap: Bitmap,
        boxes: List<RectBox>,
        maxBytes: Long = DEFAULT_MAX_BYTES
    ): Long {
        if (boxes.isEmpty() || bitmap.width <= 0 || bitmap.height <= 0) {
            return outFile.length()
        }
        val mutable = if (bitmap.isMutable && bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: run {
                Log.w(TAG, "redactChromeRegions: bitmap copy failed")
                return outFile.length()
            }
        }
        return try {
            redactInPlace(mutable, boxes)
            encodeToFile(mutable, outFile, maxBytes)
        } finally {
            if (mutable !== bitmap && !mutable.isRecycled) mutable.recycle()
        }
    }

    /** Median colour of rings of samples just outside the rect, robust to glyph pixels. */
    private fun sampleSurroundingBackground(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): Int {
        val maxX = bitmap.width - 1
        val maxY = bitmap.height - 1
        val rs = ArrayList<Int>()
        val gs = ArrayList<Int>()
        val bs = ArrayList<Int>()

        fun add(x: Int, y: Int) {
            if (x !in 0..maxX || y !in 0..maxY) return
            if (x in left until right && y in top until bottom) return
            val p = bitmap.getPixel(x, y)
            rs.add(Color.red(p))
            gs.add(Color.green(p))
            bs.add(Color.blue(p))
        }

        for (offset in RING_OFFSETS) {
            val l = left - offset
            val r = right + offset - 1
            val t = top - offset
            val b = bottom + offset - 1
            for (i in 0 until RING_STEPS) {
                val x = l + ((r - l) * i) / RING_STEPS
                add(x, t)
                add(x, b)
                val y = t + ((b - t) * i) / RING_STEPS
                add(l, y)
                add(r, y)
            }
        }
        if (rs.isEmpty()) {
            Log.w(TAG, "No ring samples for redaction rect; using white")
            return Color.WHITE
        }
        return Color.rgb(median(rs), median(gs), median(bs))
    }

    private fun median(values: List<Int>): Int = values.sorted()[values.size / 2]

    private fun scaleBitmap(src: Bitmap, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val m = Matrix().apply { setScale(w.toFloat() / src.width, h.toFloat() / src.height) }
        canvas.drawBitmap(src, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun writeBytesToFile(outFile: File, bytes: ByteArray) {
        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { stream ->
            stream.write(bytes)
            stream.flush()
        }
    }

    private fun decodeAndOrient(rawFile: File, decodeDim: Int): Bitmap {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(rawFile.absolutePath, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
            throw IllegalStateException("Unable to read image bounds: ${rawFile.absolutePath}")
        }

        val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
        var sampleSize = 1
        while (maxDim / sampleSize > decodeDim) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(rawFile.absolutePath, decodeOpts)
            ?: throw IllegalStateException("Unable to decode image: ${rawFile.absolutePath}")

        val orientation = try {
            ExifInterface(rawFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (e: Exception) {
            Log.w(TAG, "EXIF read failed for ${rawFile.name}; assuming normal orientation", e)
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = exifMatrix(orientation)
        if (matrix.isIdentity) return decoded

        val rotated = try {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        } catch (t: Throwable) {
            decoded.recycle()
            throw t
        }
        if (rotated !== decoded) decoded.recycle()
        return rotated
    }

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

    private fun warpPerspective(source: Bitmap, quad: CropQuad, maxLongEdge: Float): Bitmap {
        val w = source.width.toFloat()
        val h = source.height.toFloat()

        val tlX = quad.topLeft.x.coerceIn(0f, 1f) * w
        val tlY = quad.topLeft.y.coerceIn(0f, 1f) * h
        val trX = quad.topRight.x.coerceIn(0f, 1f) * w
        val trY = quad.topRight.y.coerceIn(0f, 1f) * h
        val brX = quad.bottomRight.x.coerceIn(0f, 1f) * w
        val brY = quad.bottomRight.y.coerceIn(0f, 1f) * h
        val blX = quad.bottomLeft.x.coerceIn(0f, 1f) * w
        val blY = quad.bottomLeft.y.coerceIn(0f, 1f) * h

        val topWidth = hypot(trX - tlX, trY - tlY)
        val bottomWidth = hypot(brX - blX, brY - blY)
        val leftHeight = hypot(blX - tlX, blY - tlY)
        val rightHeight = hypot(brX - trX, brY - trY)

        val estW = maxOf(topWidth, bottomWidth).coerceAtLeast(MIN_OUTPUT_DIM)
        val estH = maxOf(leftHeight, rightHeight).coerceAtLeast(MIN_OUTPUT_DIM)
        val maxEdge = maxOf(estW, estH)
        // Shrinks oversized crops to the memory cap and upscales small ones (<= 2x) so small text
        // reaches the ~30-40 px x-height ML Kit reads best at.
        val scale = EnhanceMath.scaleFactor(maxEdge, maxLongEdge)

        val targetW = (estW * scale).toInt().coerceAtLeast(MIN_OUTPUT_DIM.toInt())
        val targetH = (estH * scale).toInt().coerceAtLeast(MIN_OUTPUT_DIM.toInt())

        val srcPts = floatArrayOf(tlX, tlY, trX, trY, brX, brY, blX, blY)
        val dstPts = floatArrayOf(
            0f, 0f,
            targetW.toFloat(), 0f,
            targetW.toFloat(), targetH.toFloat(),
            0f, targetH.toFloat()
        )

        val warpMatrix = Matrix()
        val mapped = warpMatrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)
        if (!mapped) {
            Log.w(TAG, "setPolyToPoly failed; falling back to plain scale")
            return scaleBitmap(source, targetW, targetH)
        }

        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, warpMatrix, paint)
        return out
    }

    private fun applyFilter(source: Bitmap, filter: RelightFilter): Bitmap = when (filter) {
        RelightFilter.ORIGINAL -> source
        RelightFilter.DOCUMENT_CRISP -> applyDocumentCrisp(source)
        RelightFilter.HIGH_CONTRAST_BW -> applyHighContrastBw(source)
    }

    private fun applyDocumentCrisp(source: Bitmap): Bitmap {
        // Percentile contrast normalisation keeps paper clean without clipping colored diagrams or
        // amplifying moire; the sharpen pass below is deliberately mild.
        val stretch = EnhanceMath.contrastStretch(luminanceHistogram(source))
        val g = stretch.gain
        val o = stretch.offset
        val boostMatrix = ColorMatrix(
            floatArrayOf(
                g, 0f, 0f, 0f, o,
                0f, g, 0f, 0f, o,
                0f, 0f, g, 0f, o,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(out)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(boostMatrix)
            }
            canvas.drawBitmap(source, 0f, 0f, paint)
            applyFastUnsharp(out)
        } catch (t: Throwable) {
            out.recycle()
            throw t
        }
        return out
    }

    /** 256-bin luminance histogram sampled on a sparse grid (cheap even for large bitmaps). */
    private fun luminanceHistogram(bitmap: Bitmap): IntArray {
        val hist = IntArray(256)
        val w = bitmap.width
        val h = bitmap.height
        val step = maxOf(1, maxOf(w, h) / 400)
        val row = IntArray(w)
        var y = 0
        while (y < h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                val c = row[x]
                val lum = (((c ushr 16) and 0xFF) * 77 + ((c ushr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                hist[lum]++
                x += step
            }
            y += step
        }
        return hist
    }

    /** Row-streaming 4-neighbour unsharp mask: only three row buffers are allocated. */
    private fun applyFastUnsharp(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 3 || h < 3) return

        var prev = IntArray(w)
        var cur = IntArray(w)
        var next = IntArray(w)
        val outRow = IntArray(w)
        bitmap.getPixels(prev, 0, w, 0, 0, w, 1)
        bitmap.getPixels(cur, 0, w, 0, 1, w, 1)

        for (y in 1 until h - 1) {
            bitmap.getPixels(next, 0, w, 0, y + 1, w, 1)
            System.arraycopy(cur, 0, outRow, 0, w)
            for (x in 1 until w - 1) {
                val c = cur[x]
                val u = prev[x]
                val d = next[x]
                val l = cur[x - 1]
                val r = cur[x + 1]

                val cr = (c ushr 16) and 0xFF
                val cg = (c ushr 8) and 0xFF
                val cb = c and 0xFF

                val avgR = (((u ushr 16) and 0xFF) + ((d ushr 16) and 0xFF) +
                    ((l ushr 16) and 0xFF) + ((r ushr 16) and 0xFF)) shr 2
                val avgG = (((u ushr 8) and 0xFF) + ((d ushr 8) and 0xFF) +
                    ((l ushr 8) and 0xFF) + ((r ushr 8) and 0xFF)) shr 2
                val avgB = ((u and 0xFF) + (d and 0xFF) + (l and 0xFF) + (r and 0xFF)) shr 2

                val outR = (cr + ((cr - avgR) * UNSHARP_PERCENT) / 100).coerceIn(0, 255)
                val outG = (cg + ((cg - avgG) * UNSHARP_PERCENT) / 100).coerceIn(0, 255)
                val outB = (cb + ((cb - avgB) * UNSHARP_PERCENT) / 100).coerceIn(0, 255)
                outRow[x] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
            }
            bitmap.setPixels(outRow, 0, w, 0, y, w, 1)
            val tmp = prev
            prev = cur
            cur = next
            next = tmp
        }
    }

    private fun applyHighContrastBw(source: Bitmap): Bitmap {
        val bwMatrix = ColorMatrix().apply { setSaturation(0f) }
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                1.38f, 0f, 0f, 0f, -38f,
                0f, 1.38f, 0f, 0f, -38f,
                0f, 0f, 1.38f, 0f, -38f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        bwMatrix.postConcat(contrastMatrix)

        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(bwMatrix)
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return out
    }

    /**
     * Encodes [bitmap] as JPEG at [startQuality] stepping down to [MIN_JPEG_QUALITY]; if still above
     * [maxBytes], progressively downscales (0.85x) down to a 1200px long edge. Logs a warning when the
     * result still exceeds [maxBytes]; an [OutOfMemoryError] while downscaling returns the best bytes so far.
     */
    private fun compressToMaxBytes(bitmap: Bitmap, startQuality: Int, maxBytes: Long): ByteArray {
        val baos = ByteArrayOutputStream()
        var quality = startQuality
        while (true) {
            baos.reset()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)) {
                throw IllegalStateException("JPEG compress failed at quality $quality")
            }
            if (baos.size() <= maxBytes || quality <= MIN_JPEG_QUALITY) break
            quality = (quality - QUALITY_STEP).coerceAtLeast(MIN_JPEG_QUALITY)
        }
        var best = baos.toByteArray()
        var current = bitmap
        try {
            while (best.size > maxBytes && maxOf(current.width, current.height) * RESCALE_FACTOR >= MIN_RESCALE_LONG_EDGE) {
                val next = try {
                    scaleBitmap(
                        current,
                        (current.width * RESCALE_FACTOR).toInt().coerceAtLeast(1),
                        (current.height * RESCALE_FACTOR).toInt().coerceAtLeast(1)
                    )
                } catch (oom: OutOfMemoryError) {
                    Log.w(TAG, "OOM while downscaling for size cap; keeping ${best.size} bytes", oom)
                    break
                }
                if (current !== bitmap) current.recycle()
                current = next
                baos.reset()
                if (!current.compress(Bitmap.CompressFormat.JPEG, MIN_JPEG_QUALITY, baos)) {
                    throw IllegalStateException("JPEG compress failed on downscaled bitmap")
                }
                best = baos.toByteArray()
            }
        } finally {
            if (current !== bitmap && !current.isRecycled) current.recycle()
        }
        if (best.size > maxBytes) {
            Log.w(TAG, "Encoded JPEG ${best.size}B exceeds cap ${maxBytes}B")
        }
        return best
    }

    companion object {
        private const val TAG = "QScanImage"
        private const val DEFAULT_MAX_BYTES = 500_000L
        private const val START_JPEG_QUALITY = 88
        private const val MIN_JPEG_QUALITY = 70
        private const val QUALITY_STEP = 6
        private const val RESCALE_FACTOR = 0.85f
        private const val MIN_RESCALE_LONG_EDGE = 1200
        private const val STORED_MAX_LONG_EDGE = 2000
        private const val MIN_OUTPUT_DIM = 64f
        private const val UNSHARP_PERCENT = 10

        /** (decode max dimension, output long edge) pairs; later entries are OOM fallbacks. */
        private val RESOLUTION_LADDER = listOf(
            4096 to 2800f,
            2400 to 2000f,
            1600 to 1400f
        )

        private const val REDACT_PAD_PX = 2
        private val RING_OFFSETS = intArrayOf(3, 6)
        private const val RING_STEPS = 16
    }
}
