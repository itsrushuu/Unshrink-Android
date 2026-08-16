package com.deletewhenunzip.app

import com.deletewhenunzip.app.extract.ExtractProgress
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface ExtractUiState {
    data object Idle : ExtractUiState
    data class Starting(val label: String = "Starting...") : ExtractUiState
    data class Running(
        val progress: ExtractProgress, 
        val bytesPerSecond: Double,
        val label: String = "Extracting",
        val isCompression: Boolean = false
    ) : ExtractUiState
    data class Done(
        val filesProcessed: Int, 
        val message: String = "Success!",
        val isCompression: Boolean = false
    ) : ExtractUiState
    data class Error(val message: String) : ExtractUiState
}

/**
 * Global state for background file operations.
 */
object ExtractionStatus {
    private val _state = MutableStateFlow<ExtractUiState>(ExtractUiState.Idle)
    val state: StateFlow<ExtractUiState> = _state.asStateFlow()

    val cancelRequested = AtomicBoolean(false)

    val isRunning: Boolean get() = _state.value is ExtractUiState.Running || _state.value is ExtractUiState.Starting

    fun beginNewRun(label: String = "Starting...") {
        cancelRequested.set(false)
        _state.value = ExtractUiState.Starting(label)
    }

    fun publish(state: ExtractUiState) {
        _state.value = state
    }

    fun requestCancel() {
        cancelRequested.set(true)
    }
}
