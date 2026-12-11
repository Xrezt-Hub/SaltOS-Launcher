// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying or distribution is strictly prohibited.

package com.saltos.launcher.ui

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.saltos.launcher.nativebridge.NativeBridge
import com.saltos.launcher.plugins.PluginValidationStatus
import com.saltos.launcher.plugins.RendererPluginDescriptor
import com.saltos.launcher.plugins.RendererPluginRegistry
import com.saltos.launcher.runtime.InstalledRuntime
import com.saltos.launcher.runtime.RuntimePackageManager
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class SaltDestination(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    PLAY("play", "Play", Icons.Outlined.PlayArrow),
    MODS("mods", "Mods", Icons.Outlined.Extension),
    RUNTIMES("runtimes", "Runtimes", Icons.Outlined.Memory),
    SETTINGS("settings", "Settings", Icons.Outlined.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SaltLauncherApp(
    runtimeManager: RuntimePackageManager,
    pluginRegistry: RendererPluginRegistry,
    onRequestImportPlugin: () -> Unit
) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var installedRuntimes by remember { mutableStateOf<List<InstalledRuntime>>(emptyList()) }
    var discoveredPlugins by remember { mutableStateOf<List<RendererPluginDescriptor>>(emptyList()) }
    var activePluginId by remember { mutableStateOf<String?>(null) }

    suspend fun refreshSystemState() {
        installedRuntimes = runtimeManager.listInstalledRuntimes()
        discoveredPlugins = pluginRegistry.discoverPlugins()
        activePluginId = pluginRegistry.getActivePluginId()
    }

    LaunchedEffect(Unit) {
        refreshSystemState()
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: SaltDestination.PLAY.route

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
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
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = SaltPalette.DeepSlate,
                tonalElevation = 0.dp
            ) {
                SaltDestination.entries.forEach { destination ->
                    val selected = currentRoute == destination.route
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            navController.navigate(destination.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(destination.icon, contentDescription = destination.label) },
                        label = { Text(destination.label) }
                    )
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
                    installedRuntimes = installedRuntimes,
                    activePlugin = discoveredPlugins.firstOrNull { it.id == activePluginId },
                    onLaunchClicked = { instanceName ->
                        scope.launch {
                            when {
                                installedRuntimes.isEmpty() -> snackbarHostState.showSnackbar(
                                    "Install a runtime JDK package in Runtimes before launching $instanceName."
                                )
                                activePluginId == null -> snackbarHostState.showSnackbar(
                                    "Select an external renderer extension plugin before launching $instanceName."
                                )
                                else -> snackbarHostState.showSnackbar(
                                    "Preparing SaltOS native session for $instanceName..."
                                )
                            }
                        }
                    }
                )
            }

            composable(SaltDestination.MODS.route) {
                ModloadersAndModsScreen()
            }

            composable(SaltDestination.RUNTIMES.route) {
                RuntimesAndPluginsScreen(
                    primaryAbi = runtimeManager.primaryAbi(),
                    installedRuntimes = installedRuntimes,
                    discoveredPlugins = discoveredPlugins,
                    activePluginId = activePluginId,
                    onRefresh = {
                        scope.launch {
                            refreshSystemState()
                            snackbarHostState.showSnackbar("Refreshed runtimes and external renderer plugins.")
                        }
                    },
                    onImportPlugin = onRequestImportPlugin,
                    onActivatePlugin = { plugin ->
                        scope.launch {
                            val result = pluginRegistry.activatePlugin(plugin.id)
                            result.onSuccess {
                                activePluginId = it.id
                                snackbarHostState.showSnackbar("Activated renderer plugin: ${it.displayName}")
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar("Activation failed: ${err.message}")
                            }
                        }
                    }
                )
            }

            composable(SaltDestination.SETTINGS.route) {
                PerformanceSettingsScreen(primaryAbi = runtimeManager.primaryAbi())
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 1. Play / Instances
// -----------------------------------------------------------------------------

private data class GameInstanceUi(
    val id: String,
    val name: String,
    val mcVersion: String,
    val loader: String,
    val requiredJava: Int
)

@Composable
private fun PlayInstancesScreen(
    installedRuntimes: List<InstalledRuntime>,
    activePlugin: RendererPluginDescriptor?,
    onLaunchClicked: (String) -> Unit
) {
    val instances = remember {
        listOf(
            GameInstanceUi("vanilla-1.21.4", "SaltOS Vanilla", "1.21.4", "Vanilla", 21),
            GameInstanceUi("fabric-1.21.4", "Fabric Performance", "1.21.4", "Fabric", 21),
            GameInstanceUi("neoforge-1.21.1", "NeoForge Modded", "1.21.1", "NeoForge", 21)
        )
    }
    var selectedId by remember { mutableStateOf(instances.first().id) }
    val selectedInstance = instances.first { it.id == selectedId }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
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
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusBadge("MC ${selectedInstance.mcVersion}", SaltPalette.SaltCyan)
                        StatusBadge(selectedInstance.loader, SaltPalette.SaltIndigo)
                        StatusBadge("Java ${selectedInstance.requiredJava}", SaltPalette.SaltEmerald)
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Renderer: ${activePlugin?.displayName ?: "No external plugin active"} • " +
                            "Runtimes installed: ${installedRuntimes.size}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SaltPalette.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        onClick = { onLaunchClicked(selectedInstance.name) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SaltPalette.SaltCyan,
                            contentColor = Color(0xFF04131E)
                        )
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Launch Instance", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        item {
            Text(
                text = "Instances",
                style = MaterialTheme.typography.titleMedium,
                color = SaltPalette.TextSecondary,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        items(instances, key = { it.id }) { instance ->
            val isSelected = instance.id == selectedId
            Card(
                onClick = { selectedId = instance.id },
                shape = RoundedCornerShape(16.dp),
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
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(instance.name, style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${instance.loader} • Minecraft ${instance.mcVersion} • JDK ${instance.requiredJava}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SaltPalette.TextSecondary
                        )
                    }
                    if (isSelected) {
                        StatusBadge("Selected", SaltPalette.SaltCyan)
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 2. Modloaders & Mods
// -----------------------------------------------------------------------------

private data class ModItemUi(
    val id: String,
    val name: String,
    val version: String,
    val loader: String,
    val enabled: Boolean
)

@Composable
private fun ModloadersAndModsScreen() {
    val loaders = listOf("Fabric", "Quilt", "NeoForge", "Forge")
    var selectedLoader by remember { mutableStateOf("Fabric") }
    var mods by remember {
        mutableStateOf(
            listOf(
                ModItemUi("fabric-api", "Fabric API", "0.115.0+1.21.4", "Fabric", true),
                ModItemUi("lithium", "Lithium", "0.14.7", "Fabric", true),
                ModItemUi("ferritecore", "FerriteCore", "7.1.1", "Fabric", true),
                ModItemUi("modmenu", "Mod Menu", "13.0.0", "Fabric", false)
            )
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Modloader Profiles", style = MaterialTheme.typography.titleLarge)
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                loaders.forEach { loader ->
                    FilterChip(
                        selected = selectedLoader == loader,
                        onClick = { selectedLoader = loader },
                        label = { Text(loader) }
                    )
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                border = BorderStroke(1.dp, SaltPalette.CardBorder)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "$selectedLoader Mod Directory",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Manage installed .jar mods for the active $selectedLoader profile.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SaltPalette.TextSecondary
                    )
                }
            }
        }

        items(mods, key = { it.id }) { mod ->
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                border = BorderStroke(1.dp, SaltPalette.CardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(mod.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${mod.version} • ${mod.loader}",
                            style = MaterialTheme.typography.labelMedium,
                            color = SaltPalette.TextSecondary
                        )
                    }
                    Switch(
                        checked = mod.enabled,
                        onCheckedChange = { checked ->
                            mods = mods.map { if (it.id == mod.id) it.copy(enabled = checked) else it }
                        }
                    )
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
    installedRuntimes: List<InstalledRuntime>,
    discoveredPlugins: List<RendererPluginDescriptor>,
    activePluginId: String?,
    onRefresh: () -> Unit,
    onImportPlugin: () -> Unit,
    onActivatePlugin: (RendererPluginDescriptor) -> Unit
) {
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
                Column {
                    Text("Runtime JDK Packages", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "Downloaded on demand to filesDir/runtimes • ABI: $primaryAbi",
                        style = MaterialTheme.typography.labelSmall,
                        color = SaltPalette.TextSecondary
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh")
                }
            }
        }

        if (installedRuntimes.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                    border = BorderStroke(1.dp, SaltPalette.CardBorder)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("No JDK runtimes installed yet", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "SaltOS Launcher keeps the APK lean with zero bundled JDKs. " +
                                "Download a verified Java 21 or Java 17 runtime package to launch instances.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SaltPalette.TextSecondary
                        )
                    }
                }
            }
        } else {
            items(installedRuntimes, key = { it.id }) { rt ->
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                    border = BorderStroke(1.dp, SaltPalette.CardBorder)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(rt.displayName, style = MaterialTheme.typography.titleMedium)
                            StatusBadge("Java ${rt.javaVersion}", SaltPalette.SaltEmerald)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "${rt.arch} • SHA-256 ${rt.sha256.take(12)}...",
                            style = MaterialTheme.typography.labelMedium,
                            color = SaltPalette.TextSecondary
                        )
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
                    onClick = onImportPlugin,
                    shape = RoundedCornerShape(12.dp)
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
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = SaltPalette.DeepSlate),
                    border = BorderStroke(1.dp, SaltPalette.CardBorder)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("No external renderer plugins detected", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Install a compatible SaltOS renderer plugin APK advertising " +
                                "com.saltos.launcher.RENDERER_PLUGIN, or import a plugin bundle.",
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
                    shape = RoundedCornerShape(14.dp),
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
                        Button(
                            onClick = { onActivatePlugin(plugin) },
                            enabled = isValid && !isActive,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(if (isActive) "Active Plugin" else "Activate Plugin")
                        }
                    }
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 4. Performance & Settings
// -----------------------------------------------------------------------------

@Composable
private fun PerformanceSettingsScreen(primaryAbi: String) {
    var ramMb by remember { mutableFloatStateOf(2048f) }
    var targetFps by remember { mutableIntStateOf(60) }
    var framePacingEnabled by remember { mutableStateOf(true) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Performance & Native Engine", style = MaterialTheme.typography.titleLarge)
        }

        item {
            Card(
                shape = RoundedCornerShape(16.dp),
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
                            text = "${ramMb.roundToInt()} MB",
                            style = MaterialTheme.typography.labelMedium,
                            color = SaltPalette.SaltCyan
                        )
                    }
                    Slider(
                        value = ramMb,
                        onValueChange = { ramMb = (it / 256f).roundToInt() * 256f },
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
                            checked = framePacingEnabled,
                            onCheckedChange = { framePacingEnabled = it }
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Target FPS Cap", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(60, 90, 120, 0).forEach { fps ->
                            FilterChip(
                                selected = targetFps == fps,
                                onClick = { targetFps = fps },
                                label = { Text(if (fps == 0) "Uncapped" else "$fps FPS") }
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(16.dp),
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
                        text = "Android SDK: API ${Build.VERSION.SDK_INT} • Host ABI: $primaryAbi",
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
