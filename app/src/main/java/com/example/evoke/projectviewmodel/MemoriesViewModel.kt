package com.example.evoke.ui.projectviewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.evoke.database.repository.RecognitionRepository   // adjust to your package
import com.example.evoke.ui.MEMORY_SHELF_SIZE
import com.example.evoke.ui.MemoriesUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Backs the "Waiting Conversations" screen.
 *
 * - [state].pendingCount is the real size of the pending table (not capped; the screen caps the jars).
 * - [clearShelf] removes pending conversations ONE AT A TIME, oldest first. For each one it deletes
 *   the audio file stored at PendingConversation.audioPath and the pending row, then waits for the
 *   screen to finish the lid / fireflies / book animation before touching the next one.
 */
class MemoriesViewModel(
    private val repository: RecognitionRepository,
) : ViewModel() {

    private val count = MutableStateFlow(0)
    private val saving = MutableStateFlow(false)

    val state: StateFlow<MemoriesUiState> =
        combine(count, saving) { c, s -> MemoriesUiState(pendingCount = c, isSaving = s) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MemoriesUiState())

    /** Fires each time the screen reports a finished release animation. Conflated: never blocks the UI. */
    private val releaseDone = Channel<Unit>(Channel.CONFLATED)

    init {
        refresh()
    }

    /** Re-reads the pending table size. Call again if a recording is queued while this screen is open. */
    fun refresh() {
        if (saving.value) return
        viewModelScope.launch { count.value = repository.getPendingConversationCount() }
    }

    /** Called by the screen when a jar has finished emptying and the book has reopened. */
    fun onReleaseFinished() {
        releaseDone.trySend(Unit)
    }

    fun clearShelf() {
        if (saving.value) return
        saving.value = true
        viewModelScope.launch {
            try {
                while (true) {
                    val oldest = repository.getOldestPending() ?: break
                    val before = repository.getPendingConversationCount()

                    releaseDone.tryReceive()                       // drop any stale signal
                    repository.discardPending(oldest.pendingId)    // deletes the row, then the audio file

                    val after = repository.getPendingConversationCount()
                    if (after >= before) break                     // nothing was removed: avoid looping forever
                    count.value = after

                    // The jars only change while the pending count is within the shelf size.
                    val jarsChanged = minOf(before, MEMORY_SHELF_SIZE) != minOf(after, MEMORY_SHELF_SIZE)
                    if (jarsChanged) {
                        withTimeoutOrNull(RELEASE_TIMEOUT_MS) { releaseDone.receive() }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Leave whatever is left on the shelf; the button becomes available again.
            } finally {
                count.value = runCatching { repository.getPendingConversationCount() }.getOrDefault(count.value)
                saving.value = false
            }
        }
    }

    private companion object {
        const val RELEASE_TIMEOUT_MS = 12_000L   // safety net if the screen is not visible
    }
}