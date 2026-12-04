package com.resyst.qscan.domain.classifier

import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RectBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regressions from real laptop photos of the CET mock end-semester quiz (Dec 2026). */
class AnswerKeyCaptureFixesTest {

    private fun rows(vararg texts: String): List<OcrLineResult> = texts.mapIndexed { i, t ->
        OcrLineResult(text = t, confidence = 0.9f, box = RectBox(100, 100 + i * 60, 900, 135 + i * 60))
    }

    @Test
    fun `standalone Hide button never leaks into the stem`() {
        val parsed = QuestionParser.parseSpatialBlocks(
            rows("Hide", "Q1. The origin of the word communication is", "Select one:",
                "O1. Compute", "O 2. Computer", "O3. Communicare", "O 4. Communicate")
        ).single()
        assertFalse(parsed.questionText.startsWith("Hide"))
        assertEquals(
            listOf("1) Compute", "2) Computer", "3) Communicare", "4) Communicate"),
            parsed.options
        )
        assertTrue(QuizChrome.isTimerToggleButton("Hde"))
        assertFalse(QuizChrome.isTimerToggleButton("Side"))
    }

    @Test
    fun `debris between Select one and first option is dropped and the blank is restored`() {
        val parsed = QuestionParser.parseSpatialBlocks(
            rows("Q1. The origin of the word communication is", "Select one:", "of",
                "O1. Compute", "O 2. Computer", "O3. Communicare", "O 4. Communicate")
        ).single()
        assertEquals("Q1. The origin of the word communication is ______", parsed.questionText)
        assertEquals(4, parsed.options.size)
    }

    @Test
    fun `question ending in a full stop or question mark gets no blank`() {
        val parsed = QuestionParser.parse(
            listOf("Q2. Types of words used for verbal communication?", "O1. Acronyms", "O2. Jargons")
        )
        assertEquals("Q2. Types of words used for verbal communication?", parsed.questionText)
    }

    @Test
    fun `radio letter options without a dot are parsed in sequence`() {
        val parsed = QuestionParser.parse(
            listOf(
                "What is a computer network?",
                "Oa The physical casing that protects a computer's internal components",
                "Ob A type of software used to create documents and presentations",
                "Oc. A device used to display information on a computer screen",
                "0d. A collection of interconnected computers and devices"
            )
        )
        assertEquals("What is a computer network?", parsed.questionText)
        assertEquals(4, parsed.options.size)
        assertTrue(parsed.options[0].startsWith("A) The physical casing"))
        assertTrue(parsed.options[1].startsWith("B) A type of software"))
    }

    @Test
    fun `a stem line starting with Of is not mistaken for option F`() {
        val parsed = QuestionParser.parse(
            listOf("Of the following, which is a protocol?", "a. HTTP", "b. HTML")
        )
        assertEquals("Of the following, which is a protocol?", parsed.questionText)
        assertEquals(listOf("A) HTTP", "B) HTML"), parsed.options)
    }

    @Test
    fun `unreadable formula symbols and identical options ask for the photo`() {
        val formula = QuestionParser.ParseResult(
            questionText = "Question text (Sin 2)/(Cos ?)",
            options = listOf("A) Option C", "B) Option B", "C) Option A", "D) Option D"),
            hasInteractiveDropdowns = false,
            questionType = QuestionType.SINGLE_CHOICE
        )
        assertTrue(ConfidenceClassifier.sourceImageReason(formula) != null)

        val merged = formula.copy(
            questionText = "The origin of the word communication is ______",
            options = listOf("1) Compute", "2) Computer", "3) Communicate", "4) Communicate")
        )
        assertTrue(ConfidenceClassifier.sourceImageReason(merged) != null)

        val clean = merged.copy(options = listOf("1) Compute", "2) Computer", "3) Communicare", "4) Communicate"))
        assertNull(ConfidenceClassifier.sourceImageReason(clean))
    }

    @Test
    fun `confident formula question becomes hybrid with the photo attached`() {
        val result = ConfidenceClassifier.classifyBlocks(
            com.resyst.qscan.domain.model.OcrResult(
                lines = rows("Question text (Sin 2)/(Cos ?)", "Oa. Option C", "Ob. Option B", "Oc. Option A", "Od. Option D"),
                fullText = ""
            ),
            imageWidth = 1000
        ).single()
        assertEquals(ProcessingMode.HYBRID_DIAGRAM, result.mode)
        assertTrue(result.attachFullImage)
        assertEquals(4, result.options.size)
    }

