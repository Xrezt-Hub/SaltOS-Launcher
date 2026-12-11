// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.saltos.launcher.game.GameLaunchCoordinator
import com.saltos.launcher.game.LaunchValidationException
import com.saltos.launcher.plugins.PluginValidationStatus
import com.saltos.launcher.plugins.RendererPluginDescriptor
import com.saltos.launcher.plugins.RendererPluginRegistry
import com.saltos.launcher.runtime.InstalledRuntime
import com.saltos.launcher.runtime.RuntimeArchiveFormat
import com.saltos.launcher.runtime.RuntimeInstallProgress
import com.saltos.launcher.runtime.RuntimePackageManager
import com.saltos.launcher.runtime.RuntimeSpec
import com.saltos.mcengine.auth.AuthException
import com.saltos.mcengine.auth.DeviceCodeResponse
import com.saltos.mcengine.auth.MicrosoftAuthManager
import com.saltos.mcengine.auth.MinecraftSession
import com.saltos.mcengine.instance.InstanceConfig
import com.saltos.mcengine.instance.InstanceHandle
import com.saltos.mcengine.instance.InstanceManager
import com.saltos.mcengine.instance.MemoryAllocation
import com.saltos.mcengine.manifest.MojangManifestClient
import com.saltos.mcengine.manifest.SharedGameStorage
import com.saltos.mcengine.manifest.TargetPlatform
import com.saltos.mcengine.manifest.VersionSummary
import com.saltos.mcengine.modloaders.InstalledMod
import com.saltos.mcengine.modloaders.ModloaderEngine
import com.saltos.mcengine.modloaders.ModloaderType
import com.saltos.mcengine.modloaders.ModloaderVersionInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream

/**
 * Central MVVM state holder for SaltOS Launcher.
 *
 * Connects `:mc-engine` ([InstanceManager], [MojangManifestClient], [ModloaderEngine],
 * [MicrosoftAuthManager]), [RuntimePackageManager], [RendererPluginRegistry], and
 * [GameLaunchCoordinator] to Jetpack Compose via a single reactive [StateFlow].
 */
class LauncherViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val sessionFile = File(File(appContext.filesDir, AUTH_DIR_NAME), SESSION_FILE_NAME)

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val runtimeManager: RuntimePackageManager = RuntimePackageManager(appContext)
    val pluginRegistry: RendererPluginRegistry = RendererPluginRegistry(appContext)

    private val sharedStorage = SharedGameStorage(File(appContext.filesDir, SHARED_STORAGE_DIR))
    private val instanceManager = InstanceManager(File(appContext.filesDir, INSTANCES_DIR))
    private val manifestClient = MojangManifestClient()
    private val modloaderEngine = ModloaderEngine(manifestClient = manifestClient)

    private val launchCoordinator = GameLaunchCoordinator(
        context = appContext,
        instanceManager = instanceManager,
        runtimeManager = runtimeManager,
        pluginRegistry = pluginRegistry,
        sharedStorage = sharedStorage,
        manifestClient = manifestClient,
        modloaderEngine = modloaderEngine
    )

    private val _uiState = MutableStateFlow(
        LauncherUiState(
            primaryAbi = runtimeManager.primaryAbi(),
            msaClientId = prefs.getString(KEY_MSA_CLIENT_ID, DEFAULT_MSA_CLIENT_ID)
                ?.takeIf { it.isNotBlank() && it != PLACEHOLDER_MSA_CLIENT_ID } ?: DEFAULT_MSA_CLIENT_ID,
            defaultHeapMb = prefs.getInt(KEY_DEFAULT_HEAP_MB, 2048).coerceIn(1024, 8192),
            framePacingEnabled = prefs.getBoolean(KEY_FRAME_PACING, true),
            targetFps = prefs.getInt(KEY_TARGET_FPS, 60),
            allowOfflineFallback = prefs.getBoolean(KEY_OFFLINE_FALLBACK, false)
        )
    )
    val uiState: StateFlow<LauncherUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<LauncherEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LauncherEvent> = _events.asSharedFlow()

    private var authJob: Job? = null
    private var runtimeInstallJob: Job? = null
    private var launchJob: Job? = null
    private var loaderVersionsJob: Job? = null

    init {
        restorePersistedSession()
        refreshAll()
        refreshMojangVersions()
    }

    // -------------------------------------------------------------------------
    // Global Refresh
    // -------------------------------------------------------------------------

    fun refreshAll() {
        viewModelScope.launch {
            val runtimes = runCatching { runtimeManager.listInstalledRuntimes() }.getOrDefault(emptyList())
            val plugins = runCatching { pluginRegistry.discoverPlugins() }.getOrDefault(emptyList())
            val activePluginId = runCatching { pluginRegistry.getActivePluginId() }.getOrNull()
            val handles = runCatching { instanceManager.listInstances() }.getOrDefault(emptyList())
            val configs = handles.map { it.config }

            val currentSelectedId = _uiState.value.selectedInstanceId
            val nextSelectedId = when {
                currentSelectedId != null && configs.any { it.id == currentSelectedId } -> currentSelectedId
                else -> configs.firstOrNull()?.id
            }

            _uiState.update { state ->
                state.copy(
                    instances = configs,
                    selectedInstanceId = nextSelectedId,
                    installedRuntimes = runtimes,
                    discoveredPlugins = plugins,
                    activePluginId = activePluginId
                )
            }

            if (nextSelectedId != null) {
                loadModsForInstance(nextSelectedId)
                val selected = configs.firstOrNull { it.id == nextSelectedId }
                if (selected != null && selected.modloaderType != ModloaderType.VANILLA) {
                    loadModloaderVersions(selected.modloaderType, selected.minecraftVersion)
                }
            } else {
                _uiState.update { it.copy(selectedInstanceMods = emptyList()) }
            }
        }
    }

    fun refreshMojangVersions() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingVersions = true) }
            runCatching { manifestClient.fetchVersionManifest() }
                .onSuccess { manifest ->
                    _uiState.update {
                        it.copy(
                            availableVersions = manifest.versions,
                            latestReleaseVersion = manifest.latest.release,
                            latestSnapshotVersion = manifest.latest.snapshot,
                            isLoadingVersions = false
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoadingVersions = false) }
                    emitSnackbar("Unable to load Mojang version manifest: ${err.message}")
                }
        }
    }

    // -------------------------------------------------------------------------
    // Instances Management
    // -------------------------------------------------------------------------

    fun selectInstance(instanceId: String) {
        val target = _uiState.value.instances.firstOrNull { it.id == instanceId } ?: return
        _uiState.update {
            it.copy(
                selectedInstanceId = target.id,
                launchError = null
            )
        }
        loadModsForInstance(target.id)
        if (target.modloaderType != ModloaderType.VANILLA) {
            loadModloaderVersions(target.modloaderType, target.minecraftVersion)
        } else {
            _uiState.update { it.copy(availableLoaderVersions = emptyList(), isLoadingLoaderVersions = false) }
        }
    }

    fun createInstance(
        name: String,
        minecraftVersion: String,
        modloaderType: ModloaderType,
        modloaderVersion: String?,
        maxHeapMb: Int,
        runtimeId: String?,
        rendererPluginId: String?
    ) {
        val trimmedName = name.trim()
        val trimmedMc = minecraftVersion.trim()
        if (trimmedName.isEmpty() || trimmedMc.isEmpty()) {
            emitSnackbar("Instance name and Minecraft version are required.")
            return
        }

        viewModelScope.launch {
            val state = _uiState.value
            val resolvedRuntimeId = runtimeId?.takeIf { it.isNotBlank() }
                ?: state.installedRuntimes.firstOrNull()?.id
                ?: InstanceConfig.DEFAULT_RUNTIME_ID
            val resolvedPluginId = rendererPluginId?.takeIf { it.isNotBlank() }
                ?: state.activePluginId
                ?: state.discoveredPlugins.firstOrNull { it.validationStatus == PluginValidationStatus.VALID }?.id
                ?: InstanceConfig.DEFAULT_RENDERER_PLUGIN_ID

            val effectiveMaxMb = maxHeapMb.coerceIn(512, 8192)
            val effectiveMinMb = (effectiveMaxMb / 4).coerceIn(256, effectiveMaxMb)

            val config = InstanceConfig(
                name = trimmedName,
                minecraftVersion = trimmedMc,
                modloaderType = modloaderType,
                modloaderVersion = if (modloaderType == ModloaderType.VANILLA) null else modloaderVersion?.takeIf { it.isNotBlank() },
                memoryAllocation = MemoryAllocation(minMb = effectiveMinMb, maxMb = effectiveMaxMb),
                selectedRuntimeId = resolvedRuntimeId,
                selectedRendererPluginId = resolvedPluginId
            )

            runCatching { instanceManager.createInstance(config) }
                .onSuccess { handle ->
                    reloadInstancesAndSelect(handle.config.id)
                    emitSnackbar("Created instance \"${handle.config.name}\".")
                }
                .onFailure { err ->
                    emitSnackbar("Failed to create instance: ${err.message}")
                }
        }
    }

    fun duplicateInstance(sourceInstanceId: String) {
        val source = _uiState.value.instances.firstOrNull { it.id == sourceInstanceId } ?: return
        viewModelScope.launch {
            val copyName = "${source.name} Copy"
            runCatching { instanceManager.duplicateInstance(source.id, newName = copyName) }
                .onSuccess { duplicated ->
                    reloadInstancesAndSelect(duplicated.config.id)
                    emitSnackbar("Duplicated instance as \"$copyName\".")
                }
                .onFailure { err ->
                    emitSnackbar("Failed to duplicate instance: ${err.message}")
                }
        }
    }

    fun deleteInstance(instanceId: String) {
        val target = _uiState.value.instances.firstOrNull { it.id == instanceId } ?: return
        viewModelScope.launch {
            runCatching { instanceManager.deleteInstance(instanceId) }
                .onSuccess { deleted ->
                    if (deleted) {
                        val handles = instanceManager.listInstances()
                        val configs = handles.map { it.config }
                        val nextId = if (_uiState.value.selectedInstanceId == instanceId) {
                            configs.firstOrNull()?.id
                        } else {
                            _uiState.value.selectedInstanceId
                        }
                        _uiState.update {
                            it.copy(
                                instances = configs,
                                selectedInstanceId = nextId,
                                selectedInstanceMods = if (nextId == null) emptyList() else it.selectedInstanceMods
                            )
                        }
                        if (nextId != null) loadModsForInstance(nextId)
                        emitSnackbar("Deleted instance \"${target.name}\".")
                    }
                }
                .onFailure { err ->
                    emitSnackbar("Failed to delete instance: ${err.message}")
                }
        }
    }

    fun updateSelectedInstanceModloader(
        modloaderType: ModloaderType,
        modloaderVersion: String?
    ) {
        val instance = _uiState.value.selectedInstance ?: return
        viewModelScope.launch {
            runCatching {
                instanceManager.updateInstance(instance.id) { current ->
                    current.copy(
                        modloaderType = modloaderType,
                        modloaderVersion = if (modloaderType == ModloaderType.VANILLA) null else modloaderVersion
                    )
                }
            }.onSuccess { updated ->
                replaceInstanceInState(updated.config)
                if (modloaderType != ModloaderType.VANILLA) {
                    loadModloaderVersions(modloaderType, updated.config.minecraftVersion)
                } else {
                    _uiState.update { it.copy(availableLoaderVersions = emptyList(), isLoadingLoaderVersions = false) }
                }
                emitSnackbar(
                    if (modloaderType == ModloaderType.VANILLA) {
                        "Switched ${updated.config.name} to Vanilla."
                    } else {
                        "Updated ${updated.config.name} to ${modloaderType.name} ${modloaderVersion.orEmpty()}".trim()
                    }
                )
            }.onFailure { err ->
                emitSnackbar("Failed to update modloader: ${err.message}")
            }
        }
    }

    fun assignRuntimeToSelectedInstance(runtimeId: String) {
        val instance = _uiState.value.selectedInstance ?: return
        viewModelScope.launch {
            runCatching {
                instanceManager.updateInstance(instance.id) { it.copy(selectedRuntimeId = runtimeId) }
            }.onSuccess { updated ->
                replaceInstanceInState(updated.config)
                emitSnackbar("Assigned runtime $runtimeId to ${updated.config.name}.")
            }.onFailure { err ->
                emitSnackbar("Failed to assign runtime: ${err.message}")
            }
        }
    }

    fun loadModloaderVersions(loaderType: ModloaderType, minecraftVersion: String) {
        loaderVersionsJob?.cancel()
        if (loaderType == ModloaderType.VANILLA || minecraftVersion.isBlank()) {
            _uiState.update { it.copy(availableLoaderVersions = emptyList(), isLoadingLoaderVersions = false) }
            return
        }
        loaderVersionsJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingLoaderVersions = true) }
            runCatching { modloaderEngine.listLoaderVersions(loaderType, minecraftVersion) }
                .onSuccess { versions ->
                    _uiState.update {
                        it.copy(
                            availableLoaderVersions = versions,
                            isLoadingLoaderVersions = false
                        )
                    }
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    _uiState.update {
                        it.copy(
                            availableLoaderVersions = emptyList(),
                            isLoadingLoaderVersions = false
                        )
                    }
                    emitSnackbar("Could not fetch ${loaderType.name} versions: ${err.message}")
                }
        }
    }

    // -------------------------------------------------------------------------
    // Per-Instance Mods (ModsDirectoryManager)
    // -------------------------------------------------------------------------

    fun refreshSelectedInstanceMods() {
        val id = _uiState.value.selectedInstanceId ?: return
        loadModsForInstance(id)
    }

    private fun loadModsForInstance(instanceId: String) {
        viewModelScope.launch {
            val mods = withContext(Dispatchers.IO) {
                runCatching { instanceManager.layoutFor(instanceId).modsManager().listMods() }
                    .getOrDefault(emptyList())
            }
            if (_uiState.value.selectedInstanceId == instanceId) {
                _uiState.update { it.copy(selectedInstanceMods = mods) }
            }
        }
    }

    fun installModFromFile(tempJarFile: File, deleteSourceAfterCopy: Boolean = true) {
        val instance = _uiState.value.selectedInstance
        if (instance == null) {
            if (deleteSourceAfterCopy) tempJarFile.delete()
            emitSnackbar("Select or create an instance before installing mods.")
            return
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val manager = instanceManager.layoutFor(instance.id).modsManager()
                    Result.success(manager.installMod(tempJarFile, overwrite = true))
                } catch (t: Throwable) {
                    Result.failure(t)
                } finally {
                    if (deleteSourceAfterCopy) tempJarFile.delete()
                }
            }
            result.onSuccess { mod ->
                loadModsForInstance(instance.id)
                emitSnackbar("Installed mod: ${mod.fileName}")
            }.onFailure { err ->
                emitSnackbar("Mod install failed: ${err.message}")
            }
        }
    }

    fun toggleModEnabled(fileName: String, enabled: Boolean) {
        val instanceId = _uiState.value.selectedInstanceId ?: return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    instanceManager.layoutFor(instanceId).modsManager().setModEnabled(fileName, enabled)
                }
            }
            result.onSuccess {
                loadModsForInstance(instanceId)
            }.onFailure { err ->
                emitSnackbar("Failed to update mod state: ${err.message}")
            }
        }
    }

    fun removeMod(fileName: String) {
        val instanceId = _uiState.value.selectedInstanceId ?: return
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) {
                runCatching {
                    instanceManager.layoutFor(instanceId).modsManager().removeMod(fileName)
                }.getOrDefault(false)
            }
            if (removed) {
                loadModsForInstance(instanceId)
                emitSnackbar("Removed mod: $fileName")
            } else {
                emitSnackbar("Could not remove mod: $fileName")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Runtime Packages (RuntimePackageManager)
    // -------------------------------------------------------------------------

    fun installRuntimePackage(
        id: String,
        displayName: String,
        javaVersion: Int,
        downloadUrl: String,
        sha256: String,
        archiveFormat: RuntimeArchiveFormat
    ) {
        runtimeInstallJob?.cancel()
        val spec = RuntimeSpec(
            id = id.trim(),
            displayName = displayName.trim().ifEmpty { id.trim() },
            javaVersion = javaVersion,
            arch = runtimeManager.primaryAbi(),
            downloadUrl = downloadUrl.trim(),
            sha256 = sha256.trim().lowercase(),
            archiveFormat = archiveFormat
        )

        runtimeInstallJob = viewModelScope.launch {
            runtimeManager.installRuntime(spec)
                .catch { err ->
                    if (err is CancellationException) {
                        _uiState.update { it.copy(runtimeInstallProgress = RuntimeInstallProgress.Idle) }
                    } else {
                        _uiState.update {
                            it.copy(
                                runtimeInstallProgress = RuntimeInstallProgress.Failed(
                                    err.message ?: err::class.java.simpleName
                                )
                            )
                        }
                        emitSnackbar("Runtime install failed: ${err.message}")
                    }
                }
                .collect { progress ->
                    _uiState.update { it.copy(runtimeInstallProgress = progress) }
                    if (progress is RuntimeInstallProgress.Completed) {
                        val updatedRuntimes = runtimeManager.listInstalledRuntimes()
                        _uiState.update { it.copy(installedRuntimes = updatedRuntimes) }
                        emitSnackbar("Installed runtime: ${progress.runtime.displayName}")
                    }
                }
        }
    }

    fun importLocalRuntime(
        archiveFile: File,
        originalFileName: String,
        deleteSourceAfterImport: Boolean = true
    ) {
        runtimeInstallJob?.cancel()
        runtimeInstallJob = viewModelScope.launch {
            try {
                runtimeManager.installLocalRuntime(archiveFile, originalFileName)
                    .catch { err ->
                        if (err is CancellationException) {
                            _uiState.update { it.copy(runtimeInstallProgress = RuntimeInstallProgress.Idle) }
                        } else {
                            _uiState.update {
                                it.copy(
                                    runtimeInstallProgress = RuntimeInstallProgress.Failed(
                                        err.message ?: err::class.java.simpleName
                                    )
                                )
                            }
                            emitSnackbar("Runtime import failed: ${err.message}")
                        }
                    }
                    .collect { progress ->
                        _uiState.update { it.copy(runtimeInstallProgress = progress) }
                        if (progress is RuntimeInstallProgress.Completed) {
                            val updatedRuntimes = runtimeManager.listInstalledRuntimes()
                            _uiState.update { it.copy(installedRuntimes = updatedRuntimes) }
                            val selected = _uiState.value.selectedInstance
                            if (selected != null && updatedRuntimes.none { it.id == selected.selectedRuntimeId }) {
                                assignRuntimeToSelectedInstance(progress.runtime.id)
                            }
                            emitSnackbar("Imported runtime: ${progress.runtime.displayName}")
                        }
                    }
            } finally {
                if (deleteSourceAfterImport && archiveFile.exists()) {
                    withContext(Dispatchers.IO) { archiveFile.delete() }
                }
            }
        }
    }

    fun cancelRuntimeInstall() {
        runtimeInstallJob?.cancel()
        runtimeInstallJob = null
        _uiState.update { it.copy(runtimeInstallProgress = RuntimeInstallProgress.Idle) }
    }

    fun dismissRuntimeInstallStatus() {
        _uiState.update { it.copy(runtimeInstallProgress = RuntimeInstallProgress.Idle) }
    }

    fun removeRuntimePackage(runtimeId: String) {
        viewModelScope.launch {
            val removed = runCatching { runtimeManager.removeRuntime(runtimeId) }.getOrDefault(false)
            if (removed) {
                val updated = runtimeManager.listInstalledRuntimes()
                _uiState.update { it.copy(installedRuntimes = updated) }
                emitSnackbar("Removed runtime: $runtimeId")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Renderer Extension Plugins (RendererPluginRegistry)
    // -------------------------------------------------------------------------

    fun refreshRuntimesAndPlugins() {
        viewModelScope.launch {
            val runtimes = runCatching { runtimeManager.listInstalledRuntimes() }.getOrDefault(emptyList())
            val plugins = runCatching { pluginRegistry.discoverPlugins() }.getOrDefault(emptyList())
            val activePluginId = runCatching { pluginRegistry.getActivePluginId() }.getOrNull()
            _uiState.update {
                it.copy(
                    installedRuntimes = runtimes,
                    discoveredPlugins = plugins,
                    activePluginId = activePluginId
                )
            }
            emitSnackbar("Refreshed runtimes and external renderer plugins.")
        }
    }

    fun importPluginBundle(inputStream: InputStream) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                inputStream.use { stream ->
                    pluginRegistry.importPluginBundle(stream)
                }
            }
            result.onSuccess { descriptor ->
                val plugins = pluginRegistry.discoverPlugins()
                _uiState.update { it.copy(discoveredPlugins = plugins) }
                emitSnackbar("Imported plugin: ${descriptor.displayName}")
            }.onFailure { err ->
                emitSnackbar("Plugin import failed: ${err.message}")
            }
        }
    }

    fun activatePlugin(pluginId: String) {
        viewModelScope.launch {
            pluginRegistry.activatePlugin(pluginId)
                .onSuccess { descriptor ->
                    _uiState.update { it.copy(activePluginId = descriptor.id) }
                    val selected = _uiState.value.selectedInstance
                    if (selected != null) {
                        runCatching {
                            instanceManager.updateInstance(selected.id) {
                                it.copy(selectedRendererPluginId = descriptor.id)
                            }
                        }.onSuccess { updated ->
                            replaceInstanceInState(updated.config)
                        }
                    }
                    emitSnackbar("Activated renderer plugin: ${descriptor.displayName}")
                }
                .onFailure { err ->
                    emitSnackbar("Activation failed: ${err.message}")
                }
        }
    }

    fun removeImportedPlugin(pluginId: String) {
        viewModelScope.launch {
            val removed = runCatching { pluginRegistry.removeImportedPlugin(pluginId) }.getOrDefault(false)
            if (removed) {
                val plugins = pluginRegistry.discoverPlugins()
                val activeId = pluginRegistry.getActivePluginId()
                _uiState.update { it.copy(discoveredPlugins = plugins, activePluginId = activeId) }
                emitSnackbar("Removed plugin bundle: $pluginId")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Microsoft Authentication (MicrosoftAuthManager)
    // -------------------------------------------------------------------------

    fun updateMsaClientId(clientId: String) {
        val cleaned = clientId.trim().ifEmpty { DEFAULT_MSA_CLIENT_ID }
        prefs.edit().putString(KEY_MSA_CLIENT_ID, cleaned).apply()
        _uiState.update { it.copy(msaClientId = cleaned) }
        emitSnackbar("Updated Microsoft OAuth Client ID.")
    }

    fun startDeviceCodeSignIn() {
        authJob?.cancel()
        clearPendingDeviceCode()
        val authManager = MicrosoftAuthManager(clientId = _uiState.value.msaClientId)

        authJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    authState = AuthUiState.RequestingCode,
                    authError = null
                )
            }
            try {
                val deviceCode = authManager.requestDeviceCode()
                savePendingDeviceCode(deviceCode)
                runDeviceCodePolling(authManager, deviceCode)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: AuthException) {
                clearPendingDeviceCode()
                _uiState.update {
                    it.copy(
                        authState = AuthUiState.SignedOut,
                        authError = err.message ?: "Microsoft authentication failed."
                    )
                }
            } catch (t: Throwable) {
                clearPendingDeviceCode()
                _uiState.update {
                    it.copy(
                        authState = AuthUiState.SignedOut,
                        authError = t.message ?: "Unexpected sign-in error."
                    )
                }
            }
        }
    }

    private suspend fun runDeviceCodePolling(
        authManager: MicrosoftAuthManager,
        deviceCode: DeviceCodeResponse
    ) {
        _uiState.update {
            it.copy(
                authState = AuthUiState.DeviceCodePending(
                    userCode = deviceCode.userCode,
                    verificationUri = deviceCode.verificationUri,
                    expiresInSeconds = deviceCode.expiresInSeconds,
                    elapsedSeconds = 0,
                    message = deviceCode.message
                )
            )
        }

        try {
            val session = authManager.pollDeviceCodeAndAuthenticate(deviceCode) { elapsed ->
                _uiState.update { state ->
                    val pending = state.authState as? AuthUiState.DeviceCodePending
                    if (pending != null) {
                        state.copy(authState = pending.copy(elapsedSeconds = elapsed))
                    } else {
                        state
                    }
                }
            }

            clearPendingDeviceCode()
            persistSession(session)
            _uiState.update {
                it.copy(
                    authState = AuthUiState.SignedIn(session = session),
                    authError = null,
                    launchError = null
                )
            }
            emitSnackbar("Signed in as ${session.profile.username}.")
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: AuthException) {
            clearPendingDeviceCode()
            _uiState.update {
                it.copy(
                    authState = AuthUiState.SignedOut,
                    authError = err.message ?: "Microsoft authentication failed."
                )
            }
        } catch (t: Throwable) {
            clearPendingDeviceCode()
            _uiState.update {
                it.copy(
                    authState = AuthUiState.SignedOut,
                    authError = t.message ?: "Unexpected sign-in error."
                )
            }
        }
    }

    fun cancelDeviceCodeSignIn() {
        authJob?.cancel()
        authJob = null
        clearPendingDeviceCode()
        _uiState.update {
            it.copy(
                authState = AuthUiState.SignedOut,
                authError = null
            )
        }
    }

    fun refreshAccountSession() {
        val current = (_uiState.value.authState as? AuthUiState.SignedIn) ?: return
        val authManager = MicrosoftAuthManager(clientId = _uiState.value.msaClientId)

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    authState = current.copy(isRefreshing = true),
                    authError = null
                )
            }
            runCatching { authManager.refreshSession(current.session) }
                .onSuccess { refreshed ->
                    persistSession(refreshed)
                    _uiState.update {
                        it.copy(authState = AuthUiState.SignedIn(session = refreshed, isRefreshing = false))
                    }
                    emitSnackbar("Refreshed Microsoft session for ${refreshed.profile.username}.")
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            authState = current.copy(isRefreshing = false),
                            authError = err.message ?: "Failed to refresh session."
                        )
                    }
                }
        }
    }

    fun signOut() {
        authJob?.cancel()
        authJob = null
        viewModelScope.launch(Dispatchers.IO) {
            if (sessionFile.exists()) sessionFile.delete()
        }
        _uiState.update {
            it.copy(
                authState = AuthUiState.SignedOut,
                authError = null
            )
        }
        emitSnackbar("Signed out of Microsoft account.")
    }

    // -------------------------------------------------------------------------
    // Performance & Settings
    // -------------------------------------------------------------------------

    fun updateHeapAllocation(heapMb: Int) {
        val clamped = heapMb.coerceIn(1024, 8192)
        prefs.edit().putInt(KEY_DEFAULT_HEAP_MB, clamped).apply()
        _uiState.update { it.copy(defaultHeapMb = clamped) }

        val selected = _uiState.value.selectedInstance ?: return
        viewModelScope.launch {
            val minMb = (clamped / 4).coerceIn(256, clamped)
            runCatching {
                instanceManager.updateInstance(selected.id) { current ->
                    current.copy(memoryAllocation = MemoryAllocation(minMb = minMb, maxMb = clamped))
                }
            }.onSuccess { updated ->
                replaceInstanceInState(updated.config)
            }
        }
    }

    fun updateFramePacing(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FRAME_PACING, enabled).apply()
        _uiState.update { it.copy(framePacingEnabled = enabled) }
    }

    fun updateTargetFps(fps: Int) {
        prefs.edit().putInt(KEY_TARGET_FPS, fps).apply()
        _uiState.update { it.copy(targetFps = fps) }
    }

    fun updateAllowOfflineFallback(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OFFLINE_FALLBACK, enabled).apply()
        _uiState.update { it.copy(allowOfflineFallback = enabled) }
    }

    // -------------------------------------------------------------------------
    // Game Launch Flow (GameLaunchCoordinator)
    // -------------------------------------------------------------------------

    fun dismissLaunchError() {
        _uiState.update { it.copy(launchError = null) }
    }

    fun cancelLaunch() {
        launchJob?.cancel()
        launchJob = null
        _uiState.update { it.copy(launchState = LaunchPhaseState.Idle) }
    }

    fun launchSelectedInstance() {
        val state = _uiState.value
        val instance = state.selectedInstance
        if (instance == null) {
            _uiState.update {
                it.copy(
                    launchError = LaunchErrorBanner(
                        title = "No Instance Selected",
                        message = "Create or select a game instance before launching.",
                        actionHint = ErrorActionHint.NONE
                    )
                )
            }
            return
        }

        if (state.launchState.isBusy) return

        launchJob?.cancel()
        launchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    launchError = null,
                    launchState = LaunchPhaseState.Preflight("Checking account & environment...")
                )
            }

            try {
                // 1. Resolve or refresh Microsoft session if signed in
                var activeSession = (state.authState as? AuthUiState.SignedIn)?.session
                val authManager = MicrosoftAuthManager(clientId = state.msaClientId)
                if (activeSession != null && authManager.isSessionExpired(activeSession)) {
                    _uiState.update {
                        it.copy(launchState = LaunchPhaseState.Preflight("Refreshing Microsoft session..."))
                    }
                    val refreshed = authManager.refreshSession(activeSession)
                    activeSession = refreshed
                    persistSession(refreshed)
                    _uiState.update {
                        it.copy(authState = AuthUiState.SignedIn(session = refreshed))
                    }
                }

                // 2. Resolve Mojang + modloader profile
                _uiState.update {
                    it.copy(
                        launchState = LaunchPhaseState.ResolvingProfile(
                            "Resolving ${instance.modloaderType.name} profile for MC ${instance.minecraftVersion}..."
                        )
                    )
                }
                val platform = buildTargetPlatform(instance)
                val profile = modloaderEngine.resolveProfile(
                    minecraftVersion = instance.minecraftVersion,
                    loaderType = instance.modloaderType,
                    loaderVersion = instance.modloaderVersion,
                    platform = platform
                )

                // 3. Verify & download missing client JAR, libraries, and assets
                _uiState.update {
                    it.copy(launchState = LaunchPhaseState.VerifyingAssets("Auditing game files & SHA-1 hashes..."))
                }
                val assetIndex = profile.mergedMetadata.assetIndex?.let { ref ->
                    manifestClient.fetchAssetIndex(ref)
                }
                val downloadPlan = manifestClient.buildDownloadPlan(
                    version = profile.mergedMetadata,
                    assetIndex = assetIndex,
                    storageLayout = sharedStorage,
                    platform = platform
                )

                if (downloadPlan.pendingTasks.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            launchState = LaunchPhaseState.DownloadingAssets(
                                completedFiles = 0,
                                totalFiles = downloadPlan.pendingTasks.size,
                                downloadedBytes = 0L,
                                totalBytes = downloadPlan.pendingBytes,
                                currentFile = null
                            )
                        )
                    }
                    val execResult = manifestClient.executeDownloadPlan(downloadPlan) { progress ->
                        _uiState.update {
                            it.copy(
                                launchState = LaunchPhaseState.DownloadingAssets(
                                    completedFiles = progress.completedFiles,
                                    totalFiles = progress.totalFiles,
                                    downloadedBytes = progress.downloadedBytes,
                                    totalBytes = progress.totalBytes,
                                    currentFile = progress.currentFile
                                )
                            )
                        }
                    }
                    if (!execResult.isSuccess) {
                        val firstReason = execResult.failures.firstOrNull()?.reason ?: "Download error"
                        throw IllegalStateException(
                            "Failed to download ${execResult.failures.size} file(s): $firstReason"
                        )
                    }
                }

                // 4. Run GameLaunchCoordinator preflight & build GameActivity Intent
                _uiState.update {
                    it.copy(launchState = LaunchPhaseState.PreparingSession("Building native JVM launch spec..."))
                }
                val effectiveFps = if (state.targetFps <= 0) 240 else state.targetFps.coerceIn(30, 240)
                val planResult = launchCoordinator.prepareLaunch(
                    instanceConfig = instance,
                    session = activeSession,
                    preResolvedProfile = profile,
                    allowOfflineFallback = state.allowOfflineFallback,
                    requireClasspathFilesOnDisk = true,
                    enableFramePacing = state.framePacingEnabled,
                    targetFps = effectiveFps
                )

                planResult.fold(
                    onSuccess = { plan ->
                        runCatching { instanceManager.recordSessionStats(instance.id) }
                        reloadInstancesAndSelect(instance.id)
                        _uiState.update { it.copy(launchState = LaunchPhaseState.Idle) }
                        _events.emit(LauncherEvent.StartGameActivity(plan.intent))
                    },
                    onFailure = { error ->
                        _uiState.update {
                            it.copy(
                                launchState = LaunchPhaseState.Idle,
                                launchError = mapLaunchError(error)
                            )
                        }
                    }
                )
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(launchState = LaunchPhaseState.Idle) }
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        launchState = LaunchPhaseState.Idle,
                        launchError = mapLaunchError(t)
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private fun buildTargetPlatform(config: InstanceConfig): TargetPlatform {
        val features = buildMap {
            put("has_custom_resolution", config.resolution != null)
            put("is_demo_user", false)
        }
        return when (runtimeManager.primaryAbi()) {
            "x86_64" -> TargetPlatform.androidX86_64(features = features)
            else -> TargetPlatform.androidArm64(features = features)
        }
    }

    private fun mapLaunchError(error: Throwable): LaunchErrorBanner = when (error) {
        is LaunchValidationException.AuthenticationRequired -> LaunchErrorBanner(
            title = "Microsoft Sign-In Required",
            message = error.message ?: "Sign in with Microsoft before launching.",
            actionHint = ErrorActionHint.OPEN_ACCOUNT
        )
        is LaunchValidationException.RuntimeNotInstalled -> LaunchErrorBanner(
            title = "JDK Runtime Missing",
            message = error.message ?: "Install a compatible JDK runtime package first.",
            actionHint = ErrorActionHint.OPEN_RUNTIMES
        )
        is LaunchValidationException.RuntimeCorrupted -> LaunchErrorBanner(
            title = "JDK Runtime Corrupted",
            message = error.message ?: "Reinstall the JDK runtime package in Runtimes.",
            actionHint = ErrorActionHint.OPEN_RUNTIMES
        )
        is LaunchValidationException.RendererPluginMissing -> LaunchErrorBanner(
            title = "Renderer Plugin Required",
            message = error.message ?: "Import and activate a renderer extension plugin first.",
            actionHint = ErrorActionHint.OPEN_RUNTIMES
        )
        is LaunchValidationException.RendererPluginInvalid -> LaunchErrorBanner(
            title = "Renderer Plugin Invalid (${error.status.name})",
            message = error.message ?: "Select a valid 64-bit ABI-compatible renderer plugin.",
            actionHint = ErrorActionHint.OPEN_RUNTIMES
        )
        is LaunchValidationException.GameFilesMissing -> LaunchErrorBanner(
            title = "Game Files Incomplete",
            message = error.message ?: "Some game JARs are missing on disk.",
            actionHint = ErrorActionHint.NONE
        )
        is AuthException -> LaunchErrorBanner(
            title = "Authentication Error",
            message = error.message ?: "Please re-authenticate your Microsoft account.",
            actionHint = ErrorActionHint.OPEN_ACCOUNT
        )
        else -> LaunchErrorBanner(
            title = "Launch Failed",
            message = error.message ?: error::class.java.simpleName,
            actionHint = ErrorActionHint.NONE
        )
    }

    private suspend fun reloadInstancesAndSelect(selectedId: String) {
        val handles: List<InstanceHandle> = instanceManager.listInstances()
        val configs = handles.map { it.config }
        val resolvedId = if (configs.any { it.id == selectedId }) selectedId else configs.firstOrNull()?.id
        _uiState.update {
            it.copy(
                instances = configs,
                selectedInstanceId = resolvedId
            )
        }
        if (resolvedId != null) {
            loadModsForInstance(resolvedId)
        }
    }

    private fun replaceInstanceInState(updated: InstanceConfig) {
        _uiState.update { state ->
            state.copy(
                instances = state.instances.map { if (it.id == updated.id) updated else it }
            )
        }
    }

    private fun restorePersistedSession() {
        viewModelScope.launch(Dispatchers.IO) {
            val session = if (sessionFile.isFile) {
                runCatching {
                    json.decodeFromString<MinecraftSession>(sessionFile.readText(Charsets.UTF_8))
                }.getOrNull()
            } else {
                null
            }

            if (session != null) {
                clearPendingDeviceCode()
                _uiState.update { it.copy(authState = AuthUiState.SignedIn(session = session)) }
                return@launch
            }

            val pending = loadValidPendingDeviceCode() ?: return@launch
            withContext(Dispatchers.Main) {
                authJob?.cancel()
                val authManager = MicrosoftAuthManager(clientId = _uiState.value.msaClientId)
                authJob = viewModelScope.launch {
                    runDeviceCodePolling(authManager, pending)
                }
            }
        }
    }

    private fun savePendingDeviceCode(deviceCode: DeviceCodeResponse) {
        val expiresAtMs = System.currentTimeMillis() + (deviceCode.expiresInSeconds * 1000L)
        prefs.edit()
            .putString(KEY_PENDING_DEVICE_CODE_JSON, json.encodeToString(deviceCode))
            .putLong(KEY_PENDING_DEVICE_CODE_EXPIRES_MS, expiresAtMs)
            .apply()
    }

    private fun loadValidPendingDeviceCode(): DeviceCodeResponse? {
        val raw = prefs.getString(KEY_PENDING_DEVICE_CODE_JSON, null) ?: return null
        val expiresAtMs = prefs.getLong(KEY_PENDING_DEVICE_CODE_EXPIRES_MS, 0L)
        val remainingSec = ((expiresAtMs - System.currentTimeMillis()) / 1000L).toInt()
        if (remainingSec <= 5) {
            clearPendingDeviceCode()
            return null
        }
        return runCatching {
            json.decodeFromString<DeviceCodeResponse>(raw).copy(expiresInSeconds = remainingSec)
        }.getOrNull()
    }

    private fun clearPendingDeviceCode() {
        prefs.edit()
            .remove(KEY_PENDING_DEVICE_CODE_JSON)
            .remove(KEY_PENDING_DEVICE_CODE_EXPIRES_MS)
            .apply()
    }

    private suspend fun persistSession(session: MinecraftSession) = withContext(Dispatchers.IO) {
        sessionFile.parentFile?.mkdirs()
        val tmp = File(sessionFile.parentFile, "${sessionFile.name}.tmp")
        tmp.writeText(json.encodeToString(session), Charsets.UTF_8)
        if (sessionFile.exists()) sessionFile.delete()
        if (!tmp.renameTo(sessionFile)) {
            tmp.copyTo(sessionFile, overwrite = true)
            tmp.delete()
        }
    }

    private fun emitSnackbar(message: String) {
        _events.tryEmit(LauncherEvent.ShowSnackbar(message))
    }

    override fun onCleared() {
        authJob?.cancel()
        runtimeInstallJob?.cancel()
        launchJob?.cancel()
        loaderVersionsJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val PREFS_NAME = "saltos_launcher_prefs"
        private const val AUTH_DIR_NAME = "auth"
        private const val SESSION_FILE_NAME = "msa_session.json"
        private const val INSTANCES_DIR = "instances"
        private const val SHARED_STORAGE_DIR = "minecraft_shared"

        private const val KEY_MSA_CLIENT_ID = "msa_client_id"
        private const val KEY_DEFAULT_HEAP_MB = "default_heap_mb"
        private const val KEY_FRAME_PACING = "frame_pacing_enabled"
        private const val KEY_TARGET_FPS = "target_fps"
        private const val KEY_OFFLINE_FALLBACK = "allow_offline_fallback"
        private const val KEY_PENDING_DEVICE_CODE_JSON = "pending_device_code_json"
        private const val KEY_PENDING_DEVICE_CODE_EXPIRES_MS = "pending_device_code_expires_ms"

        const val DEFAULT_MSA_CLIENT_ID = "656b70b4-21c4-443c-807c-e06115b1221a"
        private const val PLACEHOLDER_MSA_CLIENT_ID = "00000000-0000-0000-0000-000000000000"
    }
}

