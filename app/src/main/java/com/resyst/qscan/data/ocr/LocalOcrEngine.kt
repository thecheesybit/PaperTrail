package com.resyst.qscan.data.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.OcrResult
import com.resyst.qscan.domain.model.OcrWord
import com.resyst.qscan.domain.model.RectBox
import android.util.Log
import com.google.mlkit.vision.text.TextRecognizer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Bundled 100% offline ML Kit Latin text recognizer.
 */
class LocalOcrEngine(
    private val timeoutMs: Long = OCR_TIMEOUT_MS
) {

    @Volatile
    private var recognizer: TextRecognizer = newRecognizer()
    private val recognizerLock = Mutex()

    /**
     * Recognizes text lines and per-line confidences from [bitmap] completely offline.
     *
     * ML Kit occasionally never completes a task. Because pages are processed one at a time,
     * a single stuck call used to freeze every later page in PROCESSING, so each attempt is
     * bounded by [timeoutMs]; on timeout the recognizer is recreated and the call retried once.
     *
     * @throws IOException when recognition times out on every attempt.
     */
    suspend fun recognize(bitmap: Bitmap): OcrResult {
        repeat(MAX_ATTEMPTS) { attempt ->
            val client = recognizer
            val result = withTimeoutOrNull(timeoutMs) { recognizeOnce(client, bitmap) }
            if (result != null) return result
            Log.w(TAG, "ML Kit OCR timed out after ${timeoutMs}ms (attempt ${attempt + 1}); recreating recognizer")
            resetRecognizer(client)
        }
        throw IOException("Text recognition timed out")
    }

    private suspend fun resetRecognizer(stuck: TextRecognizer) {
        recognizerLock.withLock {
            if (recognizer === stuck) {
                recognizer = newRecognizer()
                runCatching { stuck.close() }
            }
        }
    }

    private suspend fun recognizeOnce(client: TextRecognizer, bitmap: Bitmap): OcrResult {
        val image = InputImage.fromBitmap(bitmap, 0)
        val visionText = client.process(image).await()
        val lines = visionText.textBlocks
            .flatMap { it.lines }
            .map { line ->
                val b = line.boundingBox ?: Rect()
                val elemConfs = line.elements.mapNotNull { it.confidence }
                val lineConf = line.confidence ?: if (elemConfs.isNotEmpty()) elemConfs.average().toFloat() else 0f
                val words = line.elements.map { element ->
                    val eb = element.boundingBox ?: Rect()
                    OcrWord(
                        text = element.text,
                        confidence = element.confidence ?: lineConf,
                        box = RectBox(eb.left, eb.top, eb.right, eb.bottom)
                    )
                }
                OcrLineResult(
                    text = line.text,
                    confidence = lineConf,
                    box = RectBox(b.left, b.top, b.right, b.bottom),
                    words = words
                )
            }
        return OcrResult(lines = sortReadingOrder(lines), fullText = visionText.text)
    }

    /** Releases the underlying ML Kit recognizer; the engine must not be used afterwards. */
    fun close() {
        recognizer.close()
    }

    private companion object {
        const val TAG = "LocalOcrEngine"
        const val OCR_TIMEOUT_MS = 20_000L
        const val MAX_ATTEMPTS = 2

        fun newRecognizer(): TextRecognizer =
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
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
