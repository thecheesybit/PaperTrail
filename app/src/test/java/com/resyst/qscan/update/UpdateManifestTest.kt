package com.resyst.qscan.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManifestTest {
    private val sha = "a".repeat(64)
    private val url = "https://github.com/thecheesybit/PaperTrail/releases/download/v2.0.0/PaperTrail-2.0.0-release.apk"

    private fun json(
        code: String = "2", name: String = "2.0.0", apk: String = url, hash: String = sha,
        size: String = "123", notes: String = "Fixes"
    ) = """{"versionCode":$code,"versionName":"$name","apkUrl":"$apk","sha256":"$hash","sizeBytes":$size,"notes":"$notes"}"""

    @Test fun parsesValidManifest() {
        val m = UpdateManifest.parse(json())!!
        assertEquals(2, m.versionCode)
        assertEquals("2.0.0", m.versionName)
        assertEquals(123L, m.sizeBytes)
        assertEquals("Fixes", m.notes)
    }

    @Test fun uppercaseShaIsNormalised() =
        assertEquals(sha, UpdateManifest.parse(json(hash = sha.uppercase()))!!.sha256)

    @Test fun notesAndSizeAreOptional() {
        val m = UpdateManifest.parse("""{"versionCode":3,"versionName":"3","apkUrl":"$url","sha256":"$sha"}""")
        assertNotNull(m)
        assertEquals("", m!!.notes)
        assertEquals(0L, m.sizeBytes)
    }

    @Test fun rejectsMalformedAndInvalid() {
        assertNull(UpdateManifest.parse(null))
        assertNull(UpdateManifest.parse(""))
        assertNull(UpdateManifest.parse("not json"))
        assertNull(UpdateManifest.parse(json(code = "0")))
        assertNull(UpdateManifest.parse(json(code = "-1")))
        assertNull(UpdateManifest.parse(json(name = "")))
        assertNull(UpdateManifest.parse(json(hash = "abc")))
        assertNull(UpdateManifest.parse(json(hash = "g".repeat(64))))
        assertNull(UpdateManifest.parse(json(size = "-5")))
        assertNull(UpdateManifest.parse("""{"versionName":"x","apkUrl":"$url","sha256":"$sha"}"""))
    }

    @Test fun rejectsBadUrls() {
        assertNull(UpdateManifest.parse(json(apk = url.replace("https", "http"))))
        assertNull(UpdateManifest.parse(json(apk = "https://evil.example.com/a.apk")))
        assertNull(UpdateManifest.parse(json(apk = "https://github.com/other/repo/releases/download/v1/a.apk")))
        assertNull(UpdateManifest.parse(json(apk = "https://github.com/thecheesybit/PaperTrail/releases/download/../../x.apk")))
        assertNull(UpdateManifest.parse(json(apk = "https://user@github.com/thecheesybit/PaperTrail/releases/download/v1/a.apk")))
        assertNull(UpdateManifest.parse(json(apk = "https://github.com:8443/thecheesybit/PaperTrail/releases/download/v1/a.apk")))
        assertNull(UpdateManifest.parse(json(apk = "https://github.com.evil.com/thecheesybit/PaperTrail/releases/download/v1/a.apk")))
    }

    @Test fun acceptsObjectsHost() =
        assertTrue(UpdateManifest.isValidApkUrl("https://objects.githubusercontent.com/github-production-release-asset/1/a.apk"))

    @Test fun trustedDownloadHosts() {
        assertTrue(UpdateManifest.isTrustedDownloadHost("github.com"))
        assertTrue(UpdateManifest.isTrustedDownloadHost("release-assets.githubusercontent.com"))
        assertFalse(UpdateManifest.isTrustedDownloadHost("evilgithubusercontent.com"))
        assertFalse(UpdateManifest.isTrustedDownloadHost("example.com"))
        assertFalse(UpdateManifest.isTrustedDownloadHost(null))
    }

    @Test fun jsonRoundTrips() {
        val m = UpdateManifest.parse(json())!!
        assertEquals(m, UpdateManifest.parse(m.toJson()))
    }
}