// -----------------------------------------------------------------------------
// UI State & One-Shot Events
// -----------------------------------------------------------------------------

data class LauncherUiState(
    val primaryAbi: String = "arm64-v8a",
    val authState: AuthUiState = AuthUiState.SignedOut,
    val authError: String? = null,
    val msaClientId: String = LauncherViewModel.DEFAULT_MSA_CLIENT_ID,
    val instances: List<InstanceConfig> = emptyList(),
    val selectedInstanceId: String? = null,
    val availableVersions: List<VersionSummary> = emptyList(),
    val latestReleaseVersion: String? = null,
    val latestSnapshotVersion: String? = null,
    val isLoadingVersions: Boolean = false,
    val availableLoaderVersions: List<ModloaderVersionInfo> = emptyList(),
    val isLoadingLoaderVersions: Boolean = false,
    val selectedInstanceMods: List<InstalledMod> = emptyList(),
    val installedRuntimes: List<InstalledRuntime> = emptyList(),
    val runtimeInstallProgress: RuntimeInstallProgress = RuntimeInstallProgress.Idle,
    val discoveredPlugins: List<RendererPluginDescriptor> = emptyList(),
    val activePluginId: String? = null,
    val launchState: LaunchPhaseState = LaunchPhaseState.Idle,
    val launchError: LaunchErrorBanner? = null,
    val defaultHeapMb: Int = 2048,
    val framePacingEnabled: Boolean = true,
    val targetFps: Int = 60,
    val allowOfflineFallback: Boolean = false
) {
    val selectedInstance: InstanceConfig?
        get() = instances.firstOrNull { it.id == selectedInstanceId }

    val activePlugin: RendererPluginDescriptor?
        get() = discoveredPlugins.firstOrNull { it.id == activePluginId }
}

