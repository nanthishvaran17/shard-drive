package com.drivepool.app.ui.navigation

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.drivepool.app.DrivePoolApp
import com.drivepool.app.data.local.entity.TransferState
import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.ui.components.DrivePoolBrandHeader
import com.drivepool.app.ui.screens.accounts.AccountsScreen
import com.drivepool.app.ui.screens.accounts.AccountsViewModel
import com.drivepool.app.ui.screens.backup.BackupScreen
import com.drivepool.app.ui.screens.backup.BackupViewModel
import com.drivepool.app.ui.screens.files.FilesScreen
import com.drivepool.app.ui.screens.files.FilesViewModel
import com.drivepool.app.ui.screens.lock.LockScreen
import com.drivepool.app.ui.screens.preview.FilePreviewScreen
import com.drivepool.app.ui.screens.tools.ToolsScreen
import com.drivepool.app.ui.screens.tools.ToolsViewModel
import com.drivepool.app.ui.screens.transfers.TransfersScreen
import com.drivepool.app.ui.screens.transfers.TransfersViewModel

private object Routes {
    const val FILES = "files"
    const val BACKUP = "backup"
    const val TRANSFERS = "transfers"
    const val TOOLS = "tools"
    const val ACCOUNTS = "accounts"
    const val PREVIEW = "preview/{fileId}/{fileName}/{mimeType}/{size}"

    fun preview(fileId: String, fileName: String, mimeType: String, size: Long): String =
        "preview/${Uri.encode(fileId)}/${Uri.encode(fileName)}/${Uri.encode(mimeType)}/$size"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DrivePoolNavHost(container: DrivePoolApp.AppContainer) {
    val isLocked by container.appLockManager.isLocked.collectAsStateWithLifecycle()
    val securitySettings by container.appLockManager.settings.collectAsStateWithLifecycle()

    if (isLocked) {
        LockScreen(
            appLockManager = container.appLockManager,
            biometricEnabled = securitySettings.biometricEnabled
        )
        return
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val appContext = LocalContext.current.applicationContext

    val showChrome = currentRoute in setOf(
        Routes.FILES,
        Routes.BACKUP,
        Routes.TRANSFERS,
        Routes.TOOLS,
        Routes.ACCOUNTS
    )

    val filesVm: FilesViewModel = viewModel(
        factory = FilesViewModel.Factory(
            container.storagePoolRepository,
            container.accountRepository,
            container.transferScheduler
        )
    )
    val backupVm: BackupViewModel = viewModel(
        factory = BackupViewModel.Factory(
            appContext,
            container.database.backupDao(),
            container.backupSettingsStore,
            container.transferScheduler
        )
    )
    val transfersVm: TransfersViewModel = viewModel(
        factory = TransfersViewModel.Factory(
            container.database.transferDao(),
            container.transferScheduler
        )
    )
    val toolsVm: ToolsViewModel = viewModel(
        factory = ToolsViewModel.Factory(
            container.storagePoolRepository,
            container.appLockManager,
            container.transferScheduler
        )
    )
    val accountsVm: AccountsViewModel = viewModel(
        factory = AccountsViewModel.Factory(
            container.accountRepository,
            container.storagePoolRepository
        )
    )

    val transferJobs by transfersVm.jobs.collectAsStateWithLifecycle()
    val accountsState by accountsVm.uiState.collectAsStateWithLifecycle()
    val activeTransferCount = transferJobs.count {
        it.state == TransferState.QUEUED.name ||
            it.state == TransferState.RUNNING.name ||
            it.state == TransferState.PAUSED_RETRY.name
    }
    val accountWarning = accountsState.summary.isLowSpaceAlert ||
        accountsState.accounts.any { it.status == AccountStatus.NEEDS_REAUTH }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (showChrome) {
                Column {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        title = {
                            val subtitle = when (currentRoute) {
                                Routes.BACKUP -> "Photo & Video Backup"
                                Routes.TRANSFERS -> "Background Transfers"
                                Routes.TOOLS -> "Pool Tools & Security"
                                Routes.ACCOUNTS -> "Connected Accounts"
                                else -> "Unified Multi-Drive Storage"
                            }
                            DrivePoolBrandHeader(
                                title = "DrivePool",
                                subtitle = subtitle
                            )
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        },
        bottomBar = {
            if (showChrome) {
                val navItemColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        NavigationBarItem(
                            selected = currentRoute == Routes.FILES,
                            colors = navItemColors,
                            onClick = {
                                navController.navigate(Routes.FILES) {
                                    launchSingleTop = true
                                    popUpTo(Routes.FILES)
                                }
                            },
                            icon = { Icon(Icons.Default.Folder, contentDescription = null) },
                            label = { Text("Files", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                        )
                        NavigationBarItem(
                            selected = currentRoute == Routes.BACKUP,
                            colors = navItemColors,
                            onClick = {
                                navController.navigate(Routes.BACKUP) { launchSingleTop = true }
                            },
                            icon = { Icon(Icons.Default.Backup, contentDescription = null) },
                            label = { Text("Backup", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                        )
                        NavigationBarItem(
                            selected = currentRoute == Routes.TRANSFERS,
                            colors = navItemColors,
                            onClick = {
                                navController.navigate(Routes.TRANSFERS) { launchSingleTop = true }
                            },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (activeTransferCount > 0) {
                                            Badge { Text(activeTransferCount.toString()) }
                                        }
                                    }
                                ) {
                                    Icon(Icons.Default.SwapVert, contentDescription = null)
                                }
                            },
                            label = { Text("Transfers", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                        )
                        NavigationBarItem(
                            selected = currentRoute == Routes.TOOLS,
                            colors = navItemColors,
                            onClick = {
                                navController.navigate(Routes.TOOLS) { launchSingleTop = true }
                            },
                            icon = { Icon(Icons.Default.Build, contentDescription = null) },
                            label = { Text("Tools", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                        )
                        NavigationBarItem(
                            selected = currentRoute == Routes.ACCOUNTS,
                            colors = navItemColors,
                            onClick = {
                                navController.navigate(Routes.ACCOUNTS) { launchSingleTop = true }
                            },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (accountWarning) {
                                            Badge()
                                        }
                                    }
                                ) {
                                    Icon(Icons.Default.AccountCircle, contentDescription = null)
                                }
                            },
                            label = { Text("Accounts", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.FILES,
            modifier = Modifier.padding(padding)
        ) {
            composable(Routes.FILES) {
                FilesScreen(
                    viewModel = filesVm,
                    onPreviewFile = { file ->
                        navController.navigate(
                            Routes.preview(file.id, file.name, file.mimeType, file.totalSize)
                        )
                    },
                    onGoToAccounts = {
                        navController.navigate(Routes.ACCOUNTS) { launchSingleTop = true }
                    }
                )
            }

            composable(Routes.BACKUP) {
                BackupScreen(viewModel = backupVm)
            }

            composable(Routes.TRANSFERS) {
                TransfersScreen(viewModel = transfersVm)
            }

            composable(Routes.TOOLS) {
                ToolsScreen(viewModel = toolsVm)
            }

            composable(Routes.ACCOUNTS) {
                AccountsScreen(viewModel = accountsVm)
            }

            composable(
                route = Routes.PREVIEW,
                arguments = listOf(
                    navArgument("fileId") { type = NavType.StringType },
                    navArgument("fileName") { type = NavType.StringType },
                    navArgument("mimeType") { type = NavType.StringType },
                    navArgument("size") { type = NavType.LongType }
                )
            ) { entry ->
                val args = entry.arguments!!
                FilePreviewScreen(
                    fileId = Uri.decode(args.getString("fileId").orEmpty()),
                    fileName = Uri.decode(args.getString("fileName").orEmpty()),
                    mimeType = Uri.decode(args.getString("mimeType").orEmpty()),
                    fileSize = args.getLong("size"),
                    poolRepository = container.storagePoolRepository,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
