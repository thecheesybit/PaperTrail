package com.resyst.qscan.data.imaging

import com.resyst.qscan.domain.model.CropQuad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImagingHeuristicsTest {

    @Test
    fun `glare-split Moodle blue card fragments rejoin into one card`() {
        val w = 120
        val h = 80
        val pixels = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        val cardBlue = 0xFFE5EEF4.toInt()
        // Left fragment x=[24..46], y=[30..56]; right fragment x=[54..84], y=[30..56]
        for (y in 30..56) {
            for (x in 24..46) pixels[y * w + x] = cardBlue
            for (x in 54..84) pixels[y * w + x] = cardBlue
        }
        val detected = DocumentCropDetector.findMoodleCardOnPixels(pixels, w, h)
        assertNotNull(detected)
        val q = detected!!.rawQuad
        assertTrue("left should cover ~0.20, was ${q.topLeft.x}", q.topLeft.x <= 0.22f)
        assertTrue("right should cover ~0.70, was ${q.topRight.x}", q.topRight.x >= 0.68f)
    }

    @Test
    fun `AdaptiveScreenDetector finds dark-mode card on bright surround`() {
        val w = 100
        val h = 80
        val pixels = IntArray(w * h) { 0xFFEEEEEE.toInt() }
        for (y in 16..64) {
            for (x in 15..85) {
                pixels[y * w + x] = 0xFF1E2229.toInt()
            }
        }
        val region = AdaptiveScreenDetector.findRegion(pixels, w, h)
        assertNotNull(region)
        assertTrue(region!!.areaFraction > 0.35f)
    }

    @Test
    fun `ScreenshotHeuristics detects uniform screenshots and CropQuad NONE`() {
        val w = 100
        val h = 100
        val flatPixels = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        val stats = ScreenshotHeuristics.computeStats(flatPixels, w, h)
        assertTrue(ScreenshotHeuristics.isScreenshotOrRender(ImageOrigin.GALLERY_NO_EXIF, stats))
        assertTrue(ScreenshotHeuristics.isUndetected(CropQuad.NONE))
        assertTrue(ScreenshotHeuristics.isUndetected(CropQuad.FULL))
    }

    @Test
    fun `EnhanceMath upscales small crops without exceeding cap`() {
        assertEquals(2f, EnhanceMath.scaleFactor(600f, 2800f), 0.001f)
        assertEquals(1f, EnhanceMath.scaleFactor(1800f, 2800f), 0.001f)
        assertEquals(0.5f, EnhanceMath.scaleFactor(4000f, 2000f), 0.001f)
    }
}
