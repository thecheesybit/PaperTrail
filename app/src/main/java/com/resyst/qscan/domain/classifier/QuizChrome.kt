package com.resyst.qscan.domain.classifier

/** Edit-distance helpers used to match OCR-damaged UI strings. */
internal object FuzzyText {
    /** Lowercase letters and digits only. */
    fun squash(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }

    fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }

    /** True when [text] (squashed) is within a length-scaled edit distance of squashed [target]. */
    fun near(text: String, target: String): Boolean {
        val s = squash(text)
        val t = squash(target)
        return editDistance(s, t) <= maxOf(1, t.length / 4)
    }
}

/**
 * Fuzzy, position-independent recognition of LMS quiz chrome (timer, navigation buttons, breadcrumbs,
 * status lines, review-mode lines, summary-table header). Applied per OCR line before row merging.
 */
internal object QuizChrome {

    enum class Kind { CONTENT, DROP, QUESTION_HEADER, SELECT_ONE, SELECT_MULTI, ANSWER_BOX }

    data class Cleaned(val kind: Kind, val text: String)

    private val timerRegex = Regex("""\d{0,2}:\d{2}:\d{2}|\d{1,2}:\d{2}""")
    private val hasSecondsRegex = Regex("""^\d{0,2}:\d{2}:\d{2}$""")
    private val leadingHideBeforeQuestionRegex = Regex("""^Hide\s+(?=Q\s*\d+[.)]|Question\b)""", RegexOption.IGNORE_CASE)
    private val markedOutOfRegex = Regex(
        """^\S{0,2}ark(?:ed)?\s*(?:\d+(?:[.,]\d+)?\s*)?[o0c]u[tl]?\s*[o0c]f\b.*""",
        RegexOption.IGNORE_CASE
    )
    private val gradeLineRegex = Regex("""^grade\b.*\bout\s*of\b.*""", RegexOption.IGNORE_CASE)
    private val weekdayDateRegex = Regex(
        """^(?:mon|tues|wednes|thurs|fri|satur|sun)day,?\s+\d{1,2}\s+\p{L}+\s+\d{4}.*""",
        RegexOption.IGNORE_CASE
    )
    private val durationRegex = Regex(
        """^\d+\s*(?:days?|hours?|mins?|minutes?|secs?|seconds?)(?:\s+\d+\s*(?:hours?|mins?|minutes?|secs?|seconds?))*$""",
        RegexOption.IGNORE_CASE
    )
    private val headerValueRegex = Regex("""^(?:finished|in progress|never submitted|not yet started)$""", RegexOption.IGNORE_CASE)
    private val answerBoxRegex = Regex("""^answer\s*:?\s*[_\[\]\s]*$""", RegexOption.IGNORE_CASE)
    private val headerNumberRegex = Regex("""^(\p{L}{4,10})\s*(\d{1,3})$""")
    private val reviewExactRegex = Regex(
        """^(?:partially\s+correct|correct|incorrect)\.?$|^grade$|^edit\s+question$""",
        RegexOption.IGNORE_CASE
    )
    private val summaryLabelRegex = Regex("""^state\s*:?$""", RegexOption.IGNORE_CASE)

    private val navPhrases = listOf(
        "nextpage", "previouspage", "finishattempt", "flagquestion", "removeflag", "clearmychoice",
        "quiznavigation", "notanswered", "answersaved", "notyetanswered", "information", "finishreview",
        "startanewpreview", "showonepageatatime", "backtothecourse", "jumpto"
    )

    /** Phrases that count as navigation chrome even for the narrow redaction filter. */
    private val redactionPhrases = setOf(
        "nextpage", "previouspage", "finishattempt", "quiznavigation", "flagquestion", "clearmychoice"
    )

    private val summaryLabels = listOf("startedon", "completedon", "timetaken")

    /** True when the page carries a Started/State/Completed header table or review-mode marks. */
    fun hasReviewContext(texts: List<String>): Boolean = texts.any { raw ->
        val t = raw.trim()
        summaryLabelRegex.matches(t) || markedOutOfRegex.matches(t) || weekdayDateRegex.matches(t) ||
            summaryLabels.any { FuzzyText.near(t, it) }
    }

    /** Classifies one raw OCR line. [reviewContext] enables value-only rows such as "Finished" or "Correct". */
    fun clean(raw: String, reviewContext: Boolean = false): Cleaned {
        var t = stripTimer(raw.trim()).replace(leadingHideBeforeQuestionRegex, "").trim()
        if (t.isEmpty()) return Cleaned(Kind.DROP, "")
        val squashed = FuzzyText.squash(t)
        if (squashed.isEmpty()) return Cleaned(Kind.CONTENT, t)
        selectCue(squashed)?.let { return it }
        headerCell(t)?.let { return it }
        if (answerBoxRegex.matches(t) && FuzzyText.near(t.substringBefore(':'), "answer")) {
            return Cleaned(Kind.ANSWER_BOX, "Answer:")
        }
        if (isTimerToggleButton(t)) return Cleaned(Kind.DROP, "")
        if (isDroppable(t, squashed, reviewContext)) return Cleaned(Kind.DROP, "")
        t = t.trim()
        return Cleaned(Kind.CONTENT, t)
    }

    /** Narrow check for visual redaction: timer and navigation controls only. */
    fun isNavigationChrome(raw: String): Boolean {
        val t = raw.trim()
        if (hasSecondsRegex.matches(t)) return true
        if (stripTimer(t).isEmpty()) return true
        val s = FuzzyText.squash(t)
        return s.length >= 8 && redactionPhrases.any { FuzzyText.near(t, it) }
    }

    private fun isDroppable(t: String, squashed: String, reviewContext: Boolean): Boolean =
        isNavPhrase(t, squashed) ||
            markedOutOfRegex.matches(t) || gradeLineRegex.matches(t) ||
            isSummaryRow(t, reviewContext) ||
            (reviewContext && (reviewExactRegex.matches(t) || headerValueRegex.matches(t))) ||
            isBreadcrumb(t)

    private fun isNavPhrase(t: String, squashed: String): Boolean {
        if (squashed.length < 6) return false
        val core = t.trimEnd('.', ' ', '…')
        return navPhrases.any { phrase ->
            FuzzyText.near(core, phrase) ||
                (phrase == "finishattempt" && squashed.startsWith("finishattempt".take(10)) && t.contains("..."))
        }
    }

    private fun isSummaryRow(t: String, reviewContext: Boolean): Boolean {
        if (weekdayDateRegex.matches(t) || (reviewContext && durationRegex.matches(t))) return true
        if (summaryLabelRegex.matches(t)) return true
        val words = t.split(Regex("""\s+"""))
        if (words.size < 2) return false
        val label = FuzzyText.squash(words[0] + words[1])
        val rest = words.drop(2).joinToString(" ").trim()
        val isLabel = summaryLabels.any { FuzzyText.near(label, it) }
        return isLabel && (rest.isEmpty() || weekdayDateRegex.matches(rest) || rest.firstOrNull()?.isDigit() == true)
    }

    private fun isBreadcrumb(t: String): Boolean {
        if (t.contains('?') || t.length > 160) return false
        val words = t.split(Regex("""[\s/>»]+""")).filter { it.isNotBlank() }
        if (words.size < 2) return false
        val hasDashboard = words.any { it.length >= 6 && FuzzyText.near(it, "dashboard") }
        val hits = listOf("dashboard", "courses", "preview").count { target ->
            words.any { it.length >= 5 && FuzzyText.near(it, target) }
        }
        return hits >= 2 || (hasDashboard && words.size <= 12)
    }

    private fun headerCell(t: String): Cleaned? {
        val m = headerNumberRegex.matchEntire(t) ?: return null
        if (!FuzzyText.near(m.groupValues[1], "question")) return null
        return Cleaned(Kind.QUESTION_HEADER, "Question ${m.groupValues[2]}")
    }

    private fun selectCue(squashed: String): Cleaned? {
        val multi = listOf("selectoneormore", "chooseoneormore", "selectallthatapply")
        if (squashed.length in 12..24 && multi.any { FuzzyText.editDistance(squashed, it) <= maxOf(1, it.length / 5) }) {
            return Cleaned(Kind.SELECT_MULTI, "Select one or more:")
        }
        val single = listOf("selectone", "chooseone")
        if (squashed.length in 7..11 && single.any { FuzzyText.editDistance(squashed, it) <= 2 }) {
            return Cleaned(Kind.SELECT_ONE, "Select one:")
        }
        return null
    }

    /** Removes `Time left h:mm:ss Hide` (and OCR variants) wherever it sits in the line. */
    private fun stripTimer(t: String): String {
        stripLeadingTimeLeft(t)?.let { return it }
        return stripTimerByClock(t)
    }

    /**
     * `Time left 1:5530 Hde`, `Time left 1:55.36`, `lime lett 1:35:19 Hide`, `Time left 1:54`: when a
     * line opens with the two timer words, drop them, the clock tokens after them and the Hide button.
     */
    private fun stripLeadingTimeLeft(t: String): String? {
        val words = t.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (words.size < 2 || !isTimeWord(words[0]) || !isTimeWord(words[1])) return null
        val w0 = FuzzyText.squash(words[0])
        val w1 = FuzzyText.squash(words[1])
        if (FuzzyText.editDistance(w0, "time") > 1 || FuzzyText.editDistance(w1, "left") > 1) return null
        var i = 2
        while (i < words.size && isClockToken(words[i])) i++
        if (i == 2) return null
        if (i < words.size && isHideWord(words[i])) i++
        return words.drop(i).joinToString(" ")
    }

    private fun isClockToken(w: String): Boolean {
        val digits = w.count { it.isDigit() }
        return digits >= 1 && w.all { it.isDigit() || it in ":.;,|'" }
    }

    private fun stripTimerByClock(t: String): String {
        val match = timerRegex.find(t)
        if (match == null) {
            return if (t.length <= 12 && FuzzyText.near(t, "timeleft")) "" else t
        }
        val before = t.substring(0, match.range.first).trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val after = t.substring(match.range.last + 1).trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val keptBefore = before.dropLastWhile { isTimeWord(it) }
        val removedWords = before.size - keptBefore.size
        val hideFollows = after.firstOrNull()?.let { isHideWord(it) } == true
        val seconds = hasSecondsRegex.matches(match.value)
        val isTimer = removedWords > 0 || (before.isEmpty() && (hideFollows || (seconds && after.isEmpty())))
        if (!isTimer) return t
        val keptAfter = if (hideFollows) after.drop(1) else after
        return (keptBefore + keptAfter).joinToString(" ")
    }

    /** A line that is only the timer's `Hide`/`Show` toggle button (OCR variants such as `Hde`, `H1de`). */
    fun isTimerToggleButton(t: String): Boolean {
        val trimmed = t.trim()
        if (trimmed.length > 5 || trimmed.contains(' ')) return false
        val s = FuzzyText.squash(trimmed)
        return s.length >= 3 && ((s[0] == 'h' && FuzzyText.editDistance(s, "hide") <= 1) || s == "show")
    }

    private fun isTimeWord(w: String): Boolean =
        FuzzyText.editDistance(FuzzyText.squash(w), "time") <= 1 || FuzzyText.editDistance(FuzzyText.squash(w), "left") <= 1

    private fun isHideWord(w: String): Boolean {
        val s = FuzzyText.squash(w)
        return s == "h" || FuzzyText.editDistance(s, "hide") <= 1
    }
}
