package com.resyst.qscan.domain.classifier

import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.OcrResult
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RectBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for audited QuestionParser / ConfidenceClassifier bugs (one group per finding). */
class ParserRegressionTest {

    private fun line(
        text: String,
        confidence: Float = 0.94f,
        left: Int = 40,
        top: Int = 40,
        right: Int = 400,
        bottom: Int = 80
    ): OcrLineResult = OcrLineResult(text, confidence, RectBox(left, top, right, bottom))

    // 1. Chrome regexes must not delete real content
    @Test
    fun `chrome regexes keep real content that merely starts with chrome words`() {
        assertFalse(QuestionParser.isBoilerplate("Time taken to travel 100 km at 50 km/h is"))
        assertFalse(QuestionParser.isBoilerplate("State whether the statement is true"))
        assertFalse(QuestionParser.isBoilerplate("Started on a journey of a thousand miles"))
        assertFalse(QuestionParser.isBoilerplate("Completed on time, the project saved money"))
        assertFalse(QuestionParser.isBoilerplate("9.81"))
        assertFalse(QuestionParser.isBoilerplate("0.50"))
    }

    @Test
    fun `chrome regexes still drop real Moodle summary rows`() {
        assertTrue(QuestionParser.isBoilerplate("State Finished"))
        assertTrue(QuestionParser.isBoilerplate("State: In progress"))
        assertTrue(QuestionParser.isBoilerplate("Time taken 1 min 30 secs"))
        assertTrue(QuestionParser.isBoilerplate("Started on Monday, 3 June 2024, 9:00 AM"))
        assertTrue(QuestionParser.isBoilerplate("Completed on Monday, 3 June 2024, 9:05 AM"))
    }

    @Test
    fun `numeric answer line and State stem survive parsing`() {
        val parsed = QuestionParser.parse(
            listOf("State whether gravity on Earth in m/s2 is closest to the value", "9.81")
        )
        assertTrue(parsed.questionText.contains("State whether"))
        assertTrue(parsed.questionText.contains("9.81"))
    }

    // 2. Redaction chrome must be narrow
    @Test
    fun `redaction chrome ignores numeric time and State content but keeps real chrome`() {
        assertFalse(QuestionParser.isAssessmentChromeForRedaction("9.81"))
        assertFalse(QuestionParser.isAssessmentChromeForRedaction("12:30"))
        assertFalse(QuestionParser.isAssessmentChromeForRedaction("0.50"))
        assertFalse(QuestionParser.isAssessmentChromeForRedaction("State whether it is true"))
        assertFalse(QuestionParser.isAssessmentChromeForRedaction("Time left to finish the job is 5 min"))
        assertTrue(QuestionParser.isAssessmentChromeForRedaction("Time left 0:12:30"))
        assertTrue(QuestionParser.isAssessmentChromeForRedaction("Quiz navigation"))
        assertTrue(QuestionParser.isAssessmentChromeForRedaction("Finish attempt ..."))
        assertTrue(QuestionParser.isAssessmentChromeForRedaction("Tries remaining: 1"))
        assertTrue(QuestionParser.isAssessmentChromeForRedaction("Marked out of 1.00"))
        assertTrue(QuestionParser.isAssessmentChromeForRedaction("Flag question"))
        assertTrue(QuestionParser.isAssessmentChromeForRedaction("Check"))
        assertTrue(QuestionParser.isAssessmentChromeForRedaction("Not yet answered"))
        assertTrue(QuestionParser.isAssessmentChromeForRedaction("Question 4"))
    }

    // 3. Negative decimals are not options
    @Test
    fun `negative decimal line is not parsed as option`() {
        val parsed = QuestionParser.parse(listOf("What is the answer to the sum?", "-1.5"))
        assertTrue(parsed.options.isEmpty())
        assertTrue(parsed.questionText.contains("-1.5"))
    }

