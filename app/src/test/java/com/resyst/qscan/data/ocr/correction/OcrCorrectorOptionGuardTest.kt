package com.resyst.qscan.data.ocr.correction

import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.OcrResult
import com.resyst.qscan.domain.model.RectBox
import org.junit.Assert.assertEquals
import org.junit.Test

class OcrCorrectorOptionGuardTest {

    private val corrector = OcrPostCorrector(
        CorrectionDictionary.of(
            counts = mapOf(
                "communicate" to 60_000_000L,
                "compute" to 40_000_000L,
                "computer" to 400_000_000L,
                "the" to 23_000_000_000L
            ),
            bigrams = emptyMap()
        )
    )

    private fun line(text: String, top: Int) =
        OcrLineResult(text = text, confidence = 0.72f, box = RectBox(0, top, 500, top + 30))

    @Test
    fun `a correction may not turn one option into a copy of another`() {
        val result = corrector.correct(
            OcrResult(
                lines = listOf(
                    line("O1. Compute", 0),
                    line("O 2. Computer", 40),
                    line("O3. Communicare", 80),
                    line("O 4. Communicate", 120)
                ),
                fullText = ""
            )
        )
        assertEquals("O3. Communicare", result.ocrResult.lines[2].text)
        assertEquals("O 4. Communicate", result.ocrResult.lines[3].text)
        assertEquals(emptyList<String>(), result.corrections.map { it.corrected }.filter { it.equals("Communicate", true) })
    }
}
