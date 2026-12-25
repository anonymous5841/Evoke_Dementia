package com.example.evoke.ui.projectviewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.evoke.database.repository.RecognitionRepository
import com.example.evoke.transcription.PendingConversationProcessor
import com.example.evoke.transcription.ProcessStage
import com.example.evoke.ui.MEMORY_SHELF_SIZE
import com.example.evoke.ui.MemoriesUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MemoriesViewModel(
    private val repository: RecognitionRepository,
    private val processor: PendingConversationProcessor,
) : ViewModel() {

    private val _state = MutableStateFlow(MemoriesUiState())
    val state: StateFlow<MemoriesUiState> = _state.asStateFlow()

    private var job: Job? = null

    // Completed by the screen when the book has re-opened (the animation of one jar is over).
    private var animationDone: CompletableDeferred<Unit>? = null

    init { refresh() }

    /** Re-reads the number of waiting conversations from the database. */
    fun refresh() {
        viewModelScope.launch {
            val count = repository.getPendingConversationCount().coerceIn(0, MEMORY_SHELF_SIZE)
            _state.update { it.copy(pendingCount = count) }
            if (_state.value.autoSave && job?.isActive != true && count > 0) start(all = true)
        }
    }

    /** Button: process ONE conversation (the oldest). */
    fun clearShelf() = start(all = false)

    /** Button while it shows "Stop": cancel; the open DB transaction (if any) rolls back. */
    fun stop() {
        _state.update { it.copy(autoSave = false) }
        job?.cancel()
    }

    /** Tick box: process every waiting conversation, one after the other. */
    fun setAutoSave(enabled: Boolean) {
        _state.update { it.copy(autoSave = enabled) }
        if (enabled) start(all = true)
    }

    /** Called when internet comes back, so a ticked box continues after a connection error. */
    fun resumeAutoIfNeeded() {
        if (_state.value.autoSave && job?.isActive != true && _state.value.pendingCount > 0) start(all = true)
    }

    /** Screen -> "the jar animation (lid, fireflies, book close + reopen) has finished". */
    fun onReleaseFinished() {
        animationDone?.complete(Unit)
    }

    private fun start(all: Boolean) {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            if (!com.example.evoke.transcription.PendingProcessingGuard.mutex.tryLock()) {
                _state.update { it.copy(error = "Recordings are being saved for a backup. Please try again in a moment.") }
                return@launch
            }
            try {
                do {
                    _state.update { it.copy(isSaving = true, stage = ProcessStage.WORKING, error = null) }

                    val wait = CompletableDeferred<Unit>()
                    animationDone = wait

                    val result = processor.processOldest { stage ->
                        // DONE is published below together with the new count
                        if (stage != ProcessStage.DONE) _state.update { it.copy(stage = stage) }
                    }
                    val count = repository.getPendingConversationCount().coerceIn(0, MEMORY_SHELF_SIZE)

                    when (result) {
                        is PendingConversationProcessor.Result.Completed -> {
                            _state.update { it.copy(pendingCount = count, stage = ProcessStage.DONE) }
                            // keep isSaving = true until the book has re-opened (timeout in case the screen is paused)
                            withTimeoutOrNull(10_000) { wait.await() }
                        }
                        is PendingConversationProcessor.Result.Discarded -> {
                            _state.update { it.copy(pendingCount = count, stage = ProcessStage.IDLE, error = result.reason) }
                        }
                        PendingConversationProcessor.Result.NothingToDo -> {
                            _state.update { it.copy(pendingCount = count, stage = ProcessStage.IDLE) }
                            break
                        }
                    }
                } while (all && _state.value.pendingCount > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.javaClass.simpleName) }
            } finally {
                animationDone = null
                _state.update { it.copy(isSaving = false, stage = ProcessStage.IDLE) }
                // re-sync the count (e.g. after a Stop)
                withContext(NonCancellable) {
                    runCatching {
                        val count = repository.getPendingConversationCount().coerceIn(0, MEMORY_SHELF_SIZE)
                        _state.update { it.copy(pendingCount = count) }
                    }
                }
                com.example.evoke.transcription.PendingProcessingGuard.mutex.unlock()
            }
        }
    }
}