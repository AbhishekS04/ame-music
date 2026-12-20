package com.abhishek.ame.music.data.profile

import android.accounts.Account as AndroidAccount
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.abhishek.ame.music.data.drive.GoogleDriveBackupManager
import com.abhishek.ame.music.data.settings.AppSettings
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface ProfileGoogleAuthOutcome {
    data class Authorized(
        val accessToken: String,
        val driveLinkedEmail: String? = null,
    ) : ProfileGoogleAuthOutcome
    data class NeedsConsent(val pendingIntent: PendingIntent) : ProfileGoogleAuthOutcome
    data class Error(val message: String) : ProfileGoogleAuthOutcome
}

/**
 * Unified 1-tap Google authorization for Ame Profiles + Google Drive Backup.
 *
 * - Interactive flows (`authorizeUnified`) request Drive AppData + basic identity scopes
 *   in a single Google prompt so linking from Edit Profile automatically connects Google Drive
 *   Backup in Settings too (and vice versa).
 * - Least-privilege defense-in-depth: before sending any token to Cloudflare Workers, we mint
 *   a silent identity-only token (`openid`, `email`, `profile` — WITHOUT `drive.appdata`) via
 *   Play Services so Cloudflare never receives Drive permissions unless Play Services declines
 *   silent subset issuance.
 */
object ProfileGoogleAuth {

    private const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"

    private val IDENTITY_SCOPES = listOf(
        Scope("openid"),
        Scope("email"),
        Scope("profile"),
    )

    private val UNIFIED_SCOPES = listOf(
        Scope(DRIVE_APPDATA_SCOPE),
        Scope("openid"),
        Scope("email"),
        Scope("profile"),
    )

    fun isPlayServicesAvailable(context: Context): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    /**
     * Silent-only identity check (no UI prompt). Used on Profile open and by Drive sign-in
     * to mint a least-privilege `[openid, email, profile]` token without Drive scope.
     */
    suspend fun authorizeIdentitySilent(
        context: Context,
        accountEmail: String? = AppSettings.driveAccountEmail.value,
    ): String? = withContext(Dispatchers.IO) {
        if (!isPlayServicesAvailable(context)) return@withContext null
        runCatching {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(IDENTITY_SCOPES)
                .apply {
                    accountEmail?.takeIf { '@' in it }?.let {
                        setAccount(AndroidAccount(it, "com.google"))
                    }
                }
                .build()
            val result = Identity.getAuthorizationClient(context)
                .authorize(request)
                .awaitResult()
            if (result.hasResolution()) null else result.accessToken?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Silent check used by ProfileScreen auto-reclaim: succeeds without UI whenever
     * Google consent is already active on this device.
     */
    suspend fun authorize(context: Context): ProfileGoogleAuthOutcome = withContext(Dispatchers.IO) {
        val silentToken = authorizeIdentitySilent(context)
        if (silentToken != null) {
            return@withContext ProfileGoogleAuthOutcome.Authorized(
                accessToken = silentToken,
                driveLinkedEmail = AppSettings.driveAccountEmail.value,
            )
        }
        ProfileGoogleAuthOutcome.Error("Sign in with Google to restore.")
    }

    /**
     * Unified 1-tap Google authorization for Edit Profile: links Google Drive Backup in Settings
     * AND returns a verified identity token for Cloudflare profile restore/linking.
     */
    suspend fun authorizeUnified(
        context: Context,
        interactivePicker: Boolean = false,
    ): ProfileGoogleAuthOutcome = withContext(Dispatchers.IO) {
        if (!isPlayServicesAvailable(context)) {
            return@withContext ProfileGoogleAuthOutcome.Error(
                "Google Play Services is required to link or recover with Google.",
            )
        }
        val savedEmail = if (interactivePicker) null else AppSettings.driveAccountEmail.value
        runCatching {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(UNIFIED_SCOPES)
                .apply {
                    savedEmail?.takeIf { '@' in it }?.let {
                        setAccount(AndroidAccount(it, "com.google"))
                    }
                }
                .build()
            val result = Identity.getAuthorizationClient(context)
                .authorize(request)
                .awaitResult()
            if (result.hasResolution()) {
                val pi = result.pendingIntent
                    ?: return@runCatching ProfileGoogleAuthOutcome.Error("Could not open Google sign-in prompt.")
                return@runCatching ProfileGoogleAuthOutcome.NeedsConsent(pi)
            }
            finalizeUnifiedResult(context, result)
        }.getOrElse { err ->
            ProfileGoogleAuthOutcome.Error(err.message ?: "Google sign-in failed.")
        }
    }

    /**
     * Completes a unified consent intent returned from [authorizeUnified]:
     * connects Google Drive Backup in Settings AND returns a least-privilege token for Cloudflare.
     */
    suspend fun completeUnifiedFromIntent(
        context: Context,
        data: Intent?,
    ): ProfileGoogleAuthOutcome = withContext(Dispatchers.IO) {
        if (data == null) {
            return@withContext ProfileGoogleAuthOutcome.Error("Google sign-in was cancelled.")
        }
        runCatching {
            val result = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
            finalizeUnifiedResult(context, result)
        }.getOrElse { err ->
            ProfileGoogleAuthOutcome.Error(err.message ?: "Google sign-in failed.")
        }
    }

    private suspend fun finalizeUnifiedResult(
        context: Context,
        result: AuthorizationResult,
    ): ProfileGoogleAuthOutcome {
        val driveToken = result.accessToken?.takeIf { it.isNotBlank() }
            ?: return ProfileGoogleAuthOutcome.Error("Google did not return an identity token.")
        val googleAccount = result.toGoogleSignInAccount()
        // Link Google Drive Backup in Settings using the same Google account & Drive token.
        val linkedEmail = GoogleDriveBackupManager.adoptUnifiedAuthorization(
            context = context,
            accessToken = driveToken,
            googleAccount = googleAccount,
        ) ?: googleAccount?.email ?: AppSettings.driveAccountEmail.value

        // Prefer a narrower [openid, email, profile] token for Cloudflare so Drive scope never leaves the device.
        val identityToken = authorizeIdentitySilent(context, linkedEmail) ?: driveToken
        return ProfileGoogleAuthOutcome.Authorized(
            accessToken = identityToken,
            driveLinkedEmail = linkedEmail,
        )
    }

    fun clearToken(context: Context, token: String?) {
        if (token.isNullOrBlank()) return
        runCatching { GoogleAuthUtil.clearToken(context, token) }
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { value ->
            if (cont.isActive) cont.resume(value)
        }
        addOnFailureListener { err ->
            if (cont.isActive) cont.resumeWithException(err)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.cancel()
        }
    }
}
