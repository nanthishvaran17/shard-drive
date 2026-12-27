package com.drivepool.app.ui.screens.accounts

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.drivepool.app.data.auth.AppSignatureUtil
import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage
import com.drivepool.app.domain.model.formatBytes
import com.drivepool.app.ui.components.ConfirmDeleteDialog
import com.drivepool.app.ui.components.ErrorBanner
import com.drivepool.app.ui.components.StatusBanner
import com.drivepool.app.ui.components.StorageMeterCard

private val AvatarPalette = listOf(
    Color(0xFF1A73E8),
    Color(0xFF0F9D58),
    Color(0xFFE37400),
    Color(0xFF9334E6),
    Color(0xFFD93025)
)

@Composable
fun AccountsScreen(
    viewModel: AccountsViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var pendingRemove by remember { mutableStateOf<AccountStorage?>(null) }
    var showSetupGuide by remember(state.isOAuthConfigured) {
        mutableStateOf(!state.isOAuthConfigured)
    }
    var copiedNotice by remember { mutableStateOf<String?>(null) }

    val sha1 = remember(context) {
        AppSignatureUtil.getSigningSha1(context) ?: "Unavailable"
    }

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

        state.errorMessage?.let { msg ->
            item {
                ErrorBanner(
                    message = msg,
                    onDismiss = viewModel::dismissError
                )
            }
        }

        copiedNotice?.let { notice ->
            item {
                StatusBanner(message = notice, onDismiss = { copiedNotice = null })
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
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        viewModel.createSignInIntent()?.let { intent ->
                            runCatching { authLauncher.launch(intent) }
                                .onFailure {
                                    viewModel.reportError("No browser found on this device to complete Google Sign-In.")
                                }
                        }
                    },
                    enabled = !state.isBusy,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Add Account", style = MaterialTheme.typography.labelLarge)
                }

                OutlinedButton(
                    onClick = viewModel::refreshQuotas,
                    enabled = !state.isBusy && state.accounts.isNotEmpty(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh quotas")
                }

                OutlinedButton(
                    onClick = { showSetupGuide = !showSetupGuide },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = "OAuth setup help")
                }
            }
        }

        if (showSetupGuide) {
            item {
                OAuthSetupGuideCard(
                    isConfigured = state.isOAuthConfigured,
                    packageName = context.packageName,
                    sha1 = sha1,
                    onCopyPackage = {
                        clipboard.setText(AnnotatedString(context.packageName))
                        copiedNotice = "Copied package name: ${context.packageName}"
                    },
                    onCopySha1 = {
                        clipboard.setText(AnnotatedString(sha1))
                        copiedNotice = "Copied SHA-1 fingerprint."
                    },
                    onClose = { showSetupGuide = false }
                )
            }
        }

        if (state.accounts.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "No Google accounts connected yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Tap Connect Google Account above to sign in with your first Gmail account (15 GB free). Add 2 or 3 accounts to combine them into 30–45 GB in one place!",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        } else {
            itemsIndexed(state.accounts, key = { _, acc -> acc.accountId }) { index, account ->
                AccountCard(
                    account = account,
                    avatarColor = AvatarPalette[index % AvatarPalette.size],
                    onReauth = {
                        viewModel.createSignInIntent(account.email)?.let { intent ->
                            runCatching { authLauncher.launch(intent) }
                                .onFailure {
                                    viewModel.reportError("No browser found on this device to complete Google Sign-In.")
                                }
                        }
                    },
                    onRemoveClick = { pendingRemove = account }
                )
            }
        }
    }

    pendingRemove?.let { account ->
        ConfirmDeleteDialog(
            title = "Disconnect Account?",
            message = "Remove ${account.email} from DrivePool? Your files stay completely safe inside Google Drive under the DrivePool folder.",
            confirmLabel = "Disconnect",
            onConfirm = {
                viewModel.removeAccount(account.accountId)
                pendingRemove = null
            },
            onDismiss = { pendingRemove = null }
        )
    }
}

@Composable
private fun OAuthSetupGuideCard(
    isConfigured: Boolean,
    packageName: String,
    sha1: String,
    onCopyPackage: () -> Unit,
    onCopySha1: () -> Unit,
    onClose: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isConfigured) {
                MaterialTheme.colorScheme.surfaceVariant
            } else {
                MaterialTheme.colorScheme.tertiaryContainer
            }
        )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isConfigured) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = Color(0xFF0F9D58),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = if (isConfigured) "OAuth Ready • Setup Info" else "Quick Google Sign-In Setup",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                TextButton(onClick = onClose) { Text("Hide") }
            }

            Text(
                text = "1. In Google Cloud Console, enable Google Drive API and add every Gmail you want to pool under OAuth Consent Screen -> Test users.",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "2. Create an Android OAuth Client ID using these exact values:",
                style = MaterialTheme.typography.bodySmall
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Package: $packageName",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onCopyPackage) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SHA-1: $sha1",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onCopySha1) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy")
                }
            }
            if (!isConfigured) {
                Text(
                    text = "3. Paste GOOGLE_OAUTH_CLIENT_ID=...apps.googleusercontent.com in local.properties and rebuild the APK.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun AccountCard(
    account: AccountStorage,
    avatarColor: Color,
    onReauth: () -> Unit,
    onRemoveClick: () -> Unit
) {
    val usedFraction = if (account.totalBytes <= 0L) {
        0f
    } else {
        (account.usedBytes.toFloat() / account.totalBytes.toFloat()).coerceIn(0f, 1f)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(avatarColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = account.displayName.firstOrNull()?.uppercase() ?: "G",
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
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
                }

                IconButton(onClick = onRemoveClick) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Disconnect ${account.email}"
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { usedFraction },
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(6.dp))
            )
            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${formatBytes(account.usedBytes)} used • ${formatBytes(account.freeBytes)} free",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
                Button(onClick = onReauth) {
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
