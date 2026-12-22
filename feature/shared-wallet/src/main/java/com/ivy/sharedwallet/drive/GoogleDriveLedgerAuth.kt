package com.ivy.sharedwallet.drive

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.ivy.sharedwallet.engine.SharedLedgerException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thrown when Google Play Services requires an interactive consent screen before
 * issuing an access token for the non-sensitive `drive.file` scope.
 */
class GoogleDriveConsentRequiredException(
    val pendingIntent: PendingIntent,
) : Exception("Google Drive authorization required")

/**
 * OAuth for shared-ledger Google Drive sync via Google Identity Services' AuthorizationClient.
 *
 * Uses only the non-sensitive `drive.file` scope: the app can only access files it created
 * or files explicitly chosen in the Google Picker.
 */
@Singleton
class GoogleDriveLedgerAuth @Inject constructor(
    @ApplicationContext
    private val context: Context,
) {
    private val client get() = Identity.getAuthorizationClient(context)

    private val request: AuthorizationRequest
        get() = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE_DRIVE_FILE)))
            .build()

    @Suppress("ThrowsCount")
    suspend fun accessToken(): String {
        val result = try {
            client.authorize(request).await()
        } catch (e: ApiException) {
            throw SharedLedgerException.Unauthorized(e)
        }
        val pendingIntent = result.pendingIntent
        if (result.hasResolution() && pendingIntent != null) {
            throw GoogleDriveConsentRequiredException(pendingIntent)
        }
        return result.accessToken ?: throw SharedLedgerException.Unauthorized()
    }

    fun handleConsentResult(data: Intent?): Boolean = data != null && try {
        client.getAuthorizationResultFromIntent(data).accessToken != null
    } catch (e: ApiException) {
        false
    }

    companion object {
        const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
    }
}
