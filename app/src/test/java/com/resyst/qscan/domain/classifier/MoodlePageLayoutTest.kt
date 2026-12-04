package com.resyst.qscan.domain.classifier

import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.RectBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Layouts transcribed from real 1500x675 photos of the CET mock quiz (Dec 2026). */
class MoodlePageLayoutTest {

    private fun l(text: String, left: Int, top: Int, right: Int, bottom: Int) =
        OcrLineResult(text, 0.9f, RectBox(left, top, right, bottom))

    /** "Q5. By what method…" photo: info box left, timer, quiz navigation + webcam right, buttons below. */
    private val methodPage = listOf(
        l("Mock End Semester Examination", 120, 15, 715, 60),
        l("Back", 180, 140, 230, 165),
        l("Quiz navigation", 1390, 120, 1500, 140),
        l("1011 12", 1400, 200, 1500, 220),
        l("Time left 1:55:06", 1178, 222, 1278, 244),
        l("Hide", 1288, 225, 1320, 243),
        l("17 18 1920", 1400, 235, 1500, 255),
        l("Question 8", 157, 252, 225, 268),
        l("Q5. By what method we can know what the receiver understood or got the message", 292, 262, 878, 282),
        l("Not yet", 157, 280, 197, 293),
        l("answered", 157, 295, 212, 308),
        l("Select one:", 292, 298, 368, 312),
        l("Marked out of", 157, 316, 232, 330),
        l("Finish attempt...", 1390, 318, 1480, 334),
        l("1.00", 157, 335, 182, 348),
        l("O1. listening", 298, 340, 405, 358),
        l("Webcam", 1390, 352, 1480, 375),
        l("Flag", 162, 368, 190, 382),
        l("O2. message", 298, 366, 410, 383),
        l("question", 157, 384, 205, 397),
        l("O3. feedback", 298, 391, 412, 408),
        l("O 4. transmitting", 298, 416, 430, 433),
        l("Previous page", 145, 488, 262, 512),
        l("Next page", 1255, 485, 1330, 510)
    )

    @Test
    fun `finds the card between info box, navigation panel and page buttons`() {
        val result = MoodlePageLayout.analyze(methodPage, 1500, 675)
        assertNotNull(result)
        val r = result!!.region
        assertTrue("left edge right of info box: $r", r.left > 232 - 20 && r.left < 292)
        assertTrue("right edge left of quiz navigation: $r", r.right < 1390 && r.right > 878)
        assertTrue("top at the info box: $r", r.top in 200..262)
        assertTrue("bottom above the buttons: $r", r.bottom in 433..495)
        assertEquals(8, result.headers.single().number)
        assertEquals("1.00", result.headers.single().marks)
    }

    @Test
    fun `reads question number split from a bold digit and two-mark questions`() {
        val lines = listOf(
            l("Back", 255, 65, 310, 90),
            l("Time left 1:55:41", 1365, 165, 1480, 185),
            l("Question", 232, 190, 290, 205),
            l("2", 293, 188, 303, 205),
            l("What is a blockchain?", 382, 205, 555, 225),
            l("Not yet", 232, 218, 280, 232),
            l("Marked out of", 232, 265, 322, 280),
            l("2.00", 232, 285, 257, 298),
            l("Oa.", 390, 255, 425, 270),
            l("A blockchain is a decentralized, distributed, digital ledger consisting of", 450, 268, 935, 287),
            l("Ob. More than one of the above", 390, 328, 645, 345),
            l("Previous page", 222, 530, 355, 552)
        )
        val result = MoodlePageLayout.analyze(lines, 1500, 675)
        assertNotNull(result)
        assertEquals(2, result!!.headers.single().number)
        assertEquals("2.00", result.headers.single().marks)
    }

    @Test
    fun `no landmarks means no opinion`() {
        val lines = listOf(
            l("What is a computer network?", 10, 10, 400, 30),
            l("a. The physical casing", 20, 50, 300, 70),
            l("b. A device used to display information", 20, 80, 400, 100)
        )
        assertNull(MoodlePageLayout.analyze(lines, 1000, 600))
    }
}
