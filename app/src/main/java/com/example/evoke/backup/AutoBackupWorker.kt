package com.example.evoke.backup

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.evoke.auth.GoogleDriveBackupManager
import com.example.evoke.auth.GoogleDriveTokenProvider
import com.example.evoke.auth.SilentTokenResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import android.util.Log

/** One backup at a time. The manual flow can use the same lock. */
object BackupGuard {
    val mutex = Mutex()
}

class AutoBackupWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val store = BackupSettingsStore(applicationContext)
        val settings = store.current()
        val force = inputData.getBoolean("force", false)
        val minGapMs = settings.frequency.days * 24L * 60 * 60 * 1000 * 9 / 10
        val lastAttemptFailed = settings.lastError != null
        val tooSoon = settings.lastBackupTime != 0L &&
                System.currentTimeMillis() - settings.lastBackupTime < minGapMs

        if (!force && tooSoon && !lastAttemptFailed) {
            Log.d("AutoBackup", "SKIP: last backup was less than one period ago")
            return Result.success()
        }
        // Safety guard: never run without matching metadata in Drive.
        if (!settings.autoEnabled || !settings.canAutoBackup) {
            Log.d("AutoBackup", "SKIP: autoEnabled=${settings.autoEnabled} metadataInDrive=${settings.metadataInDrive}")
            return Result.success()
        }

        if (!BackupGuard.mutex.tryLock()) {
            Log.d("AutoBackup", "RETRY: another backup is running")
            return Result.retry()
        }

        var packageDir: File? = null
        try {
            if (!hasChanges(settings.lastBackupTime)) {
                Log.d("AutoBackup", "SKIP: no changes since last backup")
                return Result.success()
            }

            val token = when (val t = GoogleDriveTokenProvider(applicationContext).getTokenSilently()) {
                is SilentTokenResult.Token -> t.value
                SilentTokenResult.NoInternet -> {
                    Log.d("AutoBackup", "RETRY: no internet")
                    store.setLastError("No internet connection. Automatic backup will retry when you are online.")
                    return Result.retry()
                }
                SilentTokenResult.NeedsReconnect -> {
                    Log.d("AutoBackup", "STOP: Drive needs reconnecting")
                    store.requireManualBackup("Google Drive needs to be reconnected.")
                    return Result.success()
                }
                is SilentTokenResult.Error -> {
                    Log.d("AutoBackup", "RETRY: token error ${t.message}")
                    store.onAutoBackupFailure(t.message)
                    return Result.retry()
                }
            }

            val drive = GoogleDriveBackupManager()

            if (!drive.hasMetadata(token)) {
                Log.d("AutoBackup", "STOP: metadata missing in Drive")
                store.requireManualBackup("Backup metadata is missing in Drive. Please run a manual backup.")
                return Result.success()
            }

            val startedAt = System.currentTimeMillis()

            try {
                val handled = PendingAudioPreparer(applicationContext).processAll()
                Log.d("AutoBackup", "Processed $handled pending recordings")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("AutoBackup", "Pending audio failed", e)
                store.setLastError("Recordings could not be processed. Will retry. ${e.message ?: ""}")
                return Result.retry()
            }

            val packageManager = BackupPackageManager(applicationContext)
            packageDir = withContext(Dispatchers.IO) {
                packageManager.createEncryptedBackupOnly()
            }
            val encrypted = packageManager.getEncryptedBackupFile(packageDir)

            Log.d("AutoBackup", "Token OK, uploading")
            drive.uploadEncryptedOnly(token, encrypted)
            Log.d("AutoBackup", "SUCCESS: uploaded ${encrypted.length()} bytes")

            store.onAutoBackupSuccess(startedAt)
            return Result.success()

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("AutoBackup", "FAILED", e)
            store.onAutoBackupFailure(e.message ?: "Automatic backup failed.")
            return Result.retry()
        } finally {
            packageDir?.deleteRecursively()
            BackupGuard.mutex.unlock()
        }
    }

    /** True if the database or the photos changed after the last backup began. */
    private fun hasChanges(lastBackupTime: Long): Boolean {
        if (lastBackupTime == 0L) return true

        val db = applicationContext.getDatabasePath("evoke_database")
        val people = File(applicationContext.filesDir, "people")

        val times = mutableListOf(
            db.lastModified(),
            File(db.absolutePath + "-wal").lastModified(),   // writes may still sit in the WAL
            people.lastModified()                            // catches deleted photos too
        )
        people.listFiles()?.forEach { times.add(it.lastModified()) }

        return (times.maxOrNull() ?: 0L) > lastBackupTime
    }
}