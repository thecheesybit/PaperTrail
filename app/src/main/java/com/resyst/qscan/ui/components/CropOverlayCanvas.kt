package com.resyst.qscan.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.PointF2
import kotlin.math.hypot

private enum class QuadCorner {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_RIGHT,
    BOTTOM_LEFT
}

private val EmeraldLine = Color(0xFF3ECF7A)
private val ScrimColor = Color(0x8C000000)

/**
 * Interactive 4-corner perspective crop overlay mapped to normalized `[0f, 1f]` quad coordinates.
 * Renders a dimmed outer scrim, emerald polygon edges, and draggable corner handles.
 */
@Composable
fun CropOverlayCanvas(
    quad: CropQuad,
    onQuadChange: (CropQuad) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestQuad by rememberUpdatedState(quad)
    val latestOnQuadChange by rememberUpdatedState(onQuadChange)
    var activeCorner by remember { mutableStateOf<QuadCorner?>(null) }

    Canvas(
        modifier = modifier.pointerInput(Unit) {
            val hitRadiusPx = 28.dp.toPx()
            var dragPosition = Offset.Zero

            detectDragGestures(
                onDragStart = { startOffset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val nearest = findNearestCorner(latestQuad, startOffset, w, h, hitRadiusPx)
                    activeCorner = nearest
                    if (nearest != null) {
                        dragPosition = latestQuad.cornerPoint(nearest).toOffset(w, h)
                    }
                },
                onDrag = { change, dragAmount ->
                    val corner = activeCorner ?: return@detectDragGestures
                    change.consume()
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    dragPosition = Offset(
                        x = (dragPosition.x + dragAmount.x).coerceIn(0f, w),
                        y = (dragPosition.y + dragAmount.y).coerceIn(0f, h)
                    )
                    val normalized = PointF2(
                        x = (dragPosition.x / w).coerceIn(0f, 1f),
                        y = (dragPosition.y / h).coerceIn(0f, 1f)
                    )
                    val candidate = latestQuad.withCorner(corner, normalized)
                    // Reject drags that would make the quad concave, self-crossing or too small.
                    if (isValidQuad(candidate, w, h) || !isValidQuad(latestQuad, w, h)) {
                        latestOnQuadChange(candidate)
                    }
                },
                onDragEnd = { activeCorner = null },
                onDragCancel = { activeCorner = null }
            )
        }
    ) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val tl = quad.topLeft.toOffset(w, h)
        val tr = quad.topRight.toOffset(w, h)
        val br = quad.bottomRight.toOffset(w, h)
        val bl = quad.bottomLeft.toOffset(w, h)

        val quadPath = Path().apply {
            moveTo(tl.x, tl.y)
            lineTo(tr.x, tr.y)
            lineTo(br.x, br.y)
            lineTo(bl.x, bl.y)
            close()
        }

        // Dim region outside the active perspective crop quad
        val scrimPath = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(0f, 0f, w, h))
            addPath(quadPath)
        }
        drawPath(path = scrimPath, color = ScrimColor)

        // Crisp emerald quad perimeter
        drawPath(
            path = quadPath,
            color = EmeraldLine,
            style = Stroke(
                width = 2.5.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        // Subtle mid-edge grab indicators
        drawMidTick(tl, tr)
        drawMidTick(tr, br)
        drawMidTick(br, bl)
        drawMidTick(bl, tl)

        // Draggable corner handles
        val handleRadius = 10.dp.toPx()
        val haloRadius = 18.dp.toPx()
        listOf(
            QuadCorner.TOP_LEFT to tl,
            QuadCorner.TOP_RIGHT to tr,
            QuadCorner.BOTTOM_RIGHT to br,
            QuadCorner.BOTTOM_LEFT to bl
        ).forEach { (corner, point) ->
            val isActive = corner == activeCorner
            if (isActive) {
                drawCircle(
                    color = EmeraldLine.copy(alpha = 0.28f),
                    radius = haloRadius,
                    center = point
                )
            }
            drawCircle(
                color = Color(0xFF0E1114),
                radius = if (isActive) handleRadius * 1.15f else handleRadius,
                center = point
            )
            drawCircle(
                color = EmeraldLine,
                radius = if (isActive) handleRadius * 1.15f else handleRadius,
                center = point,
                style = Stroke(width = 3.dp.toPx())
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMidTick(
    start: Offset,
    end: Offset
) {
    val mid = Offset((start.x + end.x) / 2f, (start.y + end.y) / 2f)
    drawCircle(
        color = EmeraldLine.copy(alpha = 0.85f),
        radius = 3.5.dp.toPx(),
        center = mid
    )
}

private fun PointF2.toOffset(width: Float, height: Float): Offset =
    Offset(x.coerceIn(0f, 1f) * width, y.coerceIn(0f, 1f) * height)

private const val MIN_EDGE_FRACTION = 0.08f

/** True when the quad is convex (consistent cross-product sign) with every edge at least the minimum span. */
private fun isValidQuad(q: CropQuad, w: Float, h: Float): Boolean {
    val pts = listOf(q.topLeft, q.topRight, q.bottomRight, q.bottomLeft)
        .map { Offset(it.x * w, it.y * h) }
    val minEdge = MIN_EDGE_FRACTION * minOf(w, h)
    var positive = 0
    var negative = 0
    for (i in pts.indices) {
        val a = pts[i]
        val b = pts[(i + 1) % 4]
        val c = pts[(i + 2) % 4]
        if (hypot(b.x - a.x, b.y - a.y) < minEdge) return false
        val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
        if (cross > 0f) positive++ else if (cross < 0f) negative++ else return false
    }
    return positive == 4 || negative == 4
}

private fun CropQuad.cornerPoint(corner: QuadCorner): PointF2 = when (corner) {
    QuadCorner.TOP_LEFT -> topLeft
    QuadCorner.TOP_RIGHT -> topRight
    QuadCorner.BOTTOM_RIGHT -> bottomRight
    QuadCorner.BOTTOM_LEFT -> bottomLeft
}

private fun CropQuad.withCorner(corner: QuadCorner, point: PointF2): CropQuad = when (corner) {
    QuadCorner.TOP_LEFT -> copy(topLeft = point)
    QuadCorner.TOP_RIGHT -> copy(topRight = point)
    QuadCorner.BOTTOM_RIGHT -> copy(bottomRight = point)
    QuadCorner.BOTTOM_LEFT -> copy(bottomLeft = point)
}

private fun findNearestCorner(
    quad: CropQuad,
    touch: Offset,
    width: Float,
    height: Float,
    maxRadiusPx: Float
): QuadCorner? {
    var bestCorner: QuadCorner? = null
    var bestDistance = maxRadiusPx
    for (corner in QuadCorner.entries) {
        val pt = quad.cornerPoint(corner).toOffset(width, height)
        val dist = hypot(pt.x - touch.x, pt.y - touch.y)
        if (dist <= bestDistance) {
            bestDistance = dist
            bestCorner = corner
        }
    }
    return bestCorner
}
