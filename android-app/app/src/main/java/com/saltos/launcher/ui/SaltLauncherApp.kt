// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Login
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.saltos.launcher.nativebridge.NativeBridge
import com.saltos.launcher.plugins.PluginSource
import com.saltos.launcher.plugins.PluginValidationStatus
import com.saltos.launcher.plugins.RendererPluginDescriptor
import com.saltos.launcher.runtime.InstalledRuntime
import com.saltos.launcher.runtime.RuntimeArchiveFormat
import com.saltos.launcher.runtime.RuntimeInstallProgress
import com.saltos.launcher.viewmodel.AuthUiState
import com.saltos.launcher.viewmodel.ErrorActionHint
import com.saltos.launcher.viewmodel.LaunchErrorBanner
import com.saltos.launcher.viewmodel.LaunchPhaseState
import com.saltos.launcher.viewmodel.LauncherEvent
import com.saltos.launcher.viewmodel.LauncherUiState
import com.saltos.launcher.viewmodel.LauncherViewModel
import com.saltos.mcengine.instance.InstanceConfig
import com.saltos.mcengine.manifest.VersionSummary
import com.saltos.mcengine.modloaders.InstalledMod
import com.saltos.mcengine.modloaders.ModloaderType
import com.saltos.mcengine.modloaders.ModloaderVersionInfo
import kotlin.math.roundToInt

