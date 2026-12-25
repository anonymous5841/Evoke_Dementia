package com.example.evoke.backup

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

// Must be declared once, at top level, so there is a single DataStore instance.
private val Context.backupDataStore by preferencesDataStore(name = "backup_settings")

enum class AutoBackupFrequency(val days: Long) { DAILY(1), WEEKLY(7) }

data class BackupSettings(
    val autoEnabled: Boolean = false,
    val frequency: AutoBackupFrequency = AutoBackupFrequency.DAILY,
    val wifiOnly: Boolean = true,
    // True only after a manual backup uploaded metadata.json that matches
    // the keys on this phone. Auto-backup must never run without it.
    val metadataInDrive: Boolean = false,
    val lastBackupTime: Long = 0L,        // epoch millis, 0 = never
    val lastError: String? = null,
    val consecutiveFailures: Int = 0,
    val driveConnected: Boolean = false
) {
    val canAutoBackup: Boolean get() = metadataInDrive
}

class BackupSettingsStore(context: Context) {

    private val store = context.applicationContext.backupDataStore

    private object Keys {
        val AUTO_ENABLED = booleanPreferencesKey("auto_enabled")
        val FREQUENCY = stringPreferencesKey("frequency")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val METADATA_IN_DRIVE = booleanPreferencesKey("metadata_in_drive")
        val LAST_BACKUP = longPreferencesKey("last_backup_time")
        val LAST_ERROR = stringPreferencesKey("last_error")
        val FAILURES = intPreferencesKey("consecutive_failures")
        val DRIVE_CONNECTED = booleanPreferencesKey("drive_connected")
    }

    val settings: Flow<BackupSettings> = store.data.map { it.toSettings() }

    suspend fun current(): BackupSettings = settings.first()

    // ---- User choices ----

    suspend fun setAutoEnabled(enabled: Boolean) = store.edit {
        it[Keys.AUTO_ENABLED] = enabled
        if (!enabled) it[Keys.METADATA_IN_DRIVE] = false
    }

    suspend fun setDriveConnected(connected: Boolean) =
        store.edit { it[Keys.DRIVE_CONNECTED] = connected }

    suspend fun setFrequency(f: AutoBackupFrequency) = store.edit { it[Keys.FREQUENCY] = f.name }

    suspend fun setWifiOnly(v: Boolean) = store.edit { it[Keys.WIFI_ONLY] = v }

    // ---- Events ----

    /** Manual backup uploaded backup.enc + metadata.json successfully. */
    suspend fun onManualBackupSuccess() = store.edit {
        it[Keys.METADATA_IN_DRIVE] = true
        it[Keys.LAST_BACKUP] = System.currentTimeMillis()
        it[Keys.LAST_ERROR] = ""
        it[Keys.FAILURES] = 0
    }

    /** Restore finished: local keys no longer match the metadata in Drive. */
    suspend fun onRestoreCompleted() = store.edit {
        it[Keys.METADATA_IN_DRIVE] = false
        it[Keys.AUTO_ENABLED] = false
        it[Keys.DRIVE_CONNECTED] = false
    }

    suspend fun onAutoBackupSuccess(startedAt: Long) = store.edit {
        it[Keys.LAST_BACKUP] = startedAt
        it[Keys.LAST_ERROR] = ""
        it[Keys.FAILURES] = 0
    }

    suspend fun onAutoBackupFailure(message: String) = store.edit {
        it[Keys.LAST_ERROR] = message
        it[Keys.FAILURES] = (it[Keys.FAILURES] ?: 0) + 1
    }

    /** Metadata missing in Drive or keys changed: stop until a manual backup. */
    suspend fun requireManualBackup(message: String) = store.edit {
        it[Keys.METADATA_IN_DRIVE] = false
        it[Keys.LAST_ERROR] = message
    }

    private fun Preferences.toSettings() = BackupSettings(
        autoEnabled = this[Keys.AUTO_ENABLED] ?: false,
        frequency = this[Keys.FREQUENCY]
            ?.let { runCatching { AutoBackupFrequency.valueOf(it) }.getOrNull() }
            ?: AutoBackupFrequency.DAILY,
        wifiOnly = this[Keys.WIFI_ONLY] ?: true,
        metadataInDrive = this[Keys.METADATA_IN_DRIVE] ?: false,
        lastBackupTime = this[Keys.LAST_BACKUP] ?: 0L,
        lastError = this[Keys.LAST_ERROR]?.takeIf { it.isNotBlank() },
        consecutiveFailures = this[Keys.FAILURES] ?: 0,
        driveConnected = this[Keys.DRIVE_CONNECTED] ?: false,
    )

    suspend fun setLastError(message: String) = store.edit {
        it[Keys.LAST_ERROR] = message
    }

    suspend fun clearAll() = store.edit { it.clear() }
}