package com.drivepool.app.domain.model

/**
 * Operational status of a linked Google account.
 */
enum class AccountStatus {
    ACTIVE,
    NEEDS_REAUTH,
    OFFLINE,
    QUOTA_FULL
}

/**
 * Domain view of a connected Google Drive account and its storage metrics.
 */
data class AccountStorage(
    val accountId: String,
    val email: String,
    val displayName: String,
    val totalBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long,
    val status: AccountStatus,
    val lastSyncedAt: Long,
    val lastErrorMessage: String? = null
)

/**
 * Combined storage meter totals across all connected accounts.
 */
data class PoolSummary(
    val accountCount: Int,
    val activeAccountCount: Int,
    val totalBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long
) {
    val usedFraction: Float
        get() = if (totalBytes <= 0L) 0f else (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)

    val usedPercent: Int
        get() = (usedFraction * 100f).toInt()

    val isLowSpaceAlert: Boolean
        get() = accountCount > 0 && totalBytes > 0L && usedFraction >= LOW_SPACE_THRESHOLD

    companion object {
        const val LOW_SPACE_THRESHOLD = 0.85f
    }
}
