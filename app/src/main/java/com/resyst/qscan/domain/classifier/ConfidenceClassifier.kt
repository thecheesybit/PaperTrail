package com.resyst.qscan.domain.classifier

import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.OcrResult
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RectBox
import java.util.Locale

/** Classifies OCR output into text-extracted, hybrid-diagram, or image-fallback modes. */
object ConfidenceClassifier {

    private const val MIN_MEAN_CONFIDENCE = 0.68f
    private const val MIN_P20_CONFIDENCE = 0.48f
    private const val MIN_MATCHING_MEAN_CONFIDENCE = 0.65f
    private const val MIN_MATCHING_P20_CONFIDENCE = 0.45f
    private const val MIN_ALNUM_RATIO = 0.60f
    private const val MIN_FORMULA_READABLE_RATIO = 0.50f
    private const val MIN_STEM_WITH_OPTIONS = 10
    private const val MIN_SHORT_ANSWER_STEM = 16
    private const val MIN_OPEN_ENDED_STEM = 20
    private const val MIN_OPEN_ENDED_CONFIDENCE = 0.74f
    private const val MAX_GLYPH_LINE_CHARS = 3
    private const val MIN_OPTION_MATCH_RATIO = 0.60f
    private const val MIN_SHORT_STEM_JACCARD = 0.80f
    private const val SHORT_STEM_TOKENS = 10
    private const val MIN_STEM_TOKENS = 4

    /** Result of evaluating OCR confidence, diagram overlap, and question structure. */
    data class ClassificationResult(
        val mode: ProcessingMode,
        val questionText: String,
        val options: List<String>,
        val meanConfidence: Float,
        val minConfidence: Float,
        val reason: String,
        val questionType: QuestionType,
        /** Text is usable but not fully trustworthy: show the whole question photo next to it in the PDF. */
        val attachFullImage: Boolean = false,
        /**
         * The card crop itself looks incomplete (no or one option, options starting at "b"): the PDF must
         * show the original uncropped photo so nothing the crop cut off is lost from the answer key.
         */
        val attachFullPhoto: Boolean = false
    )

    /** Evaluates an [OcrResult] and optional [diagramBox] into a [ClassificationResult]. */
    fun classify(ocrResult: OcrResult, diagramBox: RectBox? = null): ClassificationResult =
        classify(ocrResult.lines, diagramBox)

    /**
     * Splits an [OcrResult] into 2D spatial question blocks via [QuestionParser.parseSpatialBlocks]
     * and classifies each block independently, scoping [diagramBox] by vertical overlap.
     */
    fun classifyBlocks(
        ocrResult: OcrResult,
        imageWidth: Int = 1600,
        diagramBox: RectBox? = null
    ): List<ClassificationResult> {
        if (ocrResult.lines.isEmpty()) {
            return listOf(classify(emptyList<OcrLineResult>(), diagramBox))
        }

        val blocks = QuestionParser.extractSpatialBlocks(ocrResult.lines, imageWidth)
        if (blocks.isEmpty()) {
            return listOf(classify(ocrResult.lines, diagramBox))
        }

        val rawResults = blocks.map { block ->
            val blockDiagramBox = if (blocks.size > 1) {
                diagramBox?.takeIf { overlapsVertically(block.lines, it) }
            } else {
                diagramBox
            }
            classifyLines(
                ocrLines = block.lines,
                diagramBox = blockDiagramBox,
                preParsed = block.parsed
            ) { candidateLines ->
                QuestionParser.parseSpatialBlocks(candidateLines, imageWidth).firstOrNull()
                    ?: QuestionParser.parse(candidateLines)
            }
        }

        if (rawResults.size <= 1) return rawResults

        // Several broken fragments and no complete question: this is ONE question whose crop or OCR fell
        // apart (e.g. options a/c lost their labels). Keep it as a single page backed by the full photo so
        // the question count, and therefore the answer-key numbering, stays right.
        if (rawResults.all { it.mode == ProcessingMode.IMAGE_FALLBACK && it.options.size <= 1 }) {
            val first = rawResults.first()
            return listOf(
                first.copy(
                    questionText = rawResults.joinToString(" ") { it.questionText }.trim(),
                    options = rawResults.flatMap { it.options },
                    meanConfidence = rawResults.map { it.meanConfidence }.average().toFloat(),
                    minConfidence = rawResults.minOf { it.minConfidence },
                    reason = "Fallback to full photo: ${rawResults.size} incomplete fragments of one question",
                    questionType = QuestionType.UNKNOWN,
                    attachFullImage = false,
                    attachFullPhoto = true
                )
            )
        }

        val hasStructured = rawResults.any {
            it.mode == ProcessingMode.TEXT_EXTRACTED || it.mode == ProcessingMode.HYBRID_DIAGRAM
        }
        if (!hasStructured) return rawResults

        // Drop cut-off fragments (e.g. a lone "C) 24" or half-stem with 1 option) only at the very top or
        // bottom edge of the frame; any other low-confidence block is a real question kept as IMAGE_FALLBACK.
        val topIndex = blocks.indices.minByOrNull { blocks[it].lines.minOf { l -> l.box.top } }
        val bottomIndex = blocks.indices.maxByOrNull { blocks[it].lines.maxOf { l -> l.box.bottom } }
        return rawResults.filterIndexed { index, result ->
            !(index == topIndex || index == bottomIndex) || !isCutOffFragment(result)
        }.ifEmpty { rawResults }
    }

