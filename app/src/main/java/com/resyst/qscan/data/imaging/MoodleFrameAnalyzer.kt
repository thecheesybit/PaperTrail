package com.resyst.qscan.data.imaging

import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.PointF2
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** High-level camera alignment status for live Moodle question framing. */
enum class AlignmentStatus {
    NO_CARD,
    TOO_FAR,
    OFF_CENTER,
    BLURRY,
    DUPLICATE,
    ALIGNING,
    LOCKED
}

/** Snapshot emitted by [MoodleFrameAnalyzer] to drive on-camera guidance, countdown, and auto-capture. */
data class FrameGuidance(
    val status: AlignmentStatus,
    val message: String,
    val detectedQuad: CropQuad?,
    val stabilityProgress: Float,
    val sharpnessScore: Float,
    val shouldAutoCapture: Boolean,
    val countdownSeconds: Int? = null,
    /**
     * When non-null, the screen should run one focus-and-lock at this normalized point
     * (0..1 in the preview). Focus is locked, never continuous, so the lens does not hunt.
     */
    val refocusAt: PointF2? = null
)

/**
 * Real-time CameraX [ImageAnalysis.Analyzer] tailored for Moodle question cards (`moodle.in`).
 *
 * Detects the cool-blue Moodle question card (excluding the left gray sidebar), evaluates frame
 * centering and Laplacian-like edge sharpness, emits live directional guidance, and triggers
 * auto-capture as soon as the card is framed and steady (no countdown).
 *
 * Focus: the camera is focused once and locked (see CameraFocusController). This analyzer only
 * asks for a new one-shot focus when the card stays blurry, instead of letting continuous
 * autofocus hunt. The screen then takes a short burst and keeps the sharpest shot, so a
 * slightly soft frame never blocks capture.
 */