    @Test
    fun `crop that lost the stem or first options asks for the full photo`() {
        val base = QuestionParser.ParseResult(
            questionText = "A blockchain is a decentralized, distributed, digital ledger",
            options = listOf("B) More than one of the above"),
            hasInteractiveDropdowns = false,
            questionType = QuestionType.UNKNOWN
        )
        assertTrue(ConfidenceClassifier.cropLooksCutOff(base) != null)
        assertTrue(
            ConfidenceClassifier.cropLooksCutOff(
                base.copy(options = listOf("B) More than one", "C) A digital database"), questionType = QuestionType.SINGLE_CHOICE)
            ) != null
        )
        assertNull(
            ConfidenceClassifier.cropLooksCutOff(
                base.copy(options = listOf("A) One", "B) Two"), questionType = QuestionType.SINGLE_CHOICE)
            )
        )
        assertNull(ConfidenceClassifier.cropLooksCutOff(base.copy(options = emptyList(), questionType = QuestionType.SHORT_ANSWER)))
    }

    @Test
    fun `fragments of one broken question collapse into a single full-photo page`() {
        val lines = listOf(
            OcrLineResult("A blockchain is a decentralized. distributed, digital ledger consisting of", 0.8f, RectBox(100, 100, 900, 130)),
            OcrLineResult("records called blocks", 0.8f, RectBox(100, 140, 500, 170)),
            OcrLineResult("Ob. More than one of the above", 0.8f, RectBox(60, 220, 700, 250)),
            OcrLineResult("A blockchain is a digital database consisting of records called class.", 0.8f, RectBox(100, 330, 900, 360)),
            OcrLineResult("Od.", 0.8f, RectBox(60, 430, 120, 460)),
            OcrLineResult("A blockchain is a centralized digital ledger consisting of records called", 0.8f, RectBox(100, 440, 900, 470)),
            OcrLineResult("blocks.", 0.8f, RectBox(100, 480, 200, 510))
        )
        val results = ConfidenceClassifier.classifyBlocks(
            com.resyst.qscan.domain.model.OcrResult(lines, ""),
            imageWidth = 1000
        )
        assertEquals(1, results.size)
        assertTrue(results.single().attachFullPhoto)
    }

    @Test
    fun `timer variants, debris before Q labels and OCR of the Q label are cleaned`() {
        assertEquals(
            "Q4. Which of the following shows a positive facial expression?",
            QuestionParser.parse(listOf("Time left 1:5530 Hde", ": Q4. Which of the following shows a positive facial expression?", "O1. Frowning", "O 2. Smiling")).questionText
        )
        assertEquals(
            "Q3. The first language which we learn or speak as a child",
            QuestionParser.parse(listOf("Time left 1:55.36 Hide Q3. The first language which we learn or speak as a child", "O1. Dialect", "O 2. Vernacular")).questionText
        )
        assertEquals(
            "Q6. What is a sentence?",
            QuestionParser.parse(listOf("i Q6. What is a sentence?", "O1. Expressions", "O 2. Gestures")).questionText
        )
        assertTrue(
            QuestionParser.parse(listOf("QI0. Using abbreviations leads to which barrier", "O1. Cultural", "O2. Physical"))
                .questionText.startsWith("Q10. Using")
        )
    }

    @Test
    fun `Ol is option 1 and a wide of under the stem is the blank`() {
        val parsed = QuestionParser.parseSpatialBlocks(
            listOf(
                OcrLineResult("Q3. The first language which we learn or speak as a child", 0.9f, RectBox(100, 100, 700, 125)),
                OcrLineResult("of", 0.5f, RectBox(705, 105, 790, 125)),
                OcrLineResult("Select one:", 0.9f, RectBox(100, 160, 220, 180)),
                OcrLineResult("Ol. Dialect", 0.9f, RectBox(105, 220, 260, 240)),
                OcrLineResult("O 2. Vernacular", 0.9f, RectBox(105, 250, 290, 270)),
                OcrLineResult("O 3. Mother Tongue", 0.9f, RectBox(105, 280, 320, 300)),
                OcrLineResult("O 4. Jargon", 0.9f, RectBox(105, 310, 260, 330))
            ),
            imageWidth = 1000
        ).single()
        assertEquals("Q3. The first language which we learn or speak as a child ______", parsed.questionText)
        assertEquals(listOf("1) Dialect", "2) Vernacular", "3) Mother Tongue", "4) Jargon"), parsed.options)
    }

    @Test
    fun `sidebar text glued onto a line is removed`() {
        assertEquals("type of communication barrier", QuestionParser.cleanOcrLineText("type of communication barrier Not yet answered"))
        assertEquals("O1. Language/ Linguistic", QuestionParser.cleanOcrLineText("O1. Language/ Linguistic P Fog"))
    }
}
