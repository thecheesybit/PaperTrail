package com.resyst.qscan.data.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageCompressorMathTest {

    @Test
    fun `targetDimensions never upscales`() {
        assertEquals(1000 to 800, ImageCompressorMath.targetDimensions(1000, 800, 2400))
    }

    @Test
    fun `targetDimensions scales landscape long edge to max`() {
        assertEquals(2400 to 1800, ImageCompressorMath.targetDimensions(4000, 3000, 2400))
    }

    @Test
    fun `targetDimensions scales portrait long edge to max`() {
        assertEquals(1800 to 2400, ImageCompressorMath.targetDimensions(3000, 4000, 2400))
    }

    @Test
    fun `targetDimensions handles degenerate input`() {
        assertEquals(1 to 1, ImageCompressorMath.targetDimensions(0, 0, 2400))
    }

    @Test
    fun `sampleSize keeps decoded long edge at or above max`() {
        assertEquals(1, ImageCompressorMath.sampleSize(3000, 2000, 2400))
        assertEquals(2, ImageCompressorMath.sampleSize(4800, 3200, 2400))
        assertEquals(4, ImageCompressorMath.sampleSize(9600, 6400, 2400))
        for ((w, h) in listOf(4032 to 3024, 8000 to 6000, 12000 to 9000)) {
            val s = ImageCompressorMath.sampleSize(w, h, 2400)
            assertTrue(maxOf(w, h) / s >= 2400)
        }
    }

    @Test
    fun `orientedSize swaps axes for rotated orientations`() {
        assertEquals(300 to 400, ImageCompressorMath.orientedSize(400, 300, 6))
        assertEquals(300 to 400, ImageCompressorMath.orientedSize(400, 300, 8))
        assertEquals(400 to 300, ImageCompressorMath.orientedSize(400, 300, 1))
        assertEquals(400 to 300, ImageCompressorMath.orientedSize(400, 300, 3))
    }

    @Test
    fun `quality ladder steps down to floor`() {
        assertEquals(78, ImageCompressorMath.nextQuality(85))
        assertEquals(70, ImageCompressorMath.nextQuality(78))
        assertEquals(62, ImageCompressorMath.nextQuality(70))
        assertEquals(60, ImageCompressorMath.nextQuality(62))
        assertNull(ImageCompressorMath.nextQuality(60))
    }

    @Test
    fun `long edge fallbacks descend`() {
        assertEquals(listOf(2400, 2000, 1600), ImageCompressorMath.LONG_EDGE_FALLBACKS)
    }
}
