package com.resyst.qscan.data.imaging

import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.PointF2

/**
 * Widens a card crop for the "crop looks incomplete" safety net: enough margin to bring back a stem
 * line or first option the colour-based card detector missed, while keeping the text far larger than
 * an uncropped photo of the whole laptop would.
 */
object CropExpansion {
    const val MIN_VERTICAL_PAD = 0.12f
    const val VERTICAL_PAD_OF_HEIGHT = 0.45f
    const val HORIZONTAL_PAD = 0.08f

    fun expanded(quad: CropQuad): CropQuad {
        val xs = listOf(quad.topLeft.x, quad.topRight.x, quad.bottomRight.x, quad.bottomLeft.x)
        val ys = listOf(quad.topLeft.y, quad.topRight.y, quad.bottomRight.y, quad.bottomLeft.y)
        val left = xs.min()
        val right = xs.max()
        val top = ys.min()
        val bottom = ys.max()
        if (left <= 0.001f && top <= 0.001f && right >= 0.999f && bottom >= 0.999f) return CropQuad.NONE
        val padY = maxOf(MIN_VERTICAL_PAD, (bottom - top) * VERTICAL_PAD_OF_HEIGHT)
        val l = (left - HORIZONTAL_PAD).coerceIn(0f, 1f)
        val r = (right + HORIZONTAL_PAD).coerceIn(0f, 1f)
        val t = (top - padY).coerceIn(0f, 1f)
        val b = (bottom + padY).coerceIn(0f, 1f)
        return CropQuad(
            topLeft = PointF2(l, t),
            topRight = PointF2(r, t),
            bottomRight = PointF2(r, b),
            bottomLeft = PointF2(l, b)
        )
    }
}
