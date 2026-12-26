package com.drivepool.app.data.auth

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * Reads the currently installed APK's signing SHA-1 fingerprint so the user
 * can copy-paste it directly into Google Cloud Console if needed.
 */
object AppSignatureUtil {
    fun getSigningSha1(context: Context): String? {
        return runCatching {
            val pkgManager = context.packageManager
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pkgManager.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
                val signingInfo = info.signingInfo ?: return null
                if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                @Suppress("DEPRECATION")
                pkgManager.getPackageInfo(
                    context.packageName,
                    PackageManager.GET_SIGNATURES
                ).signatures
            } ?: return null

            val cert = signatures.firstOrNull()?.toByteArray() ?: return null
            val digest = MessageDigest.getInstance("SHA-1").digest(cert)
            digest.joinToString(":") { "%02X".format(it) }
        }.getOrNull()
    }
}
