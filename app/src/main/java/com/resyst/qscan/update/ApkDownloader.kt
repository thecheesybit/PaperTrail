package com.resyst.qscan.update

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Blocking, resumable HTTPS download. An interrupted transfer leaves the partial file for the next attempt. */
internal object ApkDownloader {

    /** Total is -1 when unknown. Throw from the callback to abort. */
    fun interface Progress {
        fun onProgress(done: Long, total: Long)
    }

    fun download(url: String, part: File, expectedSize: Long, progress: Progress) {
        var have = part.length()
        repeat(2) { attempt ->
            val c = open(url, have)
            try {
                val code = c.responseCode
                if (code == 416 && have > 0 && attempt == 0) { // partial file is not a prefix of the release
                    if (!part.delete()) throw IOException("Cannot remove the partial download")
                    have = 0
                    return@repeat
                }
                if (c.url.protocol != "https" || !UpdateManifest.isTrustedDownloadHost(c.url.host)) {
                    throw IOException("Untrusted download location")
                }
                val resumed = code == HttpURLConnection.HTTP_PARTIAL && have > 0
                if (!resumed && code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
                val start = if (resumed) have else 0L
                val length = c.contentLengthLong
                val total = if (length >= 0) start + length else expectedSize.takeIf { it > 0 } ?: -1L
                if (total > UpdateConfig.MAX_APK_BYTES) throw IOException("Download is too large")
                val free = (part.parentFile ?: part).usableSpace
                if (length > 0 && free < length * 2) throw IOException("Not enough free storage")
                transfer(c, part, resumed, start, total, progress)
                return
            } finally {
                c.disconnect()
            }
        }
        throw IOException("Download failed")
    }

    private fun transfer(c: HttpURLConnection, part: File, append: Boolean, start: Long, total: Long, progress: Progress) {
        var done = start
        c.inputStream.use { input ->
            FileOutputStream(part, append).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (done > UpdateConfig.MAX_APK_BYTES) throw IOException("Download is too large")
                    progress.onProgress(done, total)
                }
            }
        }
        if (total >= 0 && done < total) throw IOException("Download was interrupted")
    }

    private fun open(url: String, from: Long): HttpURLConnection {
        val u = URL(url)
        if (u.protocol != "https") throw IOException("HTTPS required")
        val c = u.openConnection() as HttpURLConnection
        c.connectTimeout = UpdateConfig.CONNECT_TIMEOUT_MS
        c.readTimeout = UpdateConfig.READ_TIMEOUT_MS
        c.instanceFollowRedirects = true
        c.setRequestProperty("Accept-Encoding", "identity")
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        return c
    }
}
