package com.drivepool.app.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Stores OAuth 2.0 access and refresh tokens encrypted via Android Keystore (AES-256-GCM).
 * Never stores user passwords.
 */
class KeystoreTokenVault(context: Context) {

    @Serializable
    data class StoredTokenSet(
        val accessToken: String,
        val refreshToken: String?,
        val accessTokenExpiresAtMillis: Long,
        val idToken: String? = null
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context.applicationContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        EncryptedSharedPreferences.create(
            context.applicationContext,
            PREFS_FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun saveTokens(accountId: String, tokens: StoredTokenSet) {
        prefs.edit()
            .putString(keyFor(accountId), json.encodeToString(tokens))
            .apply()
    }

    fun getTokens(accountId: String): StoredTokenSet? {
        val raw = prefs.getString(keyFor(accountId), null) ?: return null
        return runCatching { json.decodeFromString<StoredTokenSet>(raw) }.getOrNull()
    }

    fun removeTokens(accountId: String) {
        prefs.edit().remove(keyFor(accountId)).apply()
    }

    fun hasRefreshToken(accountId: String): Boolean =
        !getTokens(accountId)?.refreshToken.isNullOrBlank()

    private fun keyFor(accountId: String): String = "oauth_tokens_$accountId"

    companion object {
        private const val PREFS_FILE_NAME = "drivepool_keystore_tokens"
    }
}
