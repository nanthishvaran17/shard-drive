package com.drivepool.app.ui.screens.accounts

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage
import com.drivepool.app.domain.model.formatBytes
import com.drivepool.app.ui.components.ConfirmDeleteDialog
import com.drivepool.app.ui.components.ErrorBanner
import com.drivepool.app.ui.components.StorageMeterCard

@Composable
fun AccountsScreen(
    viewModel: AccountsViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var pendingRemove by remember { mutableStateOf<AccountStorage?>(null) }

    val authLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK || result.data != null) {
            viewModel.handleSignInResult(result.data)
        } else {
            viewModel.handleSignInResult(null)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StorageMeterCard(summary = state.summary)
        }

        if (!state.isOAuthConfigured) {
            item {
                ErrorBanner(
                    message = "OAuth Client ID is not configured. Add GOOGLE_OAUTH_CLIENT_ID=<your-android-client-id> in local.properties and rebuild.",
                    onDismiss = {}
                )
            }
        }

        state.errorMessage?.let { msg ->
            item {
                ErrorBanner(
                    message = msg,
                    onDismiss = viewModel::dismissError
                )
            }
        }

        if (state.isBusy) {
            item {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        viewModel.createSignInIntent()?.let { authLauncher.launch(it) }
                    },
                    enabled = !state.isBusy,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Add Google Account")
                }

                OutlinedButton(
                    onClick = viewModel::refreshQuotas,
                    enabled = !state.isBusy && state.accounts.isNotEmpty()
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh quotas")
                }
            }
        }

        if (state.accounts.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "No accounts connected yet",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Sign in to one or more Google accounts (15 GB free each) to combine them into a single storage pool.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        } else {
            items(state.accounts, key = { it.accountId }) { account ->
                AccountCard(
                    account = account,
                    onReauth = {
                        viewModel.createSignInIntent(account.email)?.let { authLauncher.launch(it) }
                    },
                    onRemoveClick = { pendingRemove = account }
                )
            }
        }
    }

    pendingRemove?.let { account ->
        ConfirmDeleteDialog(
            title = "Remove Account?",
            message = "Unlink ${account.email} from DrivePool? Your files stay safe inside Google Drive, but files held on this account will be removed from the local pool index.",
            confirmLabel = "Remove",
            onConfirm = {
                viewModel.removeAccount(account.accountId)
                pendingRemove = null
            },
            onDismiss = { pendingRemove = null }
        )
    }
}

@Composable
private fun AccountCard(
    account: AccountStorage,
    onReauth: () -> Unit,
    onRemoveClick: () -> Unit
) {
    val usedFraction = if (account.totalBytes <= 0L) {
        0f
    } else {
        (account.usedBytes.toFloat() / account.totalBytes.toFloat()).coerceIn(0f, 1f)
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = account.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = account.email,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(onClick = onRemoveClick) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Remove ${account.email}"
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { usedFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )
            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${formatBytes(account.usedBytes)} used • ${formatBytes(account.freeBytes)} free",
                    style = MaterialTheme.typography.bodySmall
                )
                StatusChip(status = account.status)
            }

            if (account.status == AccountStatus.NEEDS_REAUTH) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = account.lastErrorMessage ?: "Session expired. Please sign in again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton(onClick = onReauth) {
                    Text("Sign in again")
                }
            } else if (account.status != AccountStatus.ACTIVE && !account.lastErrorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = account.lastErrorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun StatusChip(status: AccountStatus) {
    val (label, containerColor) = when (status) {
        AccountStatus.ACTIVE -> "Active" to MaterialTheme.colorScheme.secondaryContainer
        AccountStatus.NEEDS_REAUTH -> "Signed Out" to MaterialTheme.colorScheme.errorContainer
        AccountStatus.OFFLINE -> "Offline" to MaterialTheme.colorScheme.surfaceVariant
        AccountStatus.QUOTA_FULL -> "Full" to MaterialTheme.colorScheme.errorContainer
    }
    AssistChip(
        onClick = {},
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        colors = AssistChipDefaults.assistChipColors(containerColor = containerColor)
    )
}
