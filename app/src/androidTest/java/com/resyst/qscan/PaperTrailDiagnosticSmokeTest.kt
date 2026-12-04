package com.resyst.qscan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.resyst.qscan.data.imaging.DiagramDetector
import com.resyst.qscan.data.imaging.DocumentCropDetector
import com.resyst.qscan.data.imaging.ImageEnhancer
import com.resyst.qscan.data.imaging.ImageQualityAnalyzer
import com.resyst.qscan.data.ocr.LocalOcrEngine
import com.resyst.qscan.data.pdf.AiReadablePdfGenerator
import com.resyst.qscan.domain.classifier.ConfidenceClassifier
import com.resyst.qscan.domain.classifier.QuestionParser
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.model.RelightFilter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * On-device diagnostic smoke test exercising the real ML Kit OCR engine, cropper, diagram
 * detector, parser, deduplicator, and PDF generator on both the user-provided PDFs and real
 * tablet camera shots.
 */
@RunWith(AndroidJUnit4::class)
class PaperTrailDiagnosticSmokeTest {

    @Volatile private var currentStage: String = "start"
    @Volatile private var stageStartedAt: Long = System.currentTimeMillis()

    private fun stage(label: String) {
        currentStage = label
        stageStartedAt = System.currentTimeMillis()
        android.util.Log.i("QScanBench", label)
    }

