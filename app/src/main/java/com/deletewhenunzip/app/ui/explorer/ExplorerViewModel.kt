package com.deletewhenunzip.app.ui.explorer

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.deletewhenunzip.app.CompressionService
import com.deletewhenunzip.app.ExtractionStatus
import com.deletewhenunzip.app.data.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class SortMode { NAME, SIZE, DATE }
enum class Operation { NONE, COPY, MOVE }
enum class ViewMode { DASHBOARD, BROWSER, CATEGORY }

sealed interface ExplorerUiState {
    data object Loading : ExplorerUiState
    data class Success(
        val viewMode: ViewMode = ViewMode.DASHBOARD,
        val currentPath: File,
        val files: List<FileItem>,
        val storageStats: StorageStats,
        val trackedFiles: TrackedFiles? = null,
        val selectedCategory: FileCategory? = null,
        val searchQuery: String = "",
        val sortMode: SortMode = SortMode.NAME,
        val isGridView: Boolean = false,
        val showHiddenFiles: Boolean = true,
        val selectedFiles: Set<File> = emptySet(),
        val clipboard: List<File> = emptyList(),
        val clipboardOp: Operation = Operation.NONE,
        
        val showCompressDialog: Boolean = false,
        val compressionFiles: List<File> = emptyList(),
        val compressionName: String = "",
        val compressionFormat: String = "zip",
        val compressionDest: File? = null,
        val isPickingCompressDest: Boolean = false
    ) : ExplorerUiState
    data class Error(val message: String) : ExplorerUiState
}

class ExplorerViewModel(application: Application) : AndroidViewModel(application) {
    private val storageProvider = StorageProvider(application)
    private val _uiState = MutableStateFlow<ExplorerUiState>(ExplorerUiState.Loading)
    val uiState: StateFlow<ExplorerUiState> = _uiState.asStateFlow()

    private val rootPath = Environment.getExternalStorageDirectory()
    private var currentFolderFiles = emptyList<FileItem>()
    private var cachedTracked: TrackedFiles? = null
    
    private var scanJob: Job? = null
    private var browserJob: Job? = null
    
    private val _searchQuery = MutableStateFlow("")

