package com.resyst.qscan.update

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.resyst.qscan.BuildConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Foreground service: download, verify, hand over to the system installer. One run at a time. */
class UpdateService : Service() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var timedOut = false
    private var lastStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, UpdateNotifications.ID_PROGRESS, UpdateNotifications.progress(this, -1), type)
        lastStartId = startId
        if (RUNNING.compareAndSet(false, true)) {
            timedOut = false
            UpdateNotifications.clearAlert(this)
            UpdateState.phase(UpdatePhase.DOWNLOADING)
            Thread(::run, "papertrail-update").start()
        }
        return START_NOT_STICKY
    }

    private fun run() {
        val wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "papertrail:update")
        wake.acquire(WAKE_LIMIT_MS)
        try {
            val m = UpdateStore(this).known()
            if (m == null || m.versionCode <= BuildConfig.VERSION_CODE) {
                UpdateState.phase(UpdatePhase.IDLE)
                return
            }
            val apk = obtain(m)
            if (apk != null) {
                UpdateState.phase(UpdatePhase.INSTALLING)
                UpdateInstaller.install(this, apk, m.versionCode)
            }
        } catch (e: IOException) {
            onError(e)
        } catch (e: RuntimeException) {
            onError(e)
        } finally {
            if (wake.isHeld) wake.release()
            // On the main thread so it cannot interleave with a new onStartCommand.
            main.post {
                RUNNING.set(false)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(lastStartId)
            }
        }
    }

    private fun onError(e: Exception) {
        Log.w(UpdateConfig.TAG, "update failed: $e")
        val installing = UpdateState.current.phase == UpdatePhase.INSTALLING
        Updater.reportFailure(
            this,
            if (installing) "The update could not be installed. Tap Retry to try again."
            else "The download did not finish. Check your connection and tap Retry; it resumes where it stopped."
        )
    }

    /** The verified APK, or null after reporting why there is none. */
    private fun obtain(m: UpdateManifest): File? {
        val dir = directory(this)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create $dir")
        val base = "papertrail-${m.versionCode}-${m.sha256.substring(0, 8)}"
        val apk = File(dir, "$base.apk")
        val part = File(dir, "$base.part")
        dir.listFiles { _, n -> !n.startsWith(base) }?.forEach { it.delete() }

        if (!apk.isFile) {
            var lastPercent = -2
            var lastAt = 0L
            ApkDownloader.download(m.apkUrl, part, m.sizeBytes) { done, total ->
                if (timedOut) throw IOException("time limit reached")
                val percent = if (total > 0) (done * 100 / total).toInt() else -1
                val now = SystemClock.elapsedRealtime()
                if (percent != lastPercent && now - lastAt >= 500) {
                    lastPercent = percent
                    lastAt = now
                    UpdateState.phase(UpdatePhase.DOWNLOADING, percent)
                    UpdateNotifications.updateProgress(this, percent)
                }
            }
            if (!part.renameTo(apk)) throw IOException("Cannot finish the download")
        }

        UpdateState.phase(UpdatePhase.VERIFYING)
        val result = ApkVerifier.verify(this, apk, m)
        if (result != ApkVerifier.Result.OK) {
            apk.delete()
            Updater.reportFailure(this, verifyMessage(result))
            return null
        }
        return apk
    }

    private fun verifyMessage(r: ApkVerifier.Result): String = when (r) {
        ApkVerifier.Result.WRONG_SIGNATURE, ApkVerifier.Result.WRONG_PACKAGE ->
            "The downloaded update does not match the installed app, so it was not installed. Your data is untouched."
        else -> "The downloaded file failed verification. Tap Retry to download it again."
    }

    /** Android 15+: the daily limit of dataSync services. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        timedOut = true
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val WAKE_LIMIT_MS = 30 * 60 * 1000L
        private val RUNNING = AtomicBoolean(false)

        internal fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, UpdateService::class.java))
            } catch (e: RuntimeException) { // background start refused
                Log.w(UpdateConfig.TAG, "cannot start the download: ${e.message}")
                Updater.reportFailure(context, "Could not start the download. Open the app and try again.")
            }
        }

        internal fun directory(context: Context): File = File(context.cacheDir, "updates")

        internal fun deleteDownloads(context: Context) {
            directory(context).listFiles()?.forEach { f ->
                if (!f.delete()) Log.w(UpdateConfig.TAG, "cannot delete ${f.name}")
            }
        }
    }
}
