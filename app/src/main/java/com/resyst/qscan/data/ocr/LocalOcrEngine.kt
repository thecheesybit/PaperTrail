package com.resyst.qscan.data.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.OcrResult
import com.resyst.qscan.domain.model.RectBox
import kotlinx.coroutines.tasks.await

/**
 * Bundled 100% offline ML Kit Latin text recognizer.
 */
class LocalOcrEngine {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /**
     * Recognizes text lines and per-line confidences from [bitmap] completely offline.
     */
    suspend fun recognize(bitmap: Bitmap): OcrResult {
        val image = InputImage.fromBitmap(bitmap, 0)
        val visionText = recognizer.process(image).await()
        val lines = visionText.textBlocks
            .flatMap { it.lines }
            .map { line ->
                val b = line.boundingBox ?: Rect()
                val elemConfs = line.elements.mapNotNull { it.confidence }
                val lineConf = line.confidence ?: if (elemConfs.isNotEmpty()) elemConfs.average().toFloat() else 0f
                OcrLineResult(
                    text = line.text,
                    confidence = lineConf,
                    box = RectBox(b.left, b.top, b.right, b.bottom)
                )
            }
        return OcrResult(lines = sortReadingOrder(lines), fullText = visionText.text)
    }

    /** Releases the underlying ML Kit recognizer; the engine must not be used afterwards. */
    fun close() {
        recognizer.close()
    }

    /**
     * Sorts lines into reading order: rows grouped by top edge within half the median line height,
     * then left-to-right inside each row.
     */
    private fun sortReadingOrder(lines: List<OcrLineResult>): List<OcrLineResult> {
        if (lines.size < 2) return lines
        val heights = lines.map { (it.box.bottom - it.box.top).coerceAtLeast(1) }.sorted()
        val tolerance = (heights[heights.size / 2] / 2).coerceAtLeast(1)
        val byTop = lines.sortedBy { it.box.top }
        val result = ArrayList<OcrLineResult>(lines.size)
        var row = ArrayList<OcrLineResult>()
        var rowTop = byTop.first().box.top
        for (line in byTop) {
            if (line.box.top - rowTop > tolerance) {
                result.addAll(row.sortedBy { it.box.left })
                row = ArrayList()
                rowTop = line.box.top
            }
            row.add(line)
        }
        result.addAll(row.sortedBy { it.box.left })
        return result
    }
}
