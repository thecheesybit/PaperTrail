package com.resyst.qscan.data.imaging

import com.resyst.qscan.domain.model.CropQuad

/** Where an image came from; drives whether it may be a synthetic screenshot / rendered page. */
enum class ImageOrigin {
    /** Taken by the in-app camera: always a real photo. */
    CAMERA,

    /** Picked from the gallery and carrying camera EXIF Make/Model: a real photo. */
    GALLERY_CAMERA_PHOTO,

    /** Picked from the gallery without camera EXIF (screenshot, PDF render, or stripped photo). */
    GALLERY_NO_EXIF,

    /** Unknown (e.g. tests, legacy rows): decided from pixel statistics only. */
    UNKNOWN
}

/** Pixel statistics used to tell synthetic renders from camera photos. */
data class SyntheticStats(
    /** Fraction of horizontal neighbour pairs with (almost) identical colour. */
    val flatRatio: Float,
    /** Mean per-channel standard deviation of the outer image ring. */
    val ringStd: Float
)

/** Pure heuristics deciding when an image is a screenshot / rendered page that must never be cropped. */
object ScreenshotHeuristics {
    private const val FLAT_TOLERANCE_SUM = 2
    private const val RING_FRACTION = 0.02f
    const val STRONG_FLAT_RATIO = 0.80f
    const val EXIF_ABSENT_FLAT_RATIO = 0.60f
    const val UNIFORM_RING_STD = 4f
    const val UNIFORM_RING_FLAT_RATIO = 0.60f

    /** Computes [SyntheticStats] over ARGB [pixels] (`w x h`). */
    fun computeStats(pixels: IntArray, w: Int, h: Int): SyntheticStats {
        if (pixels.size < w * h) return SyntheticStats(0f, Float.MAX_VALUE)
        return computeStats(w, h) { y, out -> System.arraycopy(pixels, y * w, out, 0, w) }
    }

    /**
     * Streaming variant: [readRow] fills a row buffer for row `y`, so full-resolution bitmaps
     * never need to be copied into one big array. Only sampled rows plus the outer ring are read.
     */
    fun computeStats(w: Int, h: Int, readRow: (Int, IntArray) -> Unit): SyntheticStats {
        if (w < 8 || h < 8) return SyntheticStats(0f, Float.MAX_VALUE)
        val m = (minOf(w, h) * RING_FRACTION).toInt().coerceAtLeast(1)
        val rowStep = (h / 200).coerceAtLeast(1)
        val row = IntArray(w)
        var flat = 0L
        var total = 0L
        val ring = RingAccumulator()
        for (y in 0 until h) {
            val inBand = y < m || y >= h - m
            if (!inBand && y % rowStep != 0) continue
            readRow(y, row)
            for (x in 0 until w - 1) {
                if (channelSumDiff(row[x], row[x + 1]) <= FLAT_TOLERANCE_SUM) flat++
                total++
            }
            ring.addRow(row, w, inBand, m)
        }
        return SyntheticStats(
            flatRatio = if (total == 0L) 0f else flat.toFloat() / total,
            ringStd = ring.std()
        )
    }

    /** True when the image is (very likely) a screenshot or document render rather than a camera photo. */
    fun isScreenshotOrRender(origin: ImageOrigin, stats: SyntheticStats): Boolean {
        if (origin == ImageOrigin.CAMERA || origin == ImageOrigin.GALLERY_CAMERA_PHOTO) return false
        if (stats.flatRatio >= STRONG_FLAT_RATIO) return true
        if (origin == ImageOrigin.GALLERY_NO_EXIF && stats.flatRatio >= EXIF_ABSENT_FLAT_RATIO) return true
        return stats.ringStd <= UNIFORM_RING_STD && stats.flatRatio >= UNIFORM_RING_FLAT_RATIO
    }

    /** True when [quad] is the identity or the legacy 4% inset, i.e. effectively "nothing detected". */
    fun isUndetected(quad: CropQuad): Boolean = quad == CropQuad.FULL || isNoCrop(quad)

    /** True when [quad] covers the whole image within a small tolerance. */
    fun isNoCrop(quad: CropQuad, tolerance: Float = 0.002f): Boolean =
        quad.topLeft.x <= tolerance && quad.topLeft.y <= tolerance &&
            quad.bottomLeft.x <= tolerance && quad.bottomLeft.y >= 1f - tolerance &&
            quad.topRight.x >= 1f - tolerance && quad.topRight.y <= tolerance &&
            quad.bottomRight.x >= 1f - tolerance && quad.bottomRight.y >= 1f - tolerance

    private fun channelSumDiff(a: Int, b: Int): Int =
        kotlin.math.abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)) +
            kotlin.math.abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)) +
            kotlin.math.abs((a and 0xFF) - (b and 0xFF))

    private class RingAccumulator {
        private var n = 0L
        private val sum = LongArray(3)
        private val sumSq = LongArray(3)

        fun addRow(row: IntArray, w: Int, fullRow: Boolean, m: Int) {
            if (fullRow) {
                for (x in 0 until w) add(row[x])
            } else {
                for (x in 0 until m) add(row[x])
                for (x in w - m until w) add(row[x])
            }
        }

        private fun add(c: Int) {
            n++
            for (ch in 0 until 3) {
                val v = (c ushr (16 - 8 * ch)) and 0xFF
                sum[ch] += v
                sumSq[ch] += (v * v).toLong()
            }
        }

        fun std(): Float {
            if (n == 0L) return Float.MAX_VALUE
            var total = 0f
            for (ch in 0 until 3) {
                val mean = sum[ch].toDouble() / n
                total += kotlin.math.sqrt((sumSq[ch].toDouble() / n - mean * mean).coerceAtLeast(0.0)).toFloat()
            }
            return total / 3f
        }
    }
}
