package com.resyst.qscan.data.ocr.correction

import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.OcrResult
import com.resyst.qscan.domain.model.OcrWord
import com.resyst.qscan.domain.model.RectBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrPostCorrectorTest {

    private val dictionary = CorrectionDictionary.of(
        counts = mapOf(
            "the" to 23_000_000_000L,
            "what" to 1_200_000_000L,
            "is" to 4_700_000_000L,
            "to" to 12_000_000_000L,
            "this" to 3_200_000_000L,
            "be" to 2_500_000_000L,
            "must" to 250_000_000L,
            "one" to 990_000_000L,
            "answer" to 120_000_000L,
            "question" to 130_000_000L,
            "questions" to 156_000_000L,
            "correct" to 44_000_000L,
            "connect" to 45_000_000L,
            "classified" to 22_000_000L,
            "classifieds" to 38_000_000L,
            "word" to 98_000_000L,
            "world" to 430_000_000L,
            "time" to 900_000_000L,
            "left" to 170_000_000L,
            "array" to 15_000_000L,
            "list" to 140_000_000L
        ),
        bigrams = mapOf(
            "the correct" to 565_455_552,
            "correct answer" to 12_000_000
        )
    )

    private val corrector = OcrPostCorrector(dictionary)

    private fun line(text: String, conf: Float = 0.72f, words: List<OcrWord> = emptyList()) =
        OcrLineResult(text = text, confidence = conf, box = RectBox(0, 0, 500, 30), words = words)

    @Test
    fun `fixes real OCR typos using confusion weights and bigram context`() {
        val result = corrector.correct(
            OcrResult(
                lines = listOf(
                    line("What is the coect answer to this queslion?"),
                    line("The classificd wNord must be one.")
                ),
                fullText = ""
            )
        )
        assertEquals("What is the correct answer to this question?", result.ocrResult.lines[0].text)
        assertEquals("The classified word must be one.", result.ocrResult.lines[1].text)
        assertEquals(
            listOf("correct", "question", "classified", "word"),
            result.corrections.map { it.corrected }
        )
    }

    @Test
    fun `normalizes leading double caps like MUst and fixes onel`() {
        val result = corrector.correct(
            OcrResult(
                lines = listOf(line("MUst be this onel to answer the question")),
                fullText = ""
            )
        )
        assertEquals("Must be this one to answer the question", result.ocrResult.lines[0].text)
        assertEquals(listOf("Must", "one"), result.corrections.map { it.corrected })
    }

    @Test
    fun `option rows and short lines are never corrected`() {
        val result = corrector.correct(
            OcrResult(
                lines = listOf(line("Ob. MUst be this onel"), line("MUst be this onel"), line("Oa. Communicare")),
                fullText = ""
            )
        )
        assertEquals("Ob. MUst be this onel", result.ocrResult.lines[0].text)
        assertEquals("MUst be this onel", result.ocrResult.lines[1].text)
        assertEquals("Oa. Communicare", result.ocrResult.lines[2].text)
        assertTrue(result.corrections.isEmpty())
    }

    @Test
    fun `merges kerned digit groups when box gap is small`() {
        val w1 = OcrWord("11", 0.90f, RectBox(100, 10, 120, 40))
        val w2 = OcrWord("4", 0.90f, RectBox(122, 10, 132, 40))
        val result = corrector.correct(
            OcrResult(
                lines = listOf(line("Transaction ID 11 4", conf = 0.90f, words = listOf(w1, w2))),
                fullText = ""
            )
        )
        assertEquals("Transaction ID 114", result.ocrResult.lines[0].text)
    }

    @Test
    fun `preserves numbers formulas acronyms camelCase and repeated document vocabulary`() {
        val result = corrector.correct(
            OcrResult(
                lines = listOf(
                    line("CPU MSE RMSE y=mx+b 3.14 Communicare arrayList", conf = 0.95f),
                    line("Origin is Communicare", conf = 0.95f)
                ),
                fullText = ""
            )
        )
        assertEquals("CPU MSE RMSE y=mx+b 3.14 Communicare arrayList", result.ocrResult.lines[0].text)
        assertEquals("Origin is Communicare", result.ocrResult.lines[1].text)
        assertTrue(result.corrections.isEmpty())
    }
}
