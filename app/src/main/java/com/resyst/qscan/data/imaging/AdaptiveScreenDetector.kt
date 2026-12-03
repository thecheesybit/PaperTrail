package com.resyst.qscan.data.imaging

import com.resyst.qscan.data.imaging.DocumentCropDetector.MoodleCardDetection
import com.resyst.qscan.domain.model.CropQuad

/**
 * Contrast-adaptive screen/page finder that needs no colour assumptions: it splits the frame into a
 * dark and a bright luminance class with Otsu's threshold and keeps the largest compact, rectangular
 * class region that does not span the whole frame. Handles dark-mode UIs, low-contrast and moire
 * shots where the Moodle blue / bright white masks never fire.
 */
object AdaptiveScreenDetector {
    private const val MIN_CLASS_CONTRAST = 28f
    private const val MIN_AREA = 0.22f
    private const val MIN_FILL = 0.70f
    private const val MIN_WIDTH = 0.35f
    private const val MIN_HEIGHT = 0.25f
    private const val WHOLE_FRAME = 0.97f

    /** Returns the detected screen/page region in [pixels] (`w x h`), or null when unsure. */
    fun findRegion(pixels: IntArray, w: Int, h: Int): MoodleCardDetection? {
        if (w < 24 || h < 24 || pixels.size < w * h) return null
        val lum = IntArray(w * h) { luminance(pixels[it]) }
        val split = otsu(lum) ?: return null
        if (split.contrast < MIN_CLASS_CONTRAST) return null

        val bright = BooleanArray(lum.size) { lum[it] > split.threshold }
        val dark = BooleanArray(lum.size) { lum[it] <= split.threshold }
        val candidates = listOf(bright, dark).flatMap { mask ->
            DocumentCropDetector.findConnectedRegions(
                mask = closeHoles(mask, w, h),
                w = w,
                h = h,
                minAreaFrac = MIN_AREA,
                minWidthFrac = MIN_WIDTH,
                minHeightFrac = MIN_HEIGHT
            )
        }.filter { isCompactRegion(it) }
        return candidates.maxByOrNull { it.areaFraction }
    }

    /** Convenience wrapper returning only the quad of [findRegion]. */
    fun findScreenQuad(pixels: IntArray, w: Int, h: Int): CropQuad? = findRegion(pixels, w, h)?.quad

    private fun isCompactRegion(region: MoodleCardDetection): Boolean {
        val q = region.rawQuad
        val bw = q.topRight.x - q.topLeft.x
        val bh = q.bottomLeft.y - q.topLeft.y
        if (bw <= 0f || bh <= 0f) return false
        val spansFrame = bw >= WHOLE_FRAME && bh >= WHOLE_FRAME
        return !spansFrame && region.areaFraction / (bw * bh) >= MIN_FILL
    }

    /** Fills isolated holes (text strokes) with a 1-pixel majority close so regions stay solid. */
    private fun closeHoles(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = mask.copyOf()
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                if (mask[i]) continue
                val n = (if (mask[i - 1]) 1 else 0) + (if (mask[i + 1]) 1 else 0) +
                    (if (mask[i - w]) 1 else 0) + (if (mask[i + w]) 1 else 0)
                if (n >= 3) out[i] = true
            }
        }
        return out
    }

    /** Otsu split result: [threshold] and the absolute mean difference between the two classes. */
    internal data class Split(val threshold: Int, val contrast: Float)

    internal fun otsu(lum: IntArray): Split? {
        if (lum.isEmpty()) return null
        val hist = IntArray(256)
        for (v in lum) hist[v.coerceIn(0, 255)]++
        val total = lum.size.toDouble()
        var sumAll = 0.0
        for (i in 0 until 256) sumAll += i.toDouble() * hist[i]
        var wB = 0.0
        var sumB = 0.0
        var bestVar = -1.0
        var bestT = -1
        var bestContrast = 0f
        for (t in 0 until 255) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > bestVar) {
                bestVar = between
                bestT = t
                bestContrast = (mF - mB).toFloat()
            }
        }
        return if (bestT < 0) null else Split(bestT, bestContrast)
    }

    private fun luminance(c: Int): Int =
        (((c ushr 16) and 0xFF) * 77 + ((c ushr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
}