    private fun isCutOffFragment(result: ClassificationResult): Boolean =
        result.mode == ProcessingMode.IMAGE_FALLBACK &&
            result.questionText.length < MIN_OPEN_ENDED_STEM &&
            result.options.size <= 1

    /** Evaluates OCR lines and optional [diagramBox] into a [ClassificationResult]. */
    fun classify(ocrLines: List<OcrLineResult>, diagramBox: RectBox? = null): ClassificationResult =
        classifyLines(ocrLines = ocrLines, diagramBox = diagramBox) { QuestionParser.parse(it) }

    private fun classifyLines(
        ocrLines: List<OcrLineResult>,
        diagramBox: RectBox? = null,
        preParsed: QuestionParser.ParseResult? = null,
        parseCandidate: (List<OcrLineResult>) -> QuestionParser.ParseResult
    ): ClassificationResult {
        if (ocrLines.isEmpty()) {
            return ClassificationResult(
                mode = ProcessingMode.IMAGE_FALLBACK,
                questionText = "",
                options = emptyList(),
                meanConfidence = 0f,
                minConfidence = 0f,
                reason = "No text detected",
                questionType = QuestionType.UNKNOWN
            )
        }

        // Reject giant false-positive diagram boxes that cover >55% of all OCR lines or swallow >=2 option lines.
        val insideLines = if (diagramBox == null) emptyList() else ocrLines.filter { isCenterInside(it.box, diagramBox) }
        val coversTextBody = diagramBox != null && (
            insideLines.size * 100 > ocrLines.size * 55 ||
                insideLines.count { QuestionParser.looksLikeOptionLine(it.text) } >= 2
            )
        val nonDiagramLines = if (diagramBox == null || coversTextBody) {
            ocrLines
        } else {
            ocrLines.filterNot { line ->
                val trimmed = line.text.trim()
                isCenterInside(line.box, diagramBox) &&
                    !QuestionParser.looksLikeOptionLine(trimmed) &&
                    trimmed.length <= 18 &&
                    !trimmed.contains('?')
            }
        }
        val useDiagram = diagramBox != null &&
            !coversTextBody &&
            nonDiagramLines.size >= 2 &&
            nonDiagramLines.size * 5 >= ocrLines.size * 2

        val candidateLines = if (useDiagram) nonDiagramLines else ocrLines
        val contentLines = candidateLines.filterNot {
            QuestionParser.isBoilerplate(it.text) || QuestionParser.isAssessmentChromeForRedaction(it.text)
        }
        // One low-confidence glyph line ("O", "()") must not drag p20 down; ignore tiny lines when others exist.
        val substantialLines = contentLines.filter { it.text.trim().length > MAX_GLYPH_LINE_CHARS }
        val scoredLines = when {
            substantialLines.isNotEmpty() -> substantialLines
            contentLines.isNotEmpty() -> contentLines
            else -> candidateLines
        }

        val meanConfidence = computeWeightedMeanConfidence(scoredLines)
        val p20Confidence = computePercentileConfidence(scoredLines, 0.20f)
        val hasFormulaTokens = containsMathematicalSymbols(scoredLines)
        val alnumRatio = computeReadableSymbolRatio(scoredLines, countMathSymbols = hasFormulaTokens)
        val minReadableRequired = if (hasFormulaTokens) MIN_FORMULA_READABLE_RATIO else MIN_ALNUM_RATIO
        val parsed = if (preParsed != null && candidateLines.size == ocrLines.size) {
            preParsed
        } else {
            parseCandidate(candidateLines)
        }

        val (minMeanRequired, minP20Required) = when (parsed.questionType) {
            QuestionType.MATCHING_DROPDOWN -> MIN_MATCHING_MEAN_CONFIDENCE to MIN_MATCHING_P20_CONFIDENCE
            else -> MIN_MEAN_CONFIDENCE to MIN_P20_CONFIDENCE
        }

        val hasStructure = !parsed.hasBrokenMathOptions &&
            !parsed.hasUnparsedOptions &&
            hasValidStructure(parsed, meanConfidence)

        val confident = meanConfidence >= minMeanRequired &&
            p20Confidence >= minP20Required &&
            alnumRatio >= minReadableRequired &&
            hasStructure

        val cutOff = cropLooksCutOff(parsed)

        if (confident) {
            val suspicion = sourceImageReason(parsed)
            val attachPhoto = !useDiagram && suspicion != null && cutOff == null
            val fullPhoto = cutOff != null
            val mode = if (useDiagram || attachPhoto || fullPhoto) {
                ProcessingMode.HYBRID_DIAGRAM
            } else {
                ProcessingMode.TEXT_EXTRACTED
            }
            val reason = when {
                useDiagram ->
                    "Confident ${parsed.questionType.name} extraction with diagram (mean=${formatPct(meanConfidence)}, p20=${formatPct(p20Confidence)})"
                fullPhoto ->
                    "Text extracted with full photo attached: $cutOff (mean=${formatPct(meanConfidence)}, options=${parsed.options.size})"
                attachPhoto ->
                    "Text extracted with question photo attached: $suspicion (mean=${formatPct(meanConfidence)}, options=${parsed.options.size})"
                else ->
                    "Confident ${parsed.questionType.name} extraction (mean=${formatPct(meanConfidence)}, options=${parsed.options.size})"
            }
            return ClassificationResult(
                mode = mode,
                questionText = parsed.questionText,
                options = parsed.options,
                meanConfidence = meanConfidence,
                minConfidence = p20Confidence,
                reason = reason,
                questionType = parsed.questionType,
                attachFullImage = attachPhoto,
                attachFullPhoto = fullPhoto
            )
        }

        val failureReasons = buildFailureReasons(
            meanConfidence = meanConfidence,
            minMeanRequired = minMeanRequired,
            p20Confidence = p20Confidence,
            minP20Required = minP20Required,
            alnumRatio = alnumRatio,
            minReadableRequired = minReadableRequired,
            hasStructure = hasStructure,
            parsed = parsed
        )
        return ClassificationResult(
            mode = ProcessingMode.IMAGE_FALLBACK,
            questionText = parsed.questionText,
            options = parsed.options,
            meanConfidence = meanConfidence,
            minConfidence = p20Confidence,
            reason = if (cutOff != null) {
                "Fallback to full photo ($cutOff): ${failureReasons.joinToString("; ")}"
            } else {
                "Fallback to original image: ${failureReasons.joinToString("; ")}"
            },
            questionType = parsed.questionType,
            attachFullPhoto = cutOff != null
        )
    }

