package com.deletewhenunzip.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deletewhenunzip.app.ExtractUiState
import com.deletewhenunzip.app.ExtractionViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtractScreen(
    viewModel: ExtractionViewModel,
    onBack: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val state by viewModel.state.collectAsState()
    val sourceName by viewModel.sourceName.collectAsState()
    val outputName by viewModel.outputName.collectAsState()
    
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    // Password support stays available for the (small) minority of users who need it,
    // but no longer clutters the main flow every time -- it's tucked behind "Advanced".
    var showAdvanced by remember { mutableStateOf(false) }
    var showStartConfirm by remember { mutableStateOf(false) }
    var showCancelConfirm by remember { mutableStateOf(false) }

    val running = state is ExtractUiState.Running || state is ExtractUiState.Starting

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Text(
            "Extraction",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.primary
        )

        // RESTORED: Space Saving Info Banner (As circled in your screenshot)
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(
                    "Space-saving mode active: source archive will physically shrink during extraction.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        SelectionSlot(
            title = "Source Archive",
            icon = Icons.Default.Description,
            selectionName = sourceName,
            placeholder = "Select from Explorer",
            enabled = false,
            onClick = { }
        )

        SelectionSlot(
            title = "Output Folder",
            icon = Icons.Default.Folder,
            selectionName = outputName,
            placeholder = "Tap to select destination",
            enabled = !running,
            onClick = { 
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                viewModel.startPickingOutput()
                onBack()
            }
        )

        // Advanced options (password) collapsed by default -- most archives aren't
        // encrypted, so this no longer takes up permanent space on the main screen.
        TextButton(
            onClick = { showAdvanced = !showAdvanced },
            enabled = !running,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            Spacer(Modifier.width(8.dp))
            Text(if (password.isEmpty()) "Advanced (password-protected archive)" else "Advanced (password set)")
        }

        AnimatedVisibility(
            visible = showAdvanced,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Extraction Password (optional)") },
                placeholder = { Text("Password") },
                enabled = !running,
                leadingIcon = { Icon(Icons.Default.Lock, null) },
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(if (showPassword) Icons.Default.Visibility else Icons.Default.VisibilityOff, null)
                    }
                },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                shape = MaterialTheme.shapes.large
            )
        }

        Button(
            onClick = { 
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                showStartConfirm = true 
            },
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = MaterialTheme.shapes.large,
            enabled = sourceName != null && outputName != null && !running
        ) {
            Icon(Icons.Default.PlayArrow, null)
            Spacer(Modifier.width(12.dp))
            Text("Start", fontWeight = FontWeight.Bold)
        }

        AnimatedVisibility(
            visible = state !is ExtractUiState.Idle,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            ProgressCard(
                state = state,
                onCancelClick = { 
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showCancelConfirm = true 
                },
                onDismiss = { 
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.dismissResult() 
                }
            )
        }
    }

    if (showStartConfirm) {
        AlertDialog(
            onDismissRequest = { showStartConfirm = false },
            title = { Text("Ready to Extract?") },
            text = { Text("The source archive will be physically shrunk as we extract to save space. This is a destructive operation—you cannot undo it.") },
            confirmButton = {
                Button(onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.start(password)
                    showStartConfirm = false
                }) { Text("Let's Go!") }
            },
            dismissButton = {
                TextButton(onClick = { showStartConfirm = false }) { Text("Wait") }
            }
        )
    }

    if (showCancelConfirm) {
        AlertDialog(
            onDismissRequest = { showCancelConfirm = false },
            title = { Text("Stop Extraction?") },
            text = { Text("The source archive is already partially deleted and will be CORRUPTED if you stop now. Are you sure?") },
            confirmButton = {
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        viewModel.cancel()
                        showCancelConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Yes, Stop it") }
            },
            dismissButton = {
                TextButton(onClick = { showCancelConfirm = false }) { Text("No, Keep Going") }
            }
        )
    }
}

@Composable
private fun SelectionSlot(
    title: String,
    icon: ImageVector,
    selectionName: String?,
    placeholder: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier.padding(16.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(icon, null, modifier = Modifier.padding(8.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        selectionName ?: placeholder,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selectionName != null) FontWeight.Bold else FontWeight.Normal,
                        color = if (selectionName != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (selectionName != null) {
                        Text("Selected", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (selectionName != null) {
                    Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun ProgressCard(
    state: ExtractUiState,
    onCancelClick: () -> Unit,
    onDismiss: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(2.dp)
        )
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when (state) {
                is ExtractUiState.Starting -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(state.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                }
                is ExtractUiState.Running -> {
                    val p = state.progress
                    val targetFraction = if (p.sourceTotalBytes > 0) 1f - (p.sourceRemainingBytes.toFloat() / p.sourceTotalBytes.toFloat()) else 0f
                    
                    val animatedFraction by animateFloatAsState(
                        targetValue = targetFraction.coerceIn(0f, 1f),
                        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
                        label = "progress"
                    )
                    
                    val percent = (targetFraction.coerceIn(0f, 1f) * 100).toInt()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(state.label, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("$percent%", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                    }

                    LinearProgressIndicator(
                        progress = { animatedFraction },
                        modifier = Modifier.fillMaxWidth().height(14.dp),
                        strokeCap = StrokeCap.Round,
                        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                    )

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                        StatItem(Icons.Default.Speed, "Speed", formatSpeed(state.bytesPerSecond))
                        StatItem(Icons.Default.Timer, "Remaining", formatEta(p.sourceRemainingBytes, state.bytesPerSecond))
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    val isCompressing = state.label.contains("ompress", ignoreCase = true)

                    Text(
                        "Current File (${p.filesExtracted} ${if (isCompressing) "compressed" else "extracted"})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        p.currentEntryName,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedButton(
                        onClick = onCancelClick,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = MaterialTheme.shapes.large,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.Default.Close, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isCompressing) "Cancel Compression" else "Cancel Extraction")
                    }
                }
                is ExtractUiState.Done -> {
                    ResultContent(
                        icon = Icons.Default.CheckCircle,
                        iconColor = MaterialTheme.colorScheme.primary,
                        title = "Success!",
                        message = if (state.isCompression) {
                            "Successfully created archive with ${state.filesProcessed} files."
                        } else {
                            "Successfully extracted ${state.filesProcessed} files. The source archive has been deleted."
                        },
                        onDismiss = onDismiss
                    )
                }
                is ExtractUiState.Error -> {
                    ResultContent(
                        icon = Icons.Default.Error,
                        iconColor = MaterialTheme.colorScheme.error,
                        title = "Failed",
                        message = state.message,
                        onDismiss = onDismiss
                    )
                }
                else -> {}
            }
        }
    }
}

@Composable
private fun StatItem(icon: ImageVector, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ResultContent(
    icon: ImageVector,
    iconColor: androidx.compose.ui.graphics.Color,
    title: String,
    message: String,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(icon, null, modifier = Modifier.size(64.dp), tint = iconColor)
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold)
        Text(message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large
        ) {
            Text("Dismiss")
        }
    }
}

private fun formatSpeed(bytesPerSecond: Double): String {
    val mbps = bytesPerSecond / (1024.0 * 1024.0)
    return "%.1f MB/s".format(mbps)
}

private fun formatEta(remainingBytes: Long, bytesPerSecond: Double): String {
    if (bytesPerSecond <= 1024) return "--:--"
    val s = (remainingBytes / bytesPerSecond).toLong()
    if (s > 3600) return "${s / 3600}h ${ (s % 3600) / 60}m"
    return "%dm %ds".format(s / 60, s % 60)
}
