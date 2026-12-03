package com.resyst.qscan.data.local.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.resyst.qscan.domain.model.GeneratedPdf
import java.io.File

/** Exports generated PDFs to the public Downloads directory and resolves shareable URIs. */
class DownloadsPdfExporter(private val context: Context) {

    /**
     * Copies [internalFile] into `Downloads/re-syst` as [displayFileName] and returns
     * the resulting content or file URI string.
     */
    fun exportToDownloads(internalFile: File, displayFileName: String): String {
        require(internalFile.exists()) { "Internal PDF file does not exist: ${internalFile.absolutePath}" }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            exportViaMediaStore(internalFile, displayFileName)
        } else {
            exportLegacy(internalFile, displayFileName)
        }
    }

    /**
     * Returns a shareable [Uri] backed by [FileProvider] for the internal PDF file,
     * falling back to [GeneratedPdf.publicUriString] if the internal file is unavailable.
     */
    fun getShareUri(pdf: GeneratedPdf): Uri {
        val internalFile = File(pdf.internalPath)
        if (internalFile.exists()) {
            return FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                internalFile
            )
        }
        return Uri.parse(pdf.publicUriString)
    }

    private fun exportViaMediaStore(internalFile: File, displayFileName: String): String {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayFileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/re-syst")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Failed to create MediaStore entry for $displayFileName")
        try {
            val out = resolver.openOutputStream(uri)
                ?: error("Failed to open output stream for $uri")
            out.use { outputStream ->
                internalFile.inputStream().use { inputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, publishValues, null, null)
            return uri.toString()
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun exportLegacy(internalFile: File, displayFileName: String): String {
        val downloadsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val targetDir = File(downloadsRoot, "re-syst").apply { mkdirs() }
        val targetFile = File(targetDir, displayFileName)
        internalFile.copyTo(targetFile, overwrite = true)
        return Uri.fromFile(targetFile).toString()
    }
}
