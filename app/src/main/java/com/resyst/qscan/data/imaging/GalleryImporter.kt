package com.resyst.qscan.data.imaging

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.resyst.qscan.data.local.storage.ProjectFileManager
import com.resyst.qscan.domain.model.RelightFilter
import com.resyst.qscan.domain.repository.QScanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

/** Live progress of a gallery import; byte totals are cumulative over processed items. */
data class ImportProgress(
    val index: Int,
    val total: Int,
    val originalBytes: Long,
    val compressedBytes: Long
)

/** Final result of a gallery import batch. */
data class ImportSummary(
    val imported: Int,
    val skippedDuplicates: Int,
    val failed: Int,
    val totalOriginalBytes: Long,
    val totalCompressedBytes: Long
)

/**
 * Imports photos picked from the gallery: compresses each into the project's raw folder,
 * detects the document quad and perceptual hash, and enqueues it for OCR. Items are
 * processed strictly sequentially so pages are added in the user's selection order.
 */
class GalleryImporter(
    private val contentResolver: ContentResolver,
    private val fileManager: ProjectFileManager,
    private val compressor: ImageCompressor,
    private val cropDetector: DocumentCropDetector,
    private val qualityAnalyzer: ImageQualityAnalyzer,
    private val repository: QScanRepository
) {

    suspend fun import(
        projectId: String,
        uris: List<Uri>,
        replacePageId: String? = null,
        dedupEnabled: Boolean = false,
        onProgress: (ImportProgress) -> Unit = {}
    ): ImportSummary = withContext(Dispatchers.IO) {
        val batch = uris.take(MAX_ITEMS)
        val knownHashes = if (dedupEnabled) {
            repository.observePages(projectId).first()
                .filter { it.id != replacePageId }
                .map { it.perceptualHash }
                .filter { it != 0L }
                .toMutableList()
        } else {
            mutableListOf()
        }

        var imported = 0
        var skipped = 0
        var failed = 0
        var originalTotal = 0L
        var compressedTotal = 0L

        batch.forEachIndexed { i, uri ->
            coroutineContext.ensureActive()
            onProgress(ImportProgress(i + 1, batch.size, originalTotal, compressedTotal))
            val pageId = if (replacePageId != null) {
                "${replacePageId}_r_${UUID.randomUUID()}"
            } else {
                UUID.randomUUID().toString()
            }
            val rawFile = fileManager.createRawCaptureFile(projectId, pageId)
            var enqueued = false
            try {
                // The compressor re-encodes without EXIF, so read camera metadata from the source first.
                val origin = readOrigin(uri)
                val result = compressor.compress(contentResolver, uri, rawFile)
                originalTotal += result.originalBytes
                compressedTotal += result.compressedBytes
                onProgress(ImportProgress(i + 1, batch.size, originalTotal, compressedTotal))

                val (quad, hash) = analyze(rawFile, origin)
                if (dedupEnabled && hash != 0L && qualityAnalyzer.isNearDuplicate(hash, knownHashes)) {
                    skipped++
                } else {
                    repository.enqueueCapturedPage(
                        projectId = projectId,
                        rawImagePath = rawFile.absolutePath,
                        cropQuad = quad,
                        filter = RelightFilter.DOCUMENT_CRISP,
                        replacePageId = replacePageId,
                        perceptualHash = hash.takeIf { it != 0L }
                    )
                    enqueued = true
                    imported++
                    if (hash != 0L) knownHashes.add(hash)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Gallery import failed for item ${i + 1}", t)
                failed++
            } finally {
                if (!enqueued) fileManager.deleteFileIfExists(rawFile.absolutePath)
            }
        }
        ImportSummary(imported, skipped, failed, originalTotal, compressedTotal)
    }

    /** Camera EXIF Make/Model marks a real photo; its absence suggests a screenshot or PDF render. */
    private fun readOrigin(uri: Uri): ImageOrigin = runCatching {
        contentResolver.openInputStream(uri)?.use { stream ->
            val exif = ExifInterface(stream)
            val hasCamera = !exif.getAttribute(ExifInterface.TAG_MAKE).isNullOrBlank() ||
                !exif.getAttribute(ExifInterface.TAG_MODEL).isNullOrBlank()
            if (hasCamera) ImageOrigin.GALLERY_CAMERA_PHOTO else ImageOrigin.GALLERY_NO_EXIF
        }
    }.getOrNull() ?: ImageOrigin.UNKNOWN

    private fun analyze(file: File, origin: ImageOrigin): Pair<com.resyst.qscan.domain.model.CropQuad, Long> {
        val bitmap = decodePreview(file)
        try {
            val quad = cropDetector.detectQuad(bitmap, origin)
            val metrics = qualityAnalyzer.analyze(bitmap, quad)
            return quad to metrics.dHash
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /** Compressed files carry no EXIF rotation, so a plain sampled decode is oriented correctly. */
    private fun decodePreview(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val sample = ImageCompressorMath.sampleSize(bounds.outWidth, bounds.outHeight, PREVIEW_DIM)
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: throw IllegalStateException("Unable to decode imported photo")
        val longEdge = maxOf(decoded.width, decoded.height)
        if (longEdge <= PREVIEW_DIM) return decoded
        val scale = PREVIEW_DIM.toFloat() / longEdge
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    companion object {
        const val MAX_ITEMS = 50
        private const val PREVIEW_DIM = 1200
        private const val TAG = "GalleryImporter"
    }
}

/** Formats a byte count as a short human string (e.g. "4.5 MB", "380 KB"). */
fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "${bytes / 1024} KB"
    else -> "$bytes B"
}
