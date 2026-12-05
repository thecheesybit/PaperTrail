package com.resyst.qscan.data.imaging

import org.junit.Assert.assertEquals
import org.junit.Test

class BurstPickerTest {

    @Test
    fun `picks the sharpest shot`() {
        assertEquals(1, BurstPicker.sharpestIndex(listOf(210f, 640f, 380f)))
        assertEquals(2, BurstPicker.sharpestIndex(listOf(90f, 120f, 900f)))
    }

    @Test
    fun `earliest shot wins a tie`() {
        assertEquals(0, BurstPicker.sharpestIndex(listOf(500f, 500f, 300f)))
    }

    @Test
    fun `unreadable shots are skipped`() {
        assertEquals(2, BurstPicker.sharpestIndex(listOf(-1f, Float.NaN, 15f)))
    }

    @Test
    fun `falls back to the first shot when nothing scored`() {
        assertEquals(0, BurstPicker.sharpestIndex(listOf(-1f, Float.NaN)))
        assertEquals(0, BurstPicker.sharpestIndex(emptyList()))
    }
}