enum class SaltDestination(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    PLAY("play", "Play", Icons.Outlined.PlayArrow),
    MODS("mods", "Mods", Icons.Outlined.Extension),
    RUNTIMES("runtimes", "Runtimes", Icons.Outlined.Memory),
    SETTINGS("settings", "Account", Icons.Outlined.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SaltLauncherApp(
    viewModel: LauncherViewModel,
    onRequestImportRuntime: () -> Unit,
    onRequestImportPlugin: () -> Unit,
    onRequestImportMod: () -> Unit,
    onStartGameActivity: (Intent) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is LauncherEvent.ShowSnackbar -> snackbarHostState.showSnackbar(event.message)
                is LauncherEvent.StartGameActivity -> onStartGameActivity(event.intent)
            }
        }
    }

    fun navigateTo(destination: SaltDestination) {
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: SaltDestination.PLAY.route

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SaltPalette.Obsidian)
    ) {
        ArchCodeRainBackground(modifier = Modifier.fillMaxSize())

        Scaffold(
            containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    if (NativeBridge.isLibraryLoaded) SaltPalette.SaltEmerald
                                    else SaltPalette.SaltAmber
                                )
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "SaltOS Launcher",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = if (NativeBridge.isCoreInitialized) "Rust Core Online"
                                else if (NativeBridge.isLibraryLoaded) "Rust Core Loaded"
                                else "Rust Core Standby",
                                style = MaterialTheme.typography.labelSmall,
                                color = SaltPalette.TextSecondary
                            )
                        }
                    }
                },
                actions = {
                    val auth = uiState.authState
                    val badgeLabel = when (auth) {
                        is AuthUiState.SignedIn -> auth.username
                        is AuthUiState.DeviceCodePending -> "Pending..."
                        is AuthUiState.RequestingCode -> "Signing in..."
                        AuthUiState.SignedOut -> "Sign In"
                    }
                    val badgeTint = when (auth) {
                        is AuthUiState.SignedIn -> SaltPalette.SaltEmerald
                        is AuthUiState.DeviceCodePending, is AuthUiState.RequestingCode -> SaltPalette.SaltAmber
                        AuthUiState.SignedOut -> SaltPalette.SaltCyan
                    }
                    Surface(
                        onClick = { navigateTo(SaltDestination.SETTINGS) },
                        shape = RoundedCornerShape(10.dp),
                        color = badgeTint.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, badgeTint.copy(alpha = 0.45f)),
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Person,
                                contentDescription = null,
                                tint = badgeTint,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeTint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xCC05070A)
                )
            )
        },
        bottomBar = {
            Surface(
                color = Color(0xE60B0E14),
                border = BorderStroke(1.dp, SaltPalette.CardBorder)
            ) {
                NavigationBar(
                    containerColor = Color.Transparent,
                    tonalElevation = 0.dp
                ) {
                    SaltDestination.entries.forEach { destination ->
                        val selected = currentRoute == destination.route
                        NavigationBarItem(
                            selected = selected,
                            onClick = { navigateTo(destination) },
                            icon = { Icon(destination.icon, contentDescription = destination.label) },
                            label = { Text(destination.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = SaltDestination.PLAY.route,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            composable(SaltDestination.PLAY.route) {
                PlayInstancesScreen(
                    uiState = uiState,
                    onSelectInstance = viewModel::selectInstance,
                    onLaunchClicked = viewModel::launchSelectedInstance,
                    onCancelLaunch = viewModel::cancelLaunch,
                    onDismissError = viewModel::dismissLaunchError,
                    onErrorAction = { hint ->
                        when (hint) {
                            ErrorActionHint.OPEN_ACCOUNT -> navigateTo(SaltDestination.SETTINGS)
                            ErrorActionHint.OPEN_RUNTIMES -> navigateTo(SaltDestination.RUNTIMES)
                            ErrorActionHint.OPEN_MODS -> navigateTo(SaltDestination.MODS)
                            ErrorActionHint.NONE -> Unit
                        }
                    },
                    onCreateInstance = viewModel::createInstance,
                    onDuplicateInstance = viewModel::duplicateInstance,
                    onDeleteInstance = viewModel::deleteInstance,
                    onRefreshVersions = viewModel::refreshMojangVersions,
                    onLoadLoaderVersions = viewModel::loadModloaderVersions
                )
            }

            composable(SaltDestination.MODS.route) {
                ModloadersAndModsScreen(
                    selectedInstance = uiState.selectedInstance,
                    availableLoaderVersions = uiState.availableLoaderVersions,
                    isLoadingLoaderVersions = uiState.isLoadingLoaderVersions,
                    mods = uiState.selectedInstanceMods,
                    onSelectModloader = { type, version ->
                        viewModel.updateSelectedInstanceModloader(type, version)
                    },
                    onRequestImportMod = onRequestImportMod,
                    onRefreshMods = viewModel::refreshSelectedInstanceMods,
                    onToggleMod = viewModel::toggleModEnabled,
                    onRemoveMod = viewModel::removeMod,
                    onGoToPlay = { navigateTo(SaltDestination.PLAY) }
                )
            }

            composable(SaltDestination.RUNTIMES.route) {
                RuntimesAndPluginsScreen(
                    primaryAbi = uiState.primaryAbi,
                    onImportRuntimeFile = onRequestImportRuntime,
                    selectedInstance = uiState.selectedInstance,
                    installedRuntimes = uiState.installedRuntimes,
                    runtimeInstallProgress = uiState.runtimeInstallProgress,
                    discoveredPlugins = uiState.discoveredPlugins,
                    activePluginId = uiState.activePluginId,
                    onRefresh = viewModel::refreshRuntimesAndPlugins,
                    onInstallRuntime = viewModel::installRuntimePackage,
                    onCancelRuntimeInstall = viewModel::cancelRuntimeInstall,
                    onDismissRuntimeInstall = viewModel::dismissRuntimeInstallStatus,
                    onAssignRuntime = viewModel::assignRuntimeToSelectedInstance,
                    onRemoveRuntime = viewModel::removeRuntimePackage,
                    onImportPlugin = onRequestImportPlugin,
                    onActivatePlugin = { plugin -> viewModel.activatePlugin(plugin.id) },
                    onRemoveImportedPlugin = viewModel::removeImportedPlugin
                )
            }

            composable(SaltDestination.SETTINGS.route) {
                AccountAndSettingsScreen(
                    uiState = uiState,
                    onStartSignIn = viewModel::startDeviceCodeSignIn,
                    onCancelSignIn = viewModel::cancelDeviceCodeSignIn,
                    onRefreshSession = viewModel::refreshAccountSession,
                    onSignOut = viewModel::signOut,
                    onUpdateClientId = viewModel::updateMsaClientId,
                    onUpdateHeapMb = viewModel::updateHeapAllocation,
                    onUpdateFramePacing = viewModel::updateFramePacing,
                    onUpdateTargetFps = viewModel::updateTargetFps,
                    onUpdateOfflineFallback = viewModel::updateAllowOfflineFallback
                )
            }
        }
    }
    }
}

// -----------------------------------------------------------------------------
// 1. Play / Instances
// -----------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayInstancesScreen(
    uiState: LauncherUiState,
    onSelectInstance: (String) -> Unit,
    onLaunchClicked: () -> Unit,
    onCancelLaunch: () -> Unit,
    onDismissError: () -> Unit,
    onErrorAction: (ErrorActionHint) -> Unit,
    onCreateInstance: (
        name: String,
        mcVersion: String,
        loaderType: ModloaderType,
        loaderVersion: String?,
        maxHeapMb: Int,
        runtimeId: String?,
        rendererPluginId: String?
    ) -> Unit,
    onDuplicateInstance: (String) -> Unit,
    onDeleteInstance: (String) -> Unit,
    onRefreshVersions: () -> Unit,
    onLoadLoaderVersions: (ModloaderType, String) -> Unit
) {
    var showNewInstanceDialog by remember { mutableStateOf(false) }
    var pendingDeleteInstance by remember { mutableStateOf<InstanceConfig?>(null) }
    val selectedInstance = uiState.selectedInstance

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (uiState.launchError != null) {
            item(key = "launch-error") {
                LaunchErrorCard(
                    banner = uiState.launchError,
                    onAction = onErrorAction,
                    onDismiss = onDismissError
                )
            }
        }

        item(key = "active-hero") {
            if (selectedInstance != null) {
                val boundRuntime = uiState.installedRuntimes.firstOrNull { it.id == selectedInstance.selectedRuntimeId }
                val boundPlugin = uiState.discoveredPlugins.firstOrNull { it.id == selectedInstance.selectedRendererPluginId }
                    ?: uiState.activePlugin

                Card(
                    shape = RoundedCornerShape(8.dp),
                    colors = CardDefaults.cardColors(containerColor = SaltPalette.ElevatedSlate),
                    border = BorderStroke(1.dp, SaltPalette.CardBorder)
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(
                            text = "ACTIVE INSTANCE",
                            style = MaterialTheme.typography.labelSmall,
                            color = SaltPalette.SaltCyan
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = selectedInstance.name,
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            StatusBadge("MC ${selectedInstance.minecraftVersion}", SaltPalette.SaltCyan)
                            StatusBadge(
                                text = formatModloaderLabel(selectedInstance.modloaderType, selectedInstance.modloaderVersion),
                                tint = SaltPalette.SaltIndigo
                            )
                            StatusBadge("${selectedInstance.memoryAllocation.maxMb} MB", SaltPalette.SaltEmerald)
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Runtime: ${boundRuntime?.displayName ?: selectedInstance.selectedRuntimeId}\n" +
                                "Renderer: ${boundPlugin?.displayName ?: "No external plugin active"}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SaltPalette.TextSecondary
                        )

                        if (uiState.launchState.isBusy) {
                            Spacer(modifier = Modifier.height(14.dp))
                            LaunchProgressPanel(
                                state = uiState.launchState,
                                onCancel = onCancelLaunch
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = onLaunchClicked,
                            enabled = !uiState.launchState.isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, SaltPalette.CardBorder),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SaltPalette.ActionWhite,
                                contentColor = SaltPalette.ActionBlack
                            )
                        ) {
                            if (uiState.launchState.isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = SaltPalette.SaltCyan
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text("Preparing Launch...", fontWeight = FontWeight.Bold)
                            } else {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Launch Instance", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            } else {
                Card(
                    shape = RoundedCornerShape(8.dp),
                    colors = CardDefaults.cardColors(containerColor = SaltPalette.ElevatedSlate),
                    border = BorderStroke(1.dp, SaltPalette.CardBorder)
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(
                            text = "NO INSTANCES YET",
                            style = MaterialTheme.typography.labelSmall,
                            color = SaltPalette.SaltCyan
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Create your first isolated Minecraft instance",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Choose any official Mojang version with Vanilla, Fabric, Quilt, NeoForge, or Forge.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SaltPalette.TextSecondary
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = { showNewInstanceDialog = true },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, SaltPalette.CardBorder),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SaltPalette.ActionWhite,
                                contentColor = SaltPalette.ActionBlack
                            )
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Create Instance", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item(key = "instances-header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Instances (${uiState.instances.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = SaltPalette.TextSecondary
                )
                OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(containerColor = SaltPalette.ActionWhite, contentColor = SaltPalette.ActionBlack),
        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                    onClick = { showNewInstanceDialog = true },
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("New Instance")
                }
            }
        }

        items(uiState.instances, key = { it.id }) { instance ->
            val isSelected = instance.id == uiState.selectedInstanceId
            Card(
                onClick = { onSelectInstance(instance.id) },
                shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelected) SaltPalette.ElevatedSlate else SaltPalette.DeepSlate
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isSelected) SaltPalette.SaltCyan else SaltPalette.CardBorder
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = instance.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (isSelected) {
                                Spacer(modifier = Modifier.width(8.dp))
                                StatusBadge("Selected", SaltPalette.SaltCyan)
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${formatModloaderLabel(instance.modloaderType, instance.modloaderVersion)} • " +
                                "MC ${instance.minecraftVersion} • ${instance.memoryAllocation.maxMb} MB",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SaltPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { onDuplicateInstance(instance.id) }) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = "Duplicate instance",
                                tint = SaltPalette.TextSecondary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        IconButton(onClick = { pendingDeleteInstance = instance }) {
                            Icon(
                                imageVector = Icons.Outlined.Delete,
                                contentDescription = "Delete instance",
                                tint = SaltPalette.SaltCoral,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showNewInstanceDialog) {
        NewInstanceDialog(
            availableVersions = uiState.availableVersions,
            latestRelease = uiState.latestReleaseVersion,
            isLoadingVersions = uiState.isLoadingVersions,
            availableLoaderVersions = uiState.availableLoaderVersions,
            isLoadingLoaderVersions = uiState.isLoadingLoaderVersions,
            installedRuntimes = uiState.installedRuntimes,
            defaultHeapMb = uiState.defaultHeapMb,
            onRefreshVersions = onRefreshVersions,
            onLoadLoaderVersions = onLoadLoaderVersions,
            onDismiss = { showNewInstanceDialog = false },
            onConfirm = { name, mcVer, loader, loaderVer, heapMb, runtimeId ->
                onCreateInstance(name, mcVer, loader, loaderVer, heapMb, runtimeId, uiState.activePluginId)
                showNewInstanceDialog = false
            }
        )
    }

    pendingDeleteInstance?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteInstance = null },
            containerColor = SaltPalette.ElevatedSlate,
            title = { Text("Delete Instance?") },
            text = {
                Text(
                    "Permanently delete \"${target.name}\" and its isolated mods, configs, and saves?",
                    color = SaltPalette.TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteInstance(target.id)
                        pendingDeleteInstance = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SaltPalette.SaltCoral,
                        contentColor = Color(0xFF2B0707)
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteInstance = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun LaunchErrorCard(
    banner: LaunchErrorBanner,
    onAction: (ErrorActionHint) -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = SaltPalette.SaltCoral.copy(alpha = 0.12f)),
        border = BorderStroke(1.dp, SaltPalette.SaltCoral.copy(alpha = 0.55f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Warning,
                        contentDescription = null,
                        tint = SaltPalette.SaltCoral,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = banner.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = SaltPalette.SaltCoral
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Dismiss",
                        tint = SaltPalette.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = banner.message,
                style = MaterialTheme.typography.bodyMedium,
                color = SaltPalette.TextPrimary
            )
            if (banner.actionHint != ErrorActionHint.NONE) {
                Spacer(modifier = Modifier.height(10.dp))
                val actionText = when (banner.actionHint) {
                    ErrorActionHint.OPEN_ACCOUNT -> "Open Account"
                    ErrorActionHint.OPEN_RUNTIMES -> "Open Runtimes & Plugins"
                    ErrorActionHint.OPEN_MODS -> "Open Mods"
                    ErrorActionHint.NONE -> ""
                }
                OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(containerColor = SaltPalette.ActionWhite, contentColor = SaltPalette.ActionBlack),
        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                    onClick = { onAction(banner.actionHint) },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(actionText)
                }
            }
        }
    }
}

@Composable
private fun LaunchProgressPanel(
    state: LaunchPhaseState,
    onCancel: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = SaltPalette.DeepSlate,
        border = BorderStroke(1.dp, SaltPalette.CardBorder)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val label = when (state) {
                    is LaunchPhaseState.Preflight -> state.message
                    is LaunchPhaseState.ResolvingProfile -> state.message
                    is LaunchPhaseState.VerifyingAssets -> state.message
                    is LaunchPhaseState.DownloadingAssets ->
                        "Downloading ${state.completedFiles}/${state.totalFiles} • ${formatBytes(state.downloadedBytes)} / ${formatBytes(state.totalBytes)}"
                    is LaunchPhaseState.PreparingSession -> state.message
                    LaunchPhaseState.Idle -> ""
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = SaltPalette.SaltCyan,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                TextButton(onClick = onCancel) {
                    Text("Cancel", color = SaltPalette.SaltCoral)
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            if (state is LaunchPhaseState.DownloadingAssets) {
                LinearProgressIndicator(
                    progress = { state.fraction },
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                    color = SaltPalette.SaltCyan,
                    trackColor = SaltPalette.CardBorder
                )
                state.currentFile?.let { file ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = file,
                        style = MaterialTheme.typography.labelSmall,
                        color = SaltPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                    color = SaltPalette.SaltCyan,
                    trackColor = SaltPalette.CardBorder
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewInstanceDialog(
    availableVersions: List<VersionSummary>,
    latestRelease: String?,
    isLoadingVersions: Boolean,
    availableLoaderVersions: List<ModloaderVersionInfo>,
    isLoadingLoaderVersions: Boolean,
    installedRuntimes: List<InstalledRuntime>,
    defaultHeapMb: Int,
    onRefreshVersions: () -> Unit,
    onLoadLoaderVersions: (ModloaderType, String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (
        name: String,
        mcVersion: String,
        loaderType: ModloaderType,
        loaderVersion: String?,
        maxHeapMb: Int,
        runtimeId: String?
    ) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var includeSnapshots by remember { mutableStateOf(false) }
    val filteredVersions = remember(availableVersions, includeSnapshots) {
        if (includeSnapshots) availableVersions.take(24)
        else availableVersions.filter { it.type == "release" }.take(24)
    }
    var selectedMcVersion by remember(latestRelease) {
        mutableStateOf(latestRelease ?: filteredVersions.firstOrNull()?.id ?: "1.21.4")
    }
    var selectedLoader by remember { mutableStateOf(ModloaderType.VANILLA) }
    var selectedLoaderVersion by remember { mutableStateOf<String?>(null) }
    var selectedRuntimeId by remember(installedRuntimes) {
        mutableStateOf(installedRuntimes.firstOrNull()?.id)
    }
    var heapMb by remember { mutableFloatStateOf(defaultHeapMb.toFloat()) }

    LaunchedEffect(selectedLoader, selectedMcVersion) {
        selectedLoaderVersion = null
        if (selectedLoader != ModloaderType.VANILLA && selectedMcVersion.isNotBlank()) {
            onLoadLoaderVersions(selectedLoader, selectedMcVersion)
        }
    }

    LaunchedEffect(availableLoaderVersions) {
        if (selectedLoader != ModloaderType.VANILLA && selectedLoaderVersion == null) {
            selectedLoaderVersion = availableLoaderVersions.firstOrNull { it.stable }?.loaderVersion
                ?: availableLoaderVersions.firstOrNull()?.loaderVersion
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SaltPalette.ElevatedSlate,
        title = { Text("New Instance") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Instance Name") },
                    placeholder = { Text("e.g. SaltOS Survival") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Minecraft Version", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = includeSnapshots,
                            onClick = { includeSnapshots = !includeSnapshots },
                            label = { Text("Snapshots") }
                        )
                        IconButton(onClick = onRefreshVersions) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Refresh versions", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                OutlinedTextField(
                    value = selectedMcVersion,
                    onValueChange = { selectedMcVersion = it },
                    label = { Text("Version ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (isLoadingVersions) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = SaltPalette.SaltCyan)
                } else if (filteredVersions.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        filteredVersions.take(12).forEach { ver ->
                            FilterChip(
                                selected = selectedMcVersion == ver.id,
                                onClick = { selectedMcVersion = ver.id },
                                label = { Text(ver.id) }
                            )
                        }
                    }
                }

                Text("Modloader", style = MaterialTheme.typography.titleMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ModloaderType.entries.forEach { loader ->
                        FilterChip(
                            selected = selectedLoader == loader,
                            onClick = { selectedLoader = loader },
                            label = { Text(loader.displayTitle()) }
                        )
                    }
                }

                if (selectedLoader != ModloaderType.VANILLA) {
                    if (isLoadingLoaderVersions) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "Loading ${selectedLoader.displayTitle()} versions...",
                                style = MaterialTheme.typography.labelMedium,
                                color = SaltPalette.TextSecondary
                            )
                        }
                    } else if (availableLoaderVersions.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            availableLoaderVersions.take(10).forEach { info ->
                                FilterChip(
                                    selected = selectedLoaderVersion == info.loaderVersion,
                                    onClick = { selectedLoaderVersion = info.loaderVersion },
                                    label = { Text(info.loaderVersion) }
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "No ${selectedLoader.displayTitle()} builds found for MC $selectedMcVersion.",
                            style = MaterialTheme.typography.labelSmall,
                            color = SaltPalette.SaltAmber
                        )
                    }
                }

                if (installedRuntimes.isNotEmpty()) {
                    Text("JDK Runtime", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        installedRuntimes.forEach { rt ->
                            FilterChip(
                                selected = selectedRuntimeId == rt.id,
                                onClick = { selectedRuntimeId = rt.id },
                                label = { Text("${rt.displayName} (J${rt.javaVersion})") }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Max Heap", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "${heapMb.roundToInt()} MB",
                        style = MaterialTheme.typography.labelMedium,
                        color = SaltPalette.SaltCyan
                    )
                }
                Slider(
                    value = heapMb,
                    onValueChange = { heapMb = (it / 256f).roundToInt() * 256f },
                    valueRange = 1024f..8192f,
                    steps = 27
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val effectiveName = name.trim().ifEmpty {
                        "${selectedLoader.displayTitle()} $selectedMcVersion"
                    }
                    onConfirm(
                        effectiveName,
                        selectedMcVersion.trim(),
                        selectedLoader,
                        selectedLoaderVersion,
                        heapMb.roundToInt(),
                        selectedRuntimeId
                    )
                },
                enabled = selectedMcVersion.isNotBlank()
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

// -----------------------------------------------------------------------------
// 2. Modloaders & Mods
// -----------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModloadersAndModsScreen(
    selectedInstance: InstanceConfig?,
    availableLoaderVersions: List<ModloaderVersionInfo>,
    isLoadingLoaderVersions: Boolean,
    mods: List<InstalledMod>,
    onSelectModloader: (ModloaderType, String?) -> Unit,
    onRequestImportMod: () -> Unit,
    onRefreshMods: () -> Unit,
    onToggleMod: (fileName: String, enabled: Boolean) -> Unit,
    onRemoveMod: (fileName: String) -> Unit,
    onGoToPlay: () -> Unit
) {
    if (selectedInstance == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                border = BorderStroke(1.dp, SaltPalette.CardBorder)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("No Active Instance", style = MaterialTheme.typography.titleLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Create or select an instance on the Play tab to configure its modloader and manage isolated .jar mods.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SaltPalette.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Button(onClick = onGoToPlay, shape = RoundedCornerShape(6.dp)) {
                        Text("Go to Instances")
                    }
                }
            }
        }
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(containerColor = SaltPalette.ElevatedSlate),
                border = BorderStroke(1.dp, SaltPalette.CardBorder)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "ACTIVE INSTANCE MODLOADER",
                        style = MaterialTheme.typography.labelSmall,
                        color = SaltPalette.SaltCyan
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(selectedInstance.name, style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "Minecraft ${selectedInstance.minecraftVersion} • " +
                            formatModloaderLabel(selectedInstance.modloaderType, selectedInstance.modloaderVersion),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SaltPalette.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ModloaderType.entries.forEach { loader ->
                            FilterChip(
                                selected = selectedInstance.modloaderType == loader,
                                onClick = {
                                    val versionToKeep = if (loader == selectedInstance.modloaderType) {
                                        selectedInstance.modloaderVersion
                                    } else {
                                        null
                                    }
                                    onSelectModloader(loader, versionToKeep)
                                },
                                label = { Text(loader.displayTitle()) }
                            )
                        }
                    }

                    if (selectedInstance.modloaderType != ModloaderType.VANILLA) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "${selectedInstance.modloaderType.displayTitle()} Loader Version",
                            style = MaterialTheme.typography.labelMedium,
                            color = SaltPalette.TextSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        if (isLoadingLoaderVersions) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = SaltPalette.SaltCyan
                            )
                        } else if (availableLoaderVersions.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                availableLoaderVersions.take(15).forEach { info ->
                                    FilterChip(
                                        selected = selectedInstance.modloaderVersion == info.loaderVersion,
                                        onClick = {
                                            onSelectModloader(selectedInstance.modloaderType, info.loaderVersion)
                                        },
                                        label = {
                                            Text(
                                                if (info.stable) info.loaderVersion
                                                else "${info.loaderVersion} (beta)"
                                            )
                                        }
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "No loader builds available for MC ${selectedInstance.minecraftVersion}.",
                                style = MaterialTheme.typography.labelSmall,
                                color = SaltPalette.SaltAmber
                            )
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Installed Mods (${mods.size})", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "Isolated mods/ directory for ${selectedInstance.name}",
                        style = MaterialTheme.typography.labelSmall,
                        color = SaltPalette.TextSecondary
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onRefreshMods) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh mods")
                    }
                    OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(containerColor = SaltPalette.ActionWhite, contentColor = SaltPalette.ActionBlack),
        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                        onClick = onRequestImportMod,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add .jar")
                    }
                }
            }
        }

        if (mods.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(8.dp),
                    colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                    border = BorderStroke(1.dp, SaltPalette.CardBorder)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("No mods installed in this instance", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Tap Add .jar to import mod archives into this instance's isolated mods/ directory.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SaltPalette.TextSecondary
                        )
                    }
                }
            }
        } else {
            items(mods, key = { it.fileName }) { mod ->
                Card(
                    shape = RoundedCornerShape(6.dp),
                    colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                    border = BorderStroke(
                        1.dp,
                        if (mod.enabled) SaltPalette.CardBorder else SaltPalette.CardBorder.copy(alpha = 0.5f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mod.fileName.removeSuffix(".disabled"),
                                style = MaterialTheme.typography.titleMedium,
                                color = if (mod.enabled) SaltPalette.TextPrimary else SaltPalette.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${formatBytes(mod.sizeBytes)} • SHA-256 ${mod.sha256.take(10)}…",
                                style = MaterialTheme.typography.labelSmall,
                                color = SaltPalette.TextSecondary
                            )
                        }
                        Switch(
                            checked = mod.enabled,
                            onCheckedChange = { checked -> onToggleMod(mod.fileName, checked) }
                        )
                        IconButton(onClick = { onRemoveMod(mod.fileName) }) {
                            Icon(
                                imageVector = Icons.Outlined.Delete,
                                contentDescription = "Remove mod",
                                tint = SaltPalette.SaltCoral,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 3. Runtimes & Renderer Plugins
// -----------------------------------------------------------------------------

@Composable
private fun RuntimesAndPluginsScreen(
    primaryAbi: String,
    onImportRuntimeFile: () -> Unit,
    selectedInstance: InstanceConfig?,
    installedRuntimes: List<InstalledRuntime>,
    runtimeInstallProgress: RuntimeInstallProgress,
    discoveredPlugins: List<RendererPluginDescriptor>,
    activePluginId: String?,
    onRefresh: () -> Unit,
    onInstallRuntime: (
        id: String,
        displayName: String,
        javaVersion: Int,
        downloadUrl: String,
        sha256: String,
        archiveFormat: RuntimeArchiveFormat
    ) -> Unit,
    onCancelRuntimeInstall: () -> Unit,
    onDismissRuntimeInstall: () -> Unit,
    onAssignRuntime: (String) -> Unit,
    onRemoveRuntime: (String) -> Unit,
    onImportPlugin: () -> Unit,
    onActivatePlugin: (RendererPluginDescriptor) -> Unit,
    onRemoveImportedPlugin: (String) -> Unit
) {
    var showInstallRuntimeDialog by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Runtime JDK Packages", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "filesDir/runtimes • ABI: $primaryAbi",
                        style = MaterialTheme.typography.labelSmall,
                        color = SaltPalette.TextSecondary
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh")
                    }
                    OutlinedButton(
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = SaltPalette.ActionWhite,
                            contentColor = SaltPalette.ActionBlack
                        ),
                        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                        onClick = onImportRuntimeFile,
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("File")
                    }
                    OutlinedButton(
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = SaltPalette.ActionWhite,
                            contentColor = SaltPalette.ActionBlack
                        ),
                        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                        onClick = { showInstallRuntimeDialog = true },
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("URL")
                    }
                }
            }
        }

        if (runtimeInstallProgress !is RuntimeInstallProgress.Idle) {
            item(key = "runtime-install-progress") {
                RuntimeInstallProgressCard(
                    progress = runtimeInstallProgress,
                    onCancel = onCancelRuntimeInstall,
                    onDismiss = onDismissRuntimeInstall
                )
            }
        }

        if (installedRuntimes.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(8.dp),
                    colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                    border = BorderStroke(1.dp, SaltPalette.CardBorder)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("No JDK runtimes installed yet", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "SaltOS Launcher keeps the APK lean with zero bundled JDKs. " +
                                "Install a SHA-256 verified Java 21 or Java 17 runtime package to launch instances.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SaltPalette.TextSecondary
                        )
                    }
                }
            }
        } else {
            items(installedRuntimes, key = { it.id }) { rt ->
                val isAssigned = selectedInstance?.selectedRuntimeId == rt.id
                Card(
                    shape = RoundedCornerShape(6.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isAssigned) SaltPalette.ElevatedSlate else SaltPalette.DeepSlate
                    ),
                    border = BorderStroke(
                        1.dp,
                        if (isAssigned) SaltPalette.SaltCyan else SaltPalette.CardBorder
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = rt.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            StatusBadge("Java ${rt.javaVersion}", SaltPalette.SaltEmerald)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "${rt.id} • ${rt.arch} • SHA-256 ${rt.sha256.take(12)}…",
                            style = MaterialTheme.typography.labelSmall,
                            color = SaltPalette.TextSecondary
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (selectedInstance != null) {
                                Button(
                                    onClick = { onAssignRuntime(rt.id) },
                                    enabled = !isAssigned,
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(if (isAssigned) "Active on Instance" else "Use on Instance")
                                }
                            } else {
                                Spacer(modifier = Modifier.width(1.dp))
                            }
                            IconButton(onClick = { onRemoveRuntime(rt.id) }) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = "Remove runtime",
                                    tint = SaltPalette.SaltCoral,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Renderer Extension Plugins", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "External dynamic plugins • ABI v${NativeBridge.RENDERER_PLUGIN_ABI_VERSION}",
                        style = MaterialTheme.typography.labelSmall,
                        color = SaltPalette.TextSecondary
                    )
                }
                OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(containerColor = SaltPalette.ActionWhite, contentColor = SaltPalette.ActionBlack),
        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                    onClick = onImportPlugin,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import")
                }
            }
        }

        if (discoveredPlugins.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(8.dp),
                    colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                    border = BorderStroke(1.dp, SaltPalette.CardBorder)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("No external renderer plugins detected", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Install a compatible SaltOS renderer plugin APK advertising " +
                                "com.saltos.launcher.RENDERER_PLUGIN, or import a .zip plugin bundle.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SaltPalette.TextSecondary
                        )
                    }
                }
            }
        } else {
            items(discoveredPlugins, key = { it.id }) { plugin ->
                val isActive = plugin.id == activePluginId
                val isValid = plugin.validationStatus == PluginValidationStatus.VALID
                Card(
                    shape = RoundedCornerShape(6.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isActive) SaltPalette.ElevatedSlate else SaltPalette.DeepSlate
                    ),
                    border = BorderStroke(
                        1.dp,
                        if (isActive) SaltPalette.SaltCyan else SaltPalette.CardBorder
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = plugin.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            StatusBadge(
                                text = if (isValid) "ABI v${plugin.abiVersion} OK" else plugin.validationStatus.name,
                                tint = if (isValid) SaltPalette.SaltEmerald else SaltPalette.SaltCoral
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "v${plugin.version} • ${plugin.architecture} • ${plugin.source.name}",
                            style = MaterialTheme.typography.labelMedium,
                            color = SaltPalette.TextSecondary
                        )
                        if (plugin.supportedApis.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                plugin.supportedApis.take(3).forEach { api ->
                                    AssistChip(onClick = {}, label = { Text(api) })
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = { onActivatePlugin(plugin) },
                                enabled = isValid && !isActive,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(if (isActive) "Active Plugin" else "Activate Plugin")
                            }
                            if (plugin.source == PluginSource.IMPORTED_BUNDLE) {
                                IconButton(onClick = { onRemoveImportedPlugin(plugin.id) }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = "Remove plugin bundle",
                                        tint = SaltPalette.SaltCoral,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showInstallRuntimeDialog) {
        InstallRuntimeDialog(
            primaryAbi = primaryAbi,
            onDismiss = { showInstallRuntimeDialog = false },
            onConfirm = { id, displayName, javaVer, url, sha256, format ->
                onInstallRuntime(id, displayName, javaVer, url, sha256, format)
                showInstallRuntimeDialog = false
            }
        )
    }
}

@Composable
private fun RuntimeInstallProgressCard(
    progress: RuntimeInstallProgress,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val borderColor = when (progress) {
        is RuntimeInstallProgress.Failed -> SaltPalette.SaltCoral
        is RuntimeInstallProgress.Completed -> SaltPalette.SaltEmerald
        else -> SaltPalette.SaltCyan
    }
    Card(
        shape = RoundedCornerShape(6.dp),
        colors = CardDefaults.cardColors(containerColor = SaltPalette.ElevatedSlate),
        border = BorderStroke(1.dp, borderColor.copy(alpha = 0.6f))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val title = when (progress) {
                    is RuntimeInstallProgress.Downloading -> {
                        val readText = formatBytes(progress.bytesRead)
                        val totalText = if (progress.totalBytes > 0L) " / ${formatBytes(progress.totalBytes)}" else ""
                        "Downloading runtime ($readText$totalText)"
                    }
                    RuntimeInstallProgress.Verifying -> "Verifying SHA-256 digest..."
                    is RuntimeInstallProgress.Extracting -> "Extracting archive (${progress.entriesExtracted} entries)..."
                    is RuntimeInstallProgress.Completed -> "Installed ${progress.runtime.displayName}"
                    is RuntimeInstallProgress.Failed -> "Runtime install failed"
                    RuntimeInstallProgress.Idle -> ""
                }
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (progress is RuntimeInstallProgress.Completed || progress is RuntimeInstallProgress.Failed) {
                    TextButton(onClick = onDismiss) { Text("Dismiss") }
                } else {
                    TextButton(onClick = onCancel) { Text("Cancel", color = SaltPalette.SaltCoral) }
                }
            }

            when (progress) {
                is RuntimeInstallProgress.Downloading -> {
                    if (progress.fraction >= 0f) {
                        LinearProgressIndicator(
                            progress = { progress.fraction },
                            modifier = Modifier.fillMaxWidth(),
                            color = SaltPalette.SaltCyan
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = SaltPalette.SaltCyan)
                    }
                }
                RuntimeInstallProgress.Verifying, is RuntimeInstallProgress.Extracting -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = SaltPalette.SaltCyan)
                }
                is RuntimeInstallProgress.Failed -> {
                    Text(progress.reason, style = MaterialTheme.typography.bodyMedium, color = SaltPalette.SaltCoral)
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun InstallRuntimeDialog(
    primaryAbi: String,
    onDismiss: () -> Unit,
    onConfirm: (
        id: String,
        displayName: String,
        javaVersion: Int,
        downloadUrl: String,
        sha256: String,
        archiveFormat: RuntimeArchiveFormat
    ) -> Unit
) {
    var runtimeId by remember { mutableStateOf("saltos.runtime.jre21.$primaryAbi") }
    var displayName by remember { mutableStateOf("JDK 21 ($primaryAbi)") }
    var javaVersion by remember { mutableIntStateOf(21) }
    var archiveFormat by remember { mutableStateOf(RuntimeArchiveFormat.TAR_GZ) }
    var downloadUrl by remember { mutableStateOf("") }
    var sha256 by remember { mutableStateOf("") }

    val shaValid = sha256.trim().length == 64 && sha256.trim().all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    val urlValid = downloadUrl.trim().startsWith("https://") || downloadUrl.trim().startsWith("http://")

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SaltPalette.ElevatedSlate,
        title = { Text("Install JDK Runtime Package") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("One-Tap Official Preset", style = MaterialTheme.typography.labelMedium, color = SaltPalette.SaltCyan)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = downloadUrl.contains("saltos-jdk21-android"),
                        onClick = {
                            runtimeId = "saltos.runtime.jre21.$primaryAbi"
                            displayName = "SaltOS OpenJDK 21 ($primaryAbi)"
                            javaVersion = 21
                            archiveFormat = RuntimeArchiveFormat.TAR_XZ
                            downloadUrl = "https://github.com/Xrezt-Hub/SaltOS-Launcher/releases/download/runtime-jdk21-android/saltos-jdk21-android-$primaryAbi.tar.xz"
                        },
                        label = { Text("SaltOS JDK 21 ($primaryAbi)") }
                    )
                }
                OutlinedTextField(
                    value = runtimeId,
                    onValueChange = { runtimeId = it },
                    label = { Text("Runtime ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Java Version", style = MaterialTheme.typography.labelMedium, color = SaltPalette.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(21, 17, 8).forEach { ver ->
                        FilterChip(
                            selected = javaVersion == ver,
                            onClick = { javaVersion = ver },
                            label = { Text("Java $ver") }
                        )
                    }
                }
                Text("Archive Format", style = MaterialTheme.typography.labelMedium, color = SaltPalette.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuntimeArchiveFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = archiveFormat == fmt,
                            onClick = { archiveFormat = fmt },
                            label = { Text(".${fmt.extension}") }
                        )
                    }
                }
                OutlinedTextField(
                    value = downloadUrl,
                    onValueChange = { downloadUrl = it },
                    label = { Text("Download URL (HTTPS)") },
                    placeholder = { Text("https://.../jdk21-android.tar.gz") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = sha256,
                    onValueChange = { sha256 = it },
                    label = { Text("Expected SHA-256 (64 hex chars)") },
                    singleLine = true,
                    isError = sha256.isNotBlank() && !shaValid,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        runtimeId.trim(),
                        displayName.trim(),
                        javaVersion,
                        downloadUrl.trim(),
                        sha256.trim().lowercase(),
                        archiveFormat
                    )
                },
                enabled = runtimeId.isNotBlank() && urlValid && shaValid
            ) {
                Text("Download & Verify")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

// -----------------------------------------------------------------------------
// 4. Account & Settings
// -----------------------------------------------------------------------------

@Composable
private fun AccountAndSettingsScreen(
    uiState: LauncherUiState,
    onStartSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onRefreshSession: () -> Unit,
    onSignOut: () -> Unit,
    onUpdateClientId: (String) -> Unit,
    onUpdateHeapMb: (Int) -> Unit,
    onUpdateFramePacing: (Boolean) -> Unit,
    onUpdateTargetFps: (Int) -> Unit,
    onUpdateOfflineFallback: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var showClientIdEditor by remember { mutableStateOf(false) }
    var clientIdDraft by remember(uiState.msaClientId) { mutableStateOf(uiState.msaClientId) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Microsoft Account", style = MaterialTheme.typography.titleLarge)
        }

        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = SaltPalette.ElevatedSlate),
                border = BorderStroke(1.dp, SaltPalette.CardBorder)
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (val auth = uiState.authState) {
                        AuthUiState.SignedOut -> {
                            Text("Not signed in", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Authenticate via official Microsoft OAuth2 Device Code -> Xbox Live -> XSTS -> Minecraft Services.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SaltPalette.TextSecondary
                            )
                            Button(
                                onClick = onStartSignIn,
                                modifier = Modifier.fillMaxWidth().height(46.dp),
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(1.dp, SaltPalette.CardBorder),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = SaltPalette.ActionWhite,
                                    contentColor = SaltPalette.ActionBlack
                                )
                            ) {
                                Icon(Icons.Outlined.Login, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Sign in with Microsoft", fontWeight = FontWeight.Bold)
                            }
                        }

                        AuthUiState.RequestingCode -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = SaltPalette.SaltCyan
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text("Requesting Microsoft device code...", style = MaterialTheme.typography.titleMedium)
                            }
                            TextButton(onClick = onCancelSignIn) {
                                Text("Cancel", color = SaltPalette.SaltCoral)
                            }
                        }

                        is AuthUiState.DeviceCodePending -> {
                            val remainingSec = (auth.expiresInSeconds - auth.elapsedSeconds).coerceAtLeast(0)
                            Text(
                                text = "ENTER DEVICE CODE",
                                style = MaterialTheme.typography.labelSmall,
                                color = SaltPalette.SaltCyan
                            )
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = SaltPalette.Obsidian,
                                border = BorderStroke(1.dp, SaltPalette.SaltCyan.copy(alpha = 0.6f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = auth.userCode,
                                        style = MaterialTheme.typography.headlineMedium.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        color = SaltPalette.SaltCyan
                                    )
                                    IconButton(
                                        onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.setPrimaryClip(ClipData.newPlainText("Microsoft Device Code", auth.userCode))
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.ContentCopy,
                                            contentDescription = "Copy code",
                                            tint = SaltPalette.SaltCyan
                                        )
                                    }
                                }
                            }
                            Text(
                                text = "Visit ${auth.verificationUri} and enter the code above. Expires in ${remainingSec}s.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SaltPalette.TextSecondary
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = {
                                        runCatching {
                                            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(auth.verificationUri))
                                            context.startActivity(browserIntent)
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Open Browser")
                                }
                                OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(containerColor = SaltPalette.ActionWhite, contentColor = SaltPalette.ActionBlack),
        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                                    onClick = onCancelSignIn,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text("Cancel")
                                }
                            }
                        }

                        is AuthUiState.SignedIn -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Outlined.CheckCircle,
                                            contentDescription = null,
                                            tint = SaltPalette.SaltEmerald,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(auth.username, style = MaterialTheme.typography.titleLarge)
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "UUID: ${auth.uuid}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SaltPalette.TextSecondary
                                    )
                                }
                                StatusBadge("MSA Verified", SaltPalette.SaltEmerald)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(containerColor = SaltPalette.ActionWhite, contentColor = SaltPalette.ActionBlack),
        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                                    onClick = onRefreshSession,
                                    enabled = !auth.isRefreshing,
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (auth.isRefreshing) "Refreshing..." else "Refresh Token")
                                }
                                OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(containerColor = SaltPalette.ActionWhite, contentColor = SaltPalette.ActionBlack),
        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                                    onClick = onSignOut,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Logout,
                                        contentDescription = null,
                                        tint = SaltPalette.SaltCoral,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Sign Out", color = SaltPalette.SaltCoral)
                                }
                            }
                        }
                    }

                    if (uiState.authError != null) {
                        Text(
                            text = uiState.authError,
                            style = MaterialTheme.typography.labelMedium,
                            color = SaltPalette.SaltCoral
                        )
                    }

                    TextButton(onClick = { showClientIdEditor = !showClientIdEditor }) {
                        Text(
                            if (showClientIdEditor) "Hide OAuth Client ID" else "Configure Azure OAuth Client ID",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    if (showClientIdEditor) {
                        OutlinedTextField(
                            value = clientIdDraft,
                            onValueChange = { clientIdDraft = it },
                            label = { Text("Microsoft Azure Client ID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(containerColor = SaltPalette.ActionWhite, contentColor = SaltPalette.ActionBlack),
        border = BorderStroke(1.dp, SaltPalette.CardBorder),
                            onClick = {
                                onUpdateClientId(clientIdDraft)
                                showClientIdEditor = false
                            },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Save Client ID")
                        }
                    }
                }
            }
        }

        item {
            Text("Performance & Native Engine", style = MaterialTheme.typography.titleLarge)
        }

        item {
            Card(
                shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                border = BorderStroke(1.dp, SaltPalette.CardBorder)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("JVM Heap Allocation", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${uiState.defaultHeapMb} MB",
                            style = MaterialTheme.typography.labelMedium,
                            color = SaltPalette.SaltCyan
                        )
                    }
                    Slider(
                        value = uiState.defaultHeapMb.toFloat(),
                        onValueChange = { value ->
                            val snapped = ((value / 256f).roundToInt() * 256).coerceIn(1024, 8192)
                            onUpdateHeapMb(snapped)
                        },
                        valueRange = 1024f..8192f,
                        steps = 27
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Rust Frame Pacing", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Smooths frame presentation timing in core-native.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SaltPalette.TextSecondary
                            )
                        }
                        Switch(
                            checked = uiState.framePacingEnabled,
                            onCheckedChange = onUpdateFramePacing
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Target FPS Cap", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(60, 90, 120, 0).forEach { fps ->
                            FilterChip(
                                selected = uiState.targetFps == fps,
                                onClick = { onUpdateTargetFps(fps) },
                                label = { Text(if (fps == 0) "Uncapped" else "$fps FPS") }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow Offline Fallback", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Permits launching without an authenticated Microsoft session.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SaltPalette.TextSecondary
                            )
                        }
                        Switch(
                            checked = uiState.allowOfflineFallback,
                            onCheckedChange = onUpdateOfflineFallback
                        )
                    }
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(8.dp),
                colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                border = BorderStroke(1.dp, SaltPalette.CardBorder)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Tune,
                            contentDescription = null,
                            tint = SaltPalette.SaltCyan,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Platform Diagnostics", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "Android SDK: API ${Build.VERSION.SDK_INT} • Host ABI: ${uiState.primaryAbi}",
                        style = MaterialTheme.typography.labelMedium,
                        color = SaltPalette.TextSecondary
                    )
                    Text(
                        text = "16 KB Page Alignment: Enabled (useLegacyPackaging = false)",
                        style = MaterialTheme.typography.labelMedium,
                        color = SaltPalette.SaltEmerald
                    )
                    Text(
                        text = "SaltOS Launcher • Proprietary © 2026 Xrezt-Hub",
                        style = MaterialTheme.typography.labelSmall,
                        color = SaltPalette.TextMuted
                    )
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Shared UI Helpers
// -----------------------------------------------------------------------------

