package com.resyst.qscan

import android.app.Application
import com.resyst.qscan.di.AppContainer
import com.resyst.qscan.update.Updater
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

/**
 * Application entry point for QScan.
 *
 * Initializes PdfBox-Android resource loading and application-scoped dependencies,
 * then re-enqueues any unfinished background page processing tasks.
 */
class QScanApp : Application() {

    lateinit var container: AppContainer

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        Updater.init(this)
        container = AppContainer(this)
        container.pageProcessingCoordinator.reprocessPendingOnLaunch()
    }
}
