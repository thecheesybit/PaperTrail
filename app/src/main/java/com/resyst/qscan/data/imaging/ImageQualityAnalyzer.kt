package com.resyst.qscan.data.imaging

import android.graphics.Bitmap
import com.resyst.qscan.domain.model.CropQuad
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Calibrated sharpness and perceptual-hash metrics computed for a captured page or frame.
 */
data class QualityMetrics(
    val laplacianVariance: Float,
    val strongEdgeRatio: Float,
    val isBlurry: Boolean,
    val dHash: Long
)

/**
 * Evaluates frame sharpness (calibrated 4-neighbor Laplacian variance + strong-edge ratio)
 * and computes a 64-bit `9x8` difference hash (`dHash`) for near-duplicate detection.
 */
class ImageQualityAnalyzer {

    /**
     * Analyzes [bitmap], cropping to the bounding rect of [cropQuad] when provided.
     * Does not recycle the caller's [bitmap].
     */
    fun analyze(bitmap: Bitmap, cropQuad: CropQuad? = null): QualityMetrics {
        if (bitmap.width < 3 || bitmap.height < 3) {
            return QualityMetrics(
                laplacianVariance = 0f,
                strongEdgeRatio = 0f,
                isBlurry = true,
                dHash = 0L
            )
        }

        val region = cropToQuadBounds(bitmap, cropQuad)
        try {
            val (laplacianVariance, strongEdgeRatio) = computeSharpnessMetrics(region)
            val dHash = computeDHash(region)
            val isBlurry = laplacianVariance < LAPLACIAN_VARIANCE_THRESHOLD ||
                strongEdgeRatio < STRONG_EDGE_RATIO_THRESHOLD
            return QualityMetrics(
                laplacianVariance = laplacianVariance,
                strongEdgeRatio = strongEdgeRatio,
                isBlurry = isBlurry,
                dHash = dHash
            )
        } finally {
            if (region !== bitmap && !region.isRecycled) {
                region.recycle()
            }
        }
    }

    /** Returns the Hamming distance (differing bit count) between two 64-bit hashes. */
    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /** Returns true when [candidateHash] is within [maxDistance] bits of any hash in [existingHashes]. */
    fun isNearDuplicate(
        candidateHash: Long,
        existingHashes: List<Long>,
        maxDistance: Int = DEFAULT_MAX_HAMMING_DISTANCE
    ): Boolean = existingHashes.any { existing ->
        hammingDistance(candidateHash, existing) <= maxDistance
    }

    private fun cropToQuadBounds(bitmap: Bitmap, cropQuad: CropQuad?): Bitmap {
        if (cropQuad == null) return bitmap

        val minX = min(
            min(cropQuad.topLeft.x, cropQuad.bottomLeft.x),
            min(cropQuad.topRight.x, cropQuad.bottomRight.x)
        ).coerceIn(0f, 1f)
        val maxX = max(
            max(cropQuad.topLeft.x, cropQuad.bottomLeft.x),
            max(cropQuad.topRight.x, cropQuad.bottomRight.x)
        ).coerceIn(0f, 1f)
        val minY = min(
            min(cropQuad.topLeft.y, cropQuad.topRight.y),
            min(cropQuad.bottomLeft.y, cropQuad.bottomRight.y)
        ).coerceIn(0f, 1f)
        val maxY = max(
            max(cropQuad.topLeft.y, cropQuad.topRight.y),
            max(cropQuad.bottomLeft.y, cropQuad.bottomRight.y)
        ).coerceIn(0f, 1f)

        val left = (minX * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val top = (minY * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val right = (maxX * bitmap.width).toInt().coerceIn(left + 1, bitmap.width)
        val bottom = (maxY * bitmap.height).toInt().coerceIn(top + 1, bitmap.height)
        val cropW = right - left
        val cropH = bottom - top

        if (cropW < DHASH_WIDTH || cropH < DHASH_HEIGHT ||
            (left == 0 && top == 0 && cropW == bitmap.width && cropH == bitmap.height)
        ) {
            return bitmap
        }
        return Bitmap.createBitmap(bitmap, left, top, cropW, cropH)
    }

    private fun computeSharpnessMetrics(region: Bitmap): Pair<Float, Float> {
        val srcW = region.width
        val srcH = region.height
        val maxDim = max(srcW, srcH).coerceAtLeast(1)
        val proxy = if (maxDim > PROXY_MAX_EDGE) {
            val scale = PROXY_MAX_EDGE.toFloat() / maxDim.toFloat()
            val dstW = (srcW * scale).toInt().coerceAtLeast(3)
            val dstH = (srcH * scale).toInt().coerceAtLeast(3)
            Bitmap.createScaledBitmap(region, dstW, dstH, true)
        } else {
            region
        }

        val w = proxy.width
        val h = proxy.height
        val pixels = IntArray(w * h)
        try {
            proxy.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            if (proxy !== region && !proxy.isRecycled) {
                proxy.recycle()
            }
        }

        if (w < 3 || h < 3) return 0f to 0f

        val lum = IntArray(w * h) { i -> luminanceOf(pixels[i]) }
        var sum = 0.0
        var sumSq = 0.0
        var strongEdges = 0
        val count = (w - 2) * (h - 2)

        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                val c = lum[idx]
                val u = lum[idx - w]
                val d = lum[idx + w]
                val l = lum[idx - 1]
                val r = lum[idx + 1]

                val lap = (4 * c - u - d - l - r).toDouble()
                sum += lap
                sumSq += lap * lap

                if (abs(r - c) + abs(d - c) > STRONG_EDGE_THRESHOLD) {
                    strongEdges++
                }
            }
        }

        val n = count.toDouble()
        val mean = sum / n
        val variance = (sumSq / n - mean * mean).coerceAtLeast(0.0).toFloat()
        val edgeRatio = strongEdges.toFloat() / count.toFloat()
        return variance to edgeRatio
    }

