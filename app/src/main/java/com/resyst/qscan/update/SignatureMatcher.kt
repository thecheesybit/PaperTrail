package com.resyst.qscan.update

/** Compares signing certificate digests of the installed app and a downloaded APK. */
internal object SignatureMatcher {
    /** True when both sets are non-empty and share at least one certificate digest. */
    fun matches(installed: Set<String>, candidate: Set<String>): Boolean =
        installed.isNotEmpty() && candidate.isNotEmpty() && installed.any { it in candidate }
}
