package com.resyst.qscan.data.imaging

import android.graphics.Bitmap
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.PointF2
import kotlin.math.abs

/**
 * Lightweight edge-transition detector that estimates a paper document's four-corner
 * normalized [CropQuad] against darker desk/screen surroundings.
 */
class DocumentCropDetector {

    /**
     * Detects a normalized [CropQuad] for the document in [bitmap], falling back to
     * [CropQuad.FULL] when contrast is uniform or no clear boundary transitions exist.
     */
    fun detectQuad(bitmap: Bitmap): CropQuad {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW < 16 || srcH < 16) return CropQuad.FULL

        val maxDim = maxOf(srcW, srcH)
        val scale = if (maxDim > TARGET_MAX_DIM) TARGET_MAX_DIM.toFloat() / maxDim else 1f
        val w = (srcW * scale).toInt().coerceAtLeast(16)
        val h = (srcH * scale).toInt().coerceAtLeast(16)

        val scaled = if (w != srcW || h != srcH) {
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        } else {
            bitmap
        }

        val lum = try {
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            findMultiMoodleCardUnion(pixels, w, h)?.let { return it }
            findMoodleCardOnPixels(pixels, w, h)?.takeIf { it.areaFraction >= 0.14f }?.let { return it.quad }
            findBrightScreenQuad(pixels, w, h)?.let { return it }
            extractLuminanceFromPixels(pixels)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }

        val rowMean = FloatArray(h)
        val rowGrad = FloatArray(h)
        val xStart = (w * 0.20f).toInt().coerceAtLeast(1)
        val xEnd = (w * 0.80f).toInt().coerceAtMost(w - 2)
        val xSpan = (xEnd - xStart + 1).coerceAtLeast(1)

        for (y in 0 until h) {
            var sum = 0f
            val rowOffset = y * w
            for (x in xStart..xEnd) {
                sum += lum[rowOffset + x]
            }
            rowMean[y] = sum / xSpan
        }
        for (y in 1 until h - 1) {
            var gradSum = 0f
            val prevOffset = (y - 1) * w
            val nextOffset = (y + 1) * w
            for (x in xStart..xEnd) {
                gradSum += abs(lum[nextOffset + x] - lum[prevOffset + x])
            }
            rowGrad[y] = gradSum / xSpan
        }

        val colMean = FloatArray(w)
        val colGrad = FloatArray(w)
        val yStart = (h * 0.20f).toInt().coerceAtLeast(1)
        val yEnd = (h * 0.80f).toInt().coerceAtMost(h - 2)
        val ySpan = (yEnd - yStart + 1).coerceAtLeast(1)

        for (x in 0 until w) {
            var sum = 0f
            for (y in yStart..yEnd) {
                sum += lum[y * w + x]
            }
            colMean[x] = sum / ySpan
        }
        for (x in 1 until w - 1) {
            var gradSum = 0f
            for (y in yStart..yEnd) {
                val offset = y * w + x
                gradSum += abs(lum[offset + 1] - lum[offset - 1])
            }
            colGrad[x] = gradSum / ySpan
        }

        val topNorm = findLeadingEdge(rowMean, rowGrad, h)
        val bottomNorm = findTrailingEdge(rowMean, rowGrad, h)
        val leftNorm = findLeadingEdge(colMean, colGrad, w)
        val rightNorm = findTrailingEdge(colMean, colGrad, w)

        if (topNorm == null && bottomNorm == null && leftNorm == null && rightNorm == null) {
            return CropQuad.FULL
        }

        val top = (topNorm ?: DEFAULT_MARGIN).coerceIn(MIN_COORD, MAX_COORD)
        val bottom = (bottomNorm ?: (1f - DEFAULT_MARGIN)).coerceIn(MIN_COORD, MAX_COORD)
        val left = (leftNorm ?: DEFAULT_MARGIN).coerceIn(MIN_COORD, MAX_COORD)
        val right = (rightNorm ?: (1f - DEFAULT_MARGIN)).coerceIn(MIN_COORD, MAX_COORD)

        if (right - left < MIN_SPAN || bottom - top < MIN_SPAN) {
            return CropQuad.FULL
        }

