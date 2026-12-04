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

class ClassifierAndParserTest {

    private fun line(
        text: String,
        confidence: Float = 0.94f,
        left: Int = 40,
        top: Int = 40,
        right: Int = 400,
        bottom: Int = 80
    ): OcrLineResult = OcrLineResult(
        text = text,
        confidence = confidence,
        box = RectBox(left = left, top = top, right = right, bottom = bottom)
    )

    @Test
    fun `standard MCQ extracts cleanly as TEXT_EXTRACTED`() {
        val ocrLines = listOf(
            line("Q1. Which data structure uses LIFO ordering?", confidence = 0.95f, top = 40, bottom = 70),
            line("a. Queue", confidence = 0.93f, top = 90, bottom = 120),
            line("b. Stack", confidence = 0.96f, top = 130, bottom = 160),
            line("c. Heap", confidence = 0.92f, top = 170, bottom = 200),
            line("d. Graph", confidence = 0.94f, top = 210, bottom = 240)
        )

        val result = ConfidenceClassifier.classify(ocrLines)

        assertEquals(ProcessingMode.TEXT_EXTRACTED, result.mode)
        assertEquals("Q1. Which data structure uses LIFO ordering?", result.questionText)
        assertEquals(listOf("A) Queue", "B) Stack", "C) Heap", "D) Graph"), result.options)
        assertTrue(result.meanConfidence >= 0.90f)
        assertEquals(0.92f, result.minConfidence, 0.0001f)
    }

