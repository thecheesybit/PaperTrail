package com.resyst.qscan.data.imaging

/**
 * Chooses the sharpest photo of an auto-capture burst. Pure Kotlin so it is JVM-testable.
 */
object BurstPicker {

    /** Number of full-resolution shots taken per auto-capture. */
    const val BURST_SHOTS = 3

    /**
     * Index of the highest sharpness score. Negative or NaN scores mark shots that could not be
     * read and are skipped; the earliest shot wins a tie. Returns 0 when no shot has a usable score.
     */
    fun sharpestIndex(scores: List<Float>): Int {
        var best = -1
        var bestScore = Float.NEGATIVE_INFINITY
        scores.forEachIndexed { index, score ->
            if (!score.isNaN() && score >= 0f && score > bestScore) {
                best = index
                bestScore = score
            }
        }
        return if (best < 0) 0 else best
    }
}
