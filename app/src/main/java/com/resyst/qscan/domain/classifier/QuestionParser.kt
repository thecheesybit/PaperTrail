package com.resyst.qscan.domain.classifier

import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RectBox
import kotlin.math.abs

/** Pure-Kotlin parser that cleans LMS UI chrome and extracts a question stem and options. */
object QuestionParser {

    /** Structured result extracted from raw OCR text lines. */
    data class ParseResult(
        val questionText: String,
        val options: List<String>,
        val hasInteractiveDropdowns: Boolean,
        val questionType: QuestionType,
        val hasBrokenMathOptions: Boolean = false,
        /** True when options likely exist but failed to parse (a single option, or option-like rows left in the stem). */
        val hasUnparsedOptions: Boolean = false
    )

    /** Spatial question block pairing its constituent OCR lines with the parsed result. */
    internal data class SpatialBlock(
        val lines: List<OcrLineResult>,
        val parsed: ParseResult
    )

    private data class OptionMatch(
        val glyph: String,
        val label: String,
        val body: String
    )

    private val boilerplatePatterns: List<Regex> = listOf(
        """Tries\s*remaining\s*:.*""",
        """^Tries$""",
        """^remaining\s*:?\s*\d*$""",
        """^[\(\[]?\s*(?:re)?maining\s*:?\s*\d*$""",
        """^(?:[1lM]|Ll|1l|Il|M)?arked\s*[oc]u[lt]\s*[oc]f?[lt]?.*""",
        """^(?:Marked|arked)\s*[oc]u[lt]\s*[oc]f?[lt]?.*""",
        """^out\s+of(?:\s+\d+(?:\.\d+)?)?$""",
        """Not\s*yet\s*answered""",
        """^Compl[ea:]+[t:][ea]?$""",
        """^Started\s+on\s*:?\s*(?:\w+day\b|\d).*""",
        """^State\s*:?\s*(?:Finished|In\s+progress|Never\s+submitted|Not\s+yet\s+started)$""",
        """^Completed\s+on\s*:?\s*(?:\w+day\b|\d).*""",
        """^Time\s+taken\s*:?\s*\d+\s*(?:mins?|secs?|hours?|days?)\b.*""",
        """Flag\s*question""",
        """Clear\s*my\s*choice""",
        """[Ss]?elect\s*one(\s*or\s*more)?\s*:?""",
        """^Select\s+all(?:\s+that\s+apply)?\s*:?$""",
        """^[Ss]?ekect\s*(?:one|cne)\s*:?$""",
        """^Check$""",
        """Dashboard\s*/.*""",
        """Jump\s*to.*""",
        """^Informati?on$""",
        """^[QG]?uest[io]+n\s*\d+$""",
        """^(?:[1l]\s*)?Ne$""",
        """^(?:tries|ries|ies)$""",
        """^[a-z]?\s*:\s*\d+$""",
        """^\(?image\s+thanks\s+to\s+.*\)?$""",
        """^Answer\s*:?\s*[_\[\]\s]*$""",
        """^Next\s+page$""",
        """^Previous\s+page$""",
        """^[\uF106\u25B2\u25B3^]$"""
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    /** Unambiguous quiz chrome only; no numeric, time-of-day or `State` patterns (they hit real content). */
    private val redactionChromePatterns: List<Regex> = listOf(
        """^Time\s*left\s*:?(?:\s*\d.*)?$""",
        """^Quiz\s*navigation$""",
        """^Finish\s*attempt\b.*""",
        """^Tries\s*remaining\b.*""",
        """^(?:[1lM]|Ll|1l|Il|M)?arked\s*[oc]u[lt]\s*[oc]f?[lt]?.*""",
        """^Flag\s*question$""",
        """^Clear\s*my\s*choice$""",
        """^Check$""",
        """^Not\s*yet\s*answered$""",
        """^Answer\s*saved$""",
        """^[QG]?uest[io]+n\s*\d+$"""
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    /** Chrome fragments that may only be dropped when they sit in the left gutter of the card. */
    private val gutterFragmentPatterns: List<Regex> = listOf(
        """^0{2}$""",
        """^\d*\.00$""",
        """^Answer\s*saved$"""
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    /** Review/feedback lines that follow options and must never become options or option text. */
    private val trailingFeedbackPatterns: List<Regex> = listOf(
        """^The\s+correct\s+answers?\b.*""",
        """^Your\s+answer\b.*""",
        """^(?:Partially\s+)?Correct\.?$""",
        """^Incorrect\.?$""",
        """^Show\s+one\s+page\b.*""",
        """^Marks\s+for\s+this\s+submission\b.*"""
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    private val shortQuestionHeaderRegex = Regex(
        """^[QG]?uest[io]+n\s*\d+.*$|^(?:es|s)?tion\s*\d+$""",
        RegexOption.IGNORE_CASE
    )
    private val moodlePrimaryHeaderRegex = Regex(
        """^(?:[QG]?uest[io]+n|(?:es|s)?tion)\s*\d+(?:\s*[-:.)].*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val moodleSecondaryHeaderRegex = Regex(
        """^(?:Compl[ea:]+[t:][ea]?|(?:[1lM]|Ll|1l|Il)?arked\s*[oc]ut\s*[oc]f.*|Marked\s*out\s*of.*|[\(\[]?(?:re)?maining\s*:?\s*\d*|out\s+of(?:\s+\d+(?:\.\d+)?)?)$""",
        RegexOption.IGNORE_CASE
    )

    private val plainOrBracketOptionRegex = Regex(
        """^(\(\s*\)|\(\s*[Oo]\s*\)|\[\s*\])?\s*[\(\[]?([A-Ha-h]|[1-6])[\)\.\:]\s+(.+)$"""
    )
    private val radioPrefixedOptionRegex = Regex(
        """^([Oo0QqCcGgDde@©®□☐☑☒○◉●◎◯\-\*])(\s*)([A-Ha-h1-6])([\)\.\,])(\s+|(?=[A-Z0-9]))(.+)$"""
    )
    private val dotlessSequentialLetterOptionRegex = Regex(
        """^([Oo0○◯])\s?([a-h])\s+([A-Z0-9].+)$"""
    )
    private val dotlessSequentialDigitOptionRegex = Regex(
        """^([Oo0])\s*([2-6])\s+([A-Z0-9].+)$"""
    )
    private val plainOrBracketEmptyOptionRegex = Regex(
        """^(\(\s*\)|\(\s*[Oo]\s*\)|\[\s*\])?\s*[\(\[]?([A-Ha-h])[\)\.\:]\s*$"""
    )
    private val radioPrefixedEmptyOptionRegex = Regex(
        """^([Oo0QqCcGgDd@©®□☐☑☒○◉●◎◯\-\*])(\s*)([A-Ha-h])([\)\.])\s*$"""
    )

    private val ASCII_LIST_GLYPHS = setOf('-', '*')
    private val letterOrDigitRadioArtifacts =setOf('O', 'o', '0', 'Q', 'q', 'C', 'c', 'G', 'g', 'D', 'd')
    private val excludedTwoLetterOptionWords = setOf(
        "of", "or", "on", "in", "is", "it", "if", "to", "do", "go", "so", "no",
        "at", "as", "an", "by", "be", "he", "me", "we", "us", "up", "my", "ok", "id", "da", "de"
    )

    private val leadingQuestionPrefixRegex = Regex(
        """^(?:(?:[QG]?uest[io]+n\s+\d+\s*[-:.)]\s*|\d+\s*[.)]\s+(?=\p{L}))|Marked\s+[oc]u[lt]\s+[oc]f?[lt]?\s+(?:\d+(?:\.\d+)?\s+)?|00\s+)""",
        RegexOption.IGNORE_CASE
    )

    private val numberedPrefixOnlyRegex = Regex(
        """^(?:[QG]?uest[io]+n\s+\d+\s*[-:.)]|Q\s*\d+\s*[-:.)]|\d+[.)])\s+.+$""",
        RegexOption.IGNORE_CASE
    )

    private val standaloneTrueFalseRegex = Regex(
        """^(?:(?:[Oo0QqCcGg@©®□☐☑☒○◉●◎◯\-\*]|\(\)|\[\s*\])\s*)?(True|False)\.?$""",
        RegexOption.IGNORE_CASE
    )
    private val inlineRadioSplitRegex = Regex(
        """\s+(?=(?:[○◉●◎◯□☐☑☒]\s*(?:[A-Ha-h]|[1-6])[\)\.\,]|[Oo0]\s*[1-6][\)\.\,])\s+\S|[Oo0][2-6]\s+[A-Z]\p{L})"""
    )

    private val optionLabelRegex = Regex("""^[A-Ha-h1-6]\)\s*""")
    private val existingNumberedRowRegex = Regex("""^\d+[.)]\s*""")

    private val trailingMarkedChromeRegex = Regex(
        """\s+Marked\s+[oc]u[lt]\s+[oc]f?[lt]?(?:\s+\d+(?:\.\d+)?)?\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val inlineChooseEllipsisRegex = Regex(
        """(?:\s*(?:->|→|=>|—|-|:)\s*)?\bChoose\s*(?:\.{2,}|…)(?:\s*[v▼▾⌄*+|]+)*|\bChoose\.(?:\s*[v▼▾⌄*+|]+|\s*$)""",
        RegexOption.IGNORE_CASE
    )
    private val trailingChooseRegex = Regex(
        """(?:\s*(?:->|→|=>|—|-|:)\s*|\s{2,})Choose(?:\s*[v▼▾⌄*+|.]*)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val standaloneChooseRegex = Regex(
        """^Choose(?:\s*[v▼▾⌄*+|.]+)?$""",
        RegexOption.IGNORE_CASE
    )
    private val trailingCapChooseRegex = Regex("""\s+Choose(?:\s*[v▼▾⌄*+|]+)*\s*$""")
    private val trailingDropdownSymbolRegex = Regex("""\s*[▼▾⌄]+\s*$|\s+[v*+|]\s*$""")
    private val standaloneDropdownSymbolRegex = Regex("""^[*+v▼▾⌄|]+$""")

    private val dropdownChoiceLeadingGlyphRegex = Regex("""^(?:[✓✔☑•●○▸▹►▼▾⌄]+\s*|-\s+)""")
    private val leadingOptionArtifactRegex = Regex(
        """^(?:[□☐☑☒○◉●◎•▸▹►@©®\-\*]|\(\)|\[\s*\])\s*|^(?:[Oo0QqCcGg][aA][\)\.]?|[Oo0QqGg@4][\)\.]|[aA][\)\.])\s+"""
    )
    private val corruptedOptionPrefixRegex = Regex(
        """^([A-Za-z0-9@©®□☐☑☒○◉●◎\(]{1,3})([\)\.\:]?)\s+(.+)$"""
    )
    private val whitespaceRunRegex = Regex("""\s+""")

    private const val NEW_OPTION_PROB_THRESHOLD = 0.65f

    private val optionConfusionTokens: Map<Char, Set<String>> = mapOf(
        'A' to setOf("a", "4", "@", "qa", "oa", "aa", "q"),
        'B' to setOf("b", "8", "6", "ob", "qb"),
        'C' to setOf("c", "g", "q", "(", "oc", "qc", "og"),
        'D' to setOf("d", "cl", "ol", "od", "qd", "o"),
        'E' to setOf("e", "oe", "qe", "c"),
        'F' to setOf("f", "of", "qf")
    )

    private val danglingPhraseConnectors = setOf(
        "the", "a", "an", "of", "to", "in", "on", "for", "with", "and", "or",
        "by", "at", "is", "are", "was", "were", "that", "which", "as", "from",
        "before", "after", "when", "if", "into", "their", "its", "this", "these"
    )

    /** Whole-prompt multi-select markers; prose such as "more than one local minimum" must not match. */
    private val multiSelectPromptRegex = Regex(
        """^(?:[Ss]?elect|choose)\s*one\s*or\s*more\b|^select\s+all\s+that\s+apply\b""",
        RegexOption.IGNORE_CASE
    )

    private const val TRAILING_GAP_MULTIPLIER = 2.0f
    private const val MIN_TRAILING_OPTION_ROWS = 2
    private const val MAX_UNLABELED_OPTION_ROW_CHARS = 50

    private val shortAnswerHints = listOf(
        "answer:",
        "short answer",
        "numerical",
        "simple calculated",
        "calculated question",
        "write your answer",
        "write an integer",
        "write only integer",
        "write a numerical",
        "correct to one decimal",
        "correct to two decimal",
        "round to",
        "decimal places",
        "compute the",
        "calculate the",
        "evaluate the",
        "find the value",
        "determine the value",
        "estimate the",
        "what is the mse",
        "what is the rmse",
        "what is the entropy",
        "what is the perplexity",
        "what is the throughput",
        "what is the availability",
        "what is the latency",
        "answer should be",
        "essay"
    )

    private val choiceOverridesShortAnswerHints = listOf(
        "multi-choice",
        "multiple choice",
        "multiple-choice",
        "choice of answers",
        "select one",
        "select all",
        "choose one",
        "choose all"
    )

    /** Parses OCR line results into a cleaned question stem, options list, dropdown flag, and [QuestionType]. */
    @JvmName("parseOcrLines")
    fun parse(lines: List<OcrLineResult>): ParseResult = parseWithGaps(lines)

    /**
     * Parses OCR lines using 2D spatial layout analysis: sorts and merges visual rows,
     * removes left-sidebar LMS chrome, splits multi-question captures, and rescues unlabeled Option A.
     */
    fun parseSpatialBlocks(
        ocrLines: List<OcrLineResult>,
        imageWidth: Int = 1600
    ): List<ParseResult> = extractSpatialBlocks(ocrLines, imageWidth).map { it.parsed }

    /** Extracts 2D-ordered question blocks paired with their [ParseResult], including Option-A rescue. */
    internal fun extractSpatialBlocks(
        ocrLines: List<OcrLineResult>,
        imageWidth: Int = 1600
    ): List<SpatialBlock> {
        if (ocrLines.isEmpty()) return emptyList()

        val reviewContext = QuizChrome.hasReviewContext(ocrLines.map { it.text })
        val topMost = ocrLines.minByOrNull { it.box.top }
        val preprocessed = ocrLines.mapNotNull { raw ->
            val cleanedText = cleanOcrLineText(raw.text)
            when {
                cleanedText.isEmpty() -> null
                // "Tirne": the clipped "Time left" box at the very top edge of the crop.
                raw === topMost && isClippedTimerWord(cleanedText) -> null
                else -> reinterpretFragment(raw.copy(text = cleanedText))
            }
        }.flatMap { line ->
            val cleaned = QuizChrome.clean(line.text, reviewContext)
            val text = when (cleaned.kind) {
                QuizChrome.Kind.CONTENT -> stripTrailingNavChrome(cleaned.text)
                else -> line.text
            }
            val parts = splitInlineRadioOptions(text)
            if (parts.size <= 1) {
                listOf(if (text == line.text) line else line.copy(text = text))
            } else {
                val h = ((line.box.bottom - line.box.top) / parts.size.coerceAtLeast(1)).coerceAtLeast(1)
                parts.mapIndexed { idx, part ->
                    line.copy(
                        text = part,
                        box = line.box.copy(
                            top = line.box.top + idx * h,
                            bottom = if (idx == parts.lastIndex) line.box.bottom else line.box.top + (idx + 1) * h
                        )
                    )
                }
            }
        }

        val medianHeight = computeMedianHeight(preprocessed)
        val visualRows = buildVisualRows(preprocessed, medianHeight, imageWidth)
        val rawBlocks = splitIntoQuestionBlocks(visualRows, medianHeight)
        val nonEmptyBlocks = rawBlocks.filter { block ->
            block.any { !isBoilerplate(it.text) }
        }.ifEmpty { rawBlocks }

        return nonEmptyBlocks.map { block ->
            parseBlockWithOptionRecovery(block, medianHeight)
        }
    }

    /** Parses raw text lines into a cleaned question stem, options list, dropdown flag, and [QuestionType]. */
    fun parse(lines: List<String>): ParseResult = parseEntries(
        lines.flatMap { it.lines() }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LineEntry(it, largeGapBefore = false) }
    )

    /** Spatial-aware parse: lines separated from the previous line by a large vertical gap never glue onto an option. */
    private fun parseWithGaps(lines: List<OcrLineResult>): ParseResult {
        val medianHeight = computeMedianHeight(lines)
        val entries = mutableListOf<LineEntry>()
        var previous: OcrLineResult? = null
        for (line in lines) {
            val gap = previous?.let { line.box.top - it.box.bottom } ?: 0
            val isLargeGap = gap > medianHeight * TRAILING_GAP_MULTIPLIER
            line.text.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { idx, text ->
                entries.add(LineEntry(text, largeGapBefore = isLargeGap && idx == 0))
            }
            previous = line
        }
        return parseEntries(entries)
    }

    private fun parseEntries(nonEmptyEntries: List<LineEntry>): ParseResult {
        val rawLines = nonEmptyEntries.map { it.text }
        val reviewContext = QuizChrome.hasReviewContext(rawLines)
        var hasSelectMultiChrome = false
        var hasSelectOneChrome = false
        var hasAnswerBoxChrome = false

        // Between a "Select one:" cue and the first option only option rows are expected; tiny OCR debris
        // there (a blank "______" read as "of", a radio ring read as "o") must not glue onto the stem.
        var awaitingFirstOptionAfterCue = false
        val expandedEntries = nonEmptyEntries.flatMap { entry ->
            val cleaned = QuizChrome.clean(entry.text, reviewContext)
            when (cleaned.kind) {
                QuizChrome.Kind.DROP,
                QuizChrome.Kind.QUESTION_HEADER -> emptyList()
                QuizChrome.Kind.SELECT_ONE -> {
                    hasSelectOneChrome = true
                    awaitingFirstOptionAfterCue = true
                    emptyList()
                }
                QuizChrome.Kind.SELECT_MULTI -> {
                    hasSelectMultiChrome = true
                    awaitingFirstOptionAfterCue = true
                    emptyList()
                }
                QuizChrome.Kind.ANSWER_BOX -> {
                    hasAnswerBoxChrome = true
                    emptyList()
                }
                QuizChrome.Kind.CONTENT -> {
                    val text = stripTrailingNavChrome(cleaned.text)
                    val parts = splitInlineRadioOptions(text)
                    parts.mapIndexedNotNull { idx, part ->
                        when {
                            isChromeLine(part) -> null
                            awaitingFirstOptionAfterCue && isOptionCueDebris(part) -> null
                            else -> {
                                if (awaitingFirstOptionAfterCue && isOptionOrChoiceLine(part)) {
                                    awaitingFirstOptionAfterCue = false
                                }
                                LineEntry(part, largeGapBefore = entry.largeGapBefore && idx == 0)
                            }
                        }
                    }
                }
            }
        }

        val nonEmptyLines = expandedEntries.map { it.text }
        val chooseCount = nonEmptyLines.count { stripDropdownPlaceholder(it).first }
        val hasInteractiveDropdowns = chooseCount >= 2

        val filteredEntries = expandedEntries

        if (hasInteractiveDropdowns) {
            val (matchingStem, matchingRows) = parseMatchingDropdown(filteredEntries.map { it.text })
            return ParseResult(
                questionText = matchingStem,
                options = matchingRows,
                hasInteractiveDropdowns = true,
                questionType = QuestionType.MATCHING_DROPDOWN
            )
        }

        val collector = OptionCollector()
        filteredEntries.forEach { collector.accept(it) }
        collector.finish()

        val questionLines = collector.stem
        val options = collector.options
        if (options.isEmpty()) {
            extractTrueFalseOptions(questionLines, options)
        }

        val rawStem = questionLines.joinToString(" ").trim()
        val cleanedStem = withBlankMarker(
            normalizeMoodleLabel(
                leadingQuestionPrefixRegex.replaceFirst(stripLeadingDebris(rawStem), "")
                    .replace(trailingMarkedChromeRegex, "")
                    .trim()
            ),
            hasOptions = options.size >= 2
        )

        val hasMultiSelectHint = hasSelectMultiChrome || rawLines.any(::isMultiSelectPrompt)
        val hasExplicitChoiceOverride = hasSelectOneChrome || hasSelectMultiChrome || rawLines.any { line ->
            choiceOverridesShortAnswerHints.any { hint -> line.contains(hint, ignoreCase = true) }
        }
        val hasShortAnswerHint = !hasExplicitChoiceOverride && (hasAnswerBoxChrome || rawLines.any { line ->
            shortAnswerHints.any { hint -> line.contains(hint, ignoreCase = true) }
        })

        val questionType = resolveQuestionType(
            options = options,
            hasMultiSelectHint = hasMultiSelectHint || collector.hasCheckbox,
            hasShortAnswerHint = hasShortAnswerHint
        )

        return ParseResult(
            questionText = cleanedStem,
            options = options.toList(),
            hasInteractiveDropdowns = false,
            questionType = questionType,
            hasBrokenMathOptions = collector.brokenCount > 0,
            hasUnparsedOptions = questionType != QuestionType.SHORT_ANSWER &&
                (options.size == 1 || (options.isEmpty() && hasTrailingOptionRows(questionLines)))
        )
    }

    private val leadingDebrisBeforeLabelRegex = Regex("""^[^\p{L}\p{N}]*(?:\p{L}\s+)?(?=Q\s?[0-9IlOD|]{1,3}[.)]\s)""")
    private val leadingPunctuationRegex = Regex("""^[:;,.|\-–—]+\s*""")
    private val moodleLabelRegex = Regex("""^Q\s?([0-9IlOD|]{1,3})([.)])\s""")
    private val sidebarPhraseRegex = Regex(
        """\s*\b(?:Not\s*yet\s*answered|Not\s*answered|Answer\s*saved)\b\s*""",
        RegexOption.IGNORE_CASE
    )
    private val trailingFlagIconRegex = Regex("""\s+[P¶F]\s*F?[l1i]?[oa]g\s*$""")
    private val radioOneRegex = Regex("""^([Oo0]\s?)[lI|]([.,)]\s)""")
    private val underlineLikeRegex = Regex("""^(?:of|o|oo|_+|-{2,}|—+|…+)$""", RegexOption.IGNORE_CASE)
    private val tinyDebrisRegex = Regex("""^[a-z]{1,2}$""")

    /** ": Q4. Which…" / "i Q6. What…": a stray glyph before Moodle's own question label. */
    private fun stripLeadingDebris(stem: String): String {
        val t = stem.trim()
        val noDebris = leadingDebrisBeforeLabelRegex.replaceFirst(t, "")
        return leadingPunctuationRegex.replaceFirst(noDebris, "")
    }

    /** OCR of Moodle's "Q10." label: "QI0." / "QID." / "Q1O." -> "Q10."; leaves real words alone. */
    private fun normalizeMoodleLabel(stem: String): String {
        val m = moodleLabelRegex.find(stem) ?: return stem
        val digits = m.groupValues[1].map { c ->
            when (c) {
                'I', 'l', '|' -> '1'
                'O', 'D' -> '0'
                else -> c
            }
        }.joinToString("")
        if (digits.none { it.isDigit() } || digits.length > 3) return stem
        return "Q$digits${m.groupValues[2]} " + stem.substring(m.range.last + 1)
    }

    /** Line-level clean-up shared by both parse paths (before row merging). */
    internal fun cleanOcrLineText(text: String): String =
        text.replace(sidebarPhraseRegex, " ").replace(trailingFlagIconRegex, "").trim()

    private fun isClippedTimerWord(text: String): Boolean {
        val s = FuzzyText.squash(text)
        return text.trim().length <= 6 && s.length >= 3 && FuzzyText.editDistance(s, "time") <= 2
    }

    /** "Ol. Expressions" is radio + "1." with the digit read as a lowercase L. */
    private fun normalizeRadioOne(line: String): String = radioOneRegex.replaceFirst(line, "$11$2")

    /**
     * A wide, short OCR fragment such as "of" under a stem is Moodle's fill-in blank `______`, and a
     * lone lowercase scrap ("o", "ag") between rows is radio-ring or button debris.
     */
    private fun reinterpretFragment(line: OcrLineResult): OcrLineResult? {
        val t = line.text.trim()
        val w = (line.box.right - line.box.left).coerceAtLeast(1)
        val h = (line.box.bottom - line.box.top).coerceAtLeast(1)
        if (underlineLikeRegex.matches(t) && w >= h * 3f) return line.copy(text = "______")
        if (tinyDebrisRegex.matches(t) && !isOptionOrChoiceLine(t)) return null
        return line
    }

    /** Short OCR fragment that is not an option row: at most 3 characters and no option label. */
    private fun isOptionCueDebris(line: String): Boolean {
        val t = line.trim()
        return t.length <= 3 && !isOptionOrChoiceLine(t) && !t.any { it.isDigit() }
    }

    /**
     * Fill-in-the-blank stems ("The origin of the word communication is ______") lose their underline in
     * OCR. When an option question's stem ends on a word that cannot end a sentence, put the blank back.
     */
    private fun withBlankMarker(stem: String, hasOptions: Boolean): String {
        if (!hasOptions || stem.isEmpty()) return stem
        if (stem.endsWith("_")) return stem
        val last = stem.trimEnd().split(whitespaceRunRegex).lastOrNull()?.lowercase() ?: return stem
        if (last.any { !it.isLetter() }) return stem
        return if (last in blankLeadingWords) "$stem ______" else stem
    }

    private val blankLeadingWords = setOf(
        "is", "are", "was", "were", "be", "the", "a", "an", "of", "to", "by", "as", "called", "known",
        "termed", "named", "and", "or", "than", "into", "from", "with", "for", "in", "on", "at"
    )

    private fun isMultiSelectPrompt(line: String): Boolean = multiSelectPromptRegex.containsMatchIn(line.trim())

    /** True when two or more short unlabeled rows follow a `?`/`:` line, i.e. options that failed to parse. */
    private fun hasTrailingOptionRows(stemLines: List<String>): Boolean {
        val promptIdx = stemLines.indexOfLast { it.endsWith("?") || it.endsWith(":") }
        if (promptIdx < 0) return false
        val trailing = stemLines.drop(promptIdx + 1)
        return trailing.size >= MIN_TRAILING_OPTION_ROWS && trailing.all {
            it.length <= MAX_UNLABELED_OPTION_ROW_CHARS && !it.contains('?')
        }
    }

    private data class LineEntry(val text: String, val largeGapBefore: Boolean)

    /** Walks cleaned lines once, building stem lines and options (binding split labels to their bodies). */
    private class OptionCollector {
        val stem = mutableListOf<String>()
        val options = mutableListOf<String>()
        var hasCheckbox = false
        var brokenCount = 0

        private val optionLabels = mutableListOf<Char>()
        private val optionGlyphs = mutableListOf<String>()
        private val optionRawLines = mutableListOf<MutableList<String>>()
        private var pendingLabel: OptionMatch? = null
        private var trailingStarted = false
        private var questionGluedToNumberedRun = false

        fun accept(entry: LineEntry) {
            val line = normalizeRadioOne(entry.text)
            val emptyLabel = emptyOptionLabel(line)
            if (emptyLabel != null) {
                flushPendingAsBroken()
                pendingLabel = emptyLabel
                return
            }
            val isFirstStemLine = stem.isEmpty() && options.isEmpty()
            val optionMatch = when {
                isFirstStemLine && numberedPrefixOnlyRegex.matches(line) -> null
                else -> matchOption(line) ?: matchDotlessSequentialDigitOption(line)
                    ?: matchDotlessSequentialLetterOption(line)
            }
            val pending = pendingLabel
            when {
                optionMatch != null -> {
                    flushPendingAsBroken()
                    addOption(optionMatch, line)
                }
                pending != null -> {
                    pendingLabel = null
                    addOption(pending.copy(body = line), line)
                }
                options.isNotEmpty() -> acceptContinuation(entry)
                else -> stem.add(line)
            }
        }

        fun finish() {
            flushPendingAsBroken()
            val digitOnly = options.isNotEmpty() && optionLabels.all { it.isDigit() }
            val hasRadioGlyphs = optionGlyphs.any { it.isNotEmpty() }
            val sequential = if (hasRadioGlyphs) {
                optionLabels.zipWithNext().all { (a, b) -> b > a }
            } else {
                optionLabels.withIndex().all { (i, label) -> label == '1' + i }
            }
            if (digitOnly && (questionGluedToNumberedRun || !sequential)) {
                stem.addAll(optionRawLines.flatten())
                options.clear()
            }
        }

        private fun acceptContinuation(entry: LineEntry) {
            val line = entry.text
            val digitOnly = optionLabels.all { it.isDigit() }
            if (digitOnly && line.endsWith("?")) {
                questionGluedToNumberedRun = true
            } else if (trailingStarted || isTrailingFeedback(line)) {
                return
            } else if (entry.largeGapBefore) {
                trailingStarted = true
                return
            }
            options[options.lastIndex] = "${options.last()} $line"
            optionRawLines.last().add(line)
        }

        private fun addOption(match: OptionMatch, rawLine: String) {
            if (match.label[0].isLetter() && options.isNotEmpty() && optionLabels.all { it.isDigit() }) {
                stem.addAll(optionRawLines.flatten())
                options.clear()
                optionLabels.clear()
                optionGlyphs.clear()
                optionRawLines.clear()
                questionGluedToNumberedRun = false
            }
            if (isCheckboxGlyph(match.glyph)) hasCheckbox = true
            options.add("${match.label}) ${match.body}")
            optionLabels.add(match.label[0])
            optionGlyphs.add(match.glyph)
            optionRawLines.add(mutableListOf(rawLine))
        }

        private fun flushPendingAsBroken() {
            if (pendingLabel != null) brokenCount++
            pendingLabel = null
        }

        /** `Oa The physical casing` / `Ob A type of` (radio ring + letter, delimiter lost) in a,b,c order. */
        private fun matchDotlessSequentialLetterOption(line: String): OptionMatch? {
            val m = dotlessSequentialLetterOptionRegex.matchEntire(line) ?: return null
            val labelChar = m.groupValues[2][0].uppercaseChar()
            val expected = when {
                options.isEmpty() -> 'A'
                optionLabels.all { it.isLetter() } -> optionLabels.last().uppercaseChar() + 1
                else -> return null
            }
            if (labelChar != expected) return null
            return OptionMatch(glyph = m.groupValues[1], label = labelChar.toString(), body = m.groupValues[3].trim())
        }

        private fun matchDotlessSequentialDigitOption(line: String): OptionMatch? {
            if (options.isEmpty() || !optionLabels.all { it.isDigit() }) return null
            val m = dotlessSequentialDigitOptionRegex.matchEntire(line) ?: return null
            val expectedNext = optionLabels.last() + 1
            val labelChar = m.groupValues[2][0]
            if (labelChar !in expectedNext..'6') return null
            return OptionMatch(glyph = m.groupValues[1], label = m.groupValues[2], body = m.groupValues[3].trim())
        }
    }

    /** Cleans OCR lines from an open LMS `<select>` dropdown popup into ordered, deduplicated choices. */
    fun parseDropdownChoices(lines: List<String>): List<String> {
        val seen = HashSet<String>()
        val result = mutableListOf<String>()

        for (rawLine in lines.flatMap { it.lines() }) {
            val cleaned = rawLine
                .trim()
                .replace(dropdownChoiceLeadingGlyphRegex, "")
                .replace(whitespaceRunRegex, " ")
                .trim()

            if (cleaned.none { it.isLetterOrDigit() }) continue
            if (standaloneDropdownSymbolRegex.matches(cleaned)) continue
            if (isDropdownPlaceholderOnly(cleaned)) continue

            if (seen.add(cleaned.lowercase())) {
                result.add(cleaned)
            }
        }
        return result
    }

    /** Returns true when [line] matches known LMS UI chrome rather than question content. */
    fun isBoilerplate(line: String): Boolean {
        val trimmed = line.trim()
        if (boilerplatePatterns.any { it.matches(trimmed) }) return true
        if (QuizChrome.clean(trimmed, reviewContext = false).kind == QuizChrome.Kind.DROP) return true
        return trimmed.length <= 20 &&
            !trimmed.contains('?') &&
            shortQuestionHeaderRegex.matches(trimmed)
    }

    /**
     * Returns true when [line] matches LMS boilerplate or online-assessment chrome
     * (timers, quiz navigation, attempt summary) that should be visually redacted on fallback photos.
     */
    fun isAssessmentChromeForRedaction(line: String): Boolean {
        val trimmed = line.trim()
        return redactionChromePatterns.any { it.matches(trimmed) } || QuizChrome.isNavigationChrome(trimmed)
    }

    private fun splitInlineRadioOptions(line: String): List<String> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return emptyList()
        return inlineRadioSplitRegex.split(trimmed).map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun stripTrailingNavChrome(line: String): String {
        val trimmed = line.trim()
        val words = trimmed.split(whitespaceRunRegex).filter { it.isNotEmpty() }
        if (words.size < 3) return trimmed
        val tail2 = words.takeLast(2).joinToString(" ")
        val prevWord = words[words.size - 3].lowercase()
        val isNav2 = prevWord !in setOf("the", "a", "an", "on", "to", "of", "in") &&
            TRAILING_NAV_PHRASES.any { FuzzyText.near(tail2, it) }
        if (isNav2) {
            return words.dropLast(2).joinToString(" ").trim()
        }
        if (words.size >= 4 && tail2.endsWith("...")) {
            val tail3 = words.takeLast(3).joinToString(" ").trimEnd('.', ' ')
            if (FuzzyText.near(tail3, "finishattempt")) {
                return words.dropLast(3).joinToString(" ").trim()
            }
        }
        return trimmed
    }

    private val TRAILING_NAV_PHRASES = listOf("nextpage", "previouspage", "flagquestion", "clearmychoice")

    private fun isChromeLine(line: String): Boolean =
        isBoilerplate(line) || isAssessmentChromeForRedaction(line)

    private fun isTrailingFeedback(line: String): Boolean {
        val trimmed = line.trim()
        return trailingFeedbackPatterns.any { it.matches(trimmed) } || isAssessmentChromeForRedaction(trimmed)
    }

    private fun isGutterChrome(trimmed: String, isPrimary: Boolean, isSecondary: Boolean): Boolean =
        isPrimary || isSecondary || isBoilerplate(trimmed) || gutterFragmentPatterns.any { it.matches(trimmed) }

    private fun matchOption(line: String): OptionMatch? {
        radioPrefixedOptionRegex.matchEntire(line)?.let { match ->
            val glyph = match.groupValues[1]
            val gap = match.groupValues[2]
            val label = match.groupValues[3]
            val delim = match.groupValues[4]
            val hasSpaceAfterDelim = match.groupValues[5].isNotEmpty()
            val body = match.groupValues[6].trim()
            // "-1.5" / "*2.5" / "O1.5" are numbers, not option rows: digit labels and `-`/`*` glyphs need a space.
            if ((label[0].isDigit() || glyph[0] in ASCII_LIST_GLYPHS) && !hasSpaceAfterDelim) return null
            if (glyph == "e" && gap.isEmpty()) return null
            if (glyph[0] in letterOrDigitRadioArtifacts) {
                if (label[0].isDigit()) {
                    if (glyph[0] == 'Q' || glyph[0] == 'q') return null
                    if (body.firstOrNull()?.let { it.isLetter() || it.isDigit() } != true) return null
                } else {
                    val twoLetter = (glyph + label).lowercase()
                    val looksLikeCheckboxOption = gap.isNotEmpty() ||
                        ((delim == "." || delim == ")") && body.firstOrNull()?.let { it.isUpperCase() || it.isDigit() } == true)
                    if (twoLetter in excludedTwoLetterOptionWords && !looksLikeCheckboxOption) {
                        return null
                    }
                }
            }
            return OptionMatch(glyph = glyph, label = label.uppercase(), body = body)
        }

        plainOrBracketOptionRegex.matchEntire(line)?.let { match ->
            // Bare "g." / "h:" are usually radio-glyph or sidebar artifacts; G/H labels need an explicit marker.
            if (match.groupValues[1].isEmpty() && match.groupValues[2][0].uppercaseChar() in 'G'..'H') return null
            return OptionMatch(
                glyph = match.groupValues[1],
                label = match.groupValues[2].uppercase(),
                body = match.groupValues[3].trim()
            )
        }
        return null
    }

    /** Returns true if [line] looks like a structured option row (`A) ...`, `[ ] B) ...`, `True/False`, or `Choose...`). */
    fun looksLikeOptionLine(line: String): Boolean {
        val trimmed = line.trim()
        return matchOption(trimmed) != null || standaloneTrueFalseRegex.matches(trimmed) || stripDropdownPlaceholder(trimmed).first
    }

    private fun isEmptyOptionLabel(line: String): Boolean = emptyOptionLabel(line) != null

    /** Returns the label-only option (`a.`, `C)`, `O b.`) as an [OptionMatch] with an empty body, or null. */
    private fun emptyOptionLabel(line: String): OptionMatch? {
        plainOrBracketEmptyOptionRegex.matchEntire(line)?.let { match ->
            return OptionMatch(match.groupValues[1], match.groupValues[2].uppercase(), "")
        }
        val match = radioPrefixedEmptyOptionRegex.matchEntire(line) ?: return null
        val glyph = match.groupValues[1]
        val gap = match.groupValues[2]
        val label = match.groupValues[3]
        val isEnglishWord = glyph[0] in letterOrDigitRadioArtifacts &&
            gap.isEmpty() &&
            (glyph + label).lowercase() in excludedTwoLetterOptionWords
        return if (isEnglishWord) null else OptionMatch(glyph, label.uppercase(), "")
    }

    private fun isOptionOrChoiceLine(line: String): Boolean {
        val trimmed = line.trim()
        return matchOption(trimmed) != null ||
            isEmptyOptionLabel(trimmed) ||
            standaloneTrueFalseRegex.matches(trimmed) ||
            stripDropdownPlaceholder(trimmed).first
    }

    private fun computeMedianHeight(ocrLines: List<OcrLineResult>): Float {
        val heights = ocrLines
            .map { (it.box.bottom - it.box.top).coerceAtLeast(1) }
            .sorted()
        return if (heights.isEmpty()) 30f else heights[heights.size / 2].toFloat()
    }

    private data class MergedVisualRow(
        val line: OcrLineResult,
        val hadPrimaryHeader: Boolean,
        val hadSecondaryHeader: Boolean,
        val hadCheckButton: Boolean,
        val isHeaderOnly: Boolean
    )

    private fun buildVisualRows(
        ocrLines: List<OcrLineResult>,
        medianHeight: Float,
        imageWidth: Int
    ): List<MergedVisualRow> {
        val sorted = ocrLines.sortedWith(compareBy<OcrLineResult> { it.box.top }.thenBy { it.box.left })
        val rowGroups = mutableListOf<MutableList<OcrLineResult>>()
        val rowTolerance = medianHeight * 0.45f

        for (line in sorted) {
            val currentRow = rowGroups.lastOrNull()
            if (currentRow != null && abs(line.box.top - currentRow.first().box.top) <= rowTolerance) {
                currentRow.add(line)
            } else {
                rowGroups.add(mutableListOf(line))
            }
        }

        // Estimate the main card body left edge from wide prose lines so even half-cropped
        // left metadata fragments ("ies", "maining: 3", "arked out of", "g: 2") get isolated.
        val wideLefts = sorted
            .filter { (it.box.right - it.box.left) >= imageWidth * 0.28f && !isBoilerplate(it.text) }
            .map { it.box.left }
            .sorted()
        val inferredCardLeft = if (wideLefts.size >= 2) {
            wideLefts[(wideLefts.size * 0.15f).toInt().coerceIn(0, wideLefts.lastIndex)].toFloat()
        } else {
            imageWidth * 0.24f
        }
        val sidebarBoundary = maxOf(imageWidth * 0.16f, minOf(imageWidth * 0.26f, inferredCardLeft - medianHeight * 0.25f))
        val hasRightColumnContent = sorted.count { it.box.left >= sidebarBoundary } >= 2
        val mergedRows = mutableListOf<MergedVisualRow>()

        for (group in rowGroups) {
            val ordered = group.sortedBy { it.box.left }
            var hadPrimaryHeader = false
            var hadSecondaryHeader = false
            var hadCheckButton = false
            val keptLines = mutableListOf<OcrLineResult>()
            val headerCandidates = mutableListOf<OcrLineResult>()

            for (item in ordered) {
                val trimmed = item.text.trim()
                val isPrimary = moodlePrimaryHeaderRegex.matches(trimmed)
                val isSecondary = moodleSecondaryHeaderRegex.matches(trimmed)
                if (trimmed.equals("Check", ignoreCase = true)) {
                    hadCheckButton = true
                }
                val inSidebar = hasRightColumnContent &&
                    item.box.right <= sidebarBoundary &&
                    !isOptionOrChoiceLine(trimmed) &&
                    !containsFormulaToken(trimmed) &&
                    isGutterChrome(trimmed, isPrimary, isSecondary)

                if (inSidebar) {
                    if (isPrimary) {
                        hadPrimaryHeader = true
                        headerCandidates.add(item)
                    } else if (isSecondary) {
                        hadSecondaryHeader = true
                    }
                } else {
                    keptLines.add(item)
                }
            }

            if (isMultiColumnOptionRow(keptLines)) {
                // Two-column options ("a. foo   b. bar"): keep each cell as its own row, left to right.
                keptLines.forEachIndexed { index, cell ->
                    mergedRows.add(
                        MergedVisualRow(
                            line = cell,
                            hadPrimaryHeader = hadPrimaryHeader && index == 0,
                            hadSecondaryHeader = hadSecondaryHeader && index == 0,
                            hadCheckButton = hadCheckButton && index == 0,
                            isHeaderOnly = false
                        )
                    )
                }
            } else if (keptLines.isNotEmpty()) {
                mergedRows.add(
                    MergedVisualRow(
                        line = mergeRowLines(keptLines),
                        hadPrimaryHeader = hadPrimaryHeader,
                        hadSecondaryHeader = hadSecondaryHeader,
                        hadCheckButton = hadCheckButton,
                        isHeaderOnly = false
                    )
                )
            } else if (headerCandidates.isNotEmpty()) {
                mergedRows.add(
                    MergedVisualRow(
                        line = mergeRowLines(headerCandidates),
                        hadPrimaryHeader = hadPrimaryHeader,
                        hadSecondaryHeader = hadSecondaryHeader,
                        hadCheckButton = hadCheckButton,
                        isHeaderOnly = true
                    )
                )
            } else if (hadCheckButton || hadSecondaryHeader) {
                // Keep structural marker row so block splitter knows the previous question ended
                val anchor = ordered.first()
                mergedRows.add(
                    MergedVisualRow(
                        line = anchor.copy(text = if (hadCheckButton) "Check" else anchor.text),
                        hadPrimaryHeader = hadPrimaryHeader,
                        hadSecondaryHeader = hadSecondaryHeader,
                        hadCheckButton = hadCheckButton,
                        isHeaderOnly = true
                    )
                )
            }
        }
        return mergedRows
    }

    private fun isMultiColumnOptionRow(cells: List<OcrLineResult>): Boolean =
        cells.size >= 2 && cells.count { matchOption(it.text.trim()) != null } >= 2

    private fun mergeRowLines(lines: List<OcrLineResult>): OcrLineResult {
        if (lines.size == 1) return lines.first()
        var weightedConf = 0f
        var totalWeight = 0
        for (line in lines) {
            val weight = line.text.trim().length.coerceAtLeast(1)
            weightedConf += line.confidence * weight
            totalWeight += weight
        }
        return OcrLineResult(
            text = lines.joinToString(" ") { it.text.trim() },
            confidence = if (totalWeight == 0) 0f else weightedConf / totalWeight,
            box = RectBox(
                left = lines.minOf { it.box.left },
                top = lines.minOf { it.box.top },
                right = lines.maxOf { it.box.right },
                bottom = lines.maxOf { it.box.bottom }
            )
        )
    }

    private fun splitIntoQuestionBlocks(
        rows: List<MergedVisualRow>,
        medianHeight: Float
    ): List<List<OcrLineResult>> {
        val blocks = mutableListOf<MutableList<OcrLineResult>>()
        var currentBlock = mutableListOf<OcrLineResult>()
        var hasNonHeaderContent = false
        var hasSeenOption = false
        var hasSeenCheck = false
        var lastLineBottom: Int? = null
        val splitGapThreshold = medianHeight * 1.35f

        for (row in rows) {
            val trimmed = row.line.text.trim()
            val gap = lastLineBottom?.let { row.line.box.top - it } ?: 0
            val isPrimaryHeader = row.hadPrimaryHeader || moodlePrimaryHeaderRegex.matches(trimmed)
            val isSecondaryHeader = row.hadSecondaryHeader || moodleSecondaryHeaderRegex.matches(trimmed)

            val splitOnHeader = (isPrimaryHeader && hasNonHeaderContent) ||
                (isSecondaryHeader && (
                    hasSeenCheck ||
                        (hasSeenOption && gap > medianHeight * 0.5f) ||
                        (hasNonHeaderContent && gap > splitGapThreshold)
                    ))

            val isCheck = row.hadCheckButton || trimmed.equals("Check", ignoreCase = true)
            val isOption = isOptionOrChoiceLine(trimmed)
            val splitOnGap = !splitOnHeader &&
                hasNonHeaderContent &&
                gap > splitGapThreshold &&
                !isOption &&
                !isBoilerplate(trimmed) &&
                looksLikeNewStem(trimmed) &&
                (hasSeenOption || hasSeenCheck || trimmed.startsWith("This is an example", ignoreCase = true))

            if (splitOnHeader || splitOnGap) {
                if (currentBlock.isNotEmpty()) {
                    blocks.add(currentBlock)
                }
                currentBlock = mutableListOf()
                hasNonHeaderContent = false
                hasSeenOption = false
                hasSeenCheck = false
                lastLineBottom = null
            }

            if (!row.isHeaderOnly || !isCheck) {
                currentBlock.add(row.line)
            }
            if (isCheck) hasSeenCheck = true
            if (isOption) hasSeenOption = true
            if (!row.isHeaderOnly &&
                !isCheck &&
                !isBoilerplate(trimmed) &&
                !moodlePrimaryHeaderRegex.matches(trimmed) &&
                !moodleSecondaryHeaderRegex.matches(trimmed)
            ) {
                hasNonHeaderContent = true
            }
            lastLineBottom = maxOf(lastLineBottom ?: row.line.box.bottom, row.line.box.bottom)
        }

        if (currentBlock.isNotEmpty()) {
            blocks.add(currentBlock)
        }
        return blocks
    }

    private fun looksLikeNewStem(trimmed: String): Boolean =
        trimmed.length >= 18 ||
            trimmed.startsWith("This is an example", ignoreCase = true) ||
            numberedPrefixOnlyRegex.matches(trimmed) ||
            leadingQuestionPrefixRegex.containsMatchIn(trimmed)

    /**
     * Two-stage 2D spatial + sequence probability option analyzer:
     * 1. Walks post-option lines and scores whether a line is a wrapped continuation of the prior
     *    option or a new sequential option (`A -> B -> C -> D -> E -> F`) with fused/corrupted/missing
     *    radio-dot glyph (such as `◯ c.` OCR'd as `G.`, `G`, or omitted completely).
     * 2. Rescues an unlabeled/corrupted Option `A)` directly above Option `B)`.
     */
    private fun parseBlockWithOptionRecovery(
        block: List<OcrLineResult>,
        medianHeight: Float
    ): SpatialBlock {
        val afterSequential = recoverSequentialOptions(block, medianHeight)
        return parseBlockWithOptionARescue(afterSequential, medianHeight)
    }

    private fun recoverSequentialOptions(
        block: List<OcrLineResult>,
        medianHeight: Float
    ): List<OcrLineResult> {
        val contentIndices = block.indices.filterNot { isBoilerplate(block[it].text) }
        if (contentIndices.size < 2) return block
        if (contentIndices.count { stripDropdownPlaceholder(block[it].text).first } >= 2) return block

        val anchorEntries = contentIndices.mapNotNull { idx ->
            val trimmed = block[idx].text.trim()
            val match = matchOption(trimmed) ?: return@mapNotNull null
            Triple(idx, block[idx], match.label[0])
        }
        if (anchorEntries.isEmpty()) return block
        // Only apply lettered-sequence probability when options use alphabetic labels (`A..F`).
        if (anchorEntries.none { it.third in 'A'..'F' }) return block

        val anchorLeft = anchorEntries.map { it.second.box.left }.sorted().let { sorted ->
            sorted[sorted.size / 2].toFloat()
        }
        val anchorGaps = anchorEntries.zipWithNext { a, b ->
            (b.second.box.top - a.second.box.bottom).coerceAtLeast(0)
        }
        val interOptionGap = if (anchorGaps.isNotEmpty()) {
            anchorGaps.sorted()[anchorGaps.size / 2].toFloat()
        } else {
            medianHeight * 0.45f
        }
        val anchorsAreCompact = anchorEntries.all { it.second.text.trim().length <= 60 }

        val updated = block.toMutableList()
        val firstAnchorPos = contentIndices.indexOf(anchorEntries.first().first)
        if (firstAnchorPos < 0) return block

        var currentLabel = anchorEntries.first().third
        var prevLine = block[contentIndices[firstAnchorPos]]
        var changed = false

        for (pos in (firstAnchorPos + 1) until contentIndices.size) {
            val blockIdx = contentIndices[pos]
            val currLine = updated[blockIdx]
            val trimmed = currLine.text.trim()

            if (isEmptyOptionLabel(trimmed)) {
                prevLine = currLine
                continue
            }

            val existing = matchOption(trimmed)
            if (existing != null) {
                currentLabel = existing.label[0]
                prevLine = currLine
                continue
            }

            val expected = nextAlphabeticOption(currentLabel)
            if (expected != null && !standaloneTrueFalseRegex.matches(trimmed)) {
                val (prob, body) = scoreNewOptionProbability(
                    prevLine = prevLine,
                    currLine = currLine,
                    expectedLabel = expected,
                    anchorLeft = anchorLeft,
                    interOptionGap = interOptionGap,
                    anchorsAreCompact = anchorsAreCompact,
                    medianHeight = medianHeight
                )
                if (prob >= NEW_OPTION_PROB_THRESHOLD && body.isNotEmpty()) {
                    val rewritten = currLine.copy(text = "${expected.lowercaseChar()}. $body")
                    updated[blockIdx] = rewritten
                    currentLabel = expected
                    prevLine = rewritten
                    changed = true
                    continue
                }
            }
            prevLine = currLine
        }

        return if (changed) updated else block
    }

    private fun nextAlphabeticOption(label: Char): Char? = when (label) {
        in 'A'..'E' -> (label.code + 1).toChar()
        else -> null
    }

    private fun scoreNewOptionProbability(
        prevLine: OcrLineResult,
        currLine: OcrLineResult,
        expectedLabel: Char,
        anchorLeft: Float,
        interOptionGap: Float,
        anchorsAreCompact: Boolean,
        medianHeight: Float
    ): Pair<Float, String> {
        val trimmed = currLine.text.trim()
        if (trimmed.isEmpty() || trimmed.contains('?') || isTrailingFeedback(trimmed)) return 0f to ""

        val prefixMatch = corruptedOptionPrefixRegex.matchEntire(trimmed)
        val confusedSet = optionConfusionTokens[expectedLabel].orEmpty()
        var prefixScore = 0f
        var hasStrongPrefix = false
        var body = trimmed

        if (prefixMatch != null) {
            val rawTok = prefixMatch.groupValues[1]
            val delim = prefixMatch.groupValues[2]
            val rest = prefixMatch.groupValues[3].trim()
            val cleanCore = rawTok.lowercase()
            if (rest.isNotEmpty()) {
                when {
                    delim.isNotEmpty() && cleanCore in confusedSet -> {
                        prefixScore = 0.72f
                        hasStrongPrefix = true
                        body = rest
                    }
                    delim.isEmpty() && cleanCore in confusedSet &&
                        rest.firstOrNull()?.let { it.isUpperCase() || it.isDigit() } == true -> {
                        prefixScore = 0.56f
                        hasStrongPrefix = true
                        body = rest
                    }
                    delim.isNotEmpty() && rawTok.length <= 2 &&
                        rest.firstOrNull()?.let { it.isUpperCase() || it.isDigit() } == true -> {
                        prefixScore = 0.52f
                        hasStrongPrefix = true
                        body = rest
                    }
                }
            }
        }

        // Spatial alignment with detected option column (`anchorLeft`)
        val leftDiff = abs(currLine.box.left - anchorLeft)
        val alignScore = when {
            leftDiff <= medianHeight * 1.6f -> 0.25f
            currLine.box.left > anchorLeft + medianHeight * 2.0f -> -0.25f
            else -> 0f
        }

        // Vertical rhythm between consecutive option lines vs wrapped text lines
        val vGap = (currLine.box.top - prevLine.box.bottom).coerceAtLeast(0)
        val gapScore = when {
            vGap >= maxOf(medianHeight * 0.24f, interOptionGap * 0.60f) -> 0.20f
            interOptionGap > medianHeight * 0.50f && vGap < interOptionGap * 0.35f && !hasStrongPrefix -> -0.18f
            else -> 0f
        }

        // Linguistic completeness of previous line vs wrapped continuation penalty
        val prevTrimmed = prevLine.text.trim()
        val prevLastWord = prevTrimmed.substringAfterLast(' ').lowercase()
            .trimEnd(',', ';', ':')
        val prevEndsMathOp = prevTrimmed.lastOrNull() in MATH_CONTINUATION_END_CHARS
        val currStartsMathOp = trimmed.firstOrNull() in MATH_CONTINUATION_START_CHARS
        val endsMidPhrase = prevEndsMathOp ||
            prevTrimmed.endsWith("-") ||
            prevTrimmed.endsWith(",") ||
            prevLastWord in danglingPhraseConnectors
        val startsLowerContinuation = !hasStrongPrefix &&
            body.firstOrNull()?.isLowerCase() == true

        val textScore = when {
            currStartsMathOp && !hasStrongPrefix -> -0.70f
            endsMidPhrase && !hasStrongPrefix -> -0.45f
            startsLowerContinuation -> -0.50f
            prevTrimmed.length <= 56 && body.length in 1..68 &&
                body.firstOrNull()?.let { it.isUpperCase() || it.isDigit() } == true -> 0.22f
            else -> 0f
        }

        val compactnessScore = if (anchorsAreCompact && body.length <= 58) 0.12f else 0f

        val total = (prefixScore + alignScore + gapScore + textScore + compactnessScore).coerceIn(0f, 1f)
        return total to body
    }

    private fun containsFormulaToken(text: String): Boolean =
        text.any { it in FORMULA_PROTECTED_CHARS } || text.contains("=")

    private val FORMULA_PROTECTED_CHARS = setOf(
        'Σ', '∑', '∏', '√', '∇', '∂', '∫', 'θ', 'λ', 'α', 'β', 'γ', 'σ', 'μ',
        'ε', 'Δ', 'π', 'ω', 'η', 'ŷ', '≤', '≥', '≠', '≈', '∞', '×', '÷', '→', '∈'
    )
    private val MATH_CONTINUATION_END_CHARS = setOf(
        '=', '+', '-', '−', '*', '×', '/', '(', '[', '{', 'Σ', '∑', '∏', '∇', '|'
    )
    private val MATH_CONTINUATION_START_CHARS = setOf(
        '=', '+', '−', '*', '×', '/', '^', ')', ']', '}'
    )

    private fun parseBlockWithOptionARescue(
        block: List<OcrLineResult>,
        medianHeight: Float
    ): SpatialBlock {
        val initial = parse(block)
        if (initial.hasInteractiveDropdowns || initial.options.size < 2) {
            return SpatialBlock(block, initial)
        }

        val startsAtB = initial.options.first().startsWith("B)")
        val hasC = initial.options.any { it.startsWith("C)") }
        val missingA = initial.options.none { it.startsWith("A)") }
        if (!startsAtB || !hasC || !missingA) {
            return SpatialBlock(block, initial)
        }

        val contentIndices = block.indices.filterNot { isBoilerplate(block[it].text) }
        val bPos = contentIndices.indexOfFirst { idx ->
            matchOption(block[idx].text.trim())?.label == "B"
        }
        if (bPos < 2) {
            return SpatialBlock(block, initial)
        }

        val prevBlockIdx = contentIndices[bPos - 1]
        val prevLine = block[prevBlockIdx]
        val stemAboveLine = block[contentIndices[bPos - 2]]
        val bLine = block[contentIndices[bPos]]

        if (isEmptyOptionLabel(prevLine.text.trim())) {
            return SpatialBlock(block, initial)
        }

        val prevText = prevLine.text.trim()
        val stemAboveText = stemAboveLine.text.trim()
        // Never hijack a mid-sentence stem continuation (e.g. "Its / length is 17... What is its area?")
        // or a question line far above B) as Option A.
        val isMidSentenceContinuation = prevText.firstOrNull()?.isLowerCase() == true &&
            stemAboveText.lastOrNull() !in setOf('.', '?', '!', ':') &&
            !leadingOptionArtifactRegex.containsMatchIn(prevText)
        val gapAbove = (prevLine.box.top - stemAboveLine.box.bottom).coerceAtLeast(1)
        val gapToB = (bLine.box.top - prevLine.box.bottom).coerceAtLeast(1)
        val muchCloserToStemThanB = gapToB > gapAbove * 1.6f && gapToB > medianHeight * 0.8f
        if (isMidSentenceContinuation || (prevText.endsWith("?") && muchCloserToStemThanB)) {
            return SpatialBlock(block, initial)
        }

        val alignedWithB = abs(prevLine.box.left - bLine.box.left) <= medianHeight * 2.2f
        val separatedFromStem = (prevLine.box.top - stemAboveLine.box.bottom) > medianHeight * 0.4f
        if (!alignedWithB && !separatedFromStem) {
            return SpatialBlock(block, initial)
        }

        val rescuedBody = prevLine.text
            .trim()
            .replace(leadingOptionArtifactRegex, "")
            .trim()
        if (rescuedBody.isEmpty()) {
            return SpatialBlock(block, initial)
        }

        val updatedBlock = block.toMutableList()
        updatedBlock[prevBlockIdx] = prevLine.copy(text = "a. $rescuedBody")
        return SpatialBlock(updatedBlock, parse(updatedBlock))
    }

    private fun resolveQuestionType(
        options: List<String>,
        hasMultiSelectHint: Boolean,
        hasShortAnswerHint: Boolean
    ): QuestionType = when {
        options.isNotEmpty() && hasMultiSelectHint -> QuestionType.MULTI_SELECT
        isTrueFalseOptions(options) -> QuestionType.TRUE_FALSE
        options.size >= 2 -> QuestionType.SINGLE_CHOICE
        options.isEmpty() && hasShortAnswerHint -> QuestionType.SHORT_ANSWER
        else -> QuestionType.UNKNOWN
    }

    private fun isCheckboxGlyph(glyph: String): Boolean =
        glyph.startsWith("□") ||
            glyph.startsWith("☐") ||
            glyph.startsWith("☑") ||
            glyph.startsWith("☒") ||
            glyph.startsWith("[")

    private fun isTrueFalseOptions(options: List<String>): Boolean {
        if (options.size != 2) return false
        val bodies = options.map { optionLabelRegex.replaceFirst(it, "").trim().lowercase() }
        return bodies.toSet() == setOf("true", "false")
    }

    private fun parseMatchingDropdown(filteredLines: List<String>): Pair<String, List<String>> {
        val stripped = filteredLines.map(::stripDropdownPlaceholder)
        val firstPlaceholderIdx = stripped.indexOfFirst { it.first }
        val beforeLines = if (firstPlaceholderIdx >= 0) {
            filteredLines.subList(0, firstPlaceholderIdx)
        } else {
            emptyList()
        }

        val questionLines = mutableListOf<String>()
        val rowBuffer = mutableListOf<String>()
        val rows = mutableListOf<String>()

        val firstIsInline = firstPlaceholderIdx >= 0 && stripped[firstPlaceholderIdx].second.isNotEmpty()
        if (firstIsInline) {
            questionLines.addAll(beforeLines)
        } else {
            val splitIdx = findMatchingStemEndIndex(beforeLines)
            questionLines.addAll(beforeLines.subList(0, splitIdx))
            rowBuffer.addAll(beforeLines.subList(splitIdx, beforeLines.size))
        }

        val startIdx = if (firstPlaceholderIdx >= 0) firstPlaceholderIdx else filteredLines.size
        for (i in startIdx until filteredLines.size) {
            val (hasPlaceholder, cleaned) = stripped[i]
            if (hasPlaceholder) {
                if (cleaned.isNotEmpty()) {
                    rowBuffer.add(cleaned)
                }
                val rowText = rowBuffer.joinToString(" ").trim()
                if (rowText.isNotEmpty()) {
                    val normalizedRow = existingNumberedRowRegex.replaceFirst(rowText, "")
                        .trim()
                        .replace(Regex("""^(?:00|\d+\.\d{2})\s+"""), "")
                        .replace(trailingDropdownSymbolRegex, "")
                        .trim()
                    val candidateRow = "${rows.size + 1}. $normalizedRow"
                    if (normalizedRow.any { it.isLetterOrDigit() } &&
                        candidateRow.count { it.isLetterOrDigit() } >= 4
                    ) {
                        rows.add(candidateRow)
                    }
                }
                rowBuffer.clear()
            } else {
                val raw = filteredLines[i].trim()
                if (!standaloneDropdownSymbolRegex.matches(raw)) {
                    rowBuffer.add(raw)
                }
            }
        }

        val rawStem = questionLines.joinToString(" ").trim()
        val cleanedStem = leadingQuestionPrefixRegex.replaceFirst(rawStem, "")
            .replace(trailingMarkedChromeRegex, "")
            .trim()
        return cleanedStem to rows
    }

    private fun findMatchingStemEndIndex(beforeLines: List<String>): Int {
        if (beforeLines.size <= 1) return 0
        val punctuatedIdx = (0 until beforeLines.lastIndex).lastOrNull { idx ->
            val trimmed = beforeLines[idx].trim()
            trimmed.endsWith(".") || trimmed.endsWith(":") || trimmed.endsWith("?")
        }
        return if (punctuatedIdx != null) punctuatedIdx + 1 else beforeLines.lastIndex
    }

    private fun stripDropdownPlaceholder(line: String): Pair<Boolean, String> {
        val trimmed = line.trim()
        val cleaned = when {
            inlineChooseEllipsisRegex.containsMatchIn(trimmed) ->
                inlineChooseEllipsisRegex.replace(trimmed, "")
            standaloneChooseRegex.matches(trimmed) -> ""
            trailingChooseRegex.containsMatchIn(trimmed) ->
                trailingChooseRegex.replace(trimmed, "")
            trailingCapChooseRegex.containsMatchIn(trimmed) ->
                trailingCapChooseRegex.replace(trimmed, "")
            else -> return false to trimmed
        }
        val normalized = cleaned
            .trim()
            .removeSuffix("->")
            .removeSuffix("→")
            .removeSuffix("=>")
            .trim()
            .replace(trailingDropdownSymbolRegex, "")
            .trim()
        return true to normalized
    }

    private fun isDropdownPlaceholderOnly(cleaned: String): Boolean =
        standaloneChooseRegex.matches(cleaned) ||
            cleaned.startsWith("choose...", ignoreCase = true) ||
            cleaned.startsWith("choose…", ignoreCase = true)

    private fun extractTrueFalseOptions(
        questionLines: MutableList<String>,
        options: MutableList<String>
    ) {
        var hasTrue = false
        var hasFalse = false
        val remaining = mutableListOf<String>()

        for (line in questionLines) {
            val match = standaloneTrueFalseRegex.matchEntire(line)
            when (match?.groupValues?.get(1)?.lowercase()) {
                "true" -> hasTrue = true
                "false" -> hasFalse = true
                else -> remaining.add(line)
            }
        }

        if (hasTrue && hasFalse) {
            questionLines.clear()
            questionLines.addAll(remaining)
            options.add("A) True")
            options.add("B) False")
        }
    }
}
