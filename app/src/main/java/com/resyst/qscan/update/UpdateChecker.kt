package com.resyst.qscan.update

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Downloads and validates `version.json`. Blocking; call from a background dispatcher. */
internal object UpdateChecker {

    /** @throws IOException on network trouble or when the manifest is invalid. */
    fun fetch(url: String = UpdateConfig.MANIFEST_URL): UpdateManifest {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = UpdateConfig.CONNECT_TIMEOUT_MS
        c.readTimeout = UpdateConfig.READ_TIMEOUT_MS
        c.useCaches = false
        c.instanceFollowRedirects = true
        try {
            val code = c.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            if (c.url.protocol != "https" || !UpdateManifest.isTrustedDownloadHost(c.url.host)) {
                throw IOException("Untrusted manifest location")
            }
            val text = c.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > UpdateConfig.MAX_MANIFEST_BYTES) throw IOException("version.json is too large")
                }
                out.toString(Charsets.UTF_8.name())
            }
            return UpdateManifest.parse(text) ?: throw IOException("version.json is not valid")
        } finally {
            c.disconnect()
        }
    }
}
