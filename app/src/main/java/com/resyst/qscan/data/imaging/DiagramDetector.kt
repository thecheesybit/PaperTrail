package com.resyst.qscan.data.imaging

import android.graphics.Bitmap
import com.resyst.qscan.domain.model.RectBox
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Heuristic interior diagram detector using OCR-region masking and coarse Sobel edge density.
 */
class DiagramDetector {

    /**
     * Locates the largest non-text interior diagram in [bitmap], ignoring [ocrBoxes] (padded ~1.2% of width)
     * and the outer 4% border strip. Returns a padded [RectBox] in [bitmap] pixel coordinates or null.
     */
    fun detectInteriorDiagram(bitmap: Bitmap, ocrBoxes: List<RectBox>): RectBox? {
        val fullW = bitmap.width
        val fullH = bitmap.height
        if (fullW < MIN_DIAGRAM_WIDTH || fullH < MIN_DIAGRAM_HEIGHT) return null

        val maxDim = maxOf(fullW, fullH)
        val scale = if (maxDim > TARGET_MAX_DIM) TARGET_MAX_DIM.toFloat() / maxDim else 1f
        val sw = (fullW * scale).toInt().coerceAtLeast(16)
        val sh = (fullH * scale).toInt().coerceAtLeast(16)

        val scaled = if (sw != fullW || sh != fullH) {
            Bitmap.createScaledBitmap(bitmap, sw, sh, true)
        } else {
            bitmap
        }

        val (lum, chroma) = try {
            extractLumAndChroma(scaled, sw, sh)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }

        val masked = buildMask(sw, sh, scale, ocrBoxes)
        val edgeLum = boxBlur3(lum, sw, sh)
        val gridW = sw / BLOCK_SIZE
        val gridH = sh / BLOCK_SIZE
        if (gridW < 2 || gridH < 2) return null

        val highEdgeGrid = computeHighEdgeGrid(edgeLum, masked, sw, sh, gridW, gridH)
        val pageArea = fullW.toLong() * fullH.toLong()

        return findLargestDiagramBox(highEdgeGrid, lum, chroma, masked, sw, sh, gridW, gridH, scale, fullW, fullH, pageArea)
    }

    /**
     * Returns the index of the block whose line vertical extent overlaps [diagram] the most, or -1 when
     * none overlap. [blockLineBoxes] holds each block's OCR line boxes (same coordinate space as [diagram]).
     */
    fun ownerBlockIndex(blockLineBoxes: List<List<RectBox>>, diagram: RectBox): Int {
        var bestIdx = -1
        var bestOverlap = 0
        blockLineBoxes.forEachIndexed { idx, boxes ->
            if (boxes.isEmpty()) return@forEachIndexed
            val top = boxes.minOf { it.top }
            val bottom = boxes.maxOf { it.bottom }
            val overlap = minOf(bottom, diagram.bottom) - maxOf(top, diagram.top)
            if (overlap > bestOverlap) {
                bestOverlap = overlap
                bestIdx = idx
            }
        }
        return bestIdx
    }

    /** 3x3 box blur to suppress screen moire before Sobel. */
    private fun boxBlur3(lum: IntArray, w: Int, h: Int): IntArray {
        val out = lum.copyOf()
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                out[i] = (lum[i - w - 1] + lum[i - w] + lum[i - w + 1] +
                    lum[i - 1] + lum[i] + lum[i + 1] +
                    lum[i + w - 1] + lum[i + w] + lum[i + w + 1]) / 9
            }
        }
        return out
    }

    /**
     * Crops [box] safely from [bitmap], compresses as JPEG under [maxBytes], writes to [outFile],
     * and returns the resulting file size in bytes.
     */
    fun saveCroppedDiagram(
        bitmap: Bitmap,
        box: RectBox,
        outFile: File,
        maxBytes: Long = 140_000L
    ): Long {
        val left = box.left.coerceIn(0, bitmap.width - 1)
        val top = box.top.coerceIn(0, bitmap.height - 1)
        val right = box.right.coerceIn(left + 1, bitmap.width)
        val bottom = box.bottom.coerceIn(top + 1, bitmap.height)

        val cropped = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        val bytes = try {
            val baos = ByteArrayOutputStream()
            var quality = 80
            while (true) {
                baos.reset()
                cropped.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                if (baos.size() <= maxBytes || quality <= 48) {
                    break
                }
                quality = (quality - 8).coerceAtLeast(48)
            }
            baos.toByteArray()
        } finally {
            if (cropped !== bitmap && !cropped.isRecycled) cropped.recycle()
        }

        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { stream ->
            stream.write(bytes)
            stream.flush()
        }
        return bytes.size.toLong()
    }

    private fun extractLumAndChroma(bitmap: Bitmap, w: Int, h: Int): Pair<IntArray, IntArray> {
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val lum = IntArray(w * h)
        val chroma = IntArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            lum[i] = (30 * r + 59 * g + 11 * b) / 100
            chroma[i] = maxOf(r, g, b) - minOf(r, g, b)
        }
        return lum to chroma
    }

    private fun buildMask(sw: Int, sh: Int, scale: Float, ocrBoxes: List<RectBox>): BooleanArray {
        val masked = BooleanArray(sw * sh)
        val borderX = (sw * BORDER_STRIP_FRACTION).toInt()
        val borderY = (sh * BORDER_STRIP_FRACTION).toInt()

        for (y in 0 until sh) {
            val isBorderY = y < borderY || y >= sh - borderY
            val rowOffset = y * sw
            for (x in 0 until sw) {
                if (isBorderY || x < borderX || x >= sw - borderX) {
                    masked[rowOffset + x] = true
                }
            }
        }

        // Pad scales with image size (~1.2% of proxy width) plus half a block of dilation, so total
        // outward growth is about one block regardless of capture resolution.
        val pad = (sw * OCR_PAD_WIDTH_FRACTION).toInt().coerceAtLeast(2) + BLOCK_SIZE / 2
        for (box in ocrBoxes) {
            val l = ((box.left * scale).toInt() - pad).coerceIn(0, sw - 1)
            val t = ((box.top * scale).toInt() - pad).coerceIn(0, sh - 1)
            val r = ((box.right * scale).toInt() + pad).coerceIn(0, sw - 1)
            val b = ((box.bottom * scale).toInt() + pad).coerceIn(0, sh - 1)
            for (y in t..b) {
                val rowOffset = y * sw
                for (x in l..r) {
                    masked[rowOffset + x] = true
                }
            }
        }
        return masked
    }

    private fun computeHighEdgeGrid(
        lum: IntArray,
        masked: BooleanArray,
        sw: Int,
        sh: Int,
        gridW: Int,
        gridH: Int
    ): BooleanArray {
        val grid = BooleanArray(gridW * gridH)
        for (gy in 0 until gridH) {
            val yStart = (gy * BLOCK_SIZE).coerceAtLeast(1)
            val yEnd = ((gy + 1) * BLOCK_SIZE - 1).coerceAtMost(sh - 2)
            for (gx in 0 until gridW) {
                val xStart = (gx * BLOCK_SIZE).coerceAtLeast(1)
                val xEnd = ((gx + 1) * BLOCK_SIZE - 1).coerceAtMost(sw - 2)

                var maskedCount = 0
                var edgeCount = 0
                var total = 0

                for (y in yStart..yEnd) {
                    val row = y * sw
                    for (x in xStart..xEnd) {
                        total++
                        val idx = row + x
                        if (masked[idx]) {
                            maskedCount++
                            continue
                        }
                        val sx = -lum[idx - sw - 1] + lum[idx - sw + 1] -
                            2 * lum[idx - 1] + 2 * lum[idx + 1] -
                            lum[idx + sw - 1] + lum[idx + sw + 1]
                        val sy = -lum[idx - sw - 1] - 2 * lum[idx - sw] - lum[idx - sw + 1] +
                            lum[idx + sw - 1] + 2 * lum[idx + sw] + lum[idx + sw + 1]
                        if (abs(sx) + abs(sy) > SOBEL_THRESHOLD) {
                            edgeCount++
                        }
                    }
                }

                if (total > 0 && maskedCount * 2 <= total && edgeCount >= MIN_EDGE_PIXELS_PER_BLOCK) {
                    grid[gy * gridW + gx] = true
                }
            }
        }
        return grid
    }

    private fun findLargestDiagramBox(
        grid: BooleanArray,
        lum: IntArray,
        chroma: IntArray,
        masked: BooleanArray,
        sw: Int,
        sh: Int,
        gridW: Int,
        gridH: Int,
        scale: Float,
        fullW: Int,
        fullH: Int,
        pageArea: Long
    ): RectBox? {
        val visited = BooleanArray(grid.size)
        val queue = IntArray(grid.size)
        var bestBox: RectBox? = null
        var bestArea = 0L

        for (startIdx in grid.indices) {
            if (!grid[startIdx] || visited[startIdx]) continue

            var head = 0
            var tail = 0
            queue[tail++] = startIdx
            visited[startIdx] = true

            var minGx = startIdx % gridW
            var maxGx = minGx
            var minGy = startIdx / gridW
            var maxGy = minGy
            var activeBlocks = 0

            while (head < tail) {
                val curr = queue[head++]
                activeBlocks++
                val cx = curr % gridW
                val cy = curr / gridW
                if (cx < minGx) minGx = cx
                if (cx > maxGx) maxGx = cx
                if (cy < minGy) minGy = cy
                if (cy > maxGy) maxGy = cy

                val neighbors = intArrayOf(
                    if (cx > 0) curr - 1 else -1,
                    if (cx + 1 < gridW) curr + 1 else -1,
                    if (cy > 0) curr - gridW else -1,
                    if (cy + 1 < gridH) curr + gridW else -1
                )
                for (nIdx in neighbors) {
                    if (nIdx >= 0 && grid[nIdx] && !visited[nIdx]) {
                        visited[nIdx] = true
                        queue[tail++] = nIdx
                    }
                }
            }

            val boxGridCells = (maxGx - minGx + 1) * (maxGy - minGy + 1)
            val fillRatio = activeBlocks.toFloat() / boxGridCells.coerceAtLeast(1)
            if (fillRatio < MIN_FILL_RATIO) continue

            // Reject hollow UI rectangles (empty <input> boxes, Check buttons, card seams) that
            // have strong border outlines but almost no active interior texture inside the inner 68%.
            val spanGx = maxGx - minGx + 1
            val spanGy = maxGy - minGy + 1
            if (spanGx >= 5 && spanGy >= 5) {
                val insetX = (spanGx * 0.16f).toInt().coerceAtLeast(1)
                val insetY = (spanGy * 0.16f).toInt().coerceAtLeast(1)
                var innerTotal = 0
                var innerActive = 0
                for (gy in (minGy + insetY)..(maxGy - insetY)) {
                    for (gx in (minGx + insetX)..(maxGx - insetX)) {
                        innerTotal++
                        if (grid[gy * gridW + gx]) innerActive++
                    }
                }
                if (innerTotal > 0 && innerActive.toFloat() / innerTotal < MIN_INTERIOR_FILL_RATIO) {
                    continue
                }
            }

            val fullLeft = (minGx * BLOCK_SIZE / scale).toInt()
            val fullTop = (minGy * BLOCK_SIZE / scale).toInt()
            val fullRight = (((maxGx + 1) * BLOCK_SIZE) / scale).toInt().coerceAtMost(fullW)
            val fullBottom = (((maxGy + 1) * BLOCK_SIZE) / scale).toInt().coerceAtMost(fullH)

            val boxW = fullRight - fullLeft
            val boxH = fullBottom - fullTop
            if (boxW < MIN_DIAGRAM_WIDTH || boxH < MIN_DIAGRAM_HEIGHT) continue

            val aspect = maxOf(boxW.toFloat() / boxH, boxH.toFloat() / boxW)
            if (aspect >= MAX_ASPECT_RATIO) continue

            val area = boxW.toLong() * boxH.toLong()
            if (area < (pageArea * MIN_AREA_RATIO).toLong() || area > (pageArea * MAX_AREA_RATIO).toLong()) continue

            if (!hasRealContrastContent(lum, chroma, masked, sw, sh, minGx, maxGx, minGy, maxGy)) continue

            if (area > bestArea) {
                bestArea = area
                bestBox = RectBox(
                    left = (fullLeft - OUTPUT_PADDING_PX).coerceAtLeast(0),
                    top = (fullTop - OUTPUT_PADDING_PX).coerceAtLeast(0),
                    right = (fullRight + OUTPUT_PADDING_PX).coerceAtMost(fullW),
                    bottom = (fullBottom + OUTPUT_PADDING_PX).coerceAtMost(fullH)
                )
            }
        }

        return bestBox
    }

    /**
     * Rejects blank LCD moiré and monitor glare patches: real diagrams/photos contain either
     * sharp dark foreground strokes (`mean - lum >= 54` or `lum <= 95`) or saturated colors
     * (`chroma >= 48`), whereas empty cyan/white backgrounds only vary gradually.
     */
    private fun hasRealContrastContent(
        lum: IntArray,
        chroma: IntArray,
        masked: BooleanArray,
        sw: Int,
        sh: Int,
        minGx: Int,
        maxGx: Int,
        minGy: Int,
        maxGy: Int
    ): Boolean {
        val x0 = (minGx * BLOCK_SIZE).coerceIn(0, sw - 1)
        val x1 = (((maxGx + 1) * BLOCK_SIZE) - 1).coerceIn(x0, sw - 1)
        val y0 = (minGy * BLOCK_SIZE).coerceIn(0, sh - 1)
        val y1 = (((maxGy + 1) * BLOCK_SIZE) - 1).coerceIn(y0, sh - 1)

        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in y0..y1 step 2) {
            val row = y * sw
            for (x in x0..x1 step 2) {
                val idx = row + x
                if (masked[idx]) continue
                val v = lum[idx].toDouble()
                sum += v
                sumSq += v * v
                count++
            }
        }
        if (count < 20) return false
        val mean = sum / count
        val variance = (sumSq / count) - (mean * mean)
        if (variance < MIN_LUM_VARIANCE) return false

        var contrastCount = 0
        var foregroundCount = 0
        for (y in y0..y1 step 2) {
            val row = y * sw
            for (x in x0..x1 step 2) {
                val idx = row + x
                if (masked[idx]) continue
                val l = lum[idx]
                if (abs(l - mean) >= CONTRAST_DEV_THRESHOLD) {
                    contrastCount++
                }
                if (l <= DARK_INK_MAX_LUM || (mean - l) >= FOREGROUND_DARK_DROP || chroma[idx] >= RICH_CHROMA_MIN) {
                    foregroundCount++
                }
            }
        }
        val contrastRatio = contrastCount.toFloat() / count.toFloat()
        val foregroundRatio = foregroundCount.toFloat() / count.toFloat()
        return contrastRatio >= MIN_CONTRAST_PIXEL_RATIO && foregroundRatio >= MIN_FOREGROUND_RATIO
    }

    companion object {
        private const val TARGET_MAX_DIM = 360
        private const val BLOCK_SIZE = 8
        private const val BORDER_STRIP_FRACTION = 0.04f
        private const val OCR_PAD_WIDTH_FRACTION = 0.012f
        private const val SOBEL_THRESHOLD = 110
        private const val MIN_EDGE_PIXELS_PER_BLOCK = 10
        private const val MIN_FILL_RATIO = 0.24f
        private const val MIN_INTERIOR_FILL_RATIO = 0.18f
        private const val MIN_LUM_VARIANCE = 240.0
        private const val CONTRAST_DEV_THRESHOLD = 36.0
        private const val MIN_CONTRAST_PIXEL_RATIO = 0.035f
        private const val DARK_INK_MAX_LUM = 95
        private const val FOREGROUND_DARK_DROP = 54.0
        private const val RICH_CHROMA_MIN = 48
        private const val MIN_FOREGROUND_RATIO = 0.02f
        private const val MIN_DIAGRAM_WIDTH = 120
        private const val MIN_DIAGRAM_HEIGHT = 100
        private const val MIN_AREA_RATIO = 0.03
        private const val MAX_AREA_RATIO = 0.65
        private const val MAX_ASPECT_RATIO = 3.2f
        private const val OUTPUT_PADDING_PX = 12
    }
}
