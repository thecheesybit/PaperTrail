package com.resyst.qscan.data.pipeline

import android.util.Log
import com.resyst.qscan.data.imaging.ImageEnhancer
import com.resyst.qscan.data.ocr.LocalOcrEngine
import com.resyst.qscan.domain.classifier.MoodlePageLayout
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.PointF2
import com.resyst.qscan.domain.model.RelightFilter
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Reads the whole, uncropped capture once to find the Moodle page landmarks ([MoodlePageLayout]):
 * the question area to crop to, plus each question's real Moodle number and marks.
 */
class PageLayoutProbe(
    private val imageEnhancer: ImageEnhancer,
    private val ocrEngine: LocalOcrEngine
) {
    data class Probe(
        /** Normalized crop around the question area, or null when the landmarks were not found. */
        val quad: CropQuad?,
        val headers: List<MoodlePageLayout.Header>
    )

    suspend fun probe(rawFile: File): Probe = try {
        val processed = imageEnhancer.processToBitmaps(rawFile, CropQuad.NONE, RelightFilter.ORIGINAL)
        try {
            val w = processed.ocrBitmap.width
            val h = processed.ocrBitmap.height
            val ocr = ocrEngine.recognize(processed.ocrBitmap)
            val layout = MoodlePageLayout.analyze(ocr.lines, w, h)
            val headers = layout?.headers ?: MoodlePageLayout.findHeaders(ocr.lines).map { it.first }
            Log.d("QScanLayout", "anchored=${layout != null} headers=${headers.map { it.number }}")
            Probe(
                quad = layout?.region?.let { r ->
                    val l = r.left / w.toFloat()
                    val t = r.top / h.toFloat()
                    val rr = r.right / w.toFloat()
                    val b = r.bottom / h.toFloat()
                    CropQuad(PointF2(l, t), PointF2(rr, t), PointF2(rr, b), PointF2(l, b))
                },
                headers = headers.sortedBy { it.box.top }
            )
        } finally {
            processed.recycle()
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (t: Throwable) {
        Log.w("QScanLayout", "Page layout probe failed; using the colour crop", t)
        Probe(null, emptyList())
    }
}
