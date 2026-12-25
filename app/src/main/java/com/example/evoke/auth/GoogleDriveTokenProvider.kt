package com.example.evoke.auth

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

sealed class SilentTokenResult {
    data class Token(val value: String) : SilentTokenResult()
    /** Consent is needed again. Only the user can fix this, from the screen. */
    object NeedsReconnect : SilentTokenResult()
    object NoInternet : SilentTokenResult()
    data class Error(val message: String) : SilentTokenResult()
}

/**
 * Gets a Drive token without any UI. Works only after the user has
 * already authorized Drive once from the screen.
 */
class GoogleDriveTokenProvider(context: Context) {

    private val appContext = context.applicationContext

    suspend fun getTokenSilently(): SilentTokenResult {
        if (!isInternetAvailable()) return SilentTokenResult.NoInternet

        val request = AuthorizationRequest.Builder()
            .setRequestedScopes(
                listOf(Scope("https://www.googleapis.com/auth/drive.appdata"))
            )
            .build()

        return try {
            val result = Identity.getAuthorizationClient(appContext)
                .authorize(request)
                .await()

            val token = result.accessToken
            when {
                result.hasResolution() -> SilentTokenResult.NeedsReconnect
                token.isNullOrEmpty() -> SilentTokenResult.NeedsReconnect
                else -> SilentTokenResult.Token(token)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isInternetAvailable()) SilentTokenResult.NoInternet
            else SilentTokenResult.Error(e.message ?: "Drive authorization failed.")
        }
    }

    private fun isInternetAvailable(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}