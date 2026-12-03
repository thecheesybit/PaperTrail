package com.resyst.qscan.update

import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Parsed and validated `version.json` of a release. Only [parse] builds one from untrusted text. */
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val notes: String
) {
    fun toJson(): String = JSONObject()
        .put("versionCode", versionCode)
        .put("versionName", versionName)
        .put("apkUrl", apkUrl)
        .put("sha256", sha256)
        .put("sizeBytes", sizeBytes)
        .put("notes", notes)
        .toString()

    companion object {
        private val SHA_REGEX = Regex("[0-9a-f]{64}")
        private const val MAX_NAME_CHARS = 64

        /** Null for anything malformed, non-HTTPS, or pointing outside our own releases. */
        fun parse(json: String?): UpdateManifest? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                val code = o.getInt("versionCode")
                val name = o.getString("versionName").trim()
                val url = o.getString("apkUrl")
                val sha = o.getString("sha256").lowercase(Locale.ROOT)
                val size = o.optLong("sizeBytes", 0L)
                val notes = o.optString("notes", "").trim().take(UpdateConfig.MAX_NOTES_CHARS)
                val valid = code > 0 &&
                    name.isNotEmpty() && name.length <= MAX_NAME_CHARS &&
                    SHA_REGEX.matches(sha) &&
                    size in 0..UpdateConfig.MAX_APK_BYTES &&
                    isValidApkUrl(url)
                if (valid) UpdateManifest(code, name, url, sha, size, notes) else null
            } catch (e: JSONException) {
                null
            }
        }

        /** HTTPS, default port, no credentials, allowed host, and our repo path on github.com. */
        fun isValidApkUrl(url: String): Boolean {
            val uri = try {
                URI(url)
            } catch (e: URISyntaxException) {
                return false
            }
            val host = uri.host?.lowercase(Locale.ROOT) ?: return false
            val path = uri.path ?: return false
            if (uri.scheme != "https" || uri.userInfo != null || uri.port != -1) return false
            if (host !in UpdateConfig.APK_HOSTS || path.contains("..")) return false
            return host != "github.com" || path.startsWith(UpdateConfig.APK_PATH_PREFIX)
        }

        /** Hosts a download may be redirected to (checked on the final URL). */
        fun isTrustedDownloadHost(host: String?): Boolean {
            val h = host?.lowercase(Locale.ROOT) ?: return false
            return h == "github.com" || h == "githubusercontent.com" || h.endsWith(".githubusercontent.com")
        }
    }
}
