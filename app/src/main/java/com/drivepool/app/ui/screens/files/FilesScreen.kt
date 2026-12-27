package com.drivepool.app.ui.screens.files

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.drivepool.app.data.local.entity.VirtualFolderEntity
import com.drivepool.app.data.repository.FileTypeFilter
import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.VirtualNode
import com.drivepool.app.domain.model.formatBytes
import com.drivepool.app.ui.components.ConfirmDeleteDialog
import com.drivepool.app.ui.components.DrivePoolLogoMark
import com.drivepool.app.ui.components.ErrorBanner
import com.drivepool.app.ui.components.StatusBanner
import com.drivepool.app.ui.components.StorageMeterCard
import java.text.DateFormat
import java.util.Date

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
    var showSortMenu by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<VirtualNode?>(null) }
    var moveTarget by remember { mutableStateOf<VirtualNode?>(null) }
    var deleteTarget by remember { mutableStateOf<VirtualNode?>(null) }
    var redundancyTarget by remember { mutableStateOf<VirtualNode.FileItem?>(null) }
    var detailsTarget by remember { mutableStateOf<VirtualNode.FileItem?>(null) }
    var downloadTarget by remember { mutableStateOf<VirtualNode.FileItem?>(null) }

    BackHandler(enabled = state.isSearchActive || state.currentFolderId != VirtualFolderEntity.ROOT_FOLDER_ID) {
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
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { pickUploadLauncher.launch(arrayOf("*/*")) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(16.dp),
                icon = { Icon(Icons.Default.CloudUpload, contentDescription = null) },
                text = { Text("Upload", style = MaterialTheme.typography.labelLarge) }
            )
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

            // Cross-account Search & File Type Filter + Sort + Sync Drive
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = viewModel::setSearchQuery,
                    placeholder = {
                        Text(
                            "Search files across all Drives...",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (state.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    ),
                    shape = RoundedCornerShape(14.dp),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    IconButton(
                        onClick = viewModel::syncFromDrive,
                        enabled = state.poolSummary.accountCount > 0
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = "Sync files from Drive")
                    }
                }

                Box {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort files")
                        }
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false }
                    ) {
                        SortOrder.entries.forEach { order ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (state.sortOrder == order) "✓ ${order.label}" else order.label
                                    )
                                },
                                onClick = {
                                    showSortMenu = false
                                    viewModel.setSortOrder(order)
                                }
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FileTypeFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = state.typeFilter == filter,
                        onClick = { viewModel.setTypeFilter(filter) },
                        shape = RoundedCornerShape(20.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.onSurface,
                            selectedLabelColor = MaterialTheme.colorScheme.surface,
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = state.typeFilter == filter,
                            borderColor = MaterialTheme.colorScheme.outlineVariant
                        ),
                        label = {
                            Text(
                                text = filter.label,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            state.errorMessage?.let { msg ->
                val isAccountAction = msg.contains("account", ignoreCase = true) ||
                    msg.contains("signed out", ignoreCase = true)
                ErrorBanner(
                    message = msg,
                    onDismiss = viewModel::dismissError,
                    actionLabel = if (isAccountAction) "Accounts" else null,
                    onAction = if (isAccountAction) onGoToAccounts else null
                )
                Spacer(Modifier.height(8.dp))
            }

            state.statusMessage?.let { msg ->
                StatusBanner(message = msg, onDismiss = viewModel::dismissStatus)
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

            if (!state.isSearchActive) {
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
            } else {
                Text(
                    text = "Search results (${state.searchResults.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(6.dp))
            }

            val displayedNodes: List<VirtualNode> =
                if (state.isSearchActive) state.searchResults else state.nodes

            if (displayedNodes.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    if (!state.isSearchActive && state.poolSummary.accountCount == 0) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                DrivePoolLogoMark(size = 56.dp)
                                Text(
                                    text = "Welcome to DrivePool",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Combine multiple free 15 GB Google accounts into one unified storage space. Connect your first account to get started.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(onClick = onGoToAccounts) {
                                    Text("Connect Google Account")
                                }
                            }
                        }
                    } else if (!state.isSearchActive) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Text(
                                text = "This folder is empty. Upload a file or sync existing files from your DrivePool folders.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(onClick = viewModel::syncFromDrive) {
                                Icon(Icons.Default.CloudSync, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Sync Existing Drive Files")
                            }
                        }
                    } else {
                        Text(
                            text = "No matching files found across your connected accounts.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(displayedNodes, key = { it.id }) { node ->
                        VirtualNodeRow(
                            node = node,
                            showPath = state.isSearchActive,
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
                            onShare = {
                                if (node is VirtualNode.FileItem) {
                                    viewModel.prepareFileForAction(node) { localFile ->
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            localFile
                                        )
                                        val intent = Intent(Intent.ACTION_SEND).apply {
                                            type = node.mimeType
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(intent, "Share ${node.name}"))
                                    }
                                }
                            },
                            onOpenWith = {
                                if (node is VirtualNode.FileItem) {
                                    viewModel.prepareFileForAction(node) { localFile ->
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            localFile
                                        )
                                        val intent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(uri, node.mimeType)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        runCatching {
                                            context.startActivity(Intent.createChooser(intent, "Open ${node.name}"))
                                        }.onFailure {
                                            viewModel.reportError("No app found on this phone to open ${node.name} (${node.mimeType}).")
                                        }
                                    }
                                }
                            },
                            onDetails = {
                                if (node is VirtualNode.FileItem) detailsTarget = node
                            },
                            onRedundancy = {
                                if (node is VirtualNode.FileItem) redundancyTarget = node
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

    redundancyTarget?.let { file ->
        RedundancyCopiesDialog(
            file = file,
            onSelectCopies = { copies ->
                viewModel.setFileRedundancy(file, copies)
                redundancyTarget = null
            },
            onDismiss = { redundancyTarget = null }
        )
    }

    detailsTarget?.let { file ->
        FileDetailsDialog(
            file = file,
            onDismiss = { detailsTarget = null }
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
    showPath: Boolean,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onOpenWith: () -> Unit,
    onDetails: () -> Unit,
    onRedundancy: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        when (node) {
                            is VirtualNode.Folder -> MaterialTheme.colorScheme.primaryContainer
                            is VirtualNode.FileItem -> MaterialTheme.colorScheme.secondaryContainer
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when (node) {
                        is VirtualNode.Folder -> Icons.Default.Folder
                        is VirtualNode.FileItem -> when {
                            node.mimeType.startsWith("image/") -> Icons.Default.Image
                            node.mimeType.startsWith("video/") -> Icons.Default.VideoFile
                            node.mimeType.startsWith("audio/") -> Icons.Default.AudioFile
                            node.mimeType == "application/pdf" -> Icons.Default.PictureAsPdf
                            else -> Icons.AutoMirrored.Filled.InsertDriveFile
                        }
                    },
                    contentDescription = null,
                    tint = when (node) {
                        is VirtualNode.Folder -> MaterialTheme.colorScheme.primary
                        is VirtualNode.FileItem -> MaterialTheme.colorScheme.secondary
                    }
                )
            }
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
                    val copyBadge = if (node.redundancyCopies > 1) {
                        " • ${node.redundancyCopies}x copies"
                    } else {
                        ""
                    }
                    val statusSuffix = when (node.ownerAccountStatus) {
                        AccountStatus.NEEDS_REAUTH -> " • Signed out (failover if redundant)"
                        AccountStatus.OFFLINE -> " • Offline"
                        else -> ""
                    }
                    val pathPrefix = if (showPath) "${node.virtualPath} • " else ""
                    Text(
                        text = "$pathPrefix${formatBytes(node.totalSize)} • $accountLabel$copyBadge$statusSuffix",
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
                            text = { Text("Preview in App") },
                            onClick = {
                                menuExpanded = false
                                onClick()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Download / Save to Phone") },
                            onClick = {
                                menuExpanded = false
                                onDownload()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Open With App...") },
                            onClick = {
                                menuExpanded = false
                                onOpenWith()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Share") },
                            onClick = {
                                menuExpanded = false
                                onShare()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("File Details") },
                            onClick = {
                                menuExpanded = false
                                onDetails()
                            }
                        )
                        if (!node.isChunked) {
                            DropdownMenuItem(
                                text = { Text("Backup Copies (${node.redundancyCopies}x)") },
                                onClick = {
                                    menuExpanded = false
                                    onRedundancy()
                                }
                            )
                        }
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
private fun FileDetailsDialog(
    file: VirtualNode.FileItem,
    onDismiss: () -> Unit
) {
    val dateStr = remember(file.updatedAt) {
        DateFormat.getDateTimeInstance().format(Date(file.updatedAt))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("File Details") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Name: ${file.name}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text("Path: ${file.virtualPath}", style = MaterialTheme.typography.bodySmall)
                Text("Size: ${formatBytes(file.totalSize)}", style = MaterialTheme.typography.bodySmall)
                Text("Type: ${file.mimeType}", style = MaterialTheme.typography.bodySmall)
                Text(
                    "Storage: ${if (file.isChunked) "Split across ${file.chunkCount} parts" else (file.ownerAccountEmail ?: "Unknown account")}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text("Redundancy: ${file.redundancyCopies} copy/copies", style = MaterialTheme.typography.bodySmall)
                Text("Updated: $dateStr", style = MaterialTheme.typography.bodySmall)
                if (file.sha256Checksum.isNotBlank()) {
                    Text(
                        "SHA-256: ${file.sha256Checksum}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun RedundancyCopiesDialog(
    file: VirtualNode.FileItem,
    onSelectCopies: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Redundancy for ${file.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Keep 1, 2, or 3 copies on different Google accounts so files stay accessible even if one account goes offline or is signed out.",
                    style = MaterialTheme.typography.bodySmall
                )
                listOf(1, 2, 3).forEach { copies ->
                    OutlinedButton(
                        onClick = { onSelectCopies(copies) },
                        enabled = copies > file.redundancyCopies,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (copies == file.redundancyCopies) {
                                "$copies Copy / Copies (Current)"
                            } else {
                                "Ensure $copies Copies across distinct accounts"
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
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
    val eligibleFolders = remember(node, folders) {
        folders.filter { folder ->
            if (folder.id == node.id || folder.id == node.parentId) return@filter false
            if (node is VirtualNode.Folder) {
                val prefix = node.virtualPath.trimEnd('/') + "/"
                if (folder.virtualPath == node.virtualPath || folder.virtualPath.startsWith(prefix)) {
                    return@filter false
                }
            }
            true
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move \"${node.name}\" to...") },
        text = {
            if (eligibleFolders.isEmpty()) {
                Text(
                    text = "No other folders available. Create another folder first.",
                    style = MaterialTheme.typography.bodyMedium
                )
            } else {
                LazyColumn(modifier = Modifier.height(260.dp)) {
                    items(eligibleFolders, key = { it.id }) { folder ->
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
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