sealed interface AuthUiState {
    data object SignedOut : AuthUiState
    data object RequestingCode : AuthUiState
    data class DeviceCodePending(
        val userCode: String,
        val verificationUri: String,
        val expiresInSeconds: Int,
        val elapsedSeconds: Int = 0,
        val message: String? = null
    ) : AuthUiState

    data class SignedIn(
        val session: MinecraftSession,
        val isRefreshing: Boolean = false
    ) : AuthUiState {
        val username: String get() = session.profile.username
        val uuid: String get() = session.profile.uuid
    }
}

sealed interface LaunchPhaseState {
    val isBusy: Boolean get() = this !is Idle

    data object Idle : LaunchPhaseState
    data class Preflight(val message: String) : LaunchPhaseState
    data class ResolvingProfile(val message: String) : LaunchPhaseState
    data class VerifyingAssets(val message: String) : LaunchPhaseState
    data class DownloadingAssets(
        val completedFiles: Int,
        val totalFiles: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val currentFile: String?
    ) : LaunchPhaseState {
        val fraction: Float
            get() = when {
                totalBytes > 0L -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                totalFiles > 0 -> (completedFiles.toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f)
                else -> 0f
            }
    }

    data class PreparingSession(val message: String) : LaunchPhaseState
}

enum class ErrorActionHint {
    NONE,
    OPEN_ACCOUNT,
    OPEN_RUNTIMES,
    OPEN_MODS
}

data class LaunchErrorBanner(
    val title: String,
    val message: String,
    val actionHint: ErrorActionHint = ErrorActionHint.NONE
)

sealed interface LauncherEvent {
    data class StartGameActivity(val intent: Intent) : LauncherEvent
    data class ShowSnackbar(val message: String) : LauncherEvent
}
