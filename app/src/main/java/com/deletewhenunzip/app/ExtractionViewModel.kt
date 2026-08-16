package com.deletewhenunzip.app

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Extraction itself lives in [ExtractionService] so it keeps running if the app is
 * backgrounded. This ViewModel is the UI-facing handle.
 */
class ExtractionViewModel(application: Application) : AndroidViewModel(application) {

    val state: StateFlow<ExtractUiState> = ExtractionStatus.state

    // Persistent selection state to survive screen transitions
    private val _sourceUri = MutableStateFlow<Uri?>(null)
    val sourceUri = _sourceUri.asStateFlow()

    private val _sourceName = MutableStateFlow<String?>(null)
    val sourceName = _sourceName.asStateFlow()

    private val _outputUri = MutableStateFlow<Uri?>(null)
    val outputUri = _outputUri.asStateFlow()

    private val _outputName = MutableStateFlow<String?>(null)
    val outputName = _outputName.asStateFlow()
    
    // Track if we are currently in "Pick Output Folder" mode
    private val _isPickingOutput = MutableStateFlow(false)
    val isPickingOutput = _isPickingOutput.asStateFlow()

    fun setSource(uri: Uri, name: String) {
        _sourceUri.value = uri
        _sourceName.value = name
    }

    fun startPickingOutput() {
        _isPickingOutput.value = true
    }

    fun setOutput(uri: Uri, name: String) {
        _outputUri.value = uri
        _outputName.value = name
        _isPickingOutput.value = false
    }

    fun start(password: String) {
        val s = _sourceUri.value ?: return
        val o = _outputUri.value ?: return
        if (ExtractionStatus.isRunning) return
        
        ExtractionService.start(
            context = getApplication(),
            sourceUri = s,
            outputUri = o,
            password = password.ifBlank { null },
        )
    }

    fun cancel() {
        ExtractionStatus.requestCancel()
    }

    fun dismissResult() {
        ExtractionStatus.publish(ExtractUiState.Idle)
    }
}