    /** Why the card crop probably lost part of the question (stem or first options), or null. */
    internal fun cropLooksCutOff(parsed: QuestionParser.ParseResult): String? {
        if (parsed.questionType == QuestionType.MATCHING_DROPDOWN ||
            parsed.questionType == QuestionType.SHORT_ANSWER ||
            parsed.questionType == QuestionType.ESSAY_OR_CLOZE
        ) return null
        if (parsed.options.size < 2) return "only ${parsed.options.size} option(s) found"
        val firstLabel = parsed.options.first().firstOrNull()?.uppercaseChar()
        if (firstLabel != null && firstLabel != 'A' && firstLabel != '1' && parsed.options.first().getOrNull(1) == ')') {
            return "options start at $firstLabel"
        }
        if (parsed.questionText.isBlank()) return "no question text"
        return null
    }

    private val unreadableSymbolRegexes = listOf(
        Regex("""\(\s*\?|\?\s*\)"""),                                   // "(Cos ?)": a glyph OCR could not read
        Regex("""\(\s*\)"""),                                              // "()": the symbol vanished entirely
        Regex("""\b(?:sin|cos|tan|cot|sec|cosec|log|ln)\s*[)/]""", RegexOption.IGNORE_CASE), // "(Sin )/"
        Regex("""\uFFFD""")
    )
    private val optionLabelPrefixRegex = Regex("""^[A-Ha-h1-6]\)\s*""")

