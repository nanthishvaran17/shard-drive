package com.drivepool.app.data.local

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BackupSettings(
    val autoBackupEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false
)

class BackupSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "drivepool_backup_settings",
        Context.MODE_PRIVATE
    )

    private val _settings = MutableStateFlow(readFromPrefs())
    val settings: StateFlow<BackupSettings> = _settings.asStateFlow()

    fun update(transform: (BackupSettings) -> BackupSettings) {
        val next = transform(_settings.value)
        prefs.edit()
            .putBoolean(KEY_AUTO_BACKUP, next.autoBackupEnabled)
            .putBoolean(KEY_WIFI_ONLY, next.wifiOnly)
            .putBoolean(KEY_CHARGING_ONLY, next.chargingOnly)
            .apply()
        _settings.value = next
    }

    private fun readFromPrefs(): BackupSettings =
        BackupSettings(
            autoBackupEnabled = prefs.getBoolean(KEY_AUTO_BACKUP, false),
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, true),
            chargingOnly = prefs.getBoolean(KEY_CHARGING_ONLY, false)
        )

    companion object {
        private const val KEY_AUTO_BACKUP = "auto_backup_enabled"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_CHARGING_ONLY = "charging_only"
    }
}
