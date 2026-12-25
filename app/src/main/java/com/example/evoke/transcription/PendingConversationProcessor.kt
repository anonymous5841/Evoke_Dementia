package com.example.evoke.transcription

import com.example.evoke.database.PendingConversationStatus
import com.example.evoke.database.repository.RecognitionRepository
import com.example.evoke.storage.AudioStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Where one pending conversation currently is. The Memories screen uses this to drive the
 * animation, but anything else (a background worker, a debug screen...) can ignore it.
 *
 *  IDLE       nothing is running
 *  WORKING    audio -> transcription -> saved to DB (audio deleted); summary being fetched
 *  FINISHING  transcript saved AND summary received; writing the summary + removing the pending row
 *  DONE       the whole run finished successfully
 */
enum class ProcessStage { IDLE, WORKING, FINISHING, DONE }

/**
 * Reusable "process the oldest pending conversation" pipeline.
 *
 *  1. read the audio file at pending.audioPath
 *  2. Groq: audio -> English transcript
 *  3. IN PARALLEL
 *       a) DB (one transaction): transcript -> conversations.summary, status -> WAITING_SUMMARY,
 *          audio file deleted, audioPath -> NULL            (RecognitionRepository.saveTranscription)
 *       b) Groq: transcript -> summary
 *  4. when both are finished, DB (one transaction): summary overwrites conversations.summary and the
 *     pending_conversations row is deleted                  (RecognitionRepository.completeConversation)
 *
 * Every DB step is its own transaction, so cancelling at any moment is safe:
 *  - cancelled before 3a commits   -> row still WAITING_TRANSCRIPTION, audio still there
 *  - cancelled after 3a, before 4  -> row is WAITING_SUMMARY, the transcript sits in conversations.summary;
 *                                     the next run SKIPS the transcription and only does the summary
 *
 * Throws on network / Groq / DB errors (the caller decides what to show).
 * Always works on the OLDEST pending row, because the repository enforces that order.
 */
class PendingConversationProcessor(
    private val recognitionRepository: RecognitionRepository,
    private val audioStorage: AudioStorage,
) {

    sealed class Result {
        /** The queue was empty. */
        object NothingToDo : Result()

        /** Transcript + summary saved and the pending row removed. */
        data class Completed(val conversationId: Long) : Result()

        /** The row could not be processed (audio missing, nobody spoke) and was dropped from the queue. */
        data class Discarded(val reason: String) : Result()
    }

    suspend fun processOldest(onStage: (ProcessStage) -> Unit = {}): Result {
        val pending = recognitionRepository.getOldestPending() ?: return Result.NothingToDo
        onStage(ProcessStage.WORKING)

        // ── Step 1 + 2: get the English transcript ────────────────────────────────────────────
        val transcript: String
        val needsTranscriptSave: Boolean

        if (pending.status == PendingConversationStatus.WAITING_TRANSCRIPTION) {
            val audioPath = pending.audioPath
            val audio = audioPath?.let {
                withContext(Dispatchers.IO) { audioStorage.loadAudio(it)?.readBytes() }
            }
            if (audio == null) {
                recognitionRepository.discardPending(pending.pendingId)
                return Result.Discarded("Audio file is missing")
            }

            // segments are not stored in the database; audio longer than 10 min is simply cut at the limit
            transcript = GroqClient.transcribeToEnglish(filteredAudio = audio, segments = emptyList()).english
            if (transcript.isBlank()) {
                recognitionRepository.discardPending(pending.pendingId)
                return Result.Discarded("No words were recognised")
            }
            needsTranscriptSave = true
        } else {
            // Resuming an interrupted run: the transcript was already saved in conversations.summary.
            transcript = recognitionRepository.getConversation(pending.conversationId)?.summary.orEmpty()
            if (transcript.isBlank()) {
                recognitionRepository.discardPending(pending.pendingId)
                return Result.Discarded("Saved transcript is empty")
            }
            needsTranscriptSave = false
        }

        // ── Step 3: save the transcript (DB) while the summary is fetched (API) ───────────────
        val summary = coroutineScope {
            val save = async {
                if (needsTranscriptSave) {
                    recognitionRepository.saveTranscription(
                        pendingId = pending.pendingId,
                        conversationId = pending.conversationId,
                        transcription = transcript,
                    )
                }
            }
            val summarise = async { GroqClient.summarize(transcript) }
            save.await()
            summarise.await()        // if either fails the other is cancelled
        }

        // ── Step 4: summary replaces the transcript, pending row removed ──────────────────────
        onStage(ProcessStage.FINISHING)
        recognitionRepository.completeConversation(pending.conversationId, summary)
        onStage(ProcessStage.DONE)
        return Result.Completed(pending.conversationId)
    }
}