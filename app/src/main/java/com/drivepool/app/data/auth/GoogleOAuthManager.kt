package com.drivepool.app.data.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.drivepool.app.BuildConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.GrantTypeValues
import net.openid.appauth.ResponseTypeValues
import net.openid.appauth.TokenRequest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Handles Google OAuth 2.0 PKCE authentication for multiple independent accounts using AppAuth.
 * Requests the minimal `drive.file` scope plus OpenID identity scopes so each account gets
 * its own refresh token stored in [KeystoreTokenVault].
 */
class GoogleOAuthManager(
    context: Context,
    private val tokenVault: KeystoreTokenVault
) {
    data class AuthenticatedAccount(
        val accountId: String,
        val email: String,
        val displayName: String
    )

    private val appContext = context.applicationContext
    private val authService = AuthorizationService(appContext)
    private val json = Json { ignoreUnknownKeys = true }

    private val serviceConfig = AuthorizationServiceConfiguration(
        Uri.parse(GOOGLE_AUTH_ENDPOINT),
        Uri.parse(GOOGLE_TOKEN_ENDPOINT)
    )

    fun isOAuthConfigured(): Boolean =
        BuildConfig.GOOGLE_OAUTH_CLIENT_ID.isNotBlank() &&
            !BuildConfig.GOOGLE_OAUTH_CLIENT_ID.startsWith("REPLACE_WITH_")

    /**
     * Builds an Intent that launches Chrome Custom Tabs for Google OAuth sign-in.
     * `prompt=select_account consent` ensures the user can choose a different Google account
     * and that Google issues a refresh token for offline access.
     */
    fun createSignInIntent(loginHintEmail: String? = null): Intent {
        val builder = AuthorizationRequest.Builder(
            serviceConfig,
            BuildConfig.GOOGLE_OAUTH_CLIENT_ID,
            ResponseTypeValues.CODE,
            Uri.parse(BuildConfig.OAUTH_REDIRECT_URI)
        )
            .setScopes(
                "openid",
                "email",
                "profile",
                DRIVE_FILE_SCOPE
            )
            .setPrompt("select_account consent")
            .setAdditionalParameters(mapOf("access_type" to "offline"))

        if (!loginHintEmail.isNullOrBlank()) {
            builder.setLoginHint(loginHintEmail)
        }

        return authService.getAuthorizationRequestIntent(builder.build())
    }

    /**
     * Completes the PKCE authorization code exchange and persists tokens in Android Keystore.
     */
    suspend fun handleAuthResult(intent: Intent): AuthenticatedAccount {
        val response = AuthorizationResponse.fromIntent(intent)
        val ex = AuthorizationException.fromIntent(intent)
        if (ex != null) {
            throw IllegalStateException(ex.errorDescription ?: ex.error ?: "OAuth sign-in cancelled")
        }
        if (response == null) {
            throw IllegalStateException("Missing OAuth authorization response.")
        }

        val tokenResponse = suspendCancellableCoroutine { cont ->
            authService.performTokenRequest(response.createTokenExchangeRequest()) { resp, tokenEx ->
                when {
                    tokenEx != null -> cont.resumeWithException(
                        IllegalStateException(tokenEx.errorDescription ?: tokenEx.error ?: "Token exchange failed")
                    )
                    resp == null || resp.accessToken.isNullOrBlank() -> cont.resumeWithException(
                        IllegalStateException("Google did not return an access token.")
                    )
                    else -> cont.resume(resp)
                }
            }
        }

        val identity = decodeIdToken(tokenResponse.idToken)
        val existingTokens = tokenVault.getTokens(identity.accountId)
        val refreshToken = tokenResponse.refreshToken ?: existingTokens?.refreshToken

        tokenVault.saveTokens(
            accountId = identity.accountId,
            tokens = KeystoreTokenVault.StoredTokenSet(
                accessToken = tokenResponse.accessToken!!,
                refreshToken = refreshToken,
                accessTokenExpiresAtMillis = tokenResponse.accessTokenExpirationTime
                    ?: (System.currentTimeMillis() + 3500_000L),
                idToken = tokenResponse.idToken
            )
        )
        return identity
    }

    /**
     * Refreshes an expired access token using the stored refresh token for [accountId].
     * Returns null if no refresh token exists or Google rejects it (e.g., revoked or 7-day testing expiry).
     */
    suspend fun refreshAccessToken(accountId: String): String? {
        val stored = tokenVault.getTokens(accountId) ?: return null
        val now = System.currentTimeMillis()
        if (stored.accessTokenExpiresAtMillis - now > TOKEN_REFRESH_BUFFER_MS) {
            return stored.accessToken
        }

        val refreshToken = stored.refreshToken ?: return null
        val tokenRequest = TokenRequest.Builder(serviceConfig, BuildConfig.GOOGLE_OAUTH_CLIENT_ID)
            .setGrantType(GrantTypeValues.REFRESH_TOKEN)
            .setRefreshToken(refreshToken)
            .build()

        return suspendCancellableCoroutine { cont ->
            authService.performTokenRequest(tokenRequest) { resp, ex ->
                if (ex != null || resp == null || resp.accessToken.isNullOrBlank()) {
                    cont.resume(null)
                } else {
                    tokenVault.saveTokens(
                        accountId = accountId,
                        tokens = KeystoreTokenVault.StoredTokenSet(
                            accessToken = resp.accessToken!!,
                            refreshToken = resp.refreshToken ?: refreshToken,
                            accessTokenExpiresAtMillis = resp.accessTokenExpirationTime
                                ?: (System.currentTimeMillis() + 3500_000L),
                            idToken = resp.idToken ?: stored.idToken
                        )
                    )
                    cont.resume(resp.accessToken)
                }
            }
        }
    }

    fun dispose() {
        authService.dispose()
    }

    private fun decodeIdToken(idToken: String?): AuthenticatedAccount {
        require(!idToken.isNullOrBlank()) { "Missing OpenID id_token from Google." }
        val parts = idToken.split(".")
        require(parts.size >= 2) { "Malformed JWT id_token." }
        val payloadBytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val payload = json.parseToJsonElement(String(payloadBytes, Charsets.UTF_8)).jsonObject

        val sub = payload["sub"]?.jsonPrimitive?.content
            ?: error("id_token missing 'sub' claim.")
        val email = payload["email"]?.jsonPrimitive?.content
            ?: error("id_token missing 'email' claim.")
        val name = payload["name"]?.jsonPrimitive?.content ?: email.substringBefore("@")
        return AuthenticatedAccount(accountId = sub, email = email, displayName = name)
    }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val GOOGLE_AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        private const val TOKEN_REFRESH_BUFFER_MS = 60_000L
    }
}
