package com.deletewhenunzip.app.ui.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deletewhenunzip.app.extract.ArchiveEntryInfo
import com.deletewhenunzip.app.extract.EntryCheckResult
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchiveBrowserScreen(
    viewModel: ArchiveBrowserViewModel,
    outputDir: File,
    onClose: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val integrityState by viewModel.integrityState.collectAsState()
    val event by viewModel.events.collectAsState()

    var passwordAttempt by remember { mutableStateOf("") }
    var showIntegrityDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(event) {
        when (val e = event) {
            is BrowserEvent.ExtractSuccess -> {
                snackbarHostState.showSnackbar("Saved ${e.fileName}")
                viewModel.consumeEvent()
            }
            is BrowserEvent.ExtractFailure -> {
                snackbarHostState.showSnackbar("Couldn't extract ${e.fileName}")
                viewModel.consumeEvent()
            }
            null -> {}
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        (state as? BrowserUiState.Content)?.archiveName ?: "Browse Archive",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { if (viewModel.navigateUp()) onClose() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        showIntegrityDialog = true
                        viewModel.startIntegrityCheck()
                    }) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = "Check Integrity")
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (val s = state) {
                is BrowserUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))

                is BrowserUiState.PasswordRequired -> PasswordPrompt(
                    password = passwordAttempt,
                    onPasswordChange = { passwordAttempt = it },
                    onSubmit = { viewModel.retryWithPassword(passwordAttempt) },
                )

                is BrowserUiState.Error -> Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(12.dp))
                    Text(s.message, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(onClick = {
                        showIntegrityDialog = true
                        viewModel.startIntegrityCheck()
                    }) { Text("Run Integrity Check") }
                }

                is BrowserUiState.Content -> Column(Modifier.fillMaxSize()) {
                    Breadcrumb(path = s.currentPath, onCrumbClick = { viewModel.navigateTo(it) })
                    if (s.folders.isEmpty() && s.files.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Empty folder", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(s.folders) { folder ->
                                BrowserRow(
                                    icon = Icons.Default.Folder,
                                    name = folder,
                                    subtitle = null,
                                    onClick = { viewModel.navigateInto(folder) },
                                    trailing = null,
                                )
                            }
                            items(s.files) { file ->
                                BrowserRow(
                                    icon = Icons.AutoMirrored.Filled.InsertDriveFile,
                                    name = file.path.substringAfterLast('/'),
                                    subtitle = formatSize(file.size),
                                    onClick = { },
                                    trailing = {
                                        IconButton(onClick = { viewModel.extractEntry(file, outputDir) }) {
                                            Icon(Icons.Default.FileDownload, contentDescription = "Extract this file")
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showIntegrityDialog) {
        IntegrityDialog(
            state = integrityState,
            canRepair = viewModel.canRepair(),
            onCancelCheck = { viewModel.cancelIntegrityCheck() },
            onRepair = { viewModel.attemptRepair(outputDir) },
            onDismiss = {
                showIntegrityDialog = false
                viewModel.dismissIntegrity()
            },
        )
    }
}

@Composable
private fun Breadcrumb(path: String, onCrumbClick: (String) -> Unit) {
    val segments = if (path.isEmpty()) emptyList() else path.split("/")
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { onCrumbClick("") }) { Text("Root") }
        var accumulated = ""
        segments.forEach { seg ->
            accumulated = if (accumulated.isEmpty()) seg else "$accumulated/$seg"
            val target = accumulated
            Text("/", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { onCrumbClick(target) }) {
                Text(seg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun BrowserRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    name: String,
    subtitle: String?,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing?.invoke()
    }
}

@Composable
private fun PasswordPrompt(password: String, onPasswordChange: (String) -> Unit, onSubmit: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text("This archive is password-protected")
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = { Text("Password") },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onSubmit, modifier = Modifier.fillMaxWidth()) { Text("Unlock") }
    }
}

@Composable
private fun IntegrityDialog(
    state: IntegrityUiState,
    canRepair: Boolean,
    onCancelCheck: () -> Unit,
    onRepair: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Integrity Check") },
        text = {
            Column {
                when (state) {
                    is IntegrityUiState.Running -> {
                        LinearProgressIndicator(
                            progress = { if (state.total > 0) state.checked / state.total.toFloat() else 0f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("Checking: ${state.currentName}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${state.checked}/${state.total} files")
                    }
                    is IntegrityUiState.Done -> IntegrityResults(state.report, canRepair)
                    is IntegrityUiState.Repairing -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Text("Attempting to salvage recoverable files…")
                    }
                    is IntegrityUiState.RepairDone -> RepairResults(state.result)
                    IntegrityUiState.Idle -> Text("Starting…")
                }
            }
        },
        confirmButton = {
            when (state) {
                is IntegrityUiState.Done -> {
                    if (!state.report.isFullyValid && canRepair) {
                        Button(onClick = onRepair) { Text("Attempt Repair") }
                    } else {
                        TextButton(onClick = onDismiss) { Text("Close") }
                    }
                }
                is IntegrityUiState.RepairDone, is IntegrityUiState.Idle -> {
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
                else -> {
                    TextButton(onClick = { onCancelCheck(); onDismiss() }) { Text("Cancel") }
                }
            }
        },
    )
}

@Composable
private fun IntegrityResults(report: com.deletewhenunzip.app.extract.IntegrityReport, canRepair: Boolean) {
    if (report.isFullyValid) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("All ${report.totalEntries} files verified OK.")
        }
    } else {
        Text(
            "${report.corrupt.size} of ${report.checkedEntries.size} checked files failed verification" +
                if (report.stoppedEarly) " (check stopped early — one bad entry can block reading the rest of a solid archive)." else ".",
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        Column(modifier = Modifier.heightIn(max = 180.dp)) {
            report.corrupt.take(10).forEach { c: EntryCheckResult ->
                Text("• ${c.path}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (report.corrupt.size > 10) Text("… and ${report.corrupt.size - 10} more", style = MaterialTheme.typography.bodySmall)
        }
        if (!canRepair) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Automatic repair isn't available for this format — RAR/7z corruption needs recovery data this app doesn't have access to. Getting a fresh copy of the archive is the reliable fix.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RepairResults(result: com.deletewhenunzip.app.extract.ZipRepairResult) {
    when {
        result.tooLargeToAttempt -> Text("Archive is too large for on-device repair.")
        result.outputFile == null -> Text("Couldn't recover any files from this archive.")
        else -> Column {
            Icon(Icons.Default.Build, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text("Recovered ${result.recoveredEntries.size} of ${result.recoveredEntries.size + result.skippedEntries.size} files.")
            Text("Saved as: ${result.outputFile.name}", style = MaterialTheme.typography.bodySmall)
            if (result.skippedEntries.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "${result.skippedEntries.size} files couldn't be salvaged and were left out.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var unitIdx = 0
    while (value >= 1024 && unitIdx < units.size - 1) {
        value /= 1024
        unitIdx++
    }
    return String.format(Locale.US, "%.1f %s", value, units[unitIdx])
}