@Composable
private fun StatusBadge(text: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.45f))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

private fun ModloaderType.displayTitle(): String = when (this) {
    ModloaderType.VANILLA -> "Vanilla"
    ModloaderType.FABRIC -> "Fabric"
    ModloaderType.QUILT -> "Quilt"
    ModloaderType.NEOFORGE -> "NeoForge"
    ModloaderType.FORGE -> "Forge"
}

private fun formatModloaderLabel(type: ModloaderType, version: String?): String {
    val label = type.displayTitle()
    return if (type == ModloaderType.VANILLA || version.isNullOrBlank()) label else "$label $version"
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 0L) return "0 B"
    return when {
        bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }
}


@Composable
private fun ArchCodeRainBackground(modifier: Modifier = Modifier) {
    val textMeasurer = rememberTextMeasurer(cacheSize = 96)
    val density = LocalDensity.current
    val lineHeightPx = remember(density) { with(density) { 18.dp.toPx() } }

    val infiniteTransition = rememberInfiniteTransition(label = "arch_code_rain")
    val progress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 18000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "rain_scroll"
    )

    val codeLines = remember {
        val seeds = listOf(
            "pacman -Syu --noconfirm && mkinitcpio -P && sysctl -w vm.swappiness=10 && ",
            "0x7f8a4c20 elf64_hdr e_machine=EM_AARCH64 p_align=0x4000 dlopen(libsaltos_core.so) ",
            "saltos@arch:~/core-native$ cargo build --release --target aarch64-linux-android ",
            "JNI_OnLoad(JavaVM*, 0x0) -> eglInitialize(dpy, 3, 2) -> glViewport(0, 0, w, h) ",
            "mmap(NULL, 0x100000, PROT_READ|PROT_EXEC, MAP_PRIVATE|MAP_ANONYMOUS, -1, 0) ",
            "fvks9kfkekvslckakvkakkvskvkkskckkvkamvmmslckfkfckvskscmamvkakckckskckskdk ",
            "0xdeadbeef 0xcafebabe 0x40001000 0x89abcdef archiso_pxe_http systemd-journald ",
            "libjvm.so::JNI_CreateJavaVM(-Xms512m -Xmx2048m -XX:+UseG1GC) -> [OK] ",
            "chmod +x /data/user/0/com.saltos.launcher/files/runtimes/jdk21/bin/java ",
            "vulkan_1_3::vkCreateInstance(&createInfo, nullptr, &instance) == VK_SUCCESS ",
            "skvkkskckkvkamvmmslckfkfckvskscmamvkakckckskckskdksksckskcksmcksfivkskkfk ",
            "uname -a: Linux saltos-arch 6.12.1-arch1-1 #1 SMP PREEMPT_DYNAMIC aarch64 "
        )
        List(48) { row ->
            val a = seeds[row % seeds.size]
            val b = seeds[(row * 5 + 3) % seeds.size]
            val shift = (row * 7) % a.length
            (a.substring(shift) + a.substring(0, shift) + b).take(96)
        }
    }

    val dimStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = Color(0xFF4B5563).copy(alpha = 0.24f)
        )
    }
    val brightStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF9CA3AF).copy(alpha = 0.34f)
        )
    }

    Canvas(modifier = modifier) {
        val totalSpan = codeLines.size * lineHeightPx
        val scrollPx = progress * totalSpan
        val scrolledRows = (scrollPx / lineHeightPx).toInt()
        val subRowOffset = scrollPx % lineHeightPx
        val visibleRows = (size.height / lineHeightPx).toInt() + 2
        val maxW = size.width.toInt().coerceAtLeast(1)

        for (row in -1 until visibleRows) {
            val y = row * lineHeightPx + subRowOffset
            if (y < -lineHeightPx || y > size.height) continue
            val lineIndex = ((row - scrolledRows) % codeLines.size + codeLines.size) % codeLines.size
            val style = if (lineIndex % 7 == 0) brightStyle else dimStyle
            val measured = textMeasurer.measure(
                text = codeLines[lineIndex],
                style = style,
                softWrap = false,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                constraints = Constraints(maxWidth = maxW)
            )
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(0f, y)
            )
        }
    }
}
