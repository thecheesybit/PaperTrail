package com.resyst.qscan.data.pdf

import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.model.QuestionType

/**
 * Orders and labels questions the way Moodle's own review PDF does: by the "Question N" number read
 * from each photo. Pages whose number was not visible keep their capture position relative to the
 * numbered ones. Pure logic, unit tested.
 */
object PdfQuestionOrder {

    data class Entry(val page: QuestionPage, val label: String)

    fun order(pages: List<QuestionPage>): List<Entry> {
        val byCapture = pages.sortedBy { it.questionNumber }
        val anyNumbered = byCapture.any { it.sourceQuestionNumber != null }
        if (!anyNumbered) return byCapture.mapIndexed { i, p -> Entry(p, "Question ${i + 1}") }

        var lastKey = 0.0
        var sinceLast = 0
        val keyed = byCapture.map { page ->
            val n = page.sourceQuestionNumber
            val key = if (n != null) {
                lastKey = n.toDouble()
                sinceLast = 0
                n.toDouble()
            } else {
                sinceLast++
                lastKey + sinceLast * 0.001
            }
            key to page
        }
        return keyed.sortedBy { it.first }.map { (_, page) ->
            val n = page.sourceQuestionNumber
            Entry(page, if (n != null) "Question $n" else "Question (number not visible)")
        }
    }

    /** "A) Claroline" -> "a. Claroline", "3) Mother Tongue" -> "3. Mother Tongue", True/False unlabeled. */
    fun displayOption(option: String, type: QuestionType): String {
        val m = LABEL.find(option) ?: return option
        val label = m.groupValues[1]
        val body = option.substring(m.range.last + 1).trim()
        if (type == QuestionType.TRUE_FALSE && (body.equals("True", true) || body.equals("False", true))) return body
        return if (label[0].isLetter()) "${label.lowercase()}. $body" else "$label. $body"
    }

    /** " (Marks: 2.00)" when Moodle's "Marked out of" value was read, else empty. */
    fun marksSuffix(page: QuestionPage): String =
        page.sourceMarks.takeIf { it.isNotBlank() }?.let { " (Marks: $it)" }.orEmpty()

    private val LABEL = Regex("""^([A-Ha-h1-9])\)\s*""")
}