class MoodleFrameAnalyzer(
    private val qualityAnalyzer: ImageQualityAnalyzer = ImageQualityAnalyzer(),
    private val onGuidance: (FrameGuidance) -> Unit
) : ImageAnalysis.Analyzer {

    @Volatile
    var autoCaptureEnabled: Boolean = true

    @Volatile
    var dedupGuardEnabled: Boolean = true

    @Volatile
    var knownHashes: List<Long> = emptyList()

    @Volatile
    var isPaused: Boolean = false

    /**
     * Wall-clock time until which a focus sweep may still be moving the lens. Auto-capture waits
     * for it; the focus controller sets it when a sweep starts and clears it when the lens locks.
     */
    @Volatile
    var focusBusyUntilMs: Long = 0L

    // Analysis-thread-only state.
    private var lastAnalyzedMs: Long = 0L
    private var lastCaptureTriggeredMs: Long = 0L
    private var stableSinceMs: Long = 0L
    private var lastCenterX: Float = -1f
    private var lastCenterY: Float = -1f
    private var duplicateSinceMs: Long = 0L
    private var blurrySinceMs: Long = 0L
    private var lastRefocusRequestMs: Long = 0L

    // Cross-thread request: set by callers, consumed on the analysis thread.
    @Volatile
    private var cooldownRequestedAtMs: Long = 0L

    /** Resets stability counters after a capture or retake so the same frame is not double-shot. */
    fun markCapturedCooldown() {
        cooldownRequestedAtMs = System.currentTimeMillis()
    }

    private fun consumeCooldownRequest() {
        val requested = cooldownRequestedAtMs
        if (requested == 0L) return
        cooldownRequestedAtMs = 0L
        lastCaptureTriggeredMs = requested
        stableSinceMs = 0L
        lastCenterX = -1f
        lastCenterY = -1f
    }

    override fun analyze(image: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            consumeCooldownRequest()
            if (isPaused || now - lastAnalyzedMs < ANALYZE_INTERVAL_MS) {
                return
            }
            lastAnalyzedMs = now

            val guidance = evaluateFrame(image, now)
            onGuidance(guidance)
        } catch (t: Throwable) {
            // Keep camera preview resilient on unexpected device buffer quirks.
            Log.w(TAG, "Frame analysis failed", t)
        } finally {
            image.close()
        }
    }

    private fun evaluateFrame(image: ImageProxy, now: Long): FrameGuidance {
        val full = image.toBitmap()
        // toBitmap() ignores cropRect, but the saved JPEG is cropped by the shared ViewPort.
        // Crop to cropRect first (before rotating) so live quad coordinates match the capture.
        val crop = image.cropRect
        val cl = crop.left.coerceIn(0, full.width - 1)
        val ct = crop.top.coerceIn(0, full.height - 1)
        val cr = crop.right.coerceIn(cl + 1, full.width)
        val cb = crop.bottom.coerceIn(ct + 1, full.height)
        val rgba = if (cl == 0 && ct == 0 && cr == full.width && cb == full.height) {
            full
        } else {
            val cropped = Bitmap.createBitmap(full, cl, ct, cr - cl, cb - ct)
            if (cropped !== full) full.recycle()
            cropped
        }
        val rotation = image.imageInfo.rotationDegrees
        val oriented = if (rotation != 0) {
            val m = Matrix().apply { postRotate(rotation.toFloat()) }
            val rotated = Bitmap.createBitmap(rgba, 0, 0, rgba.width, rgba.height, m, true)
            if (rotated !== rgba) rgba.recycle()
            rotated
        } else {
            rgba
        }

        return try {
            analyzeOrientedBitmap(oriented, now)
        } finally {
            if (!oriented.isRecycled) oriented.recycle()
        }
    }

    private fun analyzeOrientedBitmap(bitmap: Bitmap, now: Long): FrameGuidance {
        val srcW = bitmap.width
        val srcH = bitmap.height
        val scale = PROXY_WIDTH.toFloat() / max(srcW, srcH).coerceAtLeast(1)
        val w = (srcW * scale).toInt().coerceAtLeast(32)
        val h = (srcH * scale).toInt().coerceAtLeast(32)

        val proxy = Bitmap.createScaledBitmap(bitmap, w, h, false)
        val pixels = IntArray(w * h)
        try {
            proxy.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            if (proxy !== bitmap && !proxy.isRecycled) proxy.recycle()
        }

        val card = DocumentCropDetector.findMoodleOrWhiteCardOnPixels(pixels, w, h)
        if (card == null) {
            stableSinceMs = 0L
            duplicateSinceMs = 0L
            blurrySinceMs = 0L
            return FrameGuidance(
                status = AlignmentStatus.NO_CARD,
                message = "Screen not visible — point camera at Moodle",
                detectedQuad = null,
                stabilityProgress = 0f,
                sharpnessScore = 0f,
                shouldAutoCapture = false
            )
        }

        val quad = card.quad
        val cardW = quad.topRight.x - quad.topLeft.x
        val cardH = quad.bottomLeft.y - quad.topLeft.y
        val areaFrac = cardW * cardH

        // Judge clipping on the raw (unpadded, unclamped) bounds so the detector's outward padding
        // never makes a comfortably framed card look clipped.
        val raw = card.rawQuad
        val touchesEdge = raw.topLeft.x < EDGE_MARGIN ||
            raw.topRight.x > 1f - EDGE_MARGIN ||
            raw.topLeft.y < EDGE_MARGIN ||
            raw.bottomLeft.y > 1f - EDGE_MARGIN

        if (areaFrac < MIN_CARD_AREA) {
            stableSinceMs = 0L
            return FrameGuidance(
                status = AlignmentStatus.TOO_FAR,
                message = "Move closer — screen too far",
                detectedQuad = quad,
                stabilityProgress = 0f,
                sharpnessScore = 0f,
                shouldAutoCapture = false
            )
        }

        if (touchesEdge && areaFrac > MAX_CARD_AREA) {
            stableSinceMs = 0L
            return FrameGuidance(
                status = AlignmentStatus.OFF_CENTER,
                message = "Full frame not in view — move slightly back",
                detectedQuad = quad,
                stabilityProgress = 0f,
                sharpnessScore = 0f,
                shouldAutoCapture = false
            )
        }

        if (touchesEdge) {
            stableSinceMs = 0L
            val hint = when {
                raw.topLeft.x < EDGE_MARGIN -> "Full frame clipped — shift left"
                raw.topRight.x > 1f - EDGE_MARGIN -> "Full frame clipped — shift right"
                raw.topLeft.y < EDGE_MARGIN -> "Full frame clipped — tilt up"
                else -> "Full frame clipped — tilt down"
            }
            return FrameGuidance(
                status = AlignmentStatus.OFF_CENTER,
                message = hint,
                detectedQuad = quad,
                stabilityProgress = 0f,
                sharpnessScore = 0f,
                shouldAutoCapture = false
            )
        }

        val centerX = (quad.topLeft.x + quad.topRight.x) * 0.5f
        val centerY = (quad.topLeft.y + quad.bottomLeft.y) * 0.5f
        val moved = lastCenterX >= 0f &&
            (abs(centerX - lastCenterX) > MAX_CENTER_DRIFT || abs(centerY - lastCenterY) > MAX_CENTER_DRIFT)
        lastCenterX = centerX
        lastCenterY = centerY
        if (moved || stableSinceMs == 0L) {
            stableSinceMs = now
        }

        val sharpness = computeRegionSharpness(bitmap, quad)
        val isSharp = sharpness >= MIN_SHARPNESS
        if (isSharp) {
            blurrySinceMs = 0L
        } else if (blurrySinceMs == 0L) {
            blurrySinceMs = now
        }
        val refocusAt = pickRefocusPoint(now, isSharp, centerX, centerY)

        // A 64-bit picture hash cannot tell two Moodle questions with the same layout apart (real
        // CET photos of different questions hash 0-4 bits apart), so it must never stop a capture.
        // Repeats are removed after OCR instead, by Moodle question number or question text.
        if (BLOCK_REPEATS_BY_PICTURE_HASH && dedupGuardEnabled && knownHashes.isNotEmpty()) {
            val liveHash = qualityAnalyzer.computeHash(bitmap, quad)
            if (qualityAnalyzer.isNearDuplicate(liveHash, knownHashes, maxDistance = DUPLICATE_MAX_DISTANCE)) {
                stableSinceMs = 0L
                if (duplicateSinceMs == 0L) duplicateSinceMs = now
                val persistent = now - duplicateSinceMs >= DUPLICATE_HINT_AFTER_MS
                return FrameGuidance(
                    status = AlignmentStatus.DUPLICATE,
                    // Auto-capture stays off for a repeat, but the manual shutter is never blocked.
                    message = if (persistent) {
                        "Looks like a repeat, tap shutter to capture anyway"
                    } else {
                        "Already captured · Move to next question"
                    },
                    detectedQuad = quad,
                    stabilityProgress = 0f,
                    sharpnessScore = sharpness,
                    shouldAutoCapture = false,
                    refocusAt = refocusAt
                )
            }
        }
        duplicateSinceMs = 0L

        val focusSettled = now >= focusBusyUntilMs
        val cooldownDone = now - lastCaptureTriggeredMs >= CAPTURE_COOLDOWN_MS
        if (!autoCaptureEnabled || !cooldownDone) {
            stableSinceMs = 0L
            return FrameGuidance(
                status = if (isSharp) AlignmentStatus.ALIGNING else AlignmentStatus.BLURRY,
                message = when {
                    !isSharp || !focusSettled -> "Focusing…"
                    autoCaptureEnabled -> "Preparing next scan..."
                    else -> "Screen aligned · Tap shutter"
                },
                detectedQuad = quad,
                stabilityProgress = 0f,
                sharpnessScore = sharpness,
                shouldAutoCapture = false,
                refocusAt = refocusAt
            )
        }

        // Fire as soon as the card is framed and steady. A sharp frame needs only a moment of
        // steadiness; a frame the live check calls soft still fires after a short wait, because
        // the burst keeps the sharpest of several full-resolution shots (and the blur guard still
        // rejects a truly blurred one). This replaces the old 3-2-1 countdown that restarted
        // every time autofocus hunted.
        val steadyMs = (now - stableSinceMs).coerceAtLeast(0L)
        val fire = refocusAt == null && focusSettled &&
            ((isSharp && steadyMs >= FIRE_STEADY_MS) || steadyMs >= FORCE_FIRE_STEADY_MS)

        if (fire) {
            lastCaptureTriggeredMs = now
            stableSinceMs = 0L
            return FrameGuidance(
                status = AlignmentStatus.LOCKED,
                message = "Capturing…",
                detectedQuad = quad,
                stabilityProgress = 1f,
                sharpnessScore = sharpness,
                shouldAutoCapture = true,
                countdownSeconds = null
            )
        }

        val target = if (isSharp) FIRE_STEADY_MS else FORCE_FIRE_STEADY_MS
        return FrameGuidance(
            status = if (isSharp) AlignmentStatus.ALIGNING else AlignmentStatus.BLURRY,
            message = if (isSharp && focusSettled) "Screen aligned · Hold still" else "Focusing…",
            detectedQuad = quad,
            stabilityProgress = (steadyMs.toFloat() / target.toFloat()).coerceIn(0f, 1f),
            sharpnessScore = sharpness,
            shouldAutoCapture = false,
            countdownSeconds = null,
            refocusAt = refocusAt
        )
    }

    /**
     * Returns the card centre when a fresh one-shot focus is due: the card has looked soft for
     * [REFOCUS_AFTER_BLUR_MS], and no focus was requested in the last [REFOCUS_MIN_INTERVAL_MS].
     * Otherwise null, so a locked lens is left alone.
     */
    private fun pickRefocusPoint(now: Long, isSharp: Boolean, centerX: Float, centerY: Float): PointF2? {
        if (isSharp || blurrySinceMs == 0L) return null
        if (now - blurrySinceMs < REFOCUS_AFTER_BLUR_MS) return null
        if (now - lastRefocusRequestMs < REFOCUS_MIN_INTERVAL_MS) return null
        if (now < focusBusyUntilMs) return null
        lastRefocusRequestMs = now
        blurrySinceMs = now
        // Hold auto-capture until the controller reports the lens has locked (or this expires).
        focusBusyUntilMs = now + FOCUS_SWEEP_TIMEOUT_MS
        return PointF2(centerX.coerceIn(0.05f, 0.95f), centerY.coerceIn(0.05f, 0.95f))
    }

    /**
     * Strong-edge ratio over the card region, measured on a bilinear-filtered ~480px proxy so it
     * correlates with the post-capture blur check (and is not aliased like a nearest-neighbour proxy).
     */
    private fun computeRegionSharpness(bitmap: Bitmap, quad: CropQuad): Float {
        val bw = bitmap.width
        val bh = bitmap.height
        val left = (min(quad.topLeft.x, quad.bottomLeft.x) * bw).toInt().coerceIn(0, bw - 1)
        val top = (min(quad.topLeft.y, quad.topRight.y) * bh).toInt().coerceIn(0, bh - 1)
        val right = (max(quad.topRight.x, quad.bottomRight.x) * bw).toInt().coerceIn(left + 1, bw)
        val bottom = (max(quad.bottomLeft.y, quad.bottomRight.y) * bh).toInt().coerceIn(top + 1, bh)
        val cw = right - left
        val ch = bottom - top
        if (cw < 8 || ch < 8) return 0f

        val region = Bitmap.createBitmap(bitmap, left, top, cw, ch)
        val scale = SHARPNESS_PROXY_EDGE.toFloat() / max(cw, ch)
        val proxy = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                region,
                (cw * scale).toInt().coerceAtLeast(8),
                (ch * scale).toInt().coerceAtLeast(8),
                true
            )
        } else {
            region
        }
        val w = proxy.width
        val h = proxy.height
        val pixels = IntArray(w * h)
        try {
            proxy.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            if (proxy !== region && !proxy.isRecycled) proxy.recycle()
            if (region !== bitmap && !region.isRecycled) region.recycle()
        }

        var strongEdges = 0
        var samples = 0
        for (y in 0 until h - 1) {
            val row = y * w
            for (x in 0 until w - 1) {
                val c = pixels[row + x]
                val r = pixels[row + x + 1]
                val d = pixels[row + w + x]
                val lumC = ((c ushr 16) and 0xFF) + ((c ushr 8) and 0xFF) + (c and 0xFF)
                val lumR = ((r ushr 16) and 0xFF) + ((r ushr 8) and 0xFF) + (r and 0xFF)
                val lumD = ((d ushr 16) and 0xFF) + ((d ushr 8) and 0xFF) + (d and 0xFF)
                if (abs(lumC - lumR) + abs(lumC - lumD) > 65) strongEdges++
                samples++
            }
        }
        return if (samples == 0) 0f else strongEdges.toFloat() / samples.toFloat()
    }

    companion object {
        private const val TAG = "MoodleFrameAnalyzer"
        private const val SHARPNESS_PROXY_EDGE = 480
        const val DUPLICATE_MAX_DISTANCE = 3
        const val BLOCK_REPEATS_BY_PICTURE_HASH = false
        private const val DUPLICATE_HINT_AFTER_MS = 3_000L
        private const val ANALYZE_INTERVAL_MS = 160L
        private const val CAPTURE_COOLDOWN_MS = 2_200L
        private const val PROXY_WIDTH = 180
        private const val EDGE_MARGIN = 0.015f
        private const val MIN_CARD_AREA = 0.025f
        private const val MAX_CARD_AREA = 0.92f
        private const val MIN_SHARPNESS = 0.03f
        private const val MAX_CENTER_DRIFT = 0.035f
        /** Steady time before a sharp, framed card is captured. */
        const val FIRE_STEADY_MS = 280L
        /** Steady time before a card the live check calls soft is captured anyway (burst picks). */
        const val FORCE_FIRE_STEADY_MS = 1_400L
        /** How long the card must look soft before one new focus sweep is requested. */
        const val REFOCUS_AFTER_BLUR_MS = 650L
        /** Minimum gap between two focus sweeps, so the lens never hunts in a loop. */
        const val REFOCUS_MIN_INTERVAL_MS = 2_500L
        /** Upper bound on one focus sweep; auto-capture waits at most this long for the lock. */
        const val FOCUS_SWEEP_TIMEOUT_MS = 1_500L
    }
}