    /** Why the typed text alone may mislead an answer-key reader, or null when it reads cleanly. */
    internal fun sourceImageReason(parsed: QuestionParser.ParseResult): String? {
        val texts = listOf(parsed.questionText) + parsed.options
        if (texts.any { t -> unreadableSymbolRegexes.any { it.containsMatchIn(t) } }) {
            return "symbols OCR could not read"
        }
        val bodies = parsed.options.map { opt ->
            opt.replace(optionLabelPrefixRegex, "").lowercase().filter { it.isLetterOrDigit() }
        }.filter { it.isNotEmpty() }
        if (bodies.size != bodies.toSet().size) return "two options read identically"
        return null
    }

    private fun overlapsVertically(lines: List<OcrLineResult>, diagramBox: RectBox): Boolean {
        if (lines.isEmpty()) return false
        val blockTop = lines.minOf { it.box.top }
        val blockBottom = lines.maxOf { it.box.bottom }
        return blockTop <= diagramBox.bottom && blockBottom >= diagramBox.top
    }

    private fun hasValidStructure(
        parsed: QuestionParser.ParseResult,
        meanConfidence: Float
    ): Boolean = when (parsed.questionType) {
        QuestionType.MATCHING_DROPDOWN -> parsed.options.size >= 2
        QuestionType.SHORT_ANSWER -> parsed.questionText.length >= MIN_SHORT_ANSWER_STEM
        QuestionType.SINGLE_CHOICE,
        QuestionType.MULTI_SELECT,
        QuestionType.TRUE_FALSE ->
            parsed.questionText.length >= MIN_STEM_WITH_OPTIONS && parsed.options.size >= 2
        QuestionType.ESSAY_OR_CLOZE,
        QuestionType.UNKNOWN ->
            parsed.questionText.length >= MIN_STEM_WITH_OPTIONS &&
                (parsed.options.size >= 2 ||
                    (parsed.questionText.length >= MIN_OPEN_ENDED_STEM && meanConfidence >= MIN_OPEN_ENDED_CONFIDENCE))
    }

    private fun computeWeightedMeanConfidence(lines: List<OcrLineResult>): Float {
        var weightedSum = 0f
        var weightTotal = 0
        for (line in lines) {
            val w = line.text.trim().length.coerceAtLeast(1)
            weightedSum += line.confidence * w
            weightTotal += w
        }
        return if (weightTotal == 0) 0f else weightedSum / weightTotal
    }