    init {
        showUiImmediately()
        refreshDashboard()
        
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            _searchQuery
                .debounce(300)
                .distinctUntilChanged()
                .collectLatest { query ->
                    applyFilters(query)
                }
        }
    }

    private fun showUiImmediately() {
        viewModelScope.launch {
            val stats = withContext(Dispatchers.IO) { storageProvider.getInternalStorageStats() }
            _uiState.update { 
                if (it is ExplorerUiState.Loading) {
                    ExplorerUiState.Success(
                        viewMode = ViewMode.DASHBOARD,
                        currentPath = rootPath,
                        files = emptyList(),
                        storageStats = stats,
                        trackedFiles = cachedTracked
                    )
                } else it
            }
        }
    }

    /**
     * Refreshes storage stats + the tracked-files index.
     * [returnToDashboardView] should only be true when the caller's actual intent is
     * "navigate back to the dashboard screen" (i.e. from navigateBack()). Other callers
     * just want fresh counts in the background -- forcing viewMode unconditionally
     * yanks the user out of whatever Category view they were in as a side effect.
     */
    fun refreshDashboard(returnToDashboardView: Boolean = false) {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val stats = withContext(Dispatchers.IO) { storageProvider.getInternalStorageStats() }
            
            _uiState.update { current ->
                if (current is ExplorerUiState.Success) {
                    current.copy(
                        viewMode = if (returnToDashboardView) ViewMode.DASHBOARD else current.viewMode,
                        storageStats = stats
                    )
                } else {
                    ExplorerUiState.Success(
                        viewMode = ViewMode.DASHBOARD,
                        currentPath = rootPath,
                        files = emptyList(),
                        storageStats = stats,
                        trackedFiles = cachedTracked
                    )
                }
            }

            try {
                // Never compete with an active extraction/compression for disk I/O --
                // wait it out instead of racing it.
                while (ExtractionStatus.isRunning) {
                    delay(1500)
                }
                val tracked = withContext(Dispatchers.IO) { storageProvider.trackAllFiles() }
                cachedTracked = tracked
                
                _uiState.update { current ->
                    if (current is ExplorerUiState.Success &&
                        (current.viewMode == ViewMode.DASHBOARD || returnToDashboardView)) {
                        current.copy(trackedFiles = tracked)
                    } else current
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    fun openBrowser(directory: File = rootPath) {
        browserJob?.cancel()
        browserJob = viewModelScope.launch {
            val stats = withContext(Dispatchers.IO) { storageProvider.getInternalStorageStats() }
            val currentSuccess = _uiState.value as? ExplorerUiState.Success
            val showHidden = currentSuccess?.showHiddenFiles ?: true
            
            try {
                val newList = withContext(Dispatchers.IO) { storageProvider.listFiles(directory, showHidden) }
                currentFolderFiles = newList
                
                _uiState.update { current ->
                    val base = current as? ExplorerUiState.Success ?: ExplorerUiState.Success(
                        currentPath = directory, 
                        files = currentFolderFiles, 
                        storageStats = stats,
                        trackedFiles = cachedTracked
                    )
                    
                    base.copy(
                        viewMode = ViewMode.BROWSER,
                        currentPath = directory,
                        files = currentFolderFiles,
                        storageStats = stats,
                        selectedFiles = if (directory.absolutePath != base.currentPath.absolutePath) emptySet() else base.selectedFiles
                    )
                }
                applyFilters(_searchQuery.value)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.value = ExplorerUiState.Error(e.message ?: "Failed to open folder")
            }
        }
    }

    fun toggleHiddenFiles() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        val newVal = !current.showHiddenFiles
        _uiState.update { 
            if (it is ExplorerUiState.Success) it.copy(showHiddenFiles = newVal) else it
        }
        if (current.viewMode == ViewMode.BROWSER) openBrowser(current.currentPath) else refreshDashboard()
    }

    fun openCategory(category: FileCategory) {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        val tracked = current.trackedFiles ?: return
        currentFolderFiles = tracked.categories[category] ?: emptyList()
        _uiState.update {
            if (it is ExplorerUiState.Success) {
                it.copy(
                    viewMode = ViewMode.CATEGORY,
                    selectedCategory = category,
                    files = currentFolderFiles,
                    selectedFiles = emptySet()
                )
            } else it
        }
        applyFilters(_searchQuery.value)
    }

    fun toggleViewMode() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        _uiState.value = current.copy(isGridView = !current.isGridView)
    }

    fun toggleSelection(file: File) {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        val newSelection = current.selectedFiles.toMutableSet()
        if (newSelection.contains(file)) newSelection.remove(file) else newSelection.add(file)
        _uiState.value = current.copy(selectedFiles = newSelection)
    }

    fun clearSelection() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        _uiState.value = current.copy(selectedFiles = emptySet())
    }

    fun search(query: String) {
        _searchQuery.value = query
        _uiState.update { 
            if (it is ExplorerUiState.Success) it.copy(searchQuery = query) else it 
        }
    }

    fun setSortMode(mode: SortMode) {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        _uiState.value = current.copy(sortMode = mode)
        applyFilters(_searchQuery.value)
    }

    private fun applyFilters(query: String) {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        
        var filtered = if (query.isBlank()) {
            currentFolderFiles
        } else {
            val results = mutableListOf<FileItem>()
            val foundPaths = mutableSetOf<String>()
            
            cachedTracked?.categories?.values?.forEach { list ->
                list.forEach { item ->
                    if (item.file.name.contains(query, ignoreCase = true)) {
                        if (foundPaths.add(item.file.absolutePath)) {
                            results.add(item)
                        }
                    }
                }
            }
            results
        }

        filtered = when (current.sortMode) {
            SortMode.NAME -> filtered.sortedWith(compareByDescending<FileItem> { it.isDirectory }.thenBy { it.file.name.lowercase() })
            SortMode.SIZE -> filtered.sortedWith(compareByDescending<FileItem> { it.isDirectory }.thenByDescending { it.size })
            SortMode.DATE -> filtered.sortedWith(compareByDescending<FileItem> { it.isDirectory }.thenByDescending { it.lastModified })
        }
        _uiState.update { 
            if (it is ExplorerUiState.Success) it.copy(files = filtered, searchQuery = query) else it 
        }
    }

    fun copySelected() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        _uiState.value = current.copy(clipboard = current.selectedFiles.toList(), clipboardOp = Operation.COPY, selectedFiles = emptySet())
    }

    fun moveSelected() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        _uiState.value = current.copy(clipboard = current.selectedFiles.toList(), clipboardOp = Operation.MOVE, selectedFiles = emptySet())
    }

    fun openCompressDialog() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        val selected = current.selectedFiles.toList()
        if (selected.isEmpty()) return
        
        val defaultName = if (selected.size == 1) selected[0].nameWithoutExtension else "Archive"
        _uiState.update {
            if (it is ExplorerUiState.Success) {
                it.copy(
                    showCompressDialog = true,
                    compressionFiles = selected,
                    compressionName = defaultName,
                    compressionFormat = "zip",
                    compressionDest = it.currentPath,
                    isPickingCompressDest = false
                )
            } else it
        }
    }

    fun updateCompressOptions(name: String, format: String) {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        _uiState.value = current.copy(compressionName = name, compressionFormat = format)
    }

    fun startPickingCompressDest() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        _uiState.value = current.copy(showCompressDialog = false, isPickingCompressDest = true)
    }

    fun setCompressDest() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        _uiState.value = current.copy(
            compressionDest = current.currentPath,
            isPickingCompressDest = false,
            showCompressDialog = true
        )
    }

    fun cancelCompressDialog() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        _uiState.value = current.copy(showCompressDialog = false, isPickingCompressDest = false)
    }

    fun finalizeCompression() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        if (ExtractionStatus.isRunning) {
            Toast.makeText(getApplication(), "Wait for current task to finish", Toast.LENGTH_SHORT).show()
            return
        }

        val destDir = current.compressionDest ?: current.currentPath
        val fileName = "${current.compressionName}.${current.compressionFormat}"
        val outputFile = File(destDir, fileName)
        
        CompressionService.start(
            context = getApplication(),
            files = current.compressionFiles,
            outputPath = outputFile.absolutePath,
            format = current.compressionFormat
        )
        
        _uiState.value = current.copy(showCompressDialog = false, isPickingCompressDest = false, selectedFiles = emptySet())
    }

    private fun refreshStatsOnly() {
        viewModelScope.launch {
            val stats = withContext(Dispatchers.IO) { storageProvider.getInternalStorageStats() }
            _uiState.update { if (it is ExplorerUiState.Success) it.copy(storageStats = stats) else it }
        }
    }

    private fun addToTrackedIndex(item: FileItem) {
        val cats = storageProvider.categoriesFor(item)
        if (cats.isEmpty()) return
        cachedTracked = cachedTracked?.let { tracked ->
            val updated = tracked.categories.toMutableMap()
            cats.forEach { cat ->
                val list = (updated[cat] ?: emptyList()).toMutableList()
                list.removeAll { it.file.absolutePath == item.file.absolutePath }
                list.add(0, item)
                updated[cat] = list
            }
            TrackedFiles(updated)
        }
    }

    private fun removeFromTrackedIndex(file: File) {
        cachedTracked = cachedTracked?.let { tracked ->
            TrackedFiles(tracked.categories.mapValues { (_, list) ->
                list.filter { it.file.absolutePath != file.absolutePath }
            })
        }
    }

    private fun syncTrackedIndexToState() {
        _uiState.update { if (it is ExplorerUiState.Success) it.copy(trackedFiles = cachedTracked) else it }
    }

    fun paste() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        if (current.clipboard.isEmpty()) return
        val destDir = current.currentPath
        val isMove = current.clipboardOp == Operation.MOVE
        viewModelScope.launch(Dispatchers.IO) {
            val newItems = mutableListOf<FileItem>()
            current.clipboard.forEach { file ->
                val dest = File(destDir, file.name)
                val ok = try {
                    if (!isMove) { storageProvider.copyFile(file, dest); true }
                    else storageProvider.moveFile(file, dest)
                } catch (e: Exception) { false }
                if (ok && dest.exists()) {
                    newItems.add(FileItem(dest, dest.isDirectory, if (dest.isFile) dest.length() else 0L, dest.lastModified()))
                }
            }
            withContext(Dispatchers.Main) {
                newItems.forEach { item ->
                    addToTrackedIndex(item)
                    currentFolderFiles = currentFolderFiles.filter { it.file.absolutePath != item.file.absolutePath } + item
                }
                if (isMove) {
                    current.clipboard.forEach { removeFromTrackedIndex(it) }
                }
                _uiState.update {
                    if (it !is ExplorerUiState.Success) return@update it
                    it.copy(
                        files = if (it.viewMode == ViewMode.BROWSER) currentFolderFiles else it.files,
                        trackedFiles = cachedTracked,
                        clipboard = if (isMove) emptyList() else it.clipboard,
                        clipboardOp = if (isMove) Operation.NONE else it.clipboardOp
                    )
                }
                applyFilters(_searchQuery.value)
                refreshStatsOnly()
            }
        }
    }

    fun createFolder(name: String) {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val newDir = File(current.currentPath, name)
            val created = newDir.mkdir()
            withContext(Dispatchers.Main) {
                if (created) {
                    val item = FileItem(newDir, true, 0L, newDir.lastModified())
                    currentFolderFiles = currentFolderFiles + item
                    _uiState.update { if (it is ExplorerUiState.Success) it.copy(files = currentFolderFiles) else it }
                    applyFilters(_searchQuery.value)
                }
            }
        }
    }

    fun deleteSelected() {
        val current = _uiState.value as? ExplorerUiState.Success ?: return
        val toDelete = current.selectedFiles.toSet()
        
        val updatedFiles = current.files.filter { it.file !in toDelete }
        _uiState.value = current.copy(files = updatedFiles, selectedFiles = emptySet())
        
        currentFolderFiles = currentFolderFiles.filter { it.file !in toDelete }
        toDelete.forEach { removeFromTrackedIndex(it) }
        syncTrackedIndexToState()
        refreshStatsOnly()

        viewModelScope.launch(Dispatchers.IO) {
            toDelete.forEach { file -> if (file.isDirectory) file.deleteRecursively() else file.delete() }
        }
    }

    fun renameFile(file: File, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val dest = File(file.parentFile, newName)
            val ok = file.renameTo(dest)
            withContext(Dispatchers.Main) {
                if (ok) {
                    currentFolderFiles = currentFolderFiles.filter { it.file.absolutePath != file.absolutePath } +
                        FileItem(dest, dest.isDirectory, if (dest.isFile) dest.length() else 0L, dest.lastModified())
                    removeFromTrackedIndex(file)
                    if (dest.isFile) {
                        addToTrackedIndex(FileItem(dest, false, dest.length(), dest.lastModified()))
                    }
                    _uiState.update { if (it is ExplorerUiState.Success) it.copy(files = currentFolderFiles, trackedFiles = cachedTracked) else it }
                    applyFilters(_searchQuery.value)
                }
            }
        }
    }

    fun openFile(context: Context, file: File) {
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, storageProvider.getMimeType(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Open with"))
        } catch (e: Exception) {
            Toast.makeText(context, "No app found to open this file", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * IRONCLAD BACK NAVIGATION:
     * Uses canonical paths to detect storage root.
     */
    fun navigateBack(): Boolean {
        val current = _uiState.value as? ExplorerUiState.Success ?: return false
        
        if (current.isPickingCompressDest) {
            cancelCompressDialog()
            return true
        }

        return when (current.viewMode) {
            ViewMode.DASHBOARD -> false
            ViewMode.CATEGORY -> { refreshDashboard(returnToDashboardView = true); true }
            ViewMode.BROWSER -> {
                try {
                    val currentCanonical = current.currentPath.canonicalPath.trimEnd('/')
                    val rootCanonical = rootPath.canonicalPath.trimEnd('/')
                    val isAtRoot = currentCanonical == rootCanonical
                    val parent = current.currentPath.parentFile
                    
                    if (isAtRoot || parent == null) { 
                        refreshDashboard(returnToDashboardView = true)
                        true 
                    } else { 
                        openBrowser(parent)
                        true 
                    }
                } catch (e: Exception) {
                    refreshDashboard(returnToDashboardView = true)
                    true
                }
            }
        }
    }
}
