package com.deletewhenunzip.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.deletewhenunzip.app.ui.ExtractScreen
import com.deletewhenunzip.app.ui.browser.ArchiveBrowserScreen
import com.deletewhenunzip.app.ui.browser.ArchiveBrowserViewModel
import com.deletewhenunzip.app.ui.explorer.ExplorerScreen
import com.deletewhenunzip.app.ui.explorer.ExplorerViewModel
import com.deletewhenunzip.app.ui.theme.DeleteWhenUnzipTheme
import java.io.File

class MainActivity : ComponentActivity() {
    private val extractionViewModel: ExtractionViewModel by viewModels()
    private val explorerViewModel: ExplorerViewModel by viewModels()
    private val archiveBrowserViewModel: ArchiveBrowserViewModel by viewModels()

    // Compose-observable holder for the current Intent. A plain `intent` property read
    // inside setContent{} does NOT recompose when onNewIntent() replaces it, so without
    // this, every repeat "Open With" launch (this app's primary entry point) fell through
    // to Android's default handling: a brand new MainActivity instance stacked on top of
    // the running one (standard launchMode never reuses an existing instance for a new
    // ACTION_VIEW Intent). Back then had to pop through old, stale instances before
    // actually exiting -- which is exactly what read as "the back button doesn't work."
    private val currentIntentState = mutableStateOf<Intent?>(null)

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        currentIntentState.value = intent
        setContent {
            var hasManagePermission by remember { 
                mutableStateOf(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Environment.isExternalStorageManager()
                } else {
                    ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                }) 
            }
            
            var selectedTab by remember { mutableIntStateOf(0) }
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            var showExtractionSheet by remember { mutableStateOf(false) }
            var pendingArchiveFile by remember { mutableStateOf<File?>(null) }
            var browsingArchive by remember { mutableStateOf<File?>(null) }

            // GLOBAL BACK NAVIGATION
            BackHandler(enabled = browsingArchive != null) {
                if (archiveBrowserViewModel.navigateUp()) browsingArchive = null
            }
            BackHandler(enabled = browsingArchive == null && selectedTab != 0) {
                selectedTab = 0
            }

            // Notification Permission
            val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            // Handle "Open With" -- re-fires on every new archive opened via onNewIntent(),
            // not just the launch Intent.
            val pendingIntent by currentIntentState
            LaunchedEffect(pendingIntent) {
                val data = pendingIntent
                if (data?.action == Intent.ACTION_VIEW && data.data != null) {
                    extractionViewModel.setSource(data.data!!, data.data?.lastPathSegment ?: "Archive")
                    showExtractionSheet = true
                }
            }

            val managePermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) hasManagePermission = Environment.isExternalStorageManager()
            }
            
            val legacyPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
                hasManagePermission = isGranted
            }

            DeleteWhenUnzipTheme {
                if (!hasManagePermission) {
                    PermissionGrantScreen(
                        isLegacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.R,
                        onGrantClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                    data = Uri.parse("package:${packageName}")
                                }
                                managePermissionLauncher.launch(intent)
                            } else {
                                legacyPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            }
                        }
                    )
                } else {
                    Scaffold(
                        bottomBar = {
                            NavigationBar {
                                NavigationBarItem(
                                    selected = selectedTab == 0,
                                    onClick = { selectedTab = 0 },
                                    icon = { Icon(Icons.Default.Folder, null) },
                                    label = { Text("Explorer") }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 1,
                                    onClick = { selectedTab = 1 },
                                    icon = { Icon(Icons.Default.Unarchive, null) },
                                    label = { Text("Extractor") }
                                )
                            }
                        }
                    ) { padding ->
                        Box(modifier = Modifier.padding(padding)) {
                            if (selectedTab == 0) {
                                ExplorerScreen(
                                    viewModel = explorerViewModel,
                                    extractionViewModel = extractionViewModel,
                                    onFileClick = { file ->
                                        if (isArchive(file.name)) {
                                            pendingArchiveFile = file
                                        }
                                    },
                                    onActiveExtractionClick = { showExtractionSheet = true }
                                )
                            } else {
                                ExtractScreen(viewModel = extractionViewModel, onBack = { selectedTab = 0 })
                            }
                        }

                        if (showExtractionSheet) {
                            ModalBottomSheet(
                                onDismissRequest = { showExtractionSheet = false },
                                sheetState = sheetState,
                                dragHandle = { BottomSheetDefaults.DragHandle() },
                                containerColor = MaterialTheme.colorScheme.surface,
                            ) {
                                Box(modifier = Modifier.padding(bottom = 32.dp)) {
                                    ExtractScreen(viewModel = extractionViewModel, onBack = { showExtractionSheet = false })
                                }
                            }
                        }

                        // Tapping an archive offers a choice instead of jumping straight
                        // into the (destructive, space-saving) extraction flow.
                        pendingArchiveFile?.let { file ->
                            AlertDialog(
                                onDismissRequest = { pendingArchiveFile = null },
                                title = { Text(file.name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                                text = { Text("What would you like to do with this archive?") },
                                confirmButton = {
                                    Button(onClick = {
                                        archiveBrowserViewModel.open(Uri.fromFile(file), file.name)
                                        browsingArchive = file
                                        pendingArchiveFile = null
                                    }) { Text("Browse") }
                                },
                                dismissButton = {
                                    TextButton(onClick = {
                                        extractionViewModel.setSource(Uri.fromFile(file), file.name)
                                        showExtractionSheet = true
                                        pendingArchiveFile = null
                                    }) { Text("Extract (space-saving)") }
                                },
                            )
                        }

                        // Full-screen in-app browser: peek inside an archive, extract single
                        // files, or run an integrity check -- all without touching the source.
                        browsingArchive?.let { file ->
                            Box(modifier = Modifier.fillMaxSize()) {
                                ArchiveBrowserScreen(
                                    viewModel = archiveBrowserViewModel,
                                    outputDir = file.parentFile ?: file,
                                    onClose = { browsingArchive = null },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentIntentState.value = intent
    }

    private fun isArchive(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z") || 
               lower.endsWith(".tar") || lower.endsWith(".gz") || lower.endsWith(".bz2")
    }
}

@Composable
fun PermissionGrantScreen(isLegacy: Boolean, onGrantClick: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(Icons.Default.Storage, null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                "Welcome to File Manager", 
                style = MaterialTheme.typography.headlineSmall, 
                fontWeight = FontWeight.Bold, 
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                "To work as a full File Manager and perform space-saving extractions, this app needs permission to manage files on your storage.", 
                style = MaterialTheme.typography.bodyMedium, 
                textAlign = TextAlign.Center, 
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(32.dp))
            Button(onClick = onGrantClick, modifier = Modifier.fillMaxWidth().height(56.dp), shape = MaterialTheme.shapes.large) {
                Text(if (isLegacy) "Grant Permission" else "Grant Permission in Settings")
            }
        }
    }
}
