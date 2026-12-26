package com.drivepool.app.ui.screens.files

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.drivepool.app.data.local.entity.VirtualFolderEntity
import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.VirtualNode
import com.drivepool.app.domain.model.formatBytes
import com.drivepool.app.ui.components.ConfirmDeleteDialog
import com.drivepool.app.ui.components.ErrorBanner
import com.drivepool.app.ui.components.StorageMeterCard

@Composable
fun FilesScreen(
    viewModel: FilesViewModel,
    onPreviewFile: (VirtualNode.FileItem) -> Unit,
    onGoToAccounts: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showNewFolderDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<VirtualNode?>(null) }
    var moveTarget by remember { mutableStateOf<VirtualNode?>(null) }
    var deleteTarget by remember { mutableStateOf<VirtualNode?>(null) }
    var downloadTarget by remember { mutableStateOf<VirtualNode.FileItem?>(null) }

    BackHandler(enabled = state.currentFolderId != VirtualFolderEntity.ROOT_FOLDER_ID) {
        viewModel.navigateUp()
    }

    val pickUploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.uploadFile(uri)
        }
    }

    val saveAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val fileItem = downloadTarget
        downloadTarget = null
        if (uri != null && fileItem != null) {
            viewModel.downloadFileToUri(fileItem, uri)
        }
    }

    Scaffold(
        modifier = modifier,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { pickUploadLauncher.launch(arrayOf("*/*")) }
            ) {
                Icon(Icons.Default.CloudUpload, contentDescription = "Upload file")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            StorageMeterCard(summary = state.poolSummary)

            Spacer(Modifier.height(10.dp))

            state.errorMessage?.let { msg ->
                val isAccountAction = msg.contains("account", ignoreCase = true) ||
                    msg.contains("signed out", ignoreCase = true)
                ErrorBanner(
                    message = msg,
                    actionLabel = if (isAccountAction) "Accounts" else null,
                    onAction = if (isAccountAction) onGoToAccounts else null,
                    onDismiss = viewModel::dismissError
                )
                Spacer(Modifier.height(8.dp))
            }

            state.statusMessage?.let { msg ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = viewModel::dismissStatus) {
                            Text("OK")
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            state.transferProgress?.let { progress ->
                Text(
                    text = state.transferLabel ?: "Working...",
                    style = MaterialTheme.typography.labelMedium
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
            }

            // Breadcrumbs + New Folder button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    state.breadcrumbs.forEachIndexed { idx, folder ->
                        if (idx > 0) {
                            Text(" / ", style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(
                            text = folder.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (idx == state.breadcrumbs.lastIndex) FontWeight.Bold else FontWeight.Normal,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable { viewModel.openFolder(folder.folderId) }
                                .padding(vertical = 4.dp, horizontal = 2.dp)
                        )
                    }
                }

                OutlinedButton(onClick = { showNewFolderDialog = true }) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Folder")
                }
            }

            Spacer(Modifier.height(8.dp))

            if (state.nodes.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (state.poolSummary.accountCount == 0) {
                            "Connect a Google account in Accounts, then upload files here."
                        } else {
                            "This folder is empty. Tap Upload or create a subfolder."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(state.nodes, key = { it.id }) { node ->
                        VirtualNodeRow(
                            node = node,
                            onClick = {
                                when (node) {
                                    is VirtualNode.Folder -> viewModel.openFolder(node.id)
                                    is VirtualNode.FileItem -> onPreviewFile(node)
                                }
                            },
                            onDownload = {
                                if (node is VirtualNode.FileItem) {
                                    downloadTarget = node
                                    saveAsLauncher.launch(node.name)
                                }
                            },
                            onRename = { renameTarget = node },
                            onMove = { moveTarget = node },
                            onDelete = { deleteTarget = node }
                        )
                    }
                    item { Spacer(Modifier.height(72.dp)) }
                }
            }
        }
    }

    if (showNewFolderDialog) {
        TextInputDialog(
            title = "New Virtual Folder",
            initialValue = "",
            label = "Folder name",
            confirmLabel = "Create",
            onConfirm = { name ->
                viewModel.createFolder(name)
                showNewFolderDialog = false
            },
            onDismiss = { showNewFolderDialog = false }
        )
    }

    renameTarget?.let { node ->
        TextInputDialog(
            title = "Rename",
            initialValue = node.name,
            label = "New name",
            confirmLabel = "Rename",
            onConfirm = { newName ->
                viewModel.renameNode(node, newName)
                renameTarget = null
            },
            onDismiss = { renameTarget = null }
        )
    }

    moveTarget?.let { node ->
        MoveToFolderDialog(
            node = node,
            folders = state.allFolders,
            onSelectFolder = { targetFolderId ->
                viewModel.moveNode(node, targetFolderId)
                moveTarget = null
            },
            onDismiss = { moveTarget = null }
        )
    }

    deleteTarget?.let { node ->
        val desc = when (node) {
            is VirtualNode.Folder ->
                "Delete folder \"${node.name}\" and permanently delete all files inside it from Google Drive?"
            is VirtualNode.FileItem ->
                "Permanently delete \"${node.name}\" from Google Drive (${node.ownerAccountEmail ?: "connected account"})?"
        }
        ConfirmDeleteDialog(
            title = "Confirm Delete",
            message = desc,
            onConfirm = {
                viewModel.deleteNodeConfirmed(node)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun VirtualNodeRow(
    node: VirtualNode,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = when (node) {
                    is VirtualNode.Folder -> Icons.Default.Folder
                    is VirtualNode.FileItem -> Icons.AutoMirrored.Filled.InsertDriveFile
                },
                contentDescription = null,
                tint = when (node) {
                    is VirtualNode.Folder -> MaterialTheme.colorScheme.primary
                    is VirtualNode.FileItem -> MaterialTheme.colorScheme.secondary
                }
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (node is VirtualNode.FileItem) {
                    val accountLabel = if (node.isChunked) {
                        "Split across ${node.chunkCount} parts"
                    } else {
                        node.ownerAccountEmail ?: "Unknown account"
                    }
                    val statusSuffix = when (node.ownerAccountStatus) {
                        AccountStatus.NEEDS_REAUTH -> " • Signed out"
                        AccountStatus.OFFLINE -> " • Offline"
                        else -> ""
                    }
                    Text(
                        text = "${formatBytes(node.totalSize)} • $accountLabel$statusSuffix",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (node.ownerAccountStatus == AccountStatus.NEEDS_REAUTH) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Text(
                        text = "Folder",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More actions")
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    if (node is VirtualNode.FileItem) {
                        DropdownMenuItem(
                            text = { Text("Preview") },
                            onClick = {
                                menuExpanded = false
                                onClick()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Download / Save As") },
                            onClick = {
                                menuExpanded = false
                                onDownload()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Move") },
                        onClick = {
                            menuExpanded = false
                            onMove()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    initialValue: String,
    label: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text) },
                enabled = text.isNotBlank()
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun MoveToFolderDialog(
    node: VirtualNode,
    folders: List<VirtualNode.Folder>,
    onSelectFolder: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move \"${node.name}\" to...") },
        text = {
            LazyColumn(modifier = Modifier.height(260.dp)) {
                items(
                    folders.filter { it.id != node.id && it.id != node.parentId },
                    key = { it.id }
                ) { folder ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectFolder(folder.id) }
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Folder, contentDescription = null)
                        Spacer(Modifier.width(10.dp))
                        Text(folder.virtualPath)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
