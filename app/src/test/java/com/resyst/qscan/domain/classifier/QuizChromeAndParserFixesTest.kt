package com.resyst.qscan.domain.classifier

import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RectBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizChromeAndParserFixesTest {

    private fun line(text: String, left: Int = 100, top: Int = 100, right: Int = 900, bottom: Int = 135) =
        OcrLineResult(text = text, confidence = 0.92f, box = RectBox(left, top, right, bottom))

    @Test
    fun `strips inline timer variants and trailing nav chrome from CET quiz scans`() {
        val q1 = QuestionParser.parse(
            listOf("Time left 1:59:26 Hide Q10. Using abbreviations in communication leads to which type of communication barrier O 1. Organisational O 3. Language/ Linguistic")
        )
        assertEquals(
            "Q10. Using abbreviations in communication leads to which type of communication barrier",
            q1.questionText
        )
        assertEquals(listOf("1) Organisational", "3) Language/ Linguistic"), q1.options)

        val q2 = QuestionParser.parse(
            listOf("Time left 1:59:15 Hide Q3. The first language which we learn or speak as a child O1. Dialect Mother Tongue Jargon Vernacular Ptext page")
        )
        assertEquals("Q3. The first language which we learn or speak as a child", q2.questionText)
        assertEquals(listOf("1) Dialect Mother Tongue Jargon Vernacular"), q2.options)

        val q6 = QuestionParser.parse(
            listOf("Tirme leff 1:58:48 Hide are a group of words that together act as a grammatical unit. O1. Phrase O 2. Imperative O 3. Interrogative O 4. Exclamatory Next pge")
        )
        assertEquals("are a group of words that together act as a grammatical unit.", q6.questionText)
        assertEquals(
            listOf("1) Phrase", "2) Imperative", "3) Interrogative", "4) Exclamatory"),
            q6.options
        )

        val q7 = QuestionParser.parse(
            listOf("Time left 1:58:41 H What is the correct answer to this question?", "A) Is it this one?")
        )
        assertEquals("What is the correct answer to this question?", q7.questionText)
        assertEquals(listOf("A) Is it this one?"), q7.options)

        val q8 = QuestionParser.parse(
            listOf("lime loft :59:34 Hide", "Hide Q2. Types of words used for verbal communication?")
        )
        assertEquals("Q2. Types of words used for verbal communication?", q8.questionText)
    }

    @Test
    fun `parses dotless O2 O4 and comma O1 sequential radio options`() {
        val parsed = QuestionParser.parse(
            listOf(
                "Q1. The origin of the word communication is _________",
                "O1, Compute O2 Computer",
                "O 3. Communicare O4 Communicate"
            )
        )
        assertEquals(
            listOf("1) Compute", "2) Computer", "3) Communicare", "4) Communicate"),
            parsed.options
        )
    }

    @Test
    fun `parses radio O-prefixed numbered options while keeping Q1 stem prefix intact`() {
        val parsed = QuestionParser.parse(
            listOf(
                "Q1. The origin of the word communication is _________",
                "Select one:",
                "O 1. Compute",
                "O 2. Computer",
                "O 3. Communicare",
                "O 4. Communicate"
            )
        )
        assertEquals("Q1. The origin of the word communication is _________", parsed.questionText)
        assertEquals(
            listOf("1) Compute", "2) Computer", "3) Communicare", "4) Communicate"),
            parsed.options
        )
        assertEquals(QuestionType.SINGLE_CHOICE, parsed.questionType)
    }

    @Test
    fun `parses white circle glyph true false options`() {
        val parsed = QuestionParser.parse(
            listOf(
                "A blockchain is a digital database consisting of records called class.",
                "◯ True",
                "◯ False"
            )
        )
        assertEquals(listOf("A) True", "B) False"), parsed.options)
        assertEquals(QuestionType.TRUE_FALSE, parsed.questionType)
    }

    @Test
    fun `numbered statements before lettered options remain in stem`() {
        val parsed = QuestionParser.parse(
            listOf(
                "Consider the following statements:",
                "1. TCP is connection-oriented.",
                "2. UDP is connectionless.",
                "Which of the above is true?",
                "A) Only 1",
                "B) Only 2",
                "C) Both 1 and 2",
                "D) Neither"
            )
        )
        assertTrue(parsed.questionText.contains("1. TCP is connection-oriented."))
        assertTrue(parsed.questionText.contains("2. UDP is connectionless."))
        assertEquals(
            listOf("A) Only 1", "B) Only 2", "C) Both 1 and 2", "D) Neither"),
            parsed.options
        )
    }

    @Test
    fun `review context strips summary table header without touching question stem`() {
        val blocks = QuestionParser.parseSpatialBlocks(
            listOf(
                line("Started on Thursday, 3 December 2026, 7:52 PM", top = 20, bottom = 50),
                line("State Finished", top = 60, bottom = 90),
                line("Completed on Thursday, 3 December 2026, 7:55 PM", top = 100, bottom = 130),
                line("Time taken 2 mins 27 secs", top = 140, bottom = 170),
                line("Question 1", left = 40, top = 200, right = 180, bottom = 230),
                line("Not answered", left = 40, top = 235, right = 180, bottom = 265),
                line("Marked out of 1.00", left = 40, top = 270, right = 210, bottom = 300),
                line("Q10. Using abbreviations in communication leads to which barrier", left = 250, top = 220, right = 1400, bottom = 255),
                line("Select one:", left = 250, top = 270, right = 450, bottom = 300),
                line("1. Organisational", left = 250, top = 315, right = 600, bottom = 345),
                line("2. Cultural", left = 250, top = 355, right = 600, bottom = 385),
                line("3. Language/ Linguistic", left = 250, top = 395, right = 650, bottom = 425),
                line("4. Physical", left = 250, top = 435, right = 600, bottom = 465)
            ),
            imageWidth = 1600
        )
        assertEquals(1, blocks.size)
        assertFalse(blocks[0].questionText.contains("Thursday"))
        assertFalse(blocks[0].questionText.contains("Finished"))
        assertTrue(blocks[0].questionText.startsWith("Q10. Using abbreviations"))
        assertEquals(4, blocks[0].options.size)
    }
}