    // 4. Left gutter stripping only removes known chrome
    @Test
    fun `short real lines in the left gutter are preserved`() {
        val lines = listOf(
            line("Which of the following values equals twelve exactly?", left = 300, top = 40, right = 1000, bottom = 75),
            line("Choose the matching numeric value below please", left = 300, top = 90, right = 1000, bottom = 125),
            line("7.5", left = 40, top = 150, right = 90, bottom = 185),
            line("12", left = 40, top = 200, right = 85, bottom = 235)
        )
        val parsed = QuestionParser.parseSpatialBlocks(lines).first()
        assertTrue(parsed.questionText.contains("7.5"))
        assertTrue(parsed.questionText.contains("12"))
    }

    // 5. Split label / body option rows
    @Test
    fun `option label split from its text binds the next line and is not broken`() {
        val raw = listOf("Which city is the capital of France?", "a.", "Paris", "b.", "London")
        val parsed = QuestionParser.parse(raw)
        assertEquals(listOf("A) Paris", "B) London"), parsed.options)
        assertFalse(parsed.hasBrokenMathOptions)

        val classified = ConfidenceClassifier.classify(raw.map { line(it) })
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.mode)
    }

    // 6. classifyBlocks keeps real non-edge questions
    @Test
    fun `low confidence middle question stays as IMAGE_FALLBACK instead of vanishing`() {
        val ocrLines = listOf(
            line("Question 1", left = 30, top = 40, right = 200, bottom = 75),
            line("Which shape is shown in the figure below?", left = 420, top = 40, right = 1100, bottom = 75),
            line("a. Circle", left = 420, top = 100, right = 600, bottom = 135),
            line("b. Square", left = 420, top = 150, right = 600, bottom = 185),
            line("Check", left = 420, top = 200, right = 540, bottom = 235),
            line("Question 2", left = 30, top = 300, right = 200, bottom = 335),
            line("Calculate the integral of x squared from zero to one.", confidence = 0.40f, left = 420, top = 300, right = 1200, bottom = 335),
            line("Answer:", confidence = 0.40f, left = 420, top = 360, right = 540, bottom = 395),
            line("Check", left = 420, top = 410, right = 540, bottom = 445),
            line("Question 3", left = 30, top = 520, right = 200, bottom = 555),
            line("Which protocol operates at the transport layer?", left = 420, top = 520, right = 1200, bottom = 555),
            line("a. TCP", left = 420, top = 580, right = 560, bottom = 615),
            line("b. HTTP", left = 420, top = 630, right = 580, bottom = 665)
        )
        val results = ConfidenceClassifier.classifyBlocks(OcrResult(ocrLines, ""), imageWidth = 1600)
        assertEquals(3, results.size)
        assertEquals(ProcessingMode.IMAGE_FALLBACK, results[1].mode)
        assertTrue(results[1].questionText.contains("integral"))
    }

    // 7. Unparsed options must not be reported as confident text
    @Test
    fun `single parsed option falls back to image`() {
        val result = ConfidenceClassifier.classify(
            listOf(line("Which city is the capital of France?"), line("a. Paris"))
        )
        assertEquals(ProcessingMode.IMAGE_FALLBACK, result.mode)
    }

    @Test
    fun `option rows left in the stem after a question line fall back to image`() {
        val result = ConfidenceClassifier.classify(
            listOf(
                line("Which of these is a capital city?"),
                line("Paris"),
                line("London"),
                line("Berlin")
            )
        )
        assertEquals(ProcessingMode.IMAGE_FALLBACK, result.mode)
    }

    @Test
    fun `extra radio glyphs and labels up to H parse as options`() {
        val parsed = QuestionParser.parse(
            listOf(
                "Pick the matching capital cities",
                "◯ a. Paris",
                "( ) b. Rome",
                "(O) c. Oslo",
                "e d. Bern",
                "( ) g. Quito",
                "( ) h. Lima"
            )
        )
        assertEquals(
            listOf("A) Paris", "B) Rome", "C) Oslo", "D) Bern", "G) Quito", "H) Lima"),
            parsed.options
        )
    }

    // 8. Multi-select hint is whole-line
    @Test
    fun `more than one in prose does not make MULTI_SELECT`() {
        val parsed = QuestionParser.parse(
            listOf("Which function has more than one local minimum?", "a. x^4 - x^2", "b. x^2")
        )
        assertEquals(QuestionType.SINGLE_CHOICE, parsed.questionType)
    }

    @Test
    fun `explicit select one or more prompt line is MULTI_SELECT`() {
        val parsed = QuestionParser.parse(
            listOf("Pick valid answers.", "Select one or more of the following:", "a. X", "b. Y")
        )
        assertEquals(QuestionType.MULTI_SELECT, parsed.questionType)
    }

    // 9. Trailing chrome and gaps must not glue to the last option
    @Test
    fun `assessment chrome after options is not appended to last option`() {
        val parsed = QuestionParser.parse(
            listOf(
                "Time left 0:12:30",
                "Which is right here?",
                "a. Paris",
                "b. London",
                "Time left 0:12:29",
                "Finish attempt ..."
            )
        )
        assertEquals(listOf("A) Paris", "B) London"), parsed.options)
        assertEquals("Which is right here?", parsed.questionText)
    }

    @Test
    fun `large vertical gap stops continuation gluing for spatial lines`() {
        val parsed = QuestionParser.parse(
            listOf(
                line("Which is right here?", top = 40, bottom = 75),
                line("a. Paris", top = 100, bottom = 135),
                line("b. London", top = 150, bottom = 185),
                line("footer note far below", top = 600, bottom = 635)
            )
        )
        assertEquals(listOf("A) Paris", "B) London"), parsed.options)
    }

    // 10. Trailing dropdown symbol regex
    @Test
    fun `matching dropdown rows keep C plus plus and Gov`() {
        val parsed = QuestionParser.parse(
            listOf("Match languages to features.", "Learn C++ -> Choose...", "Visit Gov -> Choose...")
        )
        assertEquals(listOf("1. Learn C++", "2. Visit Gov"), parsed.options)
    }

    @Test(timeout = 10_000)
    fun `dropdown symbol stripping does not backtrack catastrophically`() {
        val noise = "v".repeat(5000) + "x"
        val parsed = QuestionParser.parse(listOf("Match items.", "Item $noise -> Choose...", "Other item -> Choose..."))
        assertTrue(parsed.hasInteractiveDropdowns)
    }

    // 11. Numbered enumerations in the stem
    @Test
    fun `numbered statements followed by a question stay in the stem`() {
        val parsed = QuestionParser.parse(
            listOf("Consider the statements below:", "1. x = 3", "2. y = 4", "Which is correct?")
        )
        assertTrue(parsed.options.isEmpty())
        assertTrue(parsed.questionText.contains("1. x = 3"))
        assertTrue(parsed.questionText.contains("2. y = 4"))
        assertTrue(parsed.questionText.endsWith("Which is correct?"))
    }

    // 12. Two-column options
    @Test
    fun `two column option rows stay separate options`() {
        val lines = listOf(
            line("Which two numbers are listed below?", left = 400, top = 40, right = 1000, bottom = 75),
            line("a. 12", left = 400, top = 120, right = 520, bottom = 155),
            line("b. 15", left = 800, top = 120, right = 920, bottom = 155),
            line("c. 18", left = 400, top = 170, right = 520, bottom = 205),
            line("d. 21", left = 800, top = 170, right = 920, bottom = 205)
        )
        val parsed = QuestionParser.parseSpatialBlocks(lines).first()
        assertEquals(listOf("A) 12", "B) 15", "C) 18", "D) 21"), parsed.options)
    }

    // 13. Feedback lines are never promoted to options
    @Test
    fun `feedback line after options is not promoted to a fake option`() {
        val lines = listOf(
            line("Which city is the capital of France?", left = 260, top = 40, right = 900, bottom = 75),
            line("a. Paris", left = 260, top = 120, right = 400, bottom = 155),
            line("b. London", left = 260, top = 170, right = 420, bottom = 205),
            line("The correct answer is: Paris", left = 260, top = 230, right = 700, bottom = 265)
        )
        val parsed = QuestionParser.parseSpatialBlocks(lines, imageWidth = 1400).first()
        assertEquals(listOf("A) Paris", "B) London"), parsed.options)
    }

    // 14. Duplicate detection
    @Test
    fun `numeric options identical across captures are duplicates`() {
        val stem = "Evaluate the integral of the function over the given interval and report the result."
        assertTrue(
            ConfidenceClassifier.areDuplicateQuestions(stem, listOf("A) 3", "B) 4"), stem, listOf("A) 3", "B) 4"))
        )
        assertFalse(
            ConfidenceClassifier.areDuplicateQuestions(stem, listOf("A) 3", "B) 4"), stem, listOf("A) 5", "B) 6"))
        )
    }

    @Test
    fun `single shared option like None of the above is not a duplicate`() {
        val stem = "Evaluate the integral of the function over the given interval and report the result."
        assertFalse(
            ConfidenceClassifier.areDuplicateQuestions(
                stem, listOf("A) None of the above", "B) 3", "C) 4"),
                stem, listOf("A) None of the above", "B) 7", "C) 9")
            )
        )
    }

    @Test
    fun `short stems compare normalized text and use Jaccard`() {
        assertTrue(
            ConfidenceClassifier.areDuplicateQuestions(
                "Capital of France?", listOf("A) Paris", "B) Rome"),
                "capital of france", listOf("A) Paris", "B) Rome")
            )
        )
        assertFalse(
            ConfidenceClassifier.areDuplicateQuestions(
                "Capital of France?", listOf("A) Paris", "B) Rome"),
                "Capital of Spain?", listOf("A) Paris", "B) Rome")
            )
        )
    }

    // 15. Tiny glyph lines must not drag p20 down
    @Test
    fun `one low confidence glyph line does not force fallback`() {
        val result = ConfidenceClassifier.classify(
            listOf(
                line("Which city is the capital of France?", confidence = 0.95f),
                line("a. Paris", confidence = 0.95f),
                line("b. London", confidence = 0.95f),
                line("c. Berlin", confidence = 0.95f),
                line("O", confidence = 0.20f)
            )
        )
        assertEquals(ProcessingMode.TEXT_EXTRACTED, result.mode)
    }

    // 16. One-character dropdown choices
    @Test
    fun `parseDropdownChoices keeps one character choices`() {
        val choices = QuestionParser.parseDropdownChoices(
            listOf("Choose...", "A", "B", "3", "v", "-", "✓ C")
        )
        assertEquals(listOf("A", "B", "3", "C"), choices)
    }

    // 17. Leading numeric prefix vs math expression
    @Test
    fun `leading number followed by math expression is kept in stem`() {
        val parsed = QuestionParser.parse(listOf("2. 5 + 3 =", "a. 8", "b. 9"))
        assertEquals("2. 5 + 3 =", parsed.questionText)
        val prose = QuestionParser.parse(listOf("2. What is 5 + 3?", "a. 8", "b. 9"))
        assertEquals("What is 5 + 3?", prose.questionText)
    }

    // 18. Failure reason consistent with the gate
    @Test
    fun `failure reasons do not blame alnum ratio when formula threshold is met`() {
        val result = ConfidenceClassifier.classify(
            listOf(line("Find x = 12 .......", confidence = 0.30f))
        )
        assertEquals(ProcessingMode.IMAGE_FALLBACK, result.mode)
        assertFalse(result.reason.contains("alphanumeric ratio"))
    }
}
