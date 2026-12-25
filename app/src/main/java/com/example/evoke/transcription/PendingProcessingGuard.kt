package com.example.evoke.transcription

import kotlinx.coroutines.sync.Mutex

/** Only one thing may process pending conversations at a time. */
object PendingProcessingGuard {
    val mutex = Mutex()
}