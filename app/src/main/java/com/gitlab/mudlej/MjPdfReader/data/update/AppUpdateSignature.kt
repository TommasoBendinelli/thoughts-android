// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.data.update

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.security.MessageDigest

/**
 * Whether Android will take a downloaded APK as an update of the installed app: one of the APK's signing
 * certificates (its current one, or an earlier one its key rotation names) is one the installed app is
 * signed with now or was signed with. Android checks again when it installs; this only keeps an update
 * Android would refuse from being offered as if it would work.
 */
object AppUpdateSignature {
    fun acceptedBy(context: Context, apk: File): Boolean {
        val archive = archiveCertificates(context.packageManager, apk)
        if (archive == null) return Build.VERSION.SDK_INT < 28 // older Android: leave it to the installer
        return installedCertificates(context).any { it in archive }
    }

    /** SHA-256 of each certificate the installed app is or was signed with. */
    fun installedCertificates(context: Context): Set<String> {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return emptySet()
            certificates(if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory)
        } else {
            @Suppress("DEPRECATION")
            certificates(pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures)
        }
    }

    private fun archiveCertificates(pm: PackageManager, apk: File): Set<String>? {
        if (Build.VERSION.SDK_INT < 28) return null
        val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo ?: return null
        return certificates(if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory)
    }

    private fun certificates(signatures: Array<Signature>?): Set<String> = signatures.orEmpty().map { signature ->
        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
    }.toSet()
}