    @Test
    fun runDiagnosticPipelineOnProvidedPdfsAndAzShots() = runBlocking {
        val instr = InstrumentationRegistry.getInstrumentation()
        val testContext = instr.context
        val appContext = instr.targetContext

        val outDir = File(appContext.filesDir, "diag_out").apply {
            deleteRecursively()
            mkdirs()
        }
        val report = StringBuilder()

        val cropDetector = DocumentCropDetector()
        val imageEnhancer = ImageEnhancer()
        val qualityAnalyzer = ImageQualityAnalyzer()
        val diagramDetector = DiagramDetector()
        val ocrEngine = LocalOcrEngine()
        val ocrCorrector = com.resyst.qscan.data.ocr.correction.OcrPostCorrector.fromAssets(appContext)
        val pdfGenerator = AiReadablePdfGenerator(appContext)

        val only = InstrumentationRegistry.getArguments().getString("only")
        val fixtures = testContext.assets.list("diag").orEmpty().sorted()
            .filter { only == null || it.contains(only) }
        assertTrue("No diagnostic fixtures found in androidTest assets", fixtures.isNotEmpty())

        val azPages = mutableListOf<QuestionPage>()
        val pdfPages = mutableListOf<QuestionPage>()
        val mlFormulaPages = mutableListOf<QuestionPage>()

        val benchJson = org.json.JSONArray()
        val watchdog = Thread {
            var dumpedFor: String? = null
            while (!Thread.currentThread().isInterrupted) {
                try { Thread.sleep(5_000) } catch (e: InterruptedException) { break }
                val stuck = currentStage
                if (System.currentTimeMillis() - stageStartedAt > 30_000 && dumpedFor != stuck) {
                    dumpedFor = stuck
                    android.util.Log.w("QScanBench", "STUCK >30s in $stuck; dumping threads")
                    Thread.getAllStackTraces().forEach { (t, frames) ->
                        android.util.Log.w("QScanBench", "thread ${t.name} state=${t.state}\n" +
                            frames.take(25).joinToString("\n") { "    at $it" })
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        for (name in fixtures) {
            val fixtureStartMs = System.currentTimeMillis()
            val rawFile = File(outDir, "raw_$name")
            testContext.assets.open("diag/$name").use { input ->
                rawFile.outputStream().use { output -> input.copyTo(output) }
            }

            // Simulate MoodleFrameAnalyzer + CaptureViewModel post-shutter card detection on EXIF-oriented pixels
            stage("$name: decode")
            val orientedPreview = decodeExifOriented(rawFile)
            val fallbackQuad = if (name.startsWith("az_shot_") || name.startsWith("h_")) {
                detectGreenBoxOnBitmap(orientedPreview)
            } else {
                null
            }
            stage("$name: detectQuad")
            val detected = cropDetector.detectQuad(orientedPreview)
            orientedPreview.recycle()

            val colourQuad = when {
                !com.resyst.qscan.data.imaging.ScreenshotHeuristics.isUndetected(detected) -> detected
                fallbackQuad != null && !com.resyst.qscan.data.imaging.ScreenshotHeuristics.isUndetected(fallbackQuad) -> fallbackQuad
                else -> detected
            }
            stage("$name: layout probe")
            val probe = com.resyst.qscan.data.pipeline.PageLayoutProbe(imageEnhancer, ocrEngine).probe(rawFile)
            val quad = probe.quad ?: colourQuad

            val enhFile = File(outDir, "enh_$name")
            stage("$name: enhance")
            val enhanced = imageEnhancer.processAndCompress(
                rawFile = rawFile,
                cropQuad = quad,
                filter = RelightFilter.DOCUMENT_CRISP,
                outFile = enhFile
            )

            try {
                val quality = qualityAnalyzer.analyze(enhanced.bitmap)
                stage("$name: ocr")
                val rawOcr = ocrEngine.recognize(enhanced.bitmap)
                val correctedOcr = ocrCorrector.correct(rawOcr)
                val ocrResult = correctedOcr.ocrResult
                val chromeBoxes = ocrResult.lines
                    .filter { QuestionParser.isAssessmentChromeForRedaction(it.text) }
                    .map { it.box }
                if (chromeBoxes.isNotEmpty()) {
                    imageEnhancer.redactChromeRegions(enhanced.file, enhanced.bitmap, chromeBoxes)
                }

                stage("$name: diagram")
                val diagramBox = diagramDetector.detectInteriorDiagram(
                    bitmap = enhanced.bitmap,
                    ocrBoxes = ocrResult.lines.map { it.box }
                )
                stage("$name: classify")
                val blocks = ConfidenceClassifier.classifyBlocks(
                    ocrResult = ocrResult,
                    imageWidth = enhanced.bitmap.width,
                    diagramBox = diagramBox
                )

                var fullPhotoPath: String? = null
                if (blocks.any { it.attachFullPhoto }) {
                    val pf = File(outDir, "photo_$name")
                    imageEnhancer.processAndCompress(rawFile, com.resyst.qscan.data.imaging.CropExpansion.expanded(quad), RelightFilter.DOCUMENT_CRISP, pf).recycle()
                    fullPhotoPath = pf.absolutePath
                }
                var diagPath: String? = null
                if (blocks.any { it.mode == ProcessingMode.HYBRID_DIAGRAM } && diagramBox != null) {
                    val df = File(outDir, "diag_${name}")
                    diagramDetector.saveCroppedDiagram(enhanced.bitmap, diagramBox, df)
                    diagPath = df.absolutePath
                }

                val fixtureJson = org.json.JSONObject()
                    .put("fixture", name)
                    .put("elapsedMs", System.currentTimeMillis() - fixtureStartMs)
                    .put("quad", quad.toString())
                    .put("textAnchored", probe.quad != null)
                    .put("headers", org.json.JSONArray(probe.headers.map { "Q${it.number} marks=${it.marks}" }))
                    .put("ocrLines", org.json.JSONArray(ocrResult.lines.map { it.text }))
                    .put("blocks", org.json.JSONArray(blocks.map { b ->
                        org.json.JSONObject()
                            .put("question", b.questionText)
                            .put("options", org.json.JSONArray(b.options))
                            .put("type", b.questionType.name)
                            .put("mode", b.mode.name)
                    }))
                benchJson.put(fixtureJson)

                report.appendLine("=== FIXTURE: $name ===")
                report.appendLine("textAnchored=${probe.quad != null} headers=${probe.headers.map { "Q${it.number}/${it.marks}" }}")
                report.appendLine("quad=$quad blurry=${quality.isBlurry}(lap=${quality.laplacianVariance.toInt()}) diag=$diagramBox ocrLines=${ocrResult.lines.size} blocks=${blocks.size}")

                val targetList = when {
                    name.startsWith("ml_") -> mlFormulaPages
                    name.startsWith("az_shot_") || name.startsWith("h_") -> azPages
                    else -> pdfPages
                }
                fun headerFor(i: Int) = when {
                    probe.headers.isEmpty() -> null
                    blocks.size <= 1 -> if (i == 0) probe.headers.first() else null
                    probe.headers.size == blocks.size -> probe.headers[i]
                    else -> probe.headers.getOrNull(i)
                }
                for ((bIdx, b) in blocks.withIndex()) {
                    val srcNo = headerFor(bIdx)?.number
                    val isDup = targetList.any { existing ->
                        if (srcNo != null && existing.sourceQuestionNumber != null) {
                            srcNo == existing.sourceQuestionNumber
                        } else {
                            ConfidenceClassifier.areDuplicateQuestions(
                                b.questionText, b.options,
                                existing.extractedQuestion, existing.extractedOptions
                            )
                        }
                    }
                    report.appendLine("  [Block ${bIdx + 1}] dup=$isDup mode=${b.mode} type=${b.questionType} mean=${b.meanConfidence} reason=${b.reason}")
                    report.appendLine("    Q: ${b.questionText}")
                    b.options.forEach { report.appendLine("    OPT: $it") }

                    if (!isDup) {
                        targetList.add(
                            QuestionPage(
                                id = UUID.randomUUID().toString(),
                                projectId = if (name.startsWith("az_shot_")) "diag_az" else "diag_pdfs",
                                questionNumber = targetList.size + 1,
                                rawImagePath = rawFile.absolutePath,
                                enhancedImagePath = if (b.attachFullPhoto && b.mode == ProcessingMode.IMAGE_FALLBACK && fullPhotoPath != null) {
                                    fullPhotoPath
                                } else enhFile.absolutePath,
                                diagramCropPath = if (b.mode == ProcessingMode.HYBRID_DIAGRAM) {
                                    when {
                                        b.attachFullPhoto && fullPhotoPath != null -> fullPhotoPath
                                        diagPath != null -> diagPath
                                        b.attachFullImage -> enhFile.absolutePath
                                        else -> null
                                    }
                                } else null,
                                cropQuad = quad,
                                relightFilter = RelightFilter.DOCUMENT_CRISP,
                                mode = b.mode,
                                extractedQuestion = b.questionText,
                                extractedOptions = b.options,
                                meanConfidence = b.meanConfidence,
                                minConfidence = b.minConfidence,
                                decisionReason = b.reason,
                                compressedSizeBytes = enhanced.sizeBytes,
                                createdAtMs = System.currentTimeMillis(),
                                questionType = b.questionType,
                                sourceQuestionNumber = srcNo,
                                sourceMarks = headerFor(bIdx)?.marks.orEmpty()
                            )
                        )
                    }
                }
                report.appendLine()
            } finally {
                if (!enhanced.bitmap.isRecycled) enhanced.bitmap.recycle()
            }
        }

        val azPdf = File(outDir, "Az_Smoke_Diagnostic.pdf")
        val pdfsPdf = File(outDir, "UserPdfs_Smoke_Diagnostic.pdf")
        val mlPdf = File(outDir, "MlFormulas_Smoke_Diagnostic.pdf")
        val r1 = pdfGenerator.generate("Az Smoke Diagnostic", azPages, azPdf)
        val r2 = pdfGenerator.generate("User PDFs Smoke Diagnostic", pdfPages, pdfsPdf)
        val r3 = pdfGenerator.generate("ML NLP Cloud Formulas Smoke", mlFormulaPages, mlPdf)
        report.appendLine("Az PDF generated=${r1.isSuccess} pages=${azPages.size} bytes=${azPdf.length()}")
        report.appendLine("UserPDFs PDF generated=${r2.isSuccess} pages=${pdfPages.size} bytes=${pdfsPdf.length()}")
        report.appendLine("MlFormulas PDF generated=${r3.isSuccess} pages=${mlFormulaPages.size} bytes=${mlPdf.length()}")

        File(outDir, "diagnostic_report.txt").writeText(report.toString())
        File(outDir, "bench_blocks.json").writeText(benchJson.toString(1))
        watchdog.interrupt()

        assertTrue("Az diagnostic extracted no pages", azPages.isNotEmpty())
        assertTrue("User PDF diagnostic extracted no pages", pdfPages.isNotEmpty())
        assertTrue("ML formula smoke test extracted no pages", mlFormulaPages.isNotEmpty())
        assertTrue("Az PDF not created", r1.isSuccess && azPdf.exists() && azPdf.length() > 1000L)
        assertTrue("User PDFs PDF not created", r2.isSuccess && pdfsPdf.exists() && pdfsPdf.length() > 1000L)
        assertTrue("ML Formulas PDF not created", r3.isSuccess && mlPdf.exists() && mlPdf.length() > 1000L)
    }

    private fun decodeExifOriented(rawFile: File): Bitmap {
        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
        val decoded = BitmapFactory.decodeFile(rawFile.absolutePath, opts)
        val orientation = runCatching {
            ExifInterface(rawFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            }
        }
        if (matrix.isIdentity) return decoded
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (rotated !== decoded) decoded.recycle()
        return rotated
    }

    private fun detectGreenBoxOnBitmap(bitmap: Bitmap?): CropQuad? {
        bitmap ?: return null
        val scale = 180f / maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
        val w = (bitmap.width * scale).toInt().coerceAtLeast(32)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(32)
        val proxy = Bitmap.createScaledBitmap(bitmap, w, h, false)
        return try {
            val pixels = IntArray(w * h)
            proxy.getPixels(pixels, 0, w, 0, 0, w, h)
            DocumentCropDetector.findMoodleOrWhiteCardOnPixels(pixels, w, h)?.quad
        } finally {
            if (proxy !== bitmap && !proxy.isRecycled) proxy.recycle()
        }
    }
}
