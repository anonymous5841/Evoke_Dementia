package com.example.evoke.backup

import android.content.Context
import com.example.evoke.database.AppDatabase
import com.example.evoke.database.repository.RecognitionRepository
import com.example.evoke.storage.AudioStorage
import com.example.evoke.transcription.PendingConversationProcessor
import com.example.evoke.transcription.ProcessStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import com.example.evoke.transcription.PendingProcessingGuard
import kotlinx.coroutines.delay

/** Processes every waiting recording so the pending table is empty before a backup. */
class PendingAudioPreparer(context: Context) {

    private val appContext = context.applicationContext

    data class Progress(val current: Int, val total: Int, val stage: ProcessStage)

    /**
     * Returns how many recordings were handled. Throws on network / API errors,
     * and the caller decides whether to stop. Rows already finished stay finished,
     * and an interrupted row resumes from its saved step next time.
     */
    suspend fun processAll(
        pauseMs: Long = 0,
        onProgress: (Progress) -> Unit = {}
    ): Int =
        PendingProcessingGuard.mutex.withLock {
            val audioStorage = AudioStorage(appContext)
            val db = withContext(Dispatchers.IO) { AppDatabase.getDatabase(appContext) }
            val repository = RecognitionRepository(db, audioStorage)
            val processor = PendingConversationProcessor(repository, audioStorage)

            val total = repository.getPendingConversationCount()
            if (total == 0) return@withLock 0

            var handled = 0
            // The cap protects against new recordings arriving forever.
            while (handled < total + 5) {
                val remaining = repository.getPendingConversationCount()
                if (remaining == 0) break

                // If a recording arrived meanwhile, the total grows with it.
                val shownTotal = maxOf(total, handled + remaining)
                val shown = handled + 1
                onProgress(Progress(shown, shownTotal, ProcessStage.IDLE))

                val result = processor.processOldest { stage ->
                    onProgress(Progress(shown, shownTotal, stage))
                }
                if (result is PendingConversationProcessor.Result.NothingToDo) break
                if (result is PendingConversationProcessor.Result.Completed && pauseMs > 0) {
                    delay(pauseMs)   // let the "done" stage of the loader show
                }
                handled++   // Completed and Discarded both remove the row
            }

            check(repository.getPendingConversationCount() == 0) {
                "Some recordings are still waiting to be saved."
            }
            handled
        }
}