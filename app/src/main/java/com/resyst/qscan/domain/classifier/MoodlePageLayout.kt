package com.resyst.qscan.domain.classifier

import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.RectBox

/**
 * Finds the question area of a photographed Moodle quiz page from OCR text alone, using the page's
 * own landmarks instead of the card colour (which is faint or clipped on many laptop photos):
 *
 * - the grey info box on the left ("Question 7 / Not yet answered / Marked out of 1.00 / Flag question"),
 *   which also gives the real Moodle question number and its marks;
 * - the "Time left … Hide" box just above the card;
 * - the "Quiz navigation / number grid / Finish attempt / Webcam" panel on the right;
 * - the "Previous page / Next page" buttons below the card.
 *
 * [analyze] works on OCR of the whole (oriented, uncropped) photo; all boxes are in that image's pixels.
 */
object MoodlePageLayout {

    data class Header(
        /** Moodle's own question number ("Question 7"). */
        val number: Int,
        /** "Marked out of 2.00" value as printed, e.g. "2.00", or null when not readable. */
        val marks: String?,
        val box: RectBox
    )

    data class Result(
        /** Pixel rectangle that holds the question card(s) and nothing of the surrounding UI. */
        val region: RectBox,
        /** Info-box headers top to bottom (one per question on the page). */
        val headers: List<Header>,
        /** How many kinds of landmark were found (info box, timer, right panel, page buttons). */
        val landmarkKinds: Int
    )

    private val headerInlineRegex = Regex("""^(\S{4,10}?)\s*(\d{1,3})$""")
    private val digitsOnlyRegex = Regex("""^\d{1,3}$""")
    private val marksValueRegex = Regex("""(\d{1,3}[.,]\d{1,2})""")
    private val numberGridRegex = Regex("""^[\d\s|\[\]()lI!.,]+$""")
    /** "1:55:41", "1:55.36", "1:5530 Hde": h:mm with a real colon, optional seconds, a short tail. */
    private val timerRegex = Regex("""^\D{0,12}\d\s*[:;]\s*\d{2}\s*[:.;]?\s*\d{0,2}\D{0,6}$""")

    private val sidebarTargets = listOf(
        "notyetanswered", "notanswered", "answersaved", "markedoutof", "flagquestion", "removeflag",
        "incorrect", "partiallycorrect", "complete"
    )
    private val panelTargets = listOf("quiznavigation", "webcam", "finishattempt", "startanewpreview")
    private val buttonTargets = listOf("previouspage", "nextpage")

    fun analyze(lines: List<OcrLineResult>, imageWidth: Int, imageHeight: Int): Result? {
        if (lines.size < 3 || imageWidth < 50 || imageHeight < 50) return null
        val lineH = medianHeight(lines)

        val headers = findHeaders(lines, lineH)
        val strongSidebar = lines.filter { isSidebarText(it.text) } + headers.map { it.second }
        val sidebarColumn = sidebarColumn(strongSidebar, imageWidth)
        val sidebarLines = if (sidebarColumn == null) emptyList() else lines.filter { line ->
            val cx = (line.box.left + line.box.right) / 2
            line.text.trim().length <= 24 && cx in sidebarColumn.first..sidebarColumn.second
        }

        val timerLines = lines.filter { isTimerText(it.text) }
        val panelLines = lines.filter { line ->
            val cx = (line.box.left + line.box.right) / 2
            cx > imageWidth * 0.55f && (isPanelText(line.text) || isNumberGrid(line.text) || isClippedPanelText(line, imageWidth))
        }
        val buttonLines = lines.filter { isButtonText(it.text) }

        val landmarkKinds = listOf(
            sidebarColumn != null,
            timerLines.isNotEmpty(),
            panelLines.any { isPanelText(it.text) },
            buttonLines.isNotEmpty()
        ).count { it }
        if (landmarkKinds == 0) return null
        // Without the info box the left edge is a guess that can swallow sidebar text; the colour crop
        // is the better choice then.
        if (sidebarColumn == null) return null

        val chrome = (sidebarLines + timerLines + panelLines + buttonLines).toSet()
        var content = lines.filter { it !in chrome && !isPageChrome(it.text) }

        // Horizontal bounds.
        val left = when {
            sidebarColumn != null -> sidebarColumn.second + (lineH * 0.6f).toInt()
            else -> (content.minOfOrNull { it.box.left } ?: 0) - lineH
        }
        val panelLeft = panelLines.minOfOrNull { it.box.left }
        content = content.filter { (it.box.left + it.box.right) / 2 > left }
        if (panelLeft != null) content = content.filter { (it.box.left + it.box.right) / 2 < panelLeft }
        if (content.size < 2) return null

        val right = when {
            panelLeft != null -> panelLeft - (lineH * 0.6f).toInt()
            else -> maxOf(content.maxOf { it.box.right }, timerLines.maxOfOrNull { it.box.right } ?: 0) + lineH
        }

        // Vertical bounds: the card starts level with the info box ("Question N"), below the timer.
        val firstHeaderTop = headers.minOfOrNull { it.second.box.top }
        val timerBottom = timerLines.maxOfOrNull { it.box.bottom }
        val top = when {
            firstHeaderTop != null -> firstHeaderTop - lineH / 2
            timerBottom != null -> timerBottom + lineH / 4
            else -> content.minOf { it.box.top } - lineH
        }
        content = content.filter { it.box.bottom > top }
        if (content.isEmpty()) return null
        val buttonsBelow = buttonLines.filter { it.box.top > top + lineH }
        val bottom = when {
            buttonsBelow.isNotEmpty() -> buttonsBelow.minOf { it.box.top } - lineH / 4
            else -> content.maxOf { it.box.bottom } + lineH
        }
        content = content.filter { it.box.top < bottom }
        if (content.size < 2) return null

        val padX = (imageWidth * 0.01f).toInt()
        val padY = (imageHeight * 0.01f).toInt()
        // Padding never reaches back into the info box, the navigation panel or the page buttons.
        val minLeft = sidebarColumn?.second?.plus(2) ?: 0
        val maxRight = panelLeft?.minus(2) ?: imageWidth
        val maxBottom = buttonsBelow.minOfOrNull { it.box.top - 2 } ?: imageHeight
        val region = RectBox(
            left = maxOf(left - padX, minLeft).coerceIn(0, imageWidth - 1),
            top = (top - padY).coerceIn(0, imageHeight - 1),
            right = minOf(right + padX, maxRight).coerceIn(1, imageWidth),
            bottom = minOf(bottom + padY, maxBottom).coerceIn(1, imageHeight)
        )
        if (region.right - region.left < imageWidth * 0.2f || region.bottom - region.top < imageHeight * 0.06f) {
            return null
        }
        return Result(
            region = region,
            headers = headers.map { it.first }.sortedBy { it.box.top },
            landmarkKinds = landmarkKinds
        )
    }

    /** Reads every "Question N" header and the "Marked out of X" value printed below it. */
    internal fun findHeaders(lines: List<OcrLineResult>, lineH: Int = medianHeight(lines)): List<Pair<Header, OcrLineResult>> {
        val out = mutableListOf<Pair<Header, OcrLineResult>>()
        for (line in lines) {
            val t = line.text.trim()
            var number: Int? = null
            headerInlineRegex.matchEntire(t)?.let { m ->
                if (isQuestionWord(m.groupValues[1])) number = m.groupValues[2].toIntOrNull()
            }
            if (number == null && isQuestionWord(t)) {
                // Big bold number recognised as its own line, just right of "Question".
                number = lines.firstOrNull { other ->
                    other !== line && digitsOnlyRegex.matches(other.text.trim()) &&
                        other.box.left >= line.box.right - lineH &&
                        other.box.left <= line.box.right + lineH * 3 &&
                        kotlin.math.abs(centerY(other) - centerY(line)) <= lineH
                }?.text?.trim()?.toIntOrNull()
            }
            val n = number ?: continue
            if (n <= 0) continue
            out += Header(n, findMarks(lines, line, lineH), line.box) to line
        }
        return out.distinctBy { it.first.box.top / maxOf(1, lineH) to it.first.number }
    }

    private fun findMarks(lines: List<OcrLineResult>, header: OcrLineResult, lineH: Int): String? {
        val marked = lines.firstOrNull { line ->
            FuzzyText.squash(line.text).startsWith("markedout") || FuzzyText.squash(line.text).startsWith("arkedout") ||
                FuzzyText.near(line.text.trim().take(13), "markedoutof")
        }?.takeIf { it.box.top >= header.box.top && it.box.top - header.box.bottom < lineH * 8 } ?: return null
        marksValueRegex.find(marked.text)?.let { return it.groupValues[1].replace(',', '.') }
        val below = lines.filter { line ->
            line !== marked && line.box.top >= marked.box.top + lineH / 2 &&
                line.box.top - marked.box.bottom < lineH * 2 &&
                line.box.left < marked.box.right && line.box.right > marked.box.left
        }.minByOrNull { it.box.top } ?: return null
        return marksValueRegex.matchEntire(below.text.trim())?.groupValues?.get(1)?.replace(',', '.')
    }

    private fun isQuestionWord(word: String): Boolean {
        val s = FuzzyText.squash(word)
        return s.length in 6..10 && FuzzyText.editDistance(s, "question") <= 2
    }

    private fun isSidebarText(text: String): Boolean {
        val t = text.trim()
        if (t.length > 26) return false
        val s = FuzzyText.squash(t)
        if (s.startsWith("markedout") || s.startsWith("arkedout")) return true
        return s.length >= 6 && sidebarTargets.any { FuzzyText.near(t, it) }
    }

    private fun isTimerText(text: String): Boolean {
        val t = text.trim()
        val words = t.split(Regex("""\s+"""))
        val timeWord = words.getOrNull(0)?.let { FuzzyText.editDistance(FuzzyText.squash(it), "time") <= 1 } == true
        val leftWord = words.getOrNull(1)?.let { FuzzyText.editDistance(FuzzyText.squash(it), "left") <= 1 } == true
        if (timeWord && leftWord) return true
        if (t.length <= 24 && timerRegex.matches(t)) return true
        return QuizChrome.isTimerToggleButton(t)
    }

    private fun isPanelText(text: String): Boolean {
        val t = text.trim().trimEnd('.', '…', ' ')
        val s = FuzzyText.squash(t)
        return s.length >= 5 && panelTargets.any { FuzzyText.near(t, it) || s.startsWith(it.take(9)) }
    }

    /**
     * Close-ups cut the right panel at the photo edge: "Wel", "Webc", "Quiz nc", "Finis", "Qu". A short
     * scrap that starts like a panel word, or any short scrap touching the right edge, is panel.
     */
    private fun isClippedPanelText(line: OcrLineResult, imageWidth: Int): Boolean {
        val t = line.text.trim()
        if (t.length > 9 || line.box.left < imageWidth * 0.8f) return false
        val s = FuzzyText.squash(t)
        if (s.isEmpty()) return false
        val prefixOfPanelWord = s.length >= 2 && panelTargets.any { it.startsWith(s) || (s.length >= 4 && it.startsWith(s.take(4))) }
        val touchesEdge = line.box.right >= imageWidth * 0.97f && t.length <= 5
        return prefixOfPanelWord || touchesEdge
    }

    private fun isNumberGrid(text: String): Boolean {
        val t = text.trim()
        return t.count { it.isDigit() } >= 1 && t.length <= 24 && numberGridRegex.matches(t)
    }

    private fun isButtonText(text: String): Boolean {
        val t = text.trim()
        val s = FuzzyText.squash(t)
        return s.length in 6..14 && buttonTargets.any { FuzzyText.near(t, it) }
    }

    /** Page furniture that is neither the question nor a landmark: "Back", headings cut by the frame. */
    private fun isPageChrome(text: String): Boolean {
        val s = FuzzyText.squash(text)
        return s == "back" || s.length <= 1
    }

    private fun sidebarColumn(strong: List<OcrLineResult>, imageWidth: Int): Pair<Int, Int>? {
        if (strong.isEmpty()) return null
        val left = strong.minOf { it.box.left }
        val right = strong.maxOf { it.box.right }
        // The info box is a narrow column on the left; a full-width header row (printed review) is not.
        if (right - left > imageWidth * 0.30f || left > imageWidth * 0.5f) return null
        return left to right
    }

    private fun centerY(line: OcrLineResult): Int = (line.box.top + line.box.bottom) / 2

    private fun medianHeight(lines: List<OcrLineResult>): Int {
        val hs = lines.map { (it.box.bottom - it.box.top).coerceAtLeast(1) }.sorted()
        return if (hs.isEmpty()) 20 else hs[hs.size / 2]
    }
}