    @Test
    fun `moodle noisy quiz strips UI boilerplate and normalizes radio artifacts`() {
        val rawLines = listOf(
            "Dashboard / My courses / CS101 / Quiz 2",
            "Question 4",
            "Not yet answered",
            "Marked out of 2.00",
            "Flag question",
            "Information",
            "Question 4 - Which HTTP method is idempotent and used to",
            "replace a resource at a known URI?",
            "Select one:",
            "O a. POST",
            "□ b. PUT with full payload",
            "replacement",
            "0 c. CONNECT",
            "() d. PATCH",
            "Clear my choice",
            "Tries remaining: 1",
            "Check",
            "Previous page",
            "Next page"
        )

        val parsed = QuestionParser.parse(rawLines)
        assertFalse(parsed.hasInteractiveDropdowns)
        assertEquals(
            "Which HTTP method is idempotent and used to replace a resource at a known URI?",
            parsed.questionText
        )
        assertEquals(
            listOf(
                "A) POST",
                "B) PUT with full payload replacement",
                "C) CONNECT",
                "D) PATCH"
            ),
            parsed.options
        )

        val classified = ConfidenceClassifier.classify(rawLines.map { line(it, confidence = 0.91f) })
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.mode)
        assertEquals(parsed.options, classified.options)
    }

    @Test
    fun `true false question with interior diagram box classifies as HYBRID_DIAGRAM and excludes diagram labels`() {
        val diagramBox = RectBox(left = 100, top = 200, right = 500, bottom = 500)
        val ocrLines = listOf(
            line("1. The triangle shown below is equilateral.", confidence = 0.94f, left = 40, top = 40, right = 600, bottom = 80),
            line("60 deg", confidence = 0.55f, left = 220, top = 260, right = 300, bottom = 300),
            line("a = 5 cm", confidence = 0.58f, left = 180, top = 360, right = 280, bottom = 400),
            line("True", confidence = 0.95f, left = 60, top = 540, right = 140, bottom = 570),
            line("False", confidence = 0.94f, left = 60, top = 590, right = 150, bottom = 620)
        )

        val result = ConfidenceClassifier.classify(ocrLines, diagramBox = diagramBox)

        assertEquals(ProcessingMode.HYBRID_DIAGRAM, result.mode)
        assertEquals("The triangle shown below is equilateral.", result.questionText)
        assertFalse(result.questionText.contains("60 deg"))
        assertFalse(result.questionText.contains("a = 5 cm"))
        assertEquals(listOf("A) True", "B) False"), result.options)
        assertTrue(result.minConfidence >= 0.94f)
    }

    @Test
    fun `matching dropdowns extract numbered rows as TEXT_EXTRACTED`() {
        val ocrLines = listOf(
            line("Match each protocol to its default port.", confidence = 0.95f),
            line("HTTPS -> Choose...", confidence = 0.93f),
            line("SSH -> Choose...", confidence = 0.92f),
            line("DNS -> Choose...", confidence = 0.94f)
        )

        val result = ConfidenceClassifier.classify(ocrLines)

        assertEquals(ProcessingMode.TEXT_EXTRACTED, result.mode)
        assertEquals(QuestionType.MATCHING_DROPDOWN, result.questionType)
        assertEquals("Match each protocol to its default port.", result.questionText)
        assertEquals(listOf("1. HTTPS", "2. SSH", "3. DNS"), result.options)
    }

    @Test
    fun `low confidence blurry OCR triggers IMAGE_FALLBACK`() {
        val ocrLines = listOf(
            line("Which enzyme catalyzes transcription?", confidence = 0.52f),
            line("A) DNA helicase", confidence = 0.50f),
            line("B) RNA polymerase", confidence = 0.54f),
            line("C) Ligase", confidence = 0.52f)
        )

        val result = ConfidenceClassifier.classify(ocrLines)

        assertEquals(ProcessingMode.IMAGE_FALLBACK, result.mode)
        assertEquals(0.52f, result.meanConfidence, 0.001f)
        assertTrue(result.reason.contains("mean confidence", ignoreCase = true))
    }

    @Test
    fun `empty OCR lines trigger IMAGE_FALLBACK`() {
        val result = ConfidenceClassifier.classify(emptyList())

        assertEquals(ProcessingMode.IMAGE_FALLBACK, result.mode)
        assertEquals("No text detected", result.reason)
    }

    @Test
    fun `moodle true false withSelectoneAndRadioNoSpace_extractsHybridDiagram`() {
        val diagramBox = RectBox(left = 106, top = 213, right = 711, bottom = 604)
        val ocrLines = moodleTrueFalseLines()

        val result = ConfidenceClassifier.classify(ocrLines, diagramBox = diagramBox)

        assertEquals(ProcessingMode.HYBRID_DIAGRAM, result.mode)
        assertFalse(result.questionText.contains("Selectone", ignoreCase = true))
        assertFalse(result.questionText.contains("Check", ignoreCase = true))
        assertTrue(result.questionText.contains("Moodle 2.1. True or false?"))
        assertEquals(listOf("A) True", "B) False"), result.options)
    }

    @Test
    fun `giantFalsePositiveDiagramBox_doesNotEraseOcrText`() {
        val giantDiagramBox = RectBox(left = 0, top = 0, right = 1500, bottom = 950)
        val ocrLines = moodleTrueFalseLines()

        val result = ConfidenceClassifier.classify(ocrLines, diagramBox = giantDiagramBox)

        assertEquals(ProcessingMode.TEXT_EXTRACTED, result.mode)
        assertFalse(result.reason.contains("No text detected", ignoreCase = true))
        assertTrue(result.questionText.contains("Moodle 2.1. True or false?"))
        assertEquals(listOf("A) True", "B) False"), result.options)
    }

    @Test
    fun `multi select with square checkboxes and select one or more detects MULTI_SELECT`() {
        val ocrLines = listOf(
            line("Question 3", confidence = 0.94f),
            line("Which of the following are valid Moodle roles?", confidence = 0.93f),
            line("Select one or more:", confidence = 0.91f),
            line("□ a. Manager", confidence = 0.92f),
            line("□ b. Teacher", confidence = 0.90f),
            line("☐ c. Guest", confidence = 0.91f),
            line("[] d. Compiler", confidence = 0.89f)
        )

        val parsed = QuestionParser.parse(ocrLines)
        assertEquals(QuestionType.MULTI_SELECT, parsed.questionType)
        assertEquals("Which of the following are valid Moodle roles?", parsed.questionText)
        assertEquals(
            listOf("A) Manager", "B) Teacher", "C) Guest", "D) Compiler"),
            parsed.options
        )

        val classified = ConfidenceClassifier.classify(ocrLines)
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.mode)
        assertEquals(QuestionType.MULTI_SELECT, classified.questionType)
    }

    @Test
    fun `matching dropdown extracts clean numbered Moodle rows instead of discarding`() {
        val ocrLines = listOf(
            line("Question 5", confidence = 0.92f),
            line("Match the Moodle features with their release versions.", confidence = 0.91f),
            line("Repositories made their début in Choose...", confidence = 0.88f),
            line("Outcomes became available in Choose...", confidence = 0.87f),
            line("Conditional activities arrived in", confidence = 0.86f),
            line("Choose...", confidence = 0.85f)
        )

        val parsed = QuestionParser.parse(ocrLines)
        assertTrue(parsed.hasInteractiveDropdowns)
        assertEquals(QuestionType.MATCHING_DROPDOWN, parsed.questionType)
        assertEquals("Match the Moodle features with their release versions.", parsed.questionText)
        assertEquals(
            listOf(
                "1. Repositories made their début in",
                "2. Outcomes became available in",
                "3. Conditional activities arrived in"
            ),
            parsed.options
        )

        val classified = ConfidenceClassifier.classify(ocrLines)
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.mode)
        assertEquals(QuestionType.MATCHING_DROPDOWN, classified.questionType)
        assertEquals(parsed.options, classified.options)
    }

    @Test
    fun `short answer extracts question stem cleanly and classifies as SHORT_ANSWER`() {
        val ocrLines = listOf(
            line("Question 7", confidence = 0.95f),
            line("Not yet answered", confidence = 0.94f),
            line("What is the default port number for HTTPS?", confidence = 0.92f),
            line("Answer:", confidence = 0.90f),
            line("Check", confidence = 0.93f)
        )

        val parsed = QuestionParser.parse(ocrLines)
        assertEquals(QuestionType.SHORT_ANSWER, parsed.questionType)
        assertEquals("What is the default port number for HTTPS?", parsed.questionText)
        assertTrue(parsed.options.isEmpty())

        val classified = ConfidenceClassifier.classify(ocrLines)
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.mode)
        assertEquals(QuestionType.SHORT_ANSWER, classified.questionType)
        assertEquals("What is the default port number for HTTPS?", classified.questionText)
    }

    @Test
    fun `parseDropdownChoices strips placeholders blank or single-char artifacts and duplicates`() {
        val rawPopupLines = listOf(
            "Choose...",
            "",
            "   ",
            "v",
            "✓",
            "✓ Moodle 1.9",
            "Moodle 2.0",
            "Moodle   2.0",
            "moodle 2.0",
            "• Moodle 2.1",
            "-",
            "Choose..."
        )

        val choices = QuestionParser.parseDropdownChoices(rawPopupLines)

        assertEquals(
            listOf("Moodle 1.9", "Moodle 2.0", "Moodle 2.1"),
            choices
        )
    }

    @Test
    fun `white theme moodle in TrueFalse strips Complete and Marked out of headers`() {
        val ocrLines = listOf(
            line("Question 1", confidence = 0.96f),
            line("Complete", confidence = 0.95f),
            line("Marked out of 1.00", confidence = 0.94f),
            line("1. A leader is an individual who influences and guides others towards achieving individual goals or objectives.", confidence = 0.93f),
            line("True", confidence = 0.91f),
            line("False", confidence = 0.92f)
        )

        val classified = ConfidenceClassifier.classify(ocrLines)
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.mode)
        assertEquals(QuestionType.TRUE_FALSE, classified.questionType)
        assertFalse(classified.questionText.contains("Complete", ignoreCase = true))
        assertEquals(
            "A leader is an individual who influences and guides others towards achieving individual goals or objectives.",
            classified.questionText
        )
        assertEquals(listOf("A) True", "B) False"), classified.options)
    }

    @Test
    fun `moodle in Choose one or more detects MULTI_SELECT`() {
        val ocrLines = listOf(
            line("Question 9", confidence = 0.95f),
            line("Complete", confidence = 0.94f),
            line("Marked out of 1.00", confidence = 0.93f),
            line("Choose one or more most appropriate option(s). The random forest works well with", confidence = 0.92f),
            line("a. High dimensional dataset", confidence = 0.91f),
            line("b. Missing values", confidence = 0.90f),
            line("c. Numeric dataset without encoding or vectorization", confidence = 0.91f),
            line("d. None of these", confidence = 0.92f)
        )

        val classified = ConfidenceClassifier.classify(ocrLines)
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.mode)
        assertEquals(QuestionType.MULTI_SELECT, classified.questionType)
        assertEquals(4, classified.options.size)
    }

    @Test
    fun `moodle in numerical format prompt classifies as SHORT_ANSWER`() {
        val ocrLines = listOf(
            line("Question 17", confidence = 0.95f),
            line("Complete", confidence = 0.94f),
            line("Marked out of 1.00", confidence = 0.93f),
            line("The Pearson's product moment coefficient is 0.96 (write a numerical value in x.yz format and correct to two decimal places.)", confidence = 0.91f)
        )

        val classified = ConfidenceClassifier.classify(ocrLines)
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.mode)
        assertEquals(QuestionType.SHORT_ANSWER, classified.questionType)
    }

    @Test
    fun `broken math options trigger IMAGE_FALLBACK so formula is preserved`() {
        val ocrLines = listOf(
            line("Question 6", confidence = 0.94f),
            line("Which of the following is (are) true about Lagrange multiplier?", confidence = 0.92f),
            line("a.", confidence = 0.80f),
            line("b. None of these", confidence = 0.91f),
            line("c.", confidence = 0.80f),
            line("d.", confidence = 0.80f)
        )

        val classified = ConfidenceClassifier.classify(ocrLines)
        assertEquals(ProcessingMode.IMAGE_FALLBACK, classified.mode)
    }

    @Test
    fun `radio glyph OCR artifacts like Qa Ca Ga at-sign circle-c rescue Option A without false matching English words`() {
        val ocrLines = listOf(
            line("Q1. What is the value of the highlighted expression?", confidence = 0.94f, top = 40, bottom = 75),
            line("Qa. 119", confidence = 0.92f, top = 100, bottom = 135),
            line("B) 10", confidence = 0.93f, top = 150, bottom = 185),
            line("C) 24", confidence = 0.94f, top = 200, bottom = 235),
            line("D) 42", confidence = 0.95f, top = 250, bottom = 285)
        )

        val classified = ConfidenceClassifier.classify(ocrLines)
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.mode)
        assertEquals("Q1. What is the value of the highlighted expression?", classified.questionText)
        assertEquals(listOf("A) 119", "B) 10", "C) 24", "D) 42"), classified.options)

        val variantLines = listOf(
            "Select the correct count",
            "of. the following items:",
            "Ca. 119",
            "Ga. 200",
            "@b. 10",
            "◎c. 24",
            "©d. 42"
        )
        val parsedVariants = QuestionParser.parse(variantLines)
        assertEquals("Select the correct count of. the following items:", parsedVariants.questionText)
        assertEquals(listOf("A) 119", "A) 200", "B) 10", "C) 24", "D) 42"), parsedVariants.options)
    }

    @Test
    fun `unlabeled first option spatially aligned with B and C is rescued to Option A`() {
        val ocrLines = listOf(
            line("Calculate the determinant of the 2x2 matrix shown.", confidence = 0.94f, left = 40, top = 40, right = 720, bottom = 80),
            line("• 119", confidence = 0.91f, left = 110, top = 130, right = 220, bottom = 165),
            line("B) 10", confidence = 0.93f, left = 110, top = 180, right = 220, bottom = 215),
            line("C) 24", confidence = 0.94f, left = 110, top = 230, right = 220, bottom = 265),
            line("D) 36", confidence = 0.92f, left = 110, top = 280, right = 220, bottom = 315)
        )

        val blocks = QuestionParser.parseSpatialBlocks(ocrLines)
        assertEquals(1, blocks.size)
        assertEquals("Calculate the determinant of the 2x2 matrix shown.", blocks.first().questionText)
        assertEquals(listOf("A) 119", "B) 10", "C) 24", "D) 36"), blocks.first().options)

        val classified = ConfidenceClassifier.classifyBlocks(OcrResult(ocrLines, ""))
        assertEquals(1, classified.size)
        assertEquals(ProcessingMode.TEXT_EXTRACTED, classified.first().mode)
        assertEquals(listOf("A) 119", "B) 10", "C) 24", "D) 36"), classified.first().options)
    }

    @Test
    fun `multi-question capture splits into separate ClassificationResult objects and scopes diagram`() {
        val diagramBox = RectBox(left = 120, top = 120, right = 480, bottom = 260)
        val ocrLines = listOf(
            line("Question 1", confidence = 0.95f, left = 30, top = 40, right = 200, bottom = 75),
            line("Which shape is shown in the figure below?", confidence = 0.94f, left = 420, top = 40, right = 1100, bottom = 75),
            line("r = 4", confidence = 0.55f, left = 220, top = 170, right = 300, bottom = 205),
            line("a. Circle", confidence = 0.93f, left = 420, top = 280, right = 600, bottom = 315),
            line("b. Square", confidence = 0.94f, left = 420, top = 330, right = 600, bottom = 365),
            line("Check", confidence = 0.92f, left = 420, top = 380, right = 540, bottom = 415),
            line("Question 2", confidence = 0.95f, left = 30, top = 510, right = 200, bottom = 545),
            line("Which protocol operates at the transport layer?", confidence = 0.93f, left = 420, top = 510, right = 1200, bottom = 545),
            line("a. TCP", confidence = 0.92f, left = 420, top = 570, right = 560, bottom = 605),
            line("b. HTTP", confidence = 0.94f, left = 420, top = 620, right = 580, bottom = 655),
            line("c. ARP", confidence = 0.91f, left = 420, top = 670, right = 560, bottom = 705)
        )

        val results = ConfidenceClassifier.classifyBlocks(
            ocrResult = OcrResult(ocrLines, ""),
            imageWidth = 1600,
            diagramBox = diagramBox
        )

        assertEquals(2, results.size)
        assertEquals(ProcessingMode.HYBRID_DIAGRAM, results[0].mode)
        assertEquals("Which shape is shown in the figure below?", results[0].questionText)
        assertEquals(listOf("A) Circle", "B) Square"), results[0].options)

        assertEquals(ProcessingMode.TEXT_EXTRACTED, results[1].mode)
        assertEquals("Which protocol operates at the transport layer?", results[1].questionText)
        assertEquals(listOf("A) TCP", "B) HTTP", "C) ARP"), results[1].options)
    }

    @Test
    fun `fuzzy moodle OCR typos Guestion Comple_e Llarked out of and 1 Ne are stripped cleanly`() {
        val ocrLines = listOf(
            line("Guestion 8", confidence = 0.92f, left = 30, top = 40, right = 210, bottom = 75),
            line("Comple:e", confidence = 0.91f, left = 30, top = 85, right = 190, bottom = 120),
            line("Llarked out of 1.00", confidence = 0.90f, left = 30, top = 130, right = 260, bottom = 165),
            line("1 Ne", confidence = 0.89f, left = 30, top = 175, right = 110, bottom = 210),
            line("Which sorting algorithm has O(n log n) worst-case time?", confidence = 0.94f, left = 420, top = 40, right = 1280, bottom = 75),
            line("a. Merge sort", confidence = 0.93f, left = 420, top = 100, right = 680, bottom = 135),
            line("b. Quick sort", confidence = 0.92f, left = 420, top = 150, right = 680, bottom = 185),
            line("c. Bubble sort", confidence = 0.94f, left = 420, top = 200, right = 680, bottom = 235)
        )

        val blocks = ConfidenceClassifier.classifyBlocks(OcrResult(ocrLines, ""), imageWidth = 1600)
        assertEquals(1, blocks.size)
        val result = blocks.first()
        assertEquals(ProcessingMode.TEXT_EXTRACTED, result.mode)
        assertEquals("Which sorting algorithm has O(n log n) worst-case time?", result.questionText)
        assertEquals(listOf("A) Merge sort", "B) Quick sort", "C) Bubble sort"), result.options)
    }

    @Test
    fun `matching dropdown strips trailing symbols and drops junk rows or falls back when fewer than 2 real rows`() {
        val mixedLines = listOf(
            line("Match each layer to its PDU.", confidence = 0.94f),
            line("Transport layer -> Choose... *", confidence = 0.92f),
            line("*", confidence = 0.88f),
            line("Choose...", confidence = 0.90f),
            line("Network layer -> Choose... +", confidence = 0.91f),
            line("+", confidence = 0.87f),
            line("Choose... |", confidence = 0.89f)
        )

        val validResult = ConfidenceClassifier.classify(mixedLines)
        assertEquals(ProcessingMode.TEXT_EXTRACTED, validResult.mode)
        assertEquals(QuestionType.MATCHING_DROPDOWN, validResult.questionType)
        assertEquals(listOf("1. Transport layer", "2. Network layer"), validResult.options)

        val mostlyJunkLines = listOf(
            line("Match each item.", confidence = 0.94f),
            line("Transport layer -> Choose... *", confidence = 0.92f),
            line("*", confidence = 0.88f),
            line("Choose...", confidence = 0.90f),
            line("+", confidence = 0.87f),
            line("Choose...", confidence = 0.89f)
        )

        val fallbackResult = ConfidenceClassifier.classify(mostlyJunkLines)
        assertEquals(ProcessingMode.IMAGE_FALLBACK, fallbackResult.mode)
        assertEquals(listOf("1. Transport layer"), fallbackResult.options)
    }

    @Test
    fun `radio checkbox artifact Of dot parses as option F and sliced sidebar fragments strip cleanly`() {
        val ocrLines = listOf(
            // Partially cropped left sidebar fragments at x = 8..130, main card starts at x = 230
            line("ies", confidence = 0.80f, left = 8, top = 70, right = 55, bottom = 100),
            line("maining: 3", confidence = 0.82f, left = 8, top = 115, right = 125, bottom = 145),
            line("arked out of", confidence = 0.81f, left = 8, top = 160, right = 145, bottom = 190),
            line("00", confidence = 0.84f, left = 8, top = 198, right = 45, bottom = 228),
            line("Select one or more:", confidence = 0.90f, left = 240, top = 60, right = 460, bottom = 92),
            line("Several of these statements are correct. Select the ones which are correct.", confidence = 0.92f, left = 240, top = 100, right = 1240, bottom = 135),
            line("Oa. The first ever Moodle course was called \"Internet Overview\"", confidence = 0.91f, left = 250, top = 180, right = 1050, bottom = 212),
            line("Ob. Moodle documentation is in the Public Domain", confidence = 0.90f, left = 250, top = 225, right = 920, bottom = 257),
            line("Oc. The quiz module arrived in 2003.", confidence = 0.91f, left = 250, top = 270, right = 880, bottom = 302),
            line("Od. Moodle Research conference is annual.", confidence = 0.90f, left = 250, top = 315, right = 890, bottom = 347),
            line("Oe. The word Moodle is a registered trademark.", confidence = 0.91f, left = 250, top = 360, right = 960, bottom = 392),
            line("Of. There are three Moodle demonstration sites", confidence = 0.90f, left = 250, top = 405, right = 960, bottom = 437)
        )

        val blocks = ConfidenceClassifier.classifyBlocks(OcrResult(ocrLines, ""), imageWidth = 1400)
        assertEquals(1, blocks.size)
        val result = blocks.first()
        assertEquals(QuestionType.MULTI_SELECT, result.questionType)
        assertEquals(6, result.options.size)
        assertEquals("F) There are three Moodle demonstration sites", result.options.last())
        assertFalse(result.questionText.contains("maining", ignoreCase = true))
        assertFalse(result.questionText.contains("arked out", ignoreCase = true))
    }

    @Test
    fun `option A rescue does not hijack mid-sentence stem continuation and diagram box preserves options`() {
        val ocrLines = listOf(
            line("You are making a banner for your organisation's Moodle User Group meeting. Its", confidence = 0.93f, left = 260, top = 60, right = 1280, bottom = 92),
            line("length is 17 and its height is 7 What is its area?", confidence = 0.92f, left = 260, top = 98, right = 1020, bottom = 130),
            line("Select one:", confidence = 0.89f, left = 260, top = 210, right = 420, bottom = 240),
            line("b. 10", confidence = 0.91f, left = 260, top = 310, right = 340, bottom = 342),
            line("c. 24", confidence = 0.91f, left = 260, top = 360, right = 340, bottom = 392)
        )
        val parsed = QuestionParser.extractSpatialBlocks(ocrLines, imageWidth = 1400).first().parsed
        assertTrue(parsed.questionText.contains("What is its area?"))
        assertEquals(listOf("B) 10", "C) 24"), parsed.options)

        val diagramBox = RectBox(left = 200, top = 190, right = 520, bottom = 410)
        val withOptionALines = listOf(
            line("You are making a banner. Its length is 17 and height is 7. What is its area?", confidence = 0.93f, left = 260, top = 60, right = 1240, bottom = 95),
            line("Oa. 119", confidence = 0.90f, left = 260, top = 260, right = 390, bottom = 292),
            line("Ob. 10", confidence = 0.91f, left = 260, top = 310, right = 380, bottom = 342),
            line("Oc. 24", confidence = 0.91f, left = 260, top = 360, right = 380, bottom = 392)
        )
        val classified = ConfidenceClassifier.classifyBlocks(
            ocrResult = OcrResult(withOptionALines, ""),
            imageWidth = 1400,
            diagramBox = diagramBox
        )
        assertEquals(1, classified.size)
        assertEquals(listOf("A) 119", "B) 10", "C) 24"), classified.first().options)
    }

    @Test
    fun `drops cut-off top option fragment and splits short answer on Check from matching question below`() {
        val ocrLines = listOf(
            // Cut-off top fragment from scrolled previous question
            line("Oc. 24", confidence = 0.72f, left = 250, top = 20, right = 360, bottom = 52),
            line("Check", confidence = 0.88f, left = 250, top = 65, right = 340, bottom = 97),
            // Complete Q9 short answer
            line("This is an example of a simple calculated question with fewer settings.", confidence = 0.91f, left = 250, top = 160, right = 1220, bottom = 195),
            line("What is the volume of your cooler box if its height is 6.3, length is 4.0 and width is 3.0?", confidence = 0.92f, left = 250, top = 205, right = 1240, bottom = 240),
            line("Answer:", confidence = 0.90f, left = 250, top = 270, right = 360, bottom = 302),
            line("Check", confidence = 0.90f, left = 250, top = 330, right = 340, bottom = 362),
            // Q10 sidebar partially cropped + matching question below
            line("g: 2", confidence = 0.80f, left = 10, top = 430, right = 75, bottom = 460),
            line("out of", confidence = 0.81f, left = 10, top = 470, right = 95, bottom = 500),
            line("This is an example of Random short-answer matching.", confidence = 0.92f, left = 250, top = 430, right = 1120, bottom = 465),
            line("In which Australian city is Moodle HQ situated?", confidence = 0.91f, left = 250, top = 500, right = 880, bottom = 532),
            line("Choose...", confidence = 0.88f, left = 960, top = 500, right = 1120, bottom = 532),
            line("Name the Scottish city venue for the 2014 UK Moodle Moot.", confidence = 0.90f, left = 250, top = 550, right = 910, bottom = 582),
            line("Choose...", confidence = 0.89f, left = 960, top = 550, right = 1120, bottom = 582)
        )

        val blocks = ConfidenceClassifier.classifyBlocks(OcrResult(ocrLines, ""), imageWidth = 1400)
        assertEquals(2, blocks.size)
        assertEquals(QuestionType.SHORT_ANSWER, blocks[0].questionType)
        assertTrue(blocks[0].questionText.contains("cooler box"))
        assertEquals(QuestionType.MATCHING_DROPDOWN, blocks[1].questionType)
        assertEquals(2, blocks[1].options.size)
        assertFalse(blocks[1].questionText.contains("g: 2"))
    }

    @Test
    fun `duplicate detector merges identical overlapping captures while preserving numeric variants`() {
        val baseStem = "You are making a banner for your organisation Moodle User Group meeting. Its length is 17 and its height is 7. What is its area?"
        val otherVariant = "You are making a banner for your organisation Moodle User Group meeting. Its length is 12 and its height is 5. What is its area?"
        assertTrue(
            ConfidenceClassifier.areDuplicateQuestions(
                baseStem, listOf("A) 119", "B) 10", "C) 24"),
                "Making a banner for your organisation Moodle User Group meeting. Length is 17 and height is 7. What is its area?",
                listOf("A) 119", "B) 10")
            )
        )
        assertFalse(
            ConfidenceClassifier.areDuplicateQuestions(
                baseStem, listOf("A) 119", "B) 10"),
                otherVariant, listOf("A) 60", "B) 17")
            )
        )
        assertFalse(
            ConfidenceClassifier.areDuplicateQuestions(
                "Norming is the first stage in group formation.", listOf("A) True", "B) False"),
                "Forming is the first stage in group formation.", listOf("A) True", "B) False")
            )
        )
    }

    @Test
    fun `sequential option analyzer recovers fused G dot, dotless G, and glyphless Option C while keeping wrapped lines merged`() {
        // Exact failure seen in Project V Question 3: "◯ c." fused to "G." or "G"
        val fusedDotLines = listOf(
            line("When was Moodle 2.6 released?", confidence = 0.93f, left = 240, top = 60, right = 760, bottom = 92),
            line("a. November 2013", confidence = 0.91f, left = 260, top = 160, right = 540, bottom = 192),
            line("b. May 2014", confidence = 0.92f, left = 260, top = 212, right = 490, bottom = 244),
            line("G. November 2010", confidence = 0.89f, left = 260, top = 264, right = 560, bottom = 296)
        )
        val fusedResult = ConfidenceClassifier.classifyBlocks(OcrResult(fusedDotLines, ""), imageWidth = 1400).first()
        assertEquals(listOf("A) November 2013", "B) May 2014", "C) November 2010"), fusedResult.options)

        val dotlessLines = listOf(
            line("When was Moodle 2.6 released?", confidence = 0.93f, left = 240, top = 60, right = 760, bottom = 92),
            line("a. November 2013", confidence = 0.91f, left = 260, top = 160, right = 540, bottom = 192),
            line("b. May 2014", confidence = 0.92f, left = 260, top = 212, right = 490, bottom = 244),
            line("G November 2010", confidence = 0.89f, left = 260, top = 264, right = 560, bottom = 296)
        )
        val dotlessResult = ConfidenceClassifier.classifyBlocks(OcrResult(dotlessLines, ""), imageWidth = 1400).first()
        assertEquals(listOf("A) November 2013", "B) May 2014", "C) November 2010"), dotlessResult.options)

        val glyphlessAlignedLines = listOf(
            line("When was Moodle 2.6 released?", confidence = 0.93f, left = 240, top = 60, right = 760, bottom = 92),
            line("a. November 2013", confidence = 0.91f, left = 260, top = 160, right = 540, bottom = 192),
            line("b. May 2014", confidence = 0.92f, left = 260, top = 212, right = 490, bottom = 244),
            line("November 2010", confidence = 0.90f, left = 260, top = 264, right = 520, bottom = 296)
        )
        val glyphlessResult = ConfidenceClassifier.classifyBlocks(OcrResult(glyphlessAlignedLines, ""), imageWidth = 1400).first()
        assertEquals(listOf("A) November 2013", "B) May 2014", "C) November 2010"), glyphlessResult.options)

        // Genuine multi-line wrapped Option B must NOT be split into Option C
        val wrappedOptionLines = listOf(
            line("What is Moodle primarily designed for?", confidence = 0.93f, left = 240, top = 60, right = 820, bottom = 92),
            line("a. Static document archiving only", confidence = 0.92f, left = 260, top = 160, right = 760, bottom = 192),
            line("b. An open-source learning platform built to", confidence = 0.92f, left = 260, top = 212, right = 1120, bottom = 244),
            line("support collaborative online courses worldwide", confidence = 0.91f, left = 310, top = 250, right = 1080, bottom = 282),
            line("c. Spreadsheet accounting", confidence = 0.92f, left = 260, top = 306, right = 680, bottom = 338)
        )
        val wrappedResult = ConfidenceClassifier.classifyBlocks(OcrResult(wrappedOptionLines, ""), imageWidth = 1400).first()
        assertEquals(
            listOf(
                "A) Static document archiving only",
                "B) An open-source learning platform built to support collaborative online courses worldwide",
                "C) Spreadsheet accounting"
            ),
            wrappedResult.options
        )
    }

    @Test
    fun `clipped radio glyphs Da Db Dc and calculated multi-choice never misclassify as SHORT_ANSWER`() {
        val lines = listOf(
            line("This is an example of a calculated multi-choice question. What is its area?", confidence = 0.90f, left = 40, top = 60, right = 1100, bottom = 95),
            line("elect one:", confidence = 0.85f, left = 40, top = 160, right = 180, bottom = 190),
            line("Da. 119", confidence = 0.88f, left = 40, top = 210, right = 160, bottom = 242),
            line("Db. 10", confidence = 0.88f, left = 40, top = 260, right = 140, bottom = 292),
            line("Dc. 24", confidence = 0.88f, left = 40, top = 310, right = 140, bottom = 342),
            line("Of.There is no space after dot", confidence = 0.89f, left = 40, top = 360, right = 420, bottom = 392)
        )
        val result = ConfidenceClassifier.classifyBlocks(OcrResult(lines, ""), imageWidth = 1400).first()
        assertEquals(QuestionType.SINGLE_CHOICE, result.questionType)
        assertEquals(
            listOf("A) 119", "B) 10", "C) 24", "F) There is no space after dot"),
            result.options
        )
    }

    @Test
    fun `ml regression nlp and cloud sigma formulas retain symbols classify accurately and avoid PDF stripping`() {
        val lines = listOf(
            // Q1: ML Regression formula MCQ with dense math operators and Greek symbols
            line("Question 1", confidence = 0.94f, left = 40, top = 40, right = 180, bottom = 75),
            line("Ridge loss J(θ) = (1/2n) ∑ (yᵢ - wᵀxᵢ)² + λ ∑ wⱼ². Correct gradient step?", confidence = 0.91f, left = 260, top = 40, right = 1280, bottom = 75),
            line("a. θ := θ - α [ (1/n) ∑ (wᵀxᵢ - yᵢ)xᵢ +", confidence = 0.90f, left = 260, top = 110, right = 1100, bottom = 145),
            line("2λw ]", confidence = 0.89f, left = 310, top = 148, right = 430, bottom = 180),
            line("b. MSE = √((1/n) ∑ (yᵢ - ŷᵢ)²)", confidence = 0.91f, left = 260, top = 198, right = 880, bottom = 232),
            line("c. RMSE ≤ R²", confidence = 0.90f, left = 260, top = 246, right = 600, bottom = 280),
            line("Check", confidence = 0.92f, left = 260, top = 300, right = 350, bottom = 332),
            // Q2: NLP Transformer + Perplexity numerical without explicit "Answer:" label
            line("Question 2", confidence = 0.94f, left = 40, top = 420, right = 180, bottom = 455),
            line("In NLP Attention(Q, K, V) = softmax((QKᵀ)/√d_k)V. Compute the perplexity when ∑ log₂ P(wₜ) = -12 for N = 4 tokens.", confidence = 0.92f, left = 260, top = 420, right = 1320, bottom = 460),
            line("Check", confidence = 0.91f, left = 260, top = 490, right = 350, bottom = 522),
            // Q3: Cloud SLA multi-select
            line("Question 3", confidence = 0.94f, left = 40, top = 600, right = 180, bottom = 635),
            line("Cloud cluster has λ = 120 req/s, latency W = 0.05 s (L = λW), SLA A = 1 - Π(1 - Aᵢ). Select one or more:", confidence = 0.91f, left = 260, top = 600, right = 1320, bottom = 640),
            line("□ a. Mean concurrent requests L = 6.0", confidence = 0.90f, left = 260, top = 690, right = 820, bottom = 724),
            line("□ b. Series uptime A_sys ≤ min(A₁, A₂)", confidence = 0.91f, left = 260, top = 740, right = 840, bottom = 774)
        )

        val blocks = ConfidenceClassifier.classifyBlocks(OcrResult(lines, ""), imageWidth = 1400)
        assertEquals(3, blocks.size)

        val mlMcq = blocks[0]
        assertEquals(ProcessingMode.TEXT_EXTRACTED, mlMcq.mode)
        assertEquals(QuestionType.SINGLE_CHOICE, mlMcq.questionType)
        assertEquals(3, mlMcq.options.size)
        assertTrue(mlMcq.questionText.contains("∑"))
        assertTrue(mlMcq.options[0].contains("+ 2λw"))

        val nlpNum = blocks[1]
        assertEquals(ProcessingMode.TEXT_EXTRACTED, nlpNum.mode)
        assertEquals(QuestionType.SHORT_ANSWER, nlpNum.questionType)
        assertTrue(nlpNum.questionText.contains("Attention"))

        val cloudMs = blocks[2]
        assertEquals(ProcessingMode.TEXT_EXTRACTED, cloudMs.mode)
        assertEquals(QuestionType.MULTI_SELECT, cloudMs.questionType)
        assertEquals(2, cloudMs.options.size)
    }

    private fun moodleTrueFalseLines(): List<OcrLineResult> = listOf(
        line("This is an example of a True/False question type.", confidence = 0.88f, left = 40, top = 40, right = 680, bottom = 80),
        line("This picture represents the release of Moodle 2.1. True or false?", confidence = 0.91f, left = 40, top = 100, right = 720, bottom = 140),
        line("Selectone:", confidence = 0.78f, left = 40, top = 630, right = 180, bottom = 660),
        line("OTrue", confidence = 0.73f, left = 40, top = 670, right = 140, bottom = 700),
        line("OFalse", confidence = 0.76f, left = 40, top = 710, right = 150, bottom = 740),
        line("Check", confidence = 0.85f, left = 40, top = 770, right = 130, bottom = 800)
    )
}
