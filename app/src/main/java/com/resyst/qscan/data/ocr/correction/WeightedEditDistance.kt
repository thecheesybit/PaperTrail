package com.resyst.qscan.data.ocr.correction

import com.resyst.qscan.data.ocr.correction.CorrectionConfig as C

/** Edit distance helpers: a bounded plain pass for candidate admission and a weighted OCR-aware pass for ranking. */
internal object WeightedEditDistance {

    /**
     * Optimal-string-alignment distance between [a] and [b], or [limit] + 1 when it exceeds [limit].
     * Exits as soon as a whole DP row exceeds the limit.
     */
    fun boundedDistance(a: CharSequence, b: CharSequence, limit: Int): Int {
        val n = a.length
        val m = b.length
        if (kotlin.math.abs(n - m) > limit) return limit + 1
        var prev2 = IntArray(m + 1)
        var prev = IntArray(m + 1) { it }
        var cur = IntArray(m + 1)
        for (i in 1..n) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, prev2[j - 2] + 1)
                }
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > limit) return limit + 1
            val t = prev2; prev2 = prev; prev = cur; cur = t
        }
        return if (prev[m] > limit) limit + 1 else prev[m]
    }

    /**
     * Weighted distance from the [observed] OCR string to the intended [candidate]; confusable
     * substitutions, dropped thin glyphs, doubled letters and digraph swaps (rn/m, cl/d ...) are cheaper.
     */
    fun weightedCost(observed: String, candidate: String): Double {
        val n = observed.length
        val m = candidate.length
        val d = Array(n + 1) { DoubleArray(m + 1) }
        for (i in 1..n) d[i][0] = d[i - 1][0] + C.COST_DELETION
        for (j in 1..m) d[0][j] = d[0][j - 1] + insertionCost(candidate, j - 1)
        for (i in 1..n) {
            for (j in 1..m) {
                val oc = observed[i - 1]
                val cc = candidate[j - 1]
                var v = if (oc == cc) d[i - 1][j - 1] else d[i - 1][j - 1] + substitutionCost(oc, cc)
                v = minOf(v, d[i - 1][j] + C.COST_DELETION, d[i][j - 1] + insertionCost(candidate, j - 1))
                if (i > 1 && j > 1 && oc == candidate[j - 2] && observed[i - 2] == cc) {
                    v = minOf(v, d[i - 2][j - 2] + C.COST_TRANSPOSITION)
                }
                for ((x, y) in OcrConfusions.digraphs) {
                    if (matchesEnd(observed, i, x) && matchesEnd(candidate, j, y)) {
                        v = minOf(v, d[i - x.length][j - y.length] + C.COST_DIGRAPH)
                    }
                    if (matchesEnd(observed, i, y) && matchesEnd(candidate, j, x)) {
                        v = minOf(v, d[i - y.length][j - x.length] + C.COST_DIGRAPH)
                    }
                }
                d[i][j] = v
            }
        }
        return d[n][m]
    }

    private fun matchesEnd(s: String, end: Int, part: String): Boolean {
        val start = end - part.length
        return start >= 0 && s.regionMatches(start, part, 0, part.length)
    }

    private fun substitutionCost(observed: Char, intended: Char): Double =
        if (OcrConfusions.isConfusable(observed, intended)) C.COST_CONFUSABLE_SUBSTITUTION else C.COST_SUBSTITUTION

    /** Cost of the recognizer having dropped candidate[index]. */
    private fun insertionCost(candidate: String, index: Int): Double {
        val c = candidate[index]
        val doubled = (index > 0 && candidate[index - 1] == c) || (index + 1 < candidate.length && candidate[index + 1] == c)
        return when {
            doubled -> C.COST_DOUBLE_INSERTION
            OcrConfusions.isThin(c) -> C.COST_THIN_INSERTION
            else -> C.COST_INSERTION
        }
    }
}
