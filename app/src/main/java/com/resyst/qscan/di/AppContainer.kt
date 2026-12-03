package com.resyst.qscan.di

import android.content.Context
import com.resyst.qscan.data.imaging.DiagramDetector
import com.resyst.qscan.data.imaging.DocumentCropDetector
import com.resyst.qscan.data.imaging.GalleryImporter
import com.resyst.qscan.data.imaging.ImageCompressor
import com.resyst.qscan.data.imaging.ImageEnhancer
import com.resyst.qscan.data.imaging.ImageQualityAnalyzer
import com.resyst.qscan.data.local.db.QScanDatabase
import com.resyst.qscan.data.local.prefs.ThemePreferences
import com.resyst.qscan.data.local.storage.DownloadsPdfExporter
import com.resyst.qscan.data.local.storage.ProjectFileManager
import com.resyst.qscan.data.ocr.LocalOcrEngine
import com.resyst.qscan.data.ocr.correction.OcrPostCorrector
import com.resyst.qscan.data.pdf.AiReadablePdfGenerator
import com.resyst.qscan.data.pipeline.PageProcessingCoordinator
import com.resyst.qscan.data.repository.QScanRepositoryImpl
import com.resyst.qscan.domain.repository.QScanRepository

/**
 * Manual dependency injection container holding application-scoped database, storage,
 * imaging, OCR, PDF export, and repository singletons.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val database: QScanDatabase = QScanDatabase.getInstance(appContext)
    val projectDao = database.projectDao()
    val pageDao = database.questionPageDao()
    val pdfDao = database.generatedPdfDao()

    val themePreferences = ThemePreferences(appContext)
    val fileManager = ProjectFileManager(appContext)
    val downloadsExporter = DownloadsPdfExporter(appContext)

    val documentCropDetector = DocumentCropDetector()
    val imageEnhancer = ImageEnhancer()
    val imageQualityAnalyzer = ImageQualityAnalyzer()
    val diagramDetector = DiagramDetector()
    val ocrEngine = LocalOcrEngine()
    val ocrCorrector: Lazy<OcrPostCorrector> = lazy { OcrPostCorrector.fromAssets(appContext) }
    val pdfGenerator = AiReadablePdfGenerator(appContext)

    val pageProcessingCoordinator = PageProcessingCoordinator(
        database = database,
        pageDao = pageDao,
        projectDao = projectDao,
        fileManager = fileManager,
        imageEnhancer = imageEnhancer,
        imageQualityAnalyzer = imageQualityAnalyzer,
        ocrEngine = ocrEngine,
        diagramDetector = diagramDetector,
        ocrCorrector = ocrCorrector
    )

    val repository: QScanRepository = QScanRepositoryImpl(
        context = appContext,
        database = database,
        projectDao = projectDao,
        pageDao = pageDao,
        pdfDao = pdfDao,
        themePreferences = themePreferences,
        fileManager = fileManager,
        downloadsExporter = downloadsExporter,
        pdfGenerator = pdfGenerator,
        imageEnhancer = imageEnhancer,
        ocrEngine = ocrEngine,
        coordinator = pageProcessingCoordinator
    )

    val imageCompressor = ImageCompressor()

    /** Builds a [GalleryImporter] bound to the application context's ContentResolver. */
    fun createGalleryImporter(): GalleryImporter = GalleryImporter(
        contentResolver = appContext.contentResolver,
        fileManager = fileManager,
        compressor = imageCompressor,
        cropDetector = documentCropDetector,
        qualityAnalyzer = imageQualityAnalyzer,
        repository = repository
    )
}
