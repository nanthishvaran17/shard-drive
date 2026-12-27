package com.drivepool.app.ui.screens.tools

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.drivepool.app.data.repository.DuplicateGroup
import com.drivepool.app.domain.model.VirtualNode
import com.drivepool.app.domain.model.formatBytes
import com.drivepool.app.ui.components.ConfirmDeleteDialog
import com.drivepool.app.ui.components.ErrorBanner
import com.drivepool.app.ui.components.StatusBanner

@Composable
fun ToolsScreen(
    viewModel: ToolsViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var reviewingGroup by remember { mutableStateOf<DuplicateGroup?>(null) }
    var showPinDialog by remember { mutableStateOf(false) }

    val biometricStatus = remember(context) {
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.BIOMETRIC_STRONG
        )
    }
    val biometricAvailable = biometricStatus == BiometricManager.BIOMETRIC_SUCCESS

    val exportIndexLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.let { out ->
                viewModel.exportIndexToStream(out)
            }
        }
    }

    val importIndexLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            context.contentResolver.openInputStream(uri)?.let { input ->
                viewModel.importIndexFromStream(input)
            }
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        state.errorMessage?.let { msg ->
            item {
                ErrorBanner(message = msg, onDismiss = viewModel::dismissError)
            }
        }

        state.statusMessage?.let { msg ->
            item {
                StatusBanner(message = msg, onDismiss = viewModel::dismissStatus)
            }
        }

        if (state.isBusy) {
            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        }

        // 1. Default Redundancy Section
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "File Redundancy (Multi-Account Copies)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Keep 1, 2, or 3 copies of new uploads on separate accounts. If one account is offline or signed out, downloads automatically fail over.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1, 2, 3).forEach { copies ->
                            FilterChip(
                                selected = state.security.defaultRedundancyCopies == copies,
                                onClick = { viewModel.setDefaultRedundancy(copies) },
                                label = { Text(if (copies == 1) "1 Copy" else "$copies Copies") }
                            )
                        }
                    }
                }
            }
        }

        // 2. Smart Rebalancing Section
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Balance, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Smart Rebalancing",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Moves files between accounts in the background (on Wi-Fi + charging) to keep fill levels balanced.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Auto-Rebalance in Background", style = MaterialTheme.typography.bodyLarge)
                        Switch(
                            checked = state.security.autoRebalanceEnabled,
                            onCheckedChange = viewModel::setAutoRebalance
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = viewModel::runRebalanceNow) {
                        Text("Rebalance Now")
                    }
                }
            }
        }

        // 3. App Lock Section
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "App Lock (PIN & Fingerprint)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Require Unlock on Launch", style = MaterialTheme.typography.bodyLarge)
                        Switch(
                            checked = state.security.appLockEnabled,
                            onCheckedChange = viewModel::setAppLockEnabled
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Allow Fingerprint / Biometric", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = when (biometricStatus) {
                                    BiometricManager.BIOMETRIC_SUCCESS -> "Biometric hardware ready"
                                    BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                                        "No fingerprint enrolled in phone Settings"
                                    else -> "Biometric hardware unavailable on this device"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.security.biometricEnabled && biometricAvailable,
                            enabled = biometricAvailable,
                            onCheckedChange = viewModel::setBiometricEnabled
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { showPinDialog = true }) {
                            Text(if (state.security.hasPinConfigured) "Change PIN" else "Set PIN")
                        }
                        if (state.security.appLockEnabled) {
                            OutlinedButton(onClick = viewModel::lockNow) {
                                Text("Lock Now")
                            }
                        }
                        if (state.security.hasPinConfigured) {
                            TextButton(onClick = viewModel::clearPin) {
                                Text("Remove PIN")
                            }
                        }
                    }
                }
            }
        }

        // 4. Portable Index Backup & Restore
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.ImportExport, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Portable Pool Index Backup",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Export your virtual folder tree and file mappings to a JSON file so you can restore the exact layout if you reinstall or switch phones.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { exportIndexLauncher.launch("drivepool-index-backup.json") }) {
                            Text("Export Index")
                        }
                        OutlinedButton(onClick = { importIndexLauncher.launch(arrayOf("application/json")) }) {
                            Text("Import Index")
                        }
                    }
                }
            }
        }

        // 5. Checksum Duplicate Finder Section
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Duplicate Finder (SHA-256)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (state.duplicateGroups.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = "No duplicate files detected across your pool.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(state.duplicateGroups, key = { it.sha256Checksum }) { group ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${group.files.first().name} (${group.files.size} identical files)",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Each ${formatBytes(group.fileSize)} • Reclaimable: ${formatBytes(group.wastedBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(onClick = { reviewingGroup = group }) {
                            Text("Review")
                        }
                    }
                }
            }
        }
    }

    reviewingGroup?.let { group ->
        DuplicateReviewDialog(
            group = group,
            onDeleteSelected = { toDelete ->
                viewModel.deleteDuplicatesConfirmed(toDelete)
                reviewingGroup = null
            },
            onDismiss = { reviewingGroup = null }
        )
    }

    if (showPinDialog) {
        SetPinDialog(
            onSavePin = { pin ->
                viewModel.setPin(pin)
                showPinDialog = false
            },
            onDismiss = { showPinDialog = false }
        )
    }
}

@Composable
private fun DuplicateReviewDialog(
    group: DuplicateGroup,
    onDeleteSelected: (List<VirtualNode.FileItem>) -> Unit,
    onDismiss: () -> Unit
) {
    // Keep the first copy unchecked by default; pre-check the extra copies for safe review
    val checkedMap = remember(group.sha256Checksum) {
        mutableStateMapOf<String, Boolean>().apply {
            group.files.forEachIndexed { idx, file ->
                put(file.id, idx > 0)
            }
        }
    }
    var askFinalConfirm by remember { mutableStateOf(false) }
    val selectedForDeletion = group.files.filter { checkedMap[it.id] == true }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Safe Duplicate Review") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Select duplicate copies to permanently delete from Google Drive. Keeping at least one unchecked keeps your original safe.",
                    style = MaterialTheme.typography.bodySmall
                )
                group.files.forEach { file ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checkedMap[file.id] == true,
                            onCheckedChange = { checkedMap[file.id] = it }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(file.virtualPath, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                file.ownerAccountEmail ?: "Unknown account",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { askFinalConfirm = true },
                enabled = selectedForDeletion.isNotEmpty()
            ) {
                Text("Delete (${selectedForDeletion.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )

    if (askFinalConfirm) {
        ConfirmDeleteDialog(
            title = "Confirm Duplicate Deletion",
            message = "Permanently delete ${selectedForDeletion.size} selected duplicate file(s) from Google Drive?",
            onConfirm = {
                askFinalConfirm = false
                onDeleteSelected(selectedForDeletion)
            },
            onDismiss = { askFinalConfirm = false }
        )
    }
}

@Composable
private fun SetPinDialog(
    onSavePin: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    val valid = pin.length in 4..6 && pin.all { it.isDigit() } && pin == confirmPin

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set App Lock PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= 6 && it.all { c -> c.isDigit() }) pin = it },
                    label = { Text("Enter 4–6 digit PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { if (it.length <= 6 && it.all { c -> c.isDigit() }) confirmPin = it },
                    label = { Text("Confirm PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSavePin(pin) },
                enabled = valid
            ) {
                Text("Save PIN")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
