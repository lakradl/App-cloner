package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cloner.CloneBuildProgress
import com.example.ui.AppDestination
import com.example.ui.ClonerUiEffect
import com.example.ui.ClonerUiState
import com.example.ui.ClonerViewModel
import com.example.ui.screens.CloneDetailSheet
import com.example.ui.screens.CloneStudioSheet
import com.example.ui.screens.CloneVaultScreen
import com.example.ui.screens.EngineDiagnosticsScreen
import com.example.ui.screens.InstalledAppsScreen
import com.example.ui.theme.MonoLabelStyle
import com.example.ui.theme.PrismCloneTheme

class MainActivity : ComponentActivity() {

    private val viewModel: ClonerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            PrismCloneTheme(darkTheme = uiState.darkTheme) {
                PrismCloneApp(
                    uiState = uiState,
                    viewModel = viewModel
                )
            }
        }
    }
}

private data class NavItem(
    val destination: AppDestination,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrismCloneApp(
    uiState: ClonerUiState,
    viewModel: ClonerViewModel
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showInstallPermissionDialog by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onResumeSync()
    }

    LaunchedEffect(Unit) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is ClonerUiEffect.ShowMessage -> {
                    snackbarHostState.showSnackbar(effect.message)
                }
                is ClonerUiEffect.LaunchIntent -> {
                    runCatching { context.startActivity(effect.intent) }
                        .onFailure {
                            snackbarHostState.showSnackbar("Unable to open system handler: ${it.localizedMessage}")
                        }
                }
                ClonerUiEffect.RequestInstallPermission -> {
                    showInstallPermissionDialog = true
                }
            }
        }
    }

    // Handle Android Back button cleanly across non-home destinations
    BackHandler(enabled = uiState.activeDestination != AppDestination.VAULT) {
        viewModel.selectDestination(AppDestination.VAULT)
    }

    val navItems = remember {
        listOf(
            NavItem(
                destination = AppDestination.VAULT,
                labelRes = R.string.nav_clones,
                selectedIcon = Icons.Rounded.Home,
                unselectedIcon = Icons.Outlined.Home
            ),
            NavItem(
                destination = AppDestination.APPS,
                labelRes = R.string.nav_apps,
                selectedIcon = Icons.AutoMirrored.Rounded.List,
                unselectedIcon = Icons.AutoMirrored.Outlined.List
            ),
            NavItem(
                destination = AppDestination.ENGINE,
                labelRes = R.string.nav_engine,
                selectedIcon = Icons.Rounded.Build,
                unselectedIcon = Icons.Outlined.Build
            )
        )
    }

    if (showInstallPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showInstallPermissionDialog = false },
            title = { Text("Allow App Clone Installation") },
            text = {
                Text(
                    "Android requires enabling 'Install unknown apps' for PrismClone so PackageInstaller can deploy your newly built independent clone APKs into their own OS sandboxes."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showInstallPermissionDialog = false
                        viewModel.openInstallPermissionSettings()
                    },
                    modifier = Modifier.testTag("dialog_open_install_settings")
                ) {
                    Text("Open Settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallPermissionDialog = false }) {
                    Text("Later")
                }
            }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    ),
                    title = {
                        val (titleRes, subtitleRes) = when (uiState.activeDestination) {
                            AppDestination.VAULT -> R.string.vault_title to R.string.vault_subtitle
                            AppDestination.APPS -> R.string.apps_title to R.string.apps_subtitle
                            AppDestination.ENGINE -> R.string.engine_title to R.string.engine_subtitle
                        }
                        Column {
                            Text(
                                text = stringResource(titleRes),
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                text = stringResource(subtitleRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { viewModel.toggleTheme() },
                            modifier = Modifier.testTag("toggle_theme_button")
                        ) {
                            Icon(
                                imageVector = if (uiState.darkTheme) Icons.Rounded.Star else Icons.Outlined.Star,
                                contentDescription = if (uiState.darkTheme) "Switch to light mode" else "Switch to dark mode"
                            )
                        }
                    }
                )
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp
                    ) {
                        navItems.forEach { item ->
                            val selected = uiState.activeDestination == item.destination
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.selectDestination(item.destination) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                modifier = Modifier.testTag("nav_${item.destination.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        Spacer(Modifier.height(12.dp))
                        navItems.forEach { item ->
                            val selected = uiState.activeDestination == item.destination
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.selectDestination(item.destination) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                modifier = Modifier.testTag("rail_${item.destination.route}")
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val contentModifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 720.dp)

                    when (uiState.activeDestination) {
                        AppDestination.VAULT -> {
                            CloneVaultScreen(
                                uiState = uiState,
                                onSelectFilter = viewModel::setVaultFilter,
                                onBrowseApps = { viewModel.selectDestination(AppDestination.APPS) },
                                onLaunchClone = viewModel::launchClone,
                                onInstallClone = viewModel::installClone,
                                onManageClone = viewModel::openManageClone,
                                modifier = contentModifier
                            )
                        }

                        AppDestination.APPS -> {
                            InstalledAppsScreen(
                                uiState = uiState,
                                onSearchQueryChange = viewModel::setAppsSearchQuery,
                                onSelectFilter = viewModel::setAppsFilter,
                                onRefresh = viewModel::refreshAll,
                                onSelectAppToClone = viewModel::openCloneStudio,
                                modifier = contentModifier
                            )
                        }

                        AppDestination.ENGINE -> {
                            EngineDiagnosticsScreen(
                                uiState = uiState,
                                onOpenInstallPermissionSettings = viewModel::openInstallPermissionSettings,
                                onRotateSigningKey = viewModel::rotateSigningKey,
                                onPurgeStagingApks = viewModel::purgeStagingApks,
                                modifier = contentModifier
                            )
                        }
                    }
                }
            }
        }

        // Active Cloning Build Progress Modal Overlay
        AnimatedVisibility(
            visible = uiState.activeBuildProgress != null,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            uiState.activeBuildProgress?.let { progress ->
                CloneBuildProgressOverlay(progress = progress)
            }
        }

        // Clone Studio Sheet
        uiState.studioTargetApp?.let { targetApp ->
            CloneStudioSheet(
                app = targetApp,
                existingCloneCount = uiState.cloneCountBySourcePackage[targetApp.packageName] ?: 0,
                availableStorageBytes = uiState.engineInfo.storage.availableBytes,
                onDismiss = viewModel::closeCloneStudio,
                onStartClone = viewModel::startBatchClone
            )
        }

        // Clone Detail Management Sheet
        uiState.managedClone?.let { managed ->
            CloneDetailSheet(
                clone = managed,
                onDismiss = viewModel::closeManageClone,
                onLaunch = { viewModel.launchClone(managed) },
                onInstall = { viewModel.installClone(managed) },
                onOpenSettings = { viewModel.openCloneSettings(managed) },
                onExportApk = { viewModel.exportCloneApk(managed) },
                onCloneAnother = { viewModel.cloneAnotherInstanceOf(managed) },
                onSaveMetadata = { label, note, color ->
                    viewModel.updateCloneMetadata(managed.clonePackageName, label, note, color)
                },
                onUninstallFromOs = { viewModel.uninstallClone(managed) },
                onDeleteRecord = { viewModel.deleteCloneRecord(managed) }
            )
        }
    }
}

@Composable
private fun CloneBuildProgressOverlay(progress: CloneBuildProgress) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.68f))
            .padding(24.dp)
            .testTag("clone_build_progress_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "BUILDING CLONE ${progress.currentInstanceIndex} OF ${progress.totalInstances}",
                    style = MonoLabelStyle,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = progress.currentLabel,
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = progress.stage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { progress.fraction.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
                Text(
                    text = "${(progress.fraction * 100).toInt()}% • Rewriting AXML, ZipAligning & Signing v2",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
