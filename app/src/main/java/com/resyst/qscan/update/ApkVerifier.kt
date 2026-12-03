package com.resyst.qscan.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import com.resyst.qscan.BuildConfig
import java.io.File

/** Checks a downloaded APK before it is handed to the installer. */
internal object ApkVerifier {

    enum class Result { OK, CHECKSUM, WRONG_PACKAGE, NOT_NEWER, WRONG_SIGNATURE, UNREADABLE }

    @Suppress("DEPRECATION")
    private val signatureFlag: Int =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    fun verify(context: Context, apk: File, manifest: UpdateManifest): Result {
        if (Sha256.ofFile(apk) != manifest.sha256) return Result.CHECKSUM
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(apk.path, signatureFlag) ?: return Result.UNREADABLE
        if (archive.packageName != context.packageName) return Result.WRONG_PACKAGE
        val code = PackageInfoCompat.getLongVersionCode(archive)
        if (code != manifest.versionCode.toLong() || code <= BuildConfig.VERSION_CODE) return Result.NOT_NEWER
        val installed = try {
            pm.getPackageInfo(context.packageName, signatureFlag)
        } catch (e: PackageManager.NameNotFoundException) {
            return Result.UNREADABLE
        }
        return if (SignatureMatcher.matches(signerDigests(installed), signerDigests(archive))) {
            Result.OK
        } else {
            Result.WRONG_SIGNATURE
        }
    }

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = info.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else {
            info.signatures
        }
        return sigs?.mapTo(HashSet()) { Sha256.hex(it.toByteArray()) } ?: emptySet()
    }
}
