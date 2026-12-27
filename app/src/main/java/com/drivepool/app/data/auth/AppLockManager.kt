package com.drivepool.app.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom

data class SecuritySettings(
    val appLockEnabled: Boolean = false,
    val biometricEnabled: Boolean = true,
    val hasPinConfigured: Boolean = false,
    val defaultRedundancyCopies: Int = 1,
    val autoRebalanceEnabled: Boolean = false
)

/**
 * Manages app lock (PIN stored as salted SHA-256 hash inside Keystore-encrypted prefs + biometric flag)
 * and Phase 3 pool preferences (default redundancy copies & smart rebalancing).
 */
class AppLockManager(
    context: Context,
    prefsOverride: SharedPreferences? = null
) {

    private val encryptedPrefs: SharedPreferences by lazy {
        prefsOverride ?: run {
            val masterKey = MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            EncryptedSharedPreferences.create(
                context.applicationContext,
                "drivepool_security_prefs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
    }

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<SecuritySettings> = _settings.asStateFlow()

    private val _isLocked = MutableStateFlow(_settings.value.appLockEnabled)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    fun setPin(pin: String) {
        require(pin.length in 4..6 && pin.all { it.isDigit() }) {
            "PIN must be 4 to 6 digits."
        }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltHex = salt.joinToString("") { "%02x".format(it) }
        val hash = hashPin(pin, saltHex)
        encryptedPrefs.edit()
            .putString(KEY_PIN_SALT, saltHex)
            .putString(KEY_PIN_HASH, hash)
            .putBoolean(KEY_LOCK_ENABLED, true)
            .apply()
        _settings.value = readSettings()
    }

    fun verifyPin(pin: String): Boolean {
        val salt = encryptedPrefs.getString(KEY_PIN_SALT, null) ?: return false
        val expectedHash = encryptedPrefs.getString(KEY_PIN_HASH, null) ?: return false
        val ok = hashPin(pin, salt) == expectedHash
        if (ok) {
            _isLocked.value = false
        }
        return ok
    }

    fun unlockWithBiometric() {
        _isLocked.value = false
    }

    fun lockIfEnabled() {
        if (_settings.value.appLockEnabled) {
            _isLocked.value = true
        }
    }

    fun setAppLockEnabled(enabled: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_LOCK_ENABLED, enabled).apply()
        _settings.value = readSettings()
        if (!enabled) _isLocked.value = false
    }

    fun setBiometricEnabled(enabled: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, enabled).apply()
        _settings.value = readSettings()
    }

    fun clearPin() {
        encryptedPrefs.edit()
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .putBoolean(KEY_LOCK_ENABLED, false)
            .apply()
        _settings.value = readSettings()
        _isLocked.value = false
    }

    fun setDefaultRedundancyCopies(copies: Int) {
        encryptedPrefs.edit().putInt(KEY_REDUNDANCY_COPIES, copies.coerceIn(1, 3)).apply()
        _settings.value = readSettings()
    }

    fun setAutoRebalanceEnabled(enabled: Boolean) {
        encryptedPrefs.edit().putBoolean(KEY_AUTO_REBALANCE, enabled).apply()
        _settings.value = readSettings()
    }

    private fun readSettings(): SecuritySettings =
        SecuritySettings(
            appLockEnabled = encryptedPrefs.getBoolean(KEY_LOCK_ENABLED, false),
            biometricEnabled = encryptedPrefs.getBoolean(KEY_BIOMETRIC_ENABLED, true),
            hasPinConfigured = !encryptedPrefs.getString(KEY_PIN_HASH, null).isNullOrBlank(),
            defaultRedundancyCopies = encryptedPrefs.getInt(KEY_REDUNDANCY_COPIES, 1).coerceIn(1, 3),
            autoRebalanceEnabled = encryptedPrefs.getBoolean(KEY_AUTO_REBALANCE, false)
        )

    private fun hashPin(pin: String, saltHex: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest("$saltHex:$pin".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_LOCK_ENABLED = "lock_enabled"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val KEY_REDUNDANCY_COPIES = "default_redundancy_copies"
        private const val KEY_AUTO_REBALANCE = "auto_rebalance_enabled"
    }
}