        return CropQuad(
            topLeft = PointF2(left, top),
            topRight = PointF2(right, top),
            bottomRight = PointF2(right, bottom),
            bottomLeft = PointF2(left, bottom)
        )
    }

    private fun extractLuminanceFromPixels(pixels: IntArray): FloatArray {
        val lum = FloatArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            lum[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        return lum
    }

    private fun findLeadingEdge(mean: FloatArray, grad: FloatArray, size: Int): Float? {
        val maxSearch = (size * MAX_EDGE_SEARCH_FRACTION).toInt().coerceAtLeast(3)
        var bestIdx = -1
        var bestScore = MIN_TRANSITION_SCORE
        for (i in 2 until maxSearch) {
            val before = windowAvg(mean, (i - WINDOW_RADIUS).coerceAtLeast(0), i - 1)
            val after = windowAvg(mean, i + 1, (i + WINDOW_RADIUS).coerceAtMost(size - 1))
            val transition = after - before
            val score = transition + GRADIENT_WEIGHT * grad[i]
            if (transition > MIN_BRIGHTNESS_STEP && score > bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        return if (bestIdx >= 0) bestIdx.toFloat() / size else null
    }

    private fun findTrailingEdge(mean: FloatArray, grad: FloatArray, size: Int): Float? {
        val minSearch = (size * (1f - MAX_EDGE_SEARCH_FRACTION)).toInt().coerceAtMost(size - 4)
        var bestIdx = -1
        var bestScore = MIN_TRANSITION_SCORE
        for (i in minSearch..(size - 3)) {
            val before = windowAvg(mean, (i - WINDOW_RADIUS).coerceAtLeast(0), i - 1)
            val after = windowAvg(mean, i + 1, (i + WINDOW_RADIUS).coerceAtMost(size - 1))
            val transition = before - after
            val score = transition + GRADIENT_WEIGHT * grad[i]
            if (transition > MIN_BRIGHTNESS_STEP && score > bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        return if (bestIdx >= 0) bestIdx.toFloat() / size else null
    }

    private fun windowAvg(values: FloatArray, start: Int, end: Int): Float {
        if (end < start) return 0f
        var sum = 0f
        for (i in start..end) {
            sum += values[i]
        }
        return sum / (end - start + 1)
    }

    /** Result of detecting a Moodle light-blue question card inside a frame. */
    data class MoodleCardDetection(
        val quad: CropQuad,
        val areaFraction: Float
    )

    companion object {
        private const val TARGET_MAX_DIM = 240
        private const val WINDOW_RADIUS = 6
        private const val MAX_EDGE_SEARCH_FRACTION = 0.38f
        private const val MIN_BRIGHTNESS_STEP = 14f
        private const val MIN_TRANSITION_SCORE = 24f
        private const val GRADIENT_WEIGHT = 0.55f
        private const val DEFAULT_MARGIN = 0.04f
        private const val MIN_COORD = 0.01f
        private const val MAX_COORD = 0.99f
        private const val MIN_SPAN = 0.30f
        private const val CARD_OUTWARD_PAD_X = 0.018f
        private const val CARD_OUTWARD_PAD_Y = 0.014f
        private const val FULL_SCREEN_SINGLE_CARD_MIN_AREA = 0.45f
        private const val GW_MIN_GAIN = 0.85f
        private const val GW_MAX_GAIN = 1.18f

        /**
         * Estimates a full-screen / full-page [CropQuad] covering bright white screen regions and
         * all detected Moodle question cards so multiple questions or wide tables are never chopped,
         * while dark desk or monitor bezel surroundings are still trimmed.
         */
        fun findBrightScreenQuad(pixels: IntArray, w: Int, h: Int): CropQuad? {
            if (w < 24 || h < 24) return null
            val whiteRegions = findWhiteCardCandidates(pixels, w, h)
            val moodleRegions = findMoodleCardCandidates(pixels, w, h)

            val regionsToUnion = when {
                whiteRegions.isNotEmpty() -> whiteRegions + moodleRegions
                moodleRegions.size >= 2 -> moodleRegions
                moodleRegions.size == 1 && moodleRegions[0].areaFraction >= FULL_SCREEN_SINGLE_CARD_MIN_AREA ->
                    moodleRegions
                else -> return null
            }
            return unionQuads(regionsToUnion.map { it.quad })
        }

        /**
         * Unions multiple unclipped cool-blue Moodle question cards on multi-question screens
         * while ignoring partial edge cards clipped by the camera viewport border.
         */
        fun findMultiMoodleCardUnion(pixels: IntArray, w: Int, h: Int): CropQuad? {
            if (w < 24 || h < 24) return null
            val completeCards = findMoodleCardCandidates(pixels, w, h).filter { candidate ->
                val q = candidate.quad
                candidate.areaFraction >= 0.12f &&
                    q.topLeft.y > 0.0101f &&
                    q.bottomLeft.y < 0.9899f
            }
            if (completeCards.size < 2) return null
            if (completeCards.size == 2 && completeCards.minOf { it.areaFraction } < 0.18f) return null
            return unionQuads(completeCards.map { it.quad })
        }

        /**
         * Isolates the primary Moodle cool-blue question card from [pixels] (`w x h`),
         * automatically excluding the left gray sidebar (`Question N / Tries remaining / Marked out of`).
         */
        fun findMoodleCardOnPixels(pixels: IntArray, w: Int, h: Int): MoodleCardDetection? {
            val candidates = findMoodleCardCandidates(pixels, w, h)
            if (candidates.isEmpty()) return null
            // Prefer fully visible cards (not clipped by top/bottom frame border); area is the tie-break.
            val visible = candidates.filter { !touchesVerticalBorder(it.quad) }
            val pool = visible.ifEmpty { candidates }
            return pool.maxByOrNull { it.areaFraction }
        }

        private fun touchesVerticalBorder(q: CropQuad): Boolean =
            q.topLeft.y <= 0.0101f || q.bottomLeft.y >= 0.9899f

        /**
         * Detects a Moodle cool-blue question card first, and falls back to a bright white
         * `moodle.in` screen/page card against darker surroundings.
         */
        fun findMoodleOrWhiteCardOnPixels(pixels: IntArray, w: Int, h: Int): MoodleCardDetection? =
            findMoodleCardOnPixels(pixels, w, h) ?: findBrightWhiteCardOnPixels(pixels, w, h)

        /**
         * Isolates a bright neutral white `moodle.in` question screen/region bounded by darker
         * laptop bezel or room surroundings.
         */
        fun findBrightWhiteCardOnPixels(pixels: IntArray, w: Int, h: Int): MoodleCardDetection? =
            findWhiteCardCandidates(pixels, w, h).maxByOrNull { it.areaFraction }

        /**
         * Partial gray-world white-balance normalization (channel gains clamped, half strength so a
         * genuinely cool-blue Moodle card keeps its tint) so masks do not depend on camera white balance.
         */
        private fun normalizeGrayWorld(pixels: IntArray): IntArray {
            if (pixels.isEmpty()) return pixels
            var sumR = 0L
            var sumG = 0L
            var sumB = 0L
            for (c in pixels) {
                sumR += (c ushr 16) and 0xFF
                sumG += (c ushr 8) and 0xFF
                sumB += c and 0xFF
            }
            val n = pixels.size.toFloat()
            val mr = sumR / n
            val mg = sumG / n
            val mb = sumB / n
            val gray = (mr + mg + mb) / 3f
            if (mr < 1f || mg < 1f || mb < 1f) return pixels
            val gr = Math.sqrt((gray / mr).toDouble()).toFloat().coerceIn(GW_MIN_GAIN, GW_MAX_GAIN)
            val gg = Math.sqrt((gray / mg).toDouble()).toFloat().coerceIn(GW_MIN_GAIN, GW_MAX_GAIN)
            val gb = Math.sqrt((gray / mb).toDouble()).toFloat().coerceIn(GW_MIN_GAIN, GW_MAX_GAIN)
            val out = IntArray(pixels.size)
            for (i in pixels.indices) {
                val c = pixels[i]
                val r = (((c ushr 16) and 0xFF) * gr + 0.5f).toInt().coerceIn(0, 255)
                val g = (((c ushr 8) and 0xFF) * gg + 0.5f).toInt().coerceIn(0, 255)
                val b = ((c and 0xFF) * gb + 0.5f).toInt().coerceIn(0, 255)
                out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            return out
        }

        private fun findMoodleCardCandidates(rawPixels: IntArray, w: Int, h: Int): List<MoodleCardDetection> {
            if (w < 24 || h < 24) return emptyList()
            val pixels = normalizeGrayWorld(rawPixels)
            val total = w * h
            val mask = BooleanArray(total)

            for (i in 0 until total) {
                val c = pixels[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val lum = (r + g + b) / 3
                // Moodle quiz card has cool blue-cyan tint (B > R, G >= R) while gray sidebar has B ~= R.
                if (b - r >= 6 && g - r >= 2 && lum in 85..246) {
                    mask[i] = true
                }
            }

            // Simple 1-step morphological dilation to bridge thin text lines inside the blue card.
            val dilated = BooleanArray(total)
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val idx = row + x
                    dilated[idx] = mask[idx] || mask[idx - 1] || mask[idx + 1] || mask[idx - w] || mask[idx + w]
                }
            }

            return findConnectedRegions(
                mask = dilated,
                w = w,
                h = h,
                minAreaFrac = 0.08f,
                minWidthFrac = 0.35f,
                minHeightFrac = 0.14f
            )
        }

        private fun findWhiteCardCandidates(rawPixels: IntArray, w: Int, h: Int): List<MoodleCardDetection> {
            if (w < 24 || h < 24) return emptyList()
            val pixels = normalizeGrayWorld(rawPixels)
            val total = w * h
            val mask = BooleanArray(total)
            for (i in 0 until total) {
                val c = pixels[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val lum = (r + g + b) / 3
                val maxCh = maxOf(r, g, b)
                val minCh = minOf(r, g, b)
                if (lum >= 165 && (maxCh - minCh) <= 38) {
                    mask[i] = true
                }
            }

            return findConnectedRegions(
                mask = mask,
                w = w,
                h = h,
                minAreaFrac = 0.16f,
                minWidthFrac = 0.35f,
                minHeightFrac = 0.20f
            )
        }

        private fun findConnectedRegions(
            mask: BooleanArray,
            w: Int,
            h: Int,
            minAreaFrac: Float,
            minWidthFrac: Float,
            minHeightFrac: Float
        ): List<MoodleCardDetection> {
            val total = w * h
            val visited = BooleanArray(total)
            val queue = IntArray(total)
            val results = mutableListOf<MoodleCardDetection>()

            for (start in 0 until total) {
                if (!mask[start] || visited[start]) continue
                var head = 0
                var tail = 0
                queue[tail++] = start
                visited[start] = true

                var minX = start % w
                var maxX = minX
                var minY = start / w
                var maxY = minY
                var count = 0

                while (head < tail) {
                    val curr = queue[head++]
                    count++
                    val cx = curr % w
                    val cy = curr / w
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val left = if (cx > 0) curr - 1 else -1
                    val right = if (cx + 1 < w) curr + 1 else -1
                    val up = if (cy > 0) curr - w else -1
                    val down = if (cy + 1 < h) curr + w else -1
                    if (left >= 0 && mask[left] && !visited[left]) { visited[left] = true; queue[tail++] = left }
                    if (right >= 0 && mask[right] && !visited[right]) { visited[right] = true; queue[tail++] = right }
                    if (up >= 0 && mask[up] && !visited[up]) { visited[up] = true; queue[tail++] = up }
                    if (down >= 0 && mask[down] && !visited[down]) { visited[down] = true; queue[tail++] = down }
                }

                val bw = (maxX - minX + 1).toFloat() / w
                val bh = (maxY - minY + 1).toFloat() / h
                val areaFrac = count.toFloat() / total.toFloat()
                if (areaFrac >= minAreaFrac && bw >= minWidthFrac && bh >= minHeightFrac) {
                    val l = (minX.toFloat() / w - CARD_OUTWARD_PAD_X).coerceIn(MIN_COORD, MAX_COORD)
                    val t = (minY.toFloat() / h - CARD_OUTWARD_PAD_Y).coerceIn(MIN_COORD, MAX_COORD)
                    val r = ((maxX + 1).toFloat() / w + CARD_OUTWARD_PAD_X).coerceIn(MIN_COORD, MAX_COORD)
                    val b = ((maxY + 1).toFloat() / h + CARD_OUTWARD_PAD_Y).coerceIn(MIN_COORD, MAX_COORD)
                    results.add(
                        MoodleCardDetection(
                            quad = CropQuad(
                                topLeft = PointF2(l, t),
                                topRight = PointF2(r, t),
                                bottomRight = PointF2(r, b),
                                bottomLeft = PointF2(l, b)
                            ),
                            areaFraction = areaFrac
                        )
                    )
                }
            }
            return results
        }

        private fun unionQuads(quads: List<CropQuad>): CropQuad? {
            if (quads.isEmpty()) return null
            val left = quads.minOf { minOf(it.topLeft.x, it.bottomLeft.x) }.coerceIn(MIN_COORD, MAX_COORD)
            val top = quads.minOf { minOf(it.topLeft.y, it.topRight.y) }.coerceIn(MIN_COORD, MAX_COORD)
            val right = quads.maxOf { maxOf(it.topRight.x, it.bottomRight.x) }.coerceIn(MIN_COORD, MAX_COORD)
            val bottom = quads.maxOf { maxOf(it.bottomLeft.y, it.bottomRight.y) }.coerceIn(MIN_COORD, MAX_COORD)
            if (right - left < MIN_SPAN || bottom - top < MIN_SPAN) return null
            return CropQuad(
                topLeft = PointF2(left, top),
                topRight = PointF2(right, top),
                bottomRight = PointF2(right, bottom),
                bottomLeft = PointF2(left, bottom)
            )
        }
    }
}
