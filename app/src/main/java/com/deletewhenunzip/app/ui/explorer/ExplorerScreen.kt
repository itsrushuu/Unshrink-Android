package com.deletewhenunzip.app.ui.explorer

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.deletewhenunzip.app.ExtractUiState
import com.deletewhenunzip.app.ExtractionViewModel
import com.deletewhenunzip.app.data.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerScreen(
    viewModel: ExplorerViewModel,
    extractionViewModel: ExtractionViewModel,
    onFileClick: (File) -> Unit,
    onActiveExtractionClick: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val state by viewModel.uiState.collectAsState()
    val extractionState by extractionViewModel.state.collectAsState()
    
    var isSearching by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }

    val successState = state as? ExplorerUiState.Success
    val isSelectionMode = successState?.selectedFiles?.isNotEmpty() == true
    val hasClipboard = successState?.clipboard?.isNotEmpty() == true

    // FIXED BACK NAVIGATION
    BackHandler(enabled = isSearching || isSelectionMode || (successState != null && successState.viewMode != ViewMode.DASHBOARD)) {
        if (isSearching) {
            isSearching = false
            viewModel.search("")
        } else if (isSelectionMode) {
            viewModel.clearSelection()
        } else {
            viewModel.navigateBack()
        }
    }

    Scaffold(
        topBar = {
            AnimatedContent(
                targetState = if (isSelectionMode) 1 else if (isSearching) 2 else 0, 
                label = "top_bar",
                transitionSpec = { fadeIn() togetherWith fadeOut() }
            ) { targetBar ->
                when (targetBar) {
                    1 -> {
                        SelectionTopBar(
                            count = successState?.selectedFiles?.size ?: 0,
                            onClear = { viewModel.clearSelection() },
                            onCopy = { viewModel.copySelected() },
                            onMove = { viewModel.moveSelected() },
                            onCompress = { viewModel.openCompressDialog() },
                            onDelete = { viewModel.deleteSelected() }
                        )
                    }
                    2 -> {
                        SearchBar(
                            query = successState?.searchQuery ?: "",
                            onQueryChange = { q -> viewModel.search(q) },
                            onClose = {
                                isSearching = false
                                viewModel.search("")
                            }
                        )
                    }
                    else -> {
                        DefaultTopBar(
                            state = state,
                            onSearchClick = { isSearching = true },
                            onSortClick = { viewModel.setSortMode(it) },
                            onToggleView = { viewModel.toggleViewMode() },
                            onToggleHidden = { viewModel.toggleHiddenFiles() },
                            onNavigateUp = { viewModel.navigateBack() },
                            onRefresh = { 
                                if (successState?.viewMode == ViewMode.DASHBOARD) viewModel.refreshDashboard()
                                else viewModel.openBrowser(successState?.currentPath ?: File("/"))
                            }
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            val isPickingExtract = extractionViewModel.isPickingOutput.collectAsState().value
            val isPickingCompress = successState?.isPickingCompressDest == true
            
            Column(
                modifier = Modifier.animateContentSize(),
                horizontalAlignment = Alignment.End, 
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if ((isPickingExtract || isPickingCompress) && successState != null && successState.viewMode == ViewMode.BROWSER) {
                    ExtendedFloatingActionButton(
                        onClick = { 
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (isPickingExtract) {
                                extractionViewModel.setOutput(
                                    Uri.fromFile(successState.currentPath), 
                                    successState.currentPath.name.ifBlank { "Internal Storage" }
                                )
                            } else {
                                viewModel.setCompressDest()
                            }
                        },
                        icon = { Icon(Icons.Default.CheckCircle, null) },
                        text = { Text("Select This Folder") },
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                
                if (hasClipboard && successState != null) {
                    ExtendedFloatingActionButton(
                        onClick = { 
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            viewModel.paste() 
                        },
                        icon = { Icon(Icons.Default.ContentPaste, null) },
                        text = { Text("Paste Here (${successState.clipboard.size})") },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                }
                if (!isSelectionMode && successState?.viewMode == ViewMode.BROWSER && !isPickingExtract && !isPickingCompress) {
                    FloatingActionButton(onClick = { showNewFolderDialog = true }) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = "New Folder")
                    }
                }
            }
        },
        bottomBar = {
            AnimatedVisibility(
                visible = extractionState is ExtractUiState.Running || extractionState is ExtractUiState.Starting,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                MiniProgressCard(
                    state = extractionState,
                    onClick = onActiveExtractionClick
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (val s = state) {
                is ExplorerUiState.Loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                is ExplorerUiState.Success -> {
                    when (s.viewMode) {
                        ViewMode.DASHBOARD -> DashboardContent(
                            stats = s.storageStats,
                            tracked = s.trackedFiles,
                            onCategoryClick = { 
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.openCategory(it) 
                            },
                            onInternalStorageClick = { 
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.openBrowser() 
                            }
                        )
                        else -> FileBrowserContent(
                            viewMode = s.viewMode,
                            category = s.selectedCategory,
                            stats = s.storageStats,
                            files = s.files,
                            selectedFiles = s.selectedFiles,
                            isGridView = s.isGridView,
                            onFolderClick = { viewModel.openBrowser(it) },
                            onFileClick = { file ->
                                if (isSelectionMode) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleSelection(file)
                                } else {
                                    if (ArchiveFormats.isArchive(file.name)) {
                                        onFileClick(file)
                                    } else if (file.isFile) {
                                        viewModel.openFile(context, file)
                                    } else {
                                        viewModel.openBrowser(file)
                                    }
                                }
                            },
                            onLongClick = { 
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                viewModel.toggleSelection(it) 
                            },
                            onRename = { file, name -> viewModel.renameFile(file, name) }
                        )
                    }
                }
                is ExplorerUiState.Error -> {
                    Text(
                        text = s.message,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.align(Alignment.Center).padding(16.dp)
                    )
                }
            }
        }
    }

    if (showNewFolderDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("New Folder") },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("Folder Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = folderName.isNotBlank(),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        viewModel.createFolder(folderName)
                        showNewFolderDialog = false
                    }
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (successState?.showCompressDialog == true) {
        CompressDialog(
            name = successState.compressionName,
            format = successState.compressionFormat,
            destination = successState.compressionDest?.name?.ifBlank { "Internal Storage" } ?: "Current Folder",
            onNameChange = { viewModel.updateCompressOptions(it, successState.compressionFormat) },
            onFormatChange = { viewModel.updateCompressOptions(successState.compressionName, it) },
            onPickDest = { viewModel.startPickingCompressDest() },
            onConfirm = { 
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                viewModel.finalizeCompression() 
            },
            onDismiss = { viewModel.cancelCompressDialog() }
        )
    }
}

@Composable
private fun SearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Surface(
        modifier = Modifier.fillMaxWidth().height(64.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search files...") },
                modifier = Modifier.weight(1f).focusRequester(focusRequester),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() })
            )
            
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Default.Clear, contentDescription = "Clear")
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileBrowserContent(
    viewMode: ViewMode,
    category: FileCategory?,
    stats: StorageStats,
    files: List<FileItem>,
    selectedFiles: Set<File>,
    isGridView: Boolean,
    onFolderClick: (File) -> Unit,
    onFileClick: (File) -> Unit,
    onLongClick: (File) -> Unit,
    onRename: (File, String) -> Unit
) {
    if (isGridView) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(100.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(files, key = { it.file.absolutePath }) { item ->
                Box(modifier = Modifier.animateItem()) {
                    FileGridItem(
                        item = item,
                        isSelected = selectedFiles.contains(item.file),
                        onClick = { onFileClick(item.file) },
                        onLongClick = { onLongClick(item.file) }
                    )
                }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (viewMode == ViewMode.BROWSER && category == null) {
                item {
                    StorageDashboard(stats, onClick = {})
                    Spacer(modifier = Modifier.height(24.dp))
                    Text(
                        "Files & Folders",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            if (files.isEmpty()) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("No files found", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                items(files, key = { it.file.absolutePath }) { item ->
                    Box(modifier = Modifier.animateItem()) {
                        FileRow(
                            item = item,
                            isSelected = selectedFiles.contains(item.file),
                            onClick = { onFileClick(item.file) },
                            onLongClick = { onLongClick(item.file) },
                            onRename = { onRename(item.file, it) }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompressDialog(
    name: String,
    format: String,
    destination: String,
    onNameChange: (String) -> Unit,
    onFormatChange: (String) -> Unit,
    onPickDest: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Compress To...", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = onNameChange,
                    label = { Text("Archive Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium
                )
                
                Column {
                    Text("Format", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("zip", "7z", "tar").forEach { fmt ->
                            FilterChip(
                                selected = format == fmt,
                                onClick = { onFormatChange(fmt) },
                                label = { Text(fmt.uppercase()) }
                            )
                        }
                    }
                }
                
                Column {
                    Text("Destination", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        onClick = onPickDest,
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(destination, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.weight(1f))
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = name.isNotBlank()) {
                Text("Start Compression")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun DashboardContent(
    stats: StorageStats,
    tracked: TrackedFiles?,
    onCategoryClick: (FileCategory) -> Unit,
    onInternalStorageClick: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Text("Storage", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(12.dp))
            StorageDashboard(stats, onClick = onInternalStorageClick)
        }

        item {
            Text("Categories", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(12.dp))
            val categories = listOf(
                Triple(FileCategory.IMAGES, Icons.Default.Image, "Images"),
                Triple(FileCategory.VIDEOS, Icons.Default.Movie, "Videos"),
                Triple(FileCategory.APK, Icons.Default.Android, "APKs"),
                Triple(FileCategory.ARCHIVES, Icons.Default.Inventory, "Archives"),
                Triple(FileCategory.DOCUMENTS, Icons.AutoMirrored.Filled.InsertDriveFile, "Docs"),
                Triple(FileCategory.LARGE, Icons.Default.Scale, "Big Files"),
                Triple(FileCategory.RECENT, Icons.Default.History, "Recent"),
                Triple(FileCategory.OTHERS, Icons.Default.Extension, "Others")
            )
            
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                categories.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        pair.forEach { (cat, icon, label) ->
                            CategoryCard(
                                modifier = Modifier.weight(1f),
                                icon = icon,
                                label = label,
                                count = tracked?.categories?.get(cat)?.size ?: 0,
                                onClick = { onCategoryClick(cat) }
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryCard(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    count: Int,
    onClick: () -> Unit
) {
    ElevatedCard(
        onClick = onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.large
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("$count files", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionTopBar(
    count: Int,
    onClear: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onCompress: () -> Unit,
    onDelete: () -> Unit
) {
    TopAppBar(
        title = { Text("$count selected") },
        navigationIcon = {
            IconButton(onClick = onClear) {
                Icon(Icons.Default.Close, "Clear selection")
            }
        },
        actions = {
            IconButton(onClick = onCopy) { Icon(Icons.Default.ContentCopy, "Copy") }
            IconButton(onClick = onMove) { Icon(Icons.AutoMirrored.Filled.DriveFileMove, "Move") }
            IconButton(onClick = onCompress) { Icon(Icons.Default.Inventory, "Compress") }
            IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Delete", tint = MaterialTheme.colorScheme.error) }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp)
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DefaultTopBar(
    state: ExplorerUiState,
    onSearchClick: () -> Unit,
    onSortClick: (SortMode) -> Unit,
    onToggleView: () -> Unit,
    onToggleHidden: () -> Unit,
    onNavigateUp: () -> Unit,
    onRefresh: () -> Unit
) {
    var showSortMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    val s = state as? ExplorerUiState.Success

    CenterAlignedTopAppBar(
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = when (s?.viewMode) {
                        ViewMode.DASHBOARD -> "File Manager"
                        ViewMode.CATEGORY -> s.selectedCategory?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "Category"
                        else -> "File Explorer"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (s != null && s.viewMode == ViewMode.BROWSER) {
                    Text(
                        s.currentPath.name.ifBlank { "Internal Storage" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        navigationIcon = {
            if (s != null && s.viewMode != ViewMode.DASHBOARD) {
                IconButton(onClick = onNavigateUp) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            }
        },
        actions = {
            if (s != null && s.viewMode != ViewMode.DASHBOARD) {
                IconButton(onClick = onSearchClick) {
                    Icon(Icons.Default.Search, contentDescription = "Search")
                }
                IconButton(onClick = onToggleView) {
                    Icon(if (s.isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView, null)
                }
                Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(Icons.Default.Sort, contentDescription = "Sort")
                    }
                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Sort by Name") },
                            onClick = { onSortClick(SortMode.NAME); showSortMenu = false },
                            leadingIcon = { Icon(Icons.Default.SortByAlpha, null) }
                        )
                        DropdownMenuItem(
                            text = { Text("Sort by Size") },
                            onClick = { onSortClick(SortMode.SIZE); showSortMenu = false },
                            leadingIcon = { Icon(Icons.Default.Scale, null) }
                        )
                        DropdownMenuItem(
                            text = { Text("Sort by Date") },
                            onClick = { onSortClick(SortMode.DATE); showSortMenu = false },
                            leadingIcon = { Icon(Icons.Default.Event, null) }
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = { showMoreMenu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More")
                }
                DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (s?.showHiddenFiles == true) "Hide Hidden Files" else "Show Hidden Files") },
                        onClick = { onToggleHidden(); showMoreMenu = false },
                        leadingIcon = { Icon(if (s?.showHiddenFiles == true) Icons.Default.VisibilityOff else Icons.Default.Visibility, null) }
                    )
                    DropdownMenuItem(
                        text = { Text("Refresh") },
                        onClick = { onRefresh(); showMoreMenu = false },
                        leadingIcon = { Icon(Icons.Default.Refresh, null) }
                    )
                }
            }
        }
    )
}

@Composable
private fun StorageDashboard(stats: StorageStats, onClick: () -> Unit) {
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(12.dp))
                Text("Internal Storage", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(16.dp))
            LinearProgressIndicator(
                progress = { stats.usedPercentage },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = if (stats.usedPercentage > 0.9f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.1f),
                strokeCap = StrokeCap.Round
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "${(stats.usedPercentage * 100).toInt()}% used",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "${formatSize(stats.availableBytes)} free of ${formatSize(stats.totalBytes)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridItem(
    item: FileItem,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(contentAlignment = Alignment.Center) {
            val icon = getFileIcon(item)
            val iconColor = getIconColor(item)
            val isMedia = isImage(item.file.name) || isVideo(item.file.name)
            
            Surface(
                modifier = Modifier.size(64.dp),
                shape = RoundedCornerShape(16.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primary else iconColor.copy(alpha = 0.1f)
            ) {
                if (!isSelected && isMedia) {
                    AsyncImage(
                        model = item.file,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = if (isSelected) Icons.Default.Check else icon,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.onPrimary else iconColor,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            item.file.name,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    item: FileItem,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onRename: (String) -> Unit
) {
    var showRenameDialog by remember { mutableStateOf(false) }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else Color.Transparent,
        border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val icon = getFileIcon(item)
            val iconColor = getIconColor(item)
            val isMedia = isImage(item.file.name) || isVideo(item.file.name)

            Box(
                modifier = Modifier.size(48.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primary
                    ) {
                        Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.padding(12.dp))
                    }
                } else {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        shape = MaterialTheme.shapes.medium,
                        color = iconColor.copy(alpha = 0.1f)
                    ) {
                        if (isMedia) {
                            AsyncImage(
                                model = item.file,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    if (!isMedia) {
                        Icon(icon, contentDescription = null, tint = iconColor)
                    }
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.file.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (item.isDirectory) "Folder" else formatSize(item.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(" • ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = formatDate(item.lastModified),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!isSelected) {
                IconButton(onClick = { showRenameDialog = true }) {
                    Icon(Icons.Default.Edit, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
                }
            }

            if (item.isDirectory && !isSelected) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
            }
        }
    }

    if (showRenameDialog) {
        var newName by remember { mutableStateOf(item.file.name) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename File") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = { onRename(newName); showRenameDialog = false }) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun getFileIcon(item: FileItem): ImageVector {
    val name = item.file.name.lowercase()
    return when {
        item.isDirectory -> Icons.Default.Folder
        name.endsWith(".apk") -> Icons.Default.Android
        ArchiveFormats.isArchive(name) -> Icons.Default.Inventory
        isImage(name) -> Icons.Default.Image
        isVideo(name) -> Icons.Default.Movie
        else -> Icons.Default.InsertDriveFile
    }
}

@Composable
private fun getIconColor(item: FileItem): Color {
    return when {
        item.isDirectory -> MaterialTheme.colorScheme.primary
        ArchiveFormats.isArchive(item.file.name) -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
private fun MiniProgressCard(
    state: ExtractUiState,
    onClick: () -> Unit
) {
    val (label, fraction, entryName) = when (state) {
        is ExtractUiState.Running -> Triple(state.label, if (state.progress.sourceTotalBytes > 0) 1f - (state.progress.sourceRemainingBytes.toFloat() / state.progress.sourceTotalBytes.toFloat()) else 0f, state.progress.currentEntryName)
        is ExtractUiState.Starting -> Triple(state.label, 0f, "Preparing...")
        else -> Triple("", 0f, "")
    }

    if (label.isEmpty()) return

    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .animateContentSize()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "$label...",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    "${(fraction.coerceIn(0f, 1f) * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f),
                strokeCap = StrokeCap.Round
            )
            Text(
                entryName,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
            )
        }
    }
}

private fun formatSize(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> "%.2f GB".format(gb)
        mb >= 1.0 -> "%.1f MB".format(mb)
        kb >= 1.0 -> "%.0f KB".format(kb)
        else -> "$bytes B"
    }
}

private fun formatDate(timestamp: Long): String {
    val sdf = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
    return sdf.format(Date(timestamp))
}

private fun isImage(name: String): Boolean {
    val lower = name.lowercase()
    return lower.endsWith(".jpg") || lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".jpeg")
}

private fun isVideo(name: String): Boolean {
    val lower = name.lowercase()
    return lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".avi")
}
