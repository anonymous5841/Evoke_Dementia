package com.example.evoke.debug

import android.content.Context
import android.database.Cursor
import android.util.Log
import com.example.evoke.database.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * DEBUG ONLY: prints what the encrypted database really contains (every table, every row) plus the
 * audio files on disk. Filter Logcat by "DbDump". Blobs (embeddings) print as their size only.
 *
 * Remove the call (and this file) before release: the output contains personal data.
 */
object DatabaseDebugDump {

    private const val TAG = "DbDump"

    // Tables in the order that is easiest to read: people -> events -> conversations -> queue.
    private val TABLES = listOf(
        "persons",
        "recognition_events",
        "person_history",
        "conversations",
        "pending_conversations",
        "face_embeddings",
        "voice_embeddings",
        "user_voice_embeddings",
        "users",
        "emergency_contacts",
        "locations",
    )

    suspend fun dump(context: Context, label: String = "") = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext
            val db = AppDatabase.getDatabase(appContext).openHelper.readableDatabase

            Log.i(TAG, "════════ DATABASE DUMP $label ════════")
            for (table in TABLES) {
                val count = db.query("SELECT COUNT(*) FROM $table").use { c -> if (c.moveToFirst()) c.getLong(0) else -1L }
                Log.i(TAG, "── $table ($count rows) ──")
                db.query("SELECT * FROM $table").use { cursor ->
                    var n = 0
                    while (cursor.moveToNext()) {
                        Log.i(TAG, "  #${++n}  ${row(cursor)}")
                    }
                }
            }

            // Which queued conversations still have their audio file?
            Log.i(TAG, "── pending audio check ──")
            db.query("SELECT pendingId, conversationId, status, audioPath FROM pending_conversations ORDER BY pendingId").use { c ->
                if (c.count == 0) Log.i(TAG, "  (pending table is empty)")
                while (c.moveToNext()) {
                    val path = if (c.isNull(3)) null else c.getString(3)
                    val file = path?.let { File(appContext.filesDir, it) }
                    Log.i(
                        TAG,
                        "  pendingId=${c.getLong(0)} conversationId=${c.getLong(1)} status=${c.getString(2)} " +
                                "audioPath=$path file=${file?.let { "exists=${it.exists()} size=${it.length()} bytes" } ?: "none"}"
                    )
                }
            }

            // Everything in the audio folder (also shows files no row points to = orphans).
            val audioDir = File(appContext.filesDir, "audio")
            val files = audioDir.listFiles()?.sortedBy { it.name }.orEmpty()
            Log.i(TAG, "── audio folder ${audioDir.absolutePath} (${files.size} files) ──")
            files.forEach { Log.i(TAG, "  ${it.name}  ${it.length()} bytes") }

            // Profile images: check each person's stored path against the file on disk.
            Log.i(TAG, "── person images check ──")
            db.query("SELECT * FROM persons").use { c ->
                if (c.count == 0) Log.i(TAG, "  (persons table is empty)")

                // Find the columns by name instead of assuming them.
                val names = (0 until c.columnCount).map { c.getColumnName(it) }
                Log.i(TAG, "  persons columns: $names")
                val idIdx = 0  // the primary key is normally the first column
                val pathIdx = names.indexOfFirst { it.contains("image", ignoreCase = true) && it.contains("path", ignoreCase = true) }

                if (pathIdx == -1) {
                    Log.i(TAG, "  no image path column found in persons")
                } else {
                    while (c.moveToNext()) {
                        val path = if (c.isNull(pathIdx)) null else c.getString(pathIdx)
                        val file = path?.let { File(appContext.filesDir, it) }
                        Log.i(
                            TAG,
                            "  person=${c.getString(idIdx)} ${names[pathIdx]}=$path " +
                                    "file=${file?.let { "exists=${it.exists()} size=${it.length()} bytes" } ?: "none"}"
                        )
                    }
                }
            }

            // Everything in the people folder (also shows orphans no person points to).
            val peopleDir = File(appContext.filesDir, "people")
            val imageFiles = peopleDir.listFiles()?.sortedBy { it.name }.orEmpty()
            Log.i(TAG, "── people folder ${peopleDir.absolutePath} (${imageFiles.size} files) ──")
            imageFiles.forEach { Log.i(TAG, "  ${it.name}  ${it.length()} bytes") }
            Log.i(TAG, "════════ END DUMP ════════")
        } catch (e: Exception) {
            Log.e(TAG, "Database dump failed", e)
        }
    }

    private fun row(cursor: Cursor): String =
        (0 until cursor.columnCount).joinToString(", ") { i ->
            val name = cursor.getColumnName(i)
            val value = when (cursor.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> "NULL"
                Cursor.FIELD_TYPE_BLOB -> "BLOB(${cursor.getBlob(i).size} bytes)"
                else -> cursor.getString(i)
            }
            "$name=$value"
        }
}