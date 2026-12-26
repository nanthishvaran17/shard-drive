package com.drivepool.app.domain.model

/**
 * Clear, user-actionable errors surfaced by storage pool operations.
 */
sealed class PoolError(override val message: String) : Exception(message) {

    class NoConnectedAccounts :
        PoolError("No Google accounts connected. Add an account in the Accounts tab first.")

    class Offline(val accountEmail: String? = null) :
        PoolError(
            if (accountEmail != null) {
                "Cannot reach Google Drive for $accountEmail. Check your internet connection."
            } else {
                "You appear to be offline. Check your internet connection and try again."
            }
        )

    class AccountSignedOut(val accountId: String, val accountEmail: String) :
        PoolError("Account $accountEmail was signed out or its token expired. Please sign in again.")

    class PoolFull(val fileSize: Long, val maxAccountFreeBytes: Long) :
        PoolError(
            "No single connected account has enough free space for this file " +
                "(needs ${formatBytes(fileSize)}, largest single-account free space is ${formatBytes(maxAccountFreeBytes)}). " +
                "Add another account or free up space."
        )

    class InsufficientPoolSpace(val fileSize: Long, val totalPoolFreeBytes: Long) :
        PoolError(
            "Combined free space across all active accounts (${formatBytes(totalPoolFreeBytes)}) " +
                "is not enough for this file (${formatBytes(fileSize)}). Add another account or free up space."
        )

    class TransientRateLimit(detail: String) :
        PoolError("Drive rate limit or temporary server error: $detail")

    class ChecksumMismatch(fileName: String) :
        PoolError("Checksum verification failed for $fileName. The file may be corrupted.")

    class DriveApiError(val code: Int, detail: String) :
        PoolError("Google Drive error ($code): $detail")

    class OAuthNotConfigured :
        PoolError(
            "Google OAuth Client ID is not configured yet. Add GOOGLE_OAUTH_CLIENT_ID to local.properties."
        )
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return if (idx == 0) {
        "$bytes B"
    } else {
        String.format(java.util.Locale.US, "%.2f %s", value, units[idx])
    }
}