    private fun computePercentileConfidence(lines: List<OcrLineResult>, percentile: Float): Float {
        val sorted = lines.map { it.confidence }.sorted()
        if (sorted.isEmpty()) return 0f
        val idx = ((sorted.size - 1) * percentile).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private fun isCenterInside(box: RectBox, container: RectBox): Boolean {
        val centerX = (box.left + box.right) / 2f
        val centerY = (box.top + box.bottom) / 2f
        return centerX >= container.left &&
            centerX <= container.right &&
            centerY >= container.top &&
            centerY <= container.bottom
    }

    private fun containsMathematicalSymbols(lines: List<OcrLineResult>): Boolean =
        lines.any { line ->
            line.text.any { it in UNICODE_MATH_SYMBOLS || it == '=' }
        }

    private fun computeReadableSymbolRatio(
        lines: List<OcrLineResult>,
        countMathSymbols: Boolean
    ): Float {
        var totalNonWhitespace = 0
        var readableCount = 0
        var alnumCount = 0
        for (line in lines) {
            for (ch in line.text) {
                if (!ch.isWhitespace()) {
                    totalNonWhitespace++
                    if (ch.isLetterOrDigit()) {
                        alnumCount++
                        readableCount++
                    } else if (countMathSymbols && ch in FORMULA_READABLE_CHARS) {
                        readableCount++
                    }
                }
            }
        }
        if (totalNonWhitespace == 0 || alnumCount < 3) return 0f
        return readableCount.toFloat() / totalNonWhitespace
    }

    private val UNICODE_MATH_SYMBOLS = setOf(
        'Σ', '∑', '∏', '√', '∇', '∂', '∫', 'θ', 'λ', 'α', 'β', 'γ', 'σ', 'μ',
        'ε', 'Δ', 'π', 'ω', 'η', 'ŷ', '²', '³', 'ᵢ', 'ⱼ', '≤', '≥', '≠', '≈', '∞', '×', '÷', '→', '−', '∈'
    )

    private val FORMULA_READABLE_CHARS = UNICODE_MATH_SYMBOLS + setOf(
        '=', '+', '-', '*', '/', '(', ')', '[', ']', '{', '}', '^', '_', '|', '<', '>'
    )

    private fun buildFailureReasons(
        meanConfidence: Float,
        minMeanRequired: Float,
        p20Confidence: Float,
        minP20Required: Float,
        alnumRatio: Float,
        minReadableRequired: Float,
        hasStructure: Boolean,
        parsed: QuestionParser.ParseResult
    ): List<String> {
        val reasons = mutableListOf<String>()
        if (meanConfidence < minMeanRequired) {
            reasons.add("mean confidence ${formatPct(meanConfidence)} < ${formatPct(minMeanRequired)}")
        }
        if (p20Confidence < minP20Required) {
            reasons.add("p20 confidence ${formatPct(p20Confidence)} < ${formatPct(minP20Required)}")
        }
        if (alnumRatio < minReadableRequired) {
            reasons.add("alphanumeric ratio ${formatPct(alnumRatio)} < ${formatPct(minReadableRequired)}")
        }
        if (!hasStructure) {
            val hint = when {
                parsed.hasBrokenMathOptions -> ", broken option rows"
                parsed.hasUnparsedOptions -> ", options may not have parsed"
                else -> ""
            }
            reasons.add("insufficient question structure (stem=${parsed.questionText.length} chars, options=${parsed.options.size}$hint)")
        }
        return reasons
    }

    /**
     * Returns true when two extracted blocks represent the same question (e.g., overlapping
     * scrolled captures) while keeping calculated-question numeric variants and distinct
     * short statements (e.g. "Norming..." vs "Forming...") distinct.
     */
    fun areDuplicateQuestions(
        stemA: String,
        optionsA: List<String>,
        stemB: String,
        optionsB: List<String>
    ): Boolean {
        if (!stemsMatch(stemA, stemB)) return false
        if (optionNumbersConflict(optionsA, optionsB)) return false
        if (optionsA.size >= 2 && optionsB.size >= 2) return optionsMostlyMatch(optionsA, optionsB)
        return true
    }

    private fun stemsMatch(stemA: String, stemB: String): Boolean {
        val tokensA = tokenizeSignificant(stemA)
        val tokensB = tokenizeSignificant(stemB)
        val minSize = minOf(tokensA.size, tokensB.size)
        if (minSize == 0) return false
        if (minSize < MIN_STEM_TOKENS) return normalizeText(stemA) == normalizeText(stemB)

        if (extractNumbers(stemA) != extractNumbers(stemB)) return false

        val intersection = tokensA.intersect(tokensB).size
        val unionSize = tokensA.union(tokensB).size.coerceAtLeast(1)
        val jaccard = intersection.toFloat() / unionSize.toFloat()
        if (minSize < SHORT_STEM_TOKENS) return jaccard >= MIN_SHORT_STEM_JACCARD
        val containment = intersection.toFloat() / minSize.toFloat()
        return containment >= 0.85f && jaccard >= 0.72f
    }

    /** Option numbers must be compatible: one capture may be a cropped subset, but not a different variant. */
    private fun optionNumbersConflict(optionsA: List<String>, optionsB: List<String>): Boolean {
        val numsA = optionNumbers(optionsA)
        val numsB = optionNumbers(optionsB)
        return numsA.isNotEmpty() && numsB.isNotEmpty() && !numsA.containsAll(numsB) && !numsB.containsAll(numsA)
    }

    /** Requires at least [MIN_OPTION_MATCH_RATIO] of the shorter option list to appear in the other. */
    private fun optionsMostlyMatch(optionsA: List<String>, optionsB: List<String>): Boolean {
        val tokensA = optionsA.map { optionTokens(it) }.filter { it.isNotEmpty() }
        val tokensB = optionsB.map { optionTokens(it) }.filter { it.isNotEmpty() }
        val (smaller, larger) = if (tokensA.size <= tokensB.size) tokensA to tokensB else tokensB to tokensA
        if (smaller.isEmpty()) return false
        val matched = smaller.count { a ->
            larger.any { b -> a == b || a.intersect(b).size >= minOf(a.size, b.size) }
        }
        return matched.toFloat() / smaller.size >= MIN_OPTION_MATCH_RATIO
    }

    private fun optionBody(option: String): String = option.replace(OPTION_LABEL_PREFIX, "")

    /** Option tokens keep one-character numerals/letters ("3", "x") that stem tokenizing drops. */
    private fun optionTokens(option: String): Set<String> =
        TOKEN_REGEX.findAll(optionBody(option).lowercase(Locale.US)).map { it.value }.toSet()

    private fun optionNumbers(options: List<String>): Set<String> =
        options.flatMap { extractNumbers(optionBody(it)) }.toSet()

    private fun normalizeText(text: String): String =
        TOKEN_REGEX.findAll(text.lowercase(Locale.US)).joinToString(" ") { it.value }

    private val OPTION_LABEL_PREFIX = Regex("""^\s*[A-Ha-h1-6][\)\.]\s*""")
    private val TOKEN_REGEX = Regex("""[a-z0-9]+""")

    private fun tokenizeSignificant(text: String): Set<String> {
        val stopWords = setOf(
            "is", "are", "was", "were", "the", "an", "in", "on", "of", "to", "for", "and", "or",
            "its", "it", "this", "that", "which", "your", "you"
        )
        return TOKEN_REGEX
            .findAll(text.lowercase(Locale.US))
            .map { it.value }
            .filter { it.length >= 2 && it !in stopWords }
            .toSet()
    }

    private fun extractNumbers(stem: String): List<String> =
        Regex("""\d+(?:\.\d+)?""")
            .findAll(stem)
            .map { it.value }
            .toList()

    private fun formatPct(value: Float): String =
        String.format(Locale.US, "%.0f%%", value * 100f)
}