    /**
     * Computes only the perceptual hash of [bitmap] (optionally limited to [cropQuad]'s bounds).
     * Shared by live-frame and post-capture paths so both use identical hashing.
     */
    fun computeHash(bitmap: Bitmap, cropQuad: CropQuad? = null): Long {
        if (bitmap.width < 3 || bitmap.height < 3) return 0L
        val region = cropToQuadBounds(bitmap, cropQuad)
        try {
            return computeDHash(region)
        } finally {
            if (region !== bitmap && !region.isRecycled) region.recycle()
        }
    }

    /**
     * 64-bit 9x8 dHash over the card body (top [HEADER_SKIP_FRACTION] header strip excluded),
     * using area-averaged (box) downscaling to avoid aliasing.
     */
    private fun computeDHash(region: Bitmap): Long {
        val skipY = (region.height * HEADER_SKIP_FRACTION).toInt()
        val bodyH = region.height - skipY
        if (bodyH < DHASH_HEIGHT || region.width < DHASH_WIDTH) return 0L

        val maxDim = max(region.width, bodyH)
        val scale = if (maxDim > HASH_MAX_EDGE) HASH_MAX_EDGE.toFloat() / maxDim else 1f
        val body = Bitmap.createBitmap(region, 0, skipY, region.width, bodyH)
        val src = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                body,
                (body.width * scale).toInt().coerceAtLeast(DHASH_WIDTH),
                (body.height * scale).toInt().coerceAtLeast(DHASH_HEIGHT),
                true
            )
        } else {
            body
        }
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        try {
            src.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            if (src !== body && !src.isRecycled) src.recycle()
            if (body !== region && !body.isRecycled) body.recycle()
        }

        // Box-average luminance into a 32x32 grid, then into the 9x8 hash grid.
        val grid = boxAverage(pixels, w, h, GRID_SIZE, GRID_SIZE)
        val tiny = boxAverage(grid, GRID_SIZE, GRID_SIZE, DHASH_WIDTH, DHASH_HEIGHT)

        var hash = 0L
        var bit = 0
        for (y in 0 until DHASH_HEIGHT) {
            val row = y * DHASH_WIDTH
            for (x in 0 until DHASH_WIDTH - 1) {
                if (tiny[row + x] > tiny[row + x + 1]) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash
    }

    private fun boxAverage(pixels: IntArray, w: Int, h: Int, outW: Int, outH: Int): FloatArray =
        boxAverageLum(IntArray(pixels.size) { luminanceOf(pixels[it]) }, w, h, outW, outH)

    private fun boxAverage(lum: FloatArray, w: Int, h: Int, outW: Int, outH: Int): FloatArray {
        val out = FloatArray(outW * outH)
        for (oy in 0 until outH) {
            val y0 = oy * h / outH
            val y1 = max(y0 + 1, (oy + 1) * h / outH)
            for (ox in 0 until outW) {
                val x0 = ox * w / outW
                val x1 = max(x0 + 1, (ox + 1) * w / outW)
                var sum = 0f
                for (y in y0 until y1) for (x in x0 until x1) sum += lum[y * w + x]
                out[oy * outW + ox] = sum / ((y1 - y0) * (x1 - x0))
            }
        }
        return out
    }

    private fun boxAverageLum(lum: IntArray, w: Int, h: Int, outW: Int, outH: Int): FloatArray {
        val out = FloatArray(outW * outH)
        for (oy in 0 until outH) {
            val y0 = oy * h / outH
            val y1 = max(y0 + 1, (oy + 1) * h / outH)
            for (ox in 0 until outW) {
                val x0 = ox * w / outW
                val x1 = max(x0 + 1, (ox + 1) * w / outW)
                var sum = 0L
                for (y in y0 until y1) for (x in x0 until x1) sum += lum[y * w + x]
                out[oy * outW + ox] = sum.toFloat() / ((y1 - y0) * (x1 - x0))
            }
        }
        return out
    }

    private fun luminanceOf(argb: Int): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 77 + g * 150 + b * 29) shr 8
    }

    companion object {
        private const val PROXY_MAX_EDGE = 640
        private const val STRONG_EDGE_THRESHOLD = 45
        private const val LAPLACIAN_VARIANCE_THRESHOLD = 180f
        private const val STRONG_EDGE_RATIO_THRESHOLD = 0.015f
        private const val DHASH_WIDTH = 9
        private const val DHASH_HEIGHT = 8
        private const val GRID_SIZE = 32
        private const val HASH_MAX_EDGE = 512
        private const val HEADER_SKIP_FRACTION = 0.15f
        /** Kept low: consecutive questions with the same layout differ in only a few hash bits. */
        const val DEFAULT_MAX_HAMMING_DISTANCE = 3
    }
}
