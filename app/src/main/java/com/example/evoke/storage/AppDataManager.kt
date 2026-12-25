package com.example.evoke.storage

import android.content.Context
import androidx.work.WorkManager
import com.example.evoke.database.AppDatabase
import com.example.evoke.security.BackupKeyManager
import com.example.evoke.security.DatabaseKeyManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

class AppDataManager(
    private val context: Context
) {

    /**
     * Completely clears locally stored application data.
     *
     * This removes:
     * - All Room/SQLCipher database records
     * - The SQLCipher database file
     * - All locally stored profile images
     * - The encrypted database key from SharedPreferences
     * - The Android Keystore master key
     *
     * After this operation, the local database cannot be recovered.
     *
     * IMPORTANT:
     * The database must not be used again after this method
     * until the application creates a new database/key.
     */
    suspend fun clearAllLocalData() = withContext(Dispatchers.IO) {

        val ctx = context.applicationContext

        // 0. Stop background work first so nothing recreates files mid-erase.
        WorkManager.getInstance(ctx).cancelAllWork()
        WorkManager.getInstance(ctx).pruneWork()

        // 0b. Disconnect Google Drive and the signed-in account.
        disconnectGoogle(ctx)

        // 1. Close and delete the encrypted database (also removes -wal/-shm).
        AppDatabase.closeDatabase()
        check(
            ctx.deleteDatabase("evoke_database") ||
                    !ctx.getDatabasePath("evoke_database").exists()
        ) { "Could not delete the database file." }

        // 2. Profile images and conversation audio.
        PersonImageStorage(ctx).deleteAllProfileImages()
        AudioStorage(ctx).deleteAllAudio()
        File(ctx.filesDir, "audio").deleteRecursively()
        File(ctx.filesDir, "people").deleteRecursively()

        // 3. Keys: database key + backup key (SharedPreferences and Keystore).
        DatabaseKeyManager(ctx).deleteDatabaseKey()
        BackupKeyManager(ctx).deleteBackupKey()

        // 4. Every DataStore (backup settings, emergency-call state).
        File(ctx.filesDir, "datastore").deleteRecursively()

        // 5. Every SharedPreferences file (theme, language, onboarding flag...).
        File(ctx.applicationInfo.dataDir, "shared_prefs").listFiles()?.forEach { file ->
            if (file.name.endsWith(".xml")) {
                ctx.deleteSharedPreferences(file.name.removeSuffix(".xml"))
            }
        }

        // 6. Cache and temporary recordings.
        ctx.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private suspend fun disconnectGoogle(ctx: Context) {

        // 1. Revoke the Drive permission (needs internet; best effort, max 8 s).
        runCatching {
            withTimeoutOrNull(8_000) {
                val client = Identity.getAuthorizationClient(ctx)

                val authorization = client
                    .authorize(
                        AuthorizationRequest.Builder()
                            .setRequestedScopes(
                                listOf(Scope("https://www.googleapis.com/auth/drive.appdata"))
                            )
                            .build()
                    )
                    .await()

                // If consent is still needed, nothing is granted and nothing to revoke.
                val account = authorization.toGoogleSignInAccount()?.account

                if (!authorization.hasResolution() && account != null) {
                    client.revokeAccess(
                        RevokeAccessRequest.builder()
                            .setAccount(account)
                            .setScopes(
                                listOf(Scope("https://www.googleapis.com/auth/drive.appdata"))
                            )
                            .build()
                    ).await()
                }
            }
        }

        // 2. Forget the signed-in Google account.
        runCatching {
            withTimeoutOrNull(5_000) {
                CredentialManager.create(ctx)
                    .clearCredentialState(ClearCredentialStateRequest())
            }
        }
    }

}