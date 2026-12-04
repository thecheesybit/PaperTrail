package com.resyst.qscan.data.pdf

import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RelightFilter
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfQuestionOrderTest {

    private fun page(capture: Int, moodle: Int?) = QuestionPage(
        id = "p$capture", projectId = "x", questionNumber = capture, rawImagePath = "", enhancedImagePath = null,
        diagramCropPath = null, cropQuad = CropQuad.NONE, relightFilter = RelightFilter.ORIGINAL,
        mode = ProcessingMode.TEXT_EXTRACTED, extractedQuestion = "q", extractedOptions = emptyList(),
        meanConfidence = 1f, minConfidence = 1f, decisionReason = "", compressedSizeBytes = 0, createdAtMs = 0,
        sourceQuestionNumber = moodle
    )

    @Test
    fun `orders by Moodle number and keeps unnumbered pages where they were captured`() {
        val ordered = PdfQuestionOrder.order(
            listOf(page(1, 2), page(2, 1), page(3, 3), page(4, null), page(5, 5), page(6, 4))
        )
        assertEquals(listOf("p2", "p1", "p3", "p4", "p6", "p5"), ordered.map { it.page.id })
        assertEquals("Question 1", ordered[0].label)
        assertEquals("Question (number not visible)", ordered[3].label)
    }

    @Test
    fun `without any Moodle numbers capture order and 1-based numbering are kept`() {
        val ordered = PdfQuestionOrder.order(listOf(page(2, null), page(1, null)))
        assertEquals(listOf("p1", "p2"), ordered.map { it.page.id })
        assertEquals(listOf("Question 1", "Question 2"), ordered.map { it.label })
    }

    @Test
    fun `options print with Moodle style labels`() {
        assertEquals("a. Claroline", PdfQuestionOrder.displayOption("A) Claroline", QuestionType.SINGLE_CHOICE))
        assertEquals("3. Mother Tongue", PdfQuestionOrder.displayOption("3) Mother Tongue", QuestionType.SINGLE_CHOICE))
        assertEquals("True", PdfQuestionOrder.displayOption("A) True", QuestionType.TRUE_FALSE))
    }
}
