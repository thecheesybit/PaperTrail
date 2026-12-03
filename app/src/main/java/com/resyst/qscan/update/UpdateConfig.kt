package com.resyst.qscan.update

/** Single place for everything the self-updater needs to know about where releases live. */
internal object UpdateConfig {
    const val REPO = "thecheesybit/PaperTrail"

    /** Asset of the newest GitHub release; redirects to the release CDN (no API rate limit). */
    const val MANIFEST_URL = "https://github.com/$REPO/releases/latest/download/version.json"

    /** Hosts a manifest's apkUrl may name (it then redirects to *.githubusercontent.com). */
    val APK_HOSTS: Set<String> = setOf("github.com", "objects.githubusercontent.com")

    /** On github.com the APK must belong to our own repository's releases. */
    const val APK_PATH_PREFIX = "/$REPO/releases/download/"

    const val PACKAGE_NAME = "com.resyst.qscan"

    const val CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000
    const val WORK_INTERVAL_HOURS = 24L
    const val CONNECT_TIMEOUT_MS = 15_000
    const val READ_TIMEOUT_MS = 15_000
    const val MAX_MANIFEST_BYTES = 64 * 1024
    const val MAX_APK_BYTES = 500L * 1024 * 1024
    const val MAX_NOTES_CHARS = 4_000
    const val TAG = "PaperTrailUpdate"
}
