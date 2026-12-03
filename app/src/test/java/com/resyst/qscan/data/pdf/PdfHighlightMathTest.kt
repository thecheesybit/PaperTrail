package com.resyst.qscan.data.pdf

import com.resyst.qscan.data.local.db.MigrationSql
import com.resyst.qscan.data.local.db.correctionsToSerializedString
import com.resyst.qscan.data.local.db.deserializeCorrections
import com.resyst.qscan.domain.model.OcrCorrection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfHighlightMathTest {

    @Test
    fun `findHighlightWordSpans matches exact corrected words ignoring punctuation and case`() {
        val line = "What is the Correct answer to this Question?"
        val spans = AiReadablePdfGenerator.findHighlightWordSpans(line, setOf("correct", "question"))
        val matched = spans.map { line.substring(it.first, it.last + 1) }
        assertEquals(listOf("Correct", "Question"), matched)
    }

    @Test
    fun `findHighlightWordSpans avoids partial substring matches`() {
        val line = "Incorrectly worded questions are classified."
        val spans = AiReadablePdfGenerator.findHighlightWordSpans(line, setOf("correct", "word", "question"))
        assertTrue(spans.isEmpty())
    }

    @Test
    fun `corrections serialization roundtrip and migration 3 to 4`() {
        val original = listOf(
            OcrCorrection("coect", "correct", 0.72f),
            OcrCorrection("queslion", "question", 0.65f)
        )
        val roundtrip = deserializeCorrections(correctionsToSerializedString(original))
        assertEquals(original, roundtrip)

        assertEquals(1, MigrationSql.MIGRATION_3_4.size)
        assertTrue(MigrationSql.MIGRATION_3_4[0].contains("correctionsSerialized TEXT NOT NULL DEFAULT ''"))
    }
}
