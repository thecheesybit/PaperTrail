package com.resyst.qscan.data.imaging

/** Pure sizing/contrast math for [ImageEnhancer]; free of Android types so it is JVM-testable. */
object EnhanceMath {
    /** Long edge below which a warped page is upscaled so small text reaches ML Kit's sweet spot. */
    const val UPSCALE_TARGET_LONG_EDGE = 1500f
    const val MAX_UPSCALE = 2f

    const val LOW_PERCENTILE = 0.02f
    const val HIGH_PERCENTILE = 0.98f
    const val MAX_CONTRAST_GAIN = 1.35f
    const val MIN_RANGE = 60

    /**
     * Factor applied to the natural output size: 1 for already-large pages, up to [MAX_UPSCALE] for
     * small ones, never exceeding [maxLongEdge] (the memory-ladder cap) after scaling.
     */
    fun scaleFactor(naturalLongEdge: Float, maxLongEdge: Float): Float {
        if (naturalLongEdge <= 0f) return 1f
        if (naturalLongEdge >= maxLongEdge) return maxLongEdge / naturalLongEdge
        val wanted = (UPSCALE_TARGET_LONG_EDGE / naturalLongEdge).coerceIn(1f, MAX_UPSCALE)
        return minOf(wanted, maxLongEdge / naturalLongEdge)
    }

    /** Linear contrast stretch `out = gain * in + offset` on the 0..255 scale. */
    data class Stretch(val gain: Float, val offset: Float) {
        val isIdentity: Boolean get() = gain == 1f && offset == 0f
    }

    /**
     * Percentile-based stretch from a 256-bin luminance [histogram]. Gain is clamped so moire or
     * noise is never amplified aggressively; a near-flat histogram yields a mild fixed boost.
     */
    fun contrastStretch(histogram: IntArray): Stretch {
        val total = histogram.sum()
        if (histogram.size != 256 || total <= 0) return FALLBACK
        val low = percentile(histogram, total, LOW_PERCENTILE)
        val high = percentile(histogram, total, HIGH_PERCENTILE)
        if (high - low < MIN_RANGE) return FALLBACK
        val gain = (255f / (high - low)).coerceIn(1f, MAX_CONTRAST_GAIN)
        // Keep the black point where it is (dark UIs stay dark); only lift to the measured low end.
        val anchor = low.coerceAtMost(MAX_BLACK_ANCHOR)
        return Stretch(gain, -gain * anchor + BRIGHTEN)
    }

    private fun percentile(hist: IntArray, total: Int, p: Float): Int {
        val target = (total * p).toInt()
        var acc = 0
        for (i in 0 until 256) {
            acc += hist[i]
            if (acc > target) return i
        }
        return 255
    }

    private const val MAX_BLACK_ANCHOR = 70
    private const val BRIGHTEN = 6f
    private val FALLBACK = Stretch(1.10f, 6f)
}
