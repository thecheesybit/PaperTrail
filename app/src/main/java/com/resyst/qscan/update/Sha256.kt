package com.resyst.qscan.update

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

internal object Sha256 {
    fun hex(bytes: ByteArray): String = toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun ofFile(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return toHex(md.digest())
    }

    private fun toHex(digest: ByteArray): String =
        digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
