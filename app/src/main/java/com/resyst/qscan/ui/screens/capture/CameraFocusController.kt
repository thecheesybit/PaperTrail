package com.resyst.qscan.ui.screens.capture

import android.util.Log
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.view.PreviewView
import java.util.concurrent.Executor

/**
 * Runs one-shot "focus and lock" sweeps instead of CameraX's continuous autofocus.
 *
 * Continuous autofocus keeps re-hunting on a lit screen (moire, low contrast), which made the
 * preview pulse and restarted auto-capture. Here the lens is focused once when the camera opens,
 * again only when asked (the card stays blurry, or the user taps the preview), and then held:
 * [FocusMeteringAction.Builder.disableAutoCancel] keeps the lock until the next request.
 */
class CameraFocusController(private val callbackExecutor: Executor) {

    var camera: Camera? = null
    var previewView: PreviewView? = null

    /** Called on the main thread when a sweep starts and when the lens has locked (or failed). */
    var onSweepStarted: () -> Unit = {}
    var onSweepFinished: () -> Unit = {}

    /** Focuses at a normalized (0..1) point of the preview. */
    fun focusAtNormalized(nx: Float, ny: Float) {
        val view = previewView ?: return
        if (view.width == 0 || view.height == 0) return
        focusAtViewPoint(nx.coerceIn(0f, 1f) * view.width, ny.coerceIn(0f, 1f) * view.height)
    }

    /** Focuses at a point in preview-view pixels (e.g. where the user tapped). */
    fun focusAtViewPoint(x: Float, y: Float) {
        val cam = camera ?: return
        val view = previewView ?: return
        try {
            val point = view.meteringPointFactory.createPoint(x, y, FOCUS_REGION_SIZE)
            val action = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            )
                .disableAutoCancel()
                .build()
            if (!cam.cameraInfo.isFocusMeteringSupported(action)) {
                // Fixed-focus lens: nothing to lock, nothing to wait for.
                onSweepFinished()
                return
            }
            onSweepStarted()
            val future = cam.cameraControl.startFocusAndMetering(action)
            future.addListener({ onSweepFinished() }, callbackExecutor)
        } catch (t: Throwable) {
            Log.w(TAG, "Focus request failed", t)
            onSweepFinished()
        }
    }

    private companion object {
        const val TAG = "CameraFocusController"

        /** Metering region as a fraction of the preview; large enough to cover several text lines. */
        const val FOCUS_REGION_SIZE = 0.22f
    }
}
