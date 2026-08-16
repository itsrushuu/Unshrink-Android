package com.deletewhenunzip.app.ui.browser

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.deletewhenunzip.app.extract.ArchiveEntryInfo
import com.deletewhenunzip.app.extract.ArchiveInspector
import com.deletewhenunzip.app.extract.IntegrityReport
import com.deletewhenunzip.app.extract.ZipRepair
import com.deletewhenunzip.app.extract.ZipRepairResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

sealed class BrowserUiState {
    data object Loading : BrowserUiState()
    data object PasswordRequired : BrowserUiState()
    data class Error(val message: String) : BrowserUiState()
    data class Content(
        val archiveName: String,
        val currentPath: String, // "" = root
        val folders: List<String>, // immediate child folder names at currentPath
        val files: List<ArchiveEntryInfo>, // immediate child files at currentPath
    ) : BrowserUiState()
}

sealed class IntegrityUiState {
    data object Idle : IntegrityUiState()
    data class Running(val checked: Int, val total: Int, val currentName: String) : IntegrityUiState()
    data class Done(val report: IntegrityReport) : IntegrityUiState()
    data object Repairing : IntegrityUiState()
    data class RepairDone(val result: ZipRepairResult) : IntegrityUiState()
}

sealed class BrowserEvent {
    data class ExtractSuccess(val fileName: String, val destPath: String) : BrowserEvent()
    data class ExtractFailure(val fileName: String) : BrowserEvent()
}

class ArchiveBrowserViewModel(application: Application) : AndroidViewModel(application) {

    private val inspector = ArchiveInspector(application)

    private var sourceUri: Uri? = null
    private var archiveFormat: String = ""
    private var allEntries: List<ArchiveEntryInfo> = emptyList()
    private var currentPassword: String? = null

    private val _state = MutableStateFlow<BrowserUiState>(BrowserUiState.Loading)
    val state: StateFlow<BrowserUiState> = _state.asStateFlow()

    private val _integrityState = MutableStateFlow<IntegrityUiState>(IntegrityUiState.Idle)
    val integrityState: StateFlow<IntegrityUiState> = _integrityState.asStateFlow()

    private val _events = MutableStateFlow<BrowserEvent?>(null)
    val events: StateFlow<BrowserEvent?> = _events.asStateFlow()

    private val cancelRequested = AtomicBoolean(false)
    private var integrityJob: Job? = null

    override fun onCleared() {
        super.onCleared()
        inspector.close()
    }

    fun open(uri: Uri, displayName: String, password: String? = null) {
        sourceUri = uri
        archiveFormat = displayName.substringAfterLast('.', "").lowercase()
        currentPassword = password
        _state.value = BrowserUiState.Loading
        _integrityState.value = IntegrityUiState.Idle

        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { inspector.listEntries(uri, password) }
            when (result) {
                is com.deletewhenunzip.app.extract.InspectResult.Success -> {
                    allEntries = result.entries
                    showFolder("", displayName)
                }
                is com.deletewhenunzip.app.extract.InspectResult.PasswordRequired ->
                    _state.value = BrowserUiState.PasswordRequired
                is com.deletewhenunzip.app.extract.InspectResult.Failure ->
                    _state.value = BrowserUiState.Error(result.message)
            }
        }
    }

    fun retryWithPassword(password: String) {
        val uri = sourceUri ?: return
        val name = (_state.value as? BrowserUiState.Content)?.archiveName
            ?: "Archive"
        open(uri, name, password)
    }

    fun navigateInto(folderName: String) {
        val current = (_state.value as? BrowserUiState.Content) ?: return
        val newPath = if (current.currentPath.isEmpty()) folderName else "${current.currentPath}/$folderName"
        showFolder(newPath, current.archiveName)
    }

    fun navigateTo(path: String) {
        val current = (_state.value as? BrowserUiState.Content) ?: return
        showFolder(path, current.archiveName)
    }

    /** True if we were already at the root (caller should close the browser). */
    fun navigateUp(): Boolean {
        val current = (_state.value as? BrowserUiState.Content) ?: return true
        if (current.currentPath.isEmpty()) return true
        val parent = current.currentPath.substringBeforeLast('/', "")
        showFolder(parent, current.archiveName)
        return false
    }

    private fun showFolder(path: String, archiveName: String) {
        val prefix = if (path.isEmpty()) "" else "$path/"
        val childFolders = linkedSetOf<String>()
        val childFiles = mutableListOf<ArchiveEntryInfo>()

        for (entry in allEntries) {
            val p = entry.path.trim('/')
            if (!p.startsWith(prefix) || p == path) continue
            val remainder = p.removePrefix(prefix)
            if (remainder.isEmpty()) continue
            val slashIdx = remainder.indexOf('/')
            if (slashIdx == -1) {
                if (!entry.isDirectory) childFiles.add(entry)
                else childFolders.add(remainder)
            } else {
                childFolders.add(remainder.substring(0, slashIdx))
            }
        }

        _state.value = BrowserUiState.Content(
            archiveName = archiveName,
            currentPath = path,
            folders = childFolders.sorted(),
            files = childFiles.sortedBy { it.path.substringAfterLast('/') },
        )
    }

    fun extractEntry(entry: ArchiveEntryInfo, outputDir: File) {
        val uri = sourceUri ?: return
        viewModelScope.launch {
            val destFile = File(outputDir, entry.path.substringAfterLast('/'))
            val success = withContext(Dispatchers.IO) {
                try {
                    inspector.extractSingleEntry(uri, entry.path, destFile, currentPassword)
                } catch (e: Exception) {
                    false
                }
            }
            _events.value = if (success) {
                BrowserEvent.ExtractSuccess(destFile.name, destFile.path)
            } else {
                BrowserEvent.ExtractFailure(destFile.name)
            }
        }
    }

    fun consumeEvent() {
        _events.value = null
    }

    fun startIntegrityCheck() {
        val uri = sourceUri ?: return
        cancelRequested.set(false)
        _integrityState.value = IntegrityUiState.Running(0, 0, "Starting…")
        integrityJob = viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                inspector.checkIntegrity(
                    uri,
                    currentPassword,
                    isCancelled = { cancelRequested.get() },
                    onProgress = { checked, total, name ->
                        _integrityState.update { IntegrityUiState.Running(checked, total, name) }
                    },
                )
            }
            _integrityState.value = IntegrityUiState.Done(report)
        }
    }

    fun cancelIntegrityCheck() {
        cancelRequested.set(true)
    }

    fun dismissIntegrity() {
        integrityJob?.cancel()
        _integrityState.value = IntegrityUiState.Idle
    }

    fun canRepair(): Boolean = ZipRepair.canAttempt(archiveFormat)

    fun attemptRepair(outputDir: File) {
        val uri = sourceUri ?: return
        val current = (_state.value as? BrowserUiState.Content) ?: return
        _integrityState.value = IntegrityUiState.Repairing
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val sourceFile = if (uri.scheme == "file") File(uri.path ?: "") else null
                if (sourceFile == null || !sourceFile.exists()) {
                    ZipRepairResult(emptyList(), emptyList(), null)
                } else {
                    val repairedFile = File(outputDir, "repaired_${current.archiveName}")
                    ZipRepair.repair(sourceFile, repairedFile)
                }
            }
            _integrityState.value = IntegrityUiState.RepairDone(result)
        }
    }
}
