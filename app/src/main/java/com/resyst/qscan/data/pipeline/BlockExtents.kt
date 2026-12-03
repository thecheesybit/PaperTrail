package com.resyst.qscan.data.pipeline

import com.resyst.qscan.domain.model.RectBox

/** Pure geometry/matching helpers for cropping a multi-question screenshot to one block. */
object BlockExtents {
    private const val PAD_FRACTION = 0.012f
    private const val MIN_PAD_PX = 8
    private const val MIN_EXTENT_PX = 16

    /**
     * Vertical extent (top, bottom) in pixels covering [boxes] plus padding, clamped to
     * [0, imageHeight], or null when there are no boxes or the result would be degenerate.
     */
    fun verticalExtent(boxes: List<RectBox>, imageHeight: Int): Pair<Int, Int>? {
        if (boxes.isEmpty() || imageHeight <= 0) return null
        val pad = (imageHeight * PAD_FRACTION).toInt().coerceAtLeast(MIN_PAD_PX)
        val top = (boxes.minOf { it.top } - pad).coerceIn(0, imageHeight)
        val bottom = (boxes.maxOf { it.bottom } + pad).coerceIn(0, imageHeight)
        return if (bottom - top >= MIN_EXTENT_PX) top to bottom else null
    }

    /**
     * Greedily maps each classified block stem to the first unused spatial block with an equal stem.
     * Returns, per classified block, the index into [spatialStems] or null when no match exists.
     */
    fun matchBlocks(classifiedStems: List<String>, spatialStems: List<String>): List<Int?> {
        val used = BooleanArray(spatialStems.size)
        return classifiedStems.map { stem ->
            val idx = spatialStems.indices.firstOrNull { !used[it] && spatialStems[it] == stem }
            if (idx != null) used[idx] = true
            idx
        }
    }
}
