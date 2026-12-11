/*
 * Copyright (c) 2026 Xrezt-Hub. All rights reserved.
 * Proprietary and Confidential - SaltOS Launcher (com.saltos.launcher).
 * Unauthorized copying, distribution, or modification of this file is strictly prohibited.
 */

package com.saltos.mcengine.instance

import com.saltos.mcengine.modloaders.ModloaderType
import com.saltos.mcengine.modloaders.ModsDirectoryManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Isolated per-instance configuration for SaltOS Launcher.
 *
 * Each instance binds its own Minecraft version, modloader, memory budget, JRE runtime plugin ID,
 * graphics renderer plugin ID, and JVM flags while keeping saves, configs, and mods isolated
 * under its dedicated game directory.
 */
@Serializable
data class InstanceConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val minecraftVersion: String,
    val modloaderType: ModloaderType = ModloaderType.VANILLA,
    val modloaderVersion: String? = null,
    val memoryAllocation: MemoryAllocation = MemoryAllocation(),
    val selectedRuntimeId: String = DEFAULT_RUNTIME_ID,
    val selectedRendererPluginId: String = DEFAULT_RENDERER_PLUGIN_ID,
    val jvmFlags: List<String> = DEFAULT_JVM_FLAGS,
    val extraGameArgs: List<String> = emptyList(),
    val resolution: ResolutionConfig? = null,
    val environmentVariables: Map<String, String> = emptyMap(),
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val lastPlayedAtEpochMs: Long? = null,
    val totalPlayTimeSeconds: Long = 0L
) {
    companion object {
        const val DEFAULT_RUNTIME_ID = "saltos.runtime.jre21.arm64"
        const val DEFAULT_RENDERER_PLUGIN_ID = "saltos.renderer.vulkan-zink"

        val DEFAULT_JVM_FLAGS: List<String> = listOf(
            "-XX:+UseG1GC",
            "-XX:+ParallelRefProcEnabled",
            "-XX:MaxGCPauseMillis=100",
            "-XX:+UnlockExperimentalVMOptions",
            "-XX:+DisableExplicitGC",
            "-XX:G1NewSizePercent=20",
            "-XX:G1ReservePercent=20"
        )
    }

    init {
        require(id.isNotBlank()) { "Instance id must not be blank." }
        require(name.isNotBlank()) { "Instance name must not be blank." }
        require(minecraftVersion.isNotBlank()) { "Minecraft version must not be blank." }
        require(selectedRuntimeId.isNotBlank()) { "selectedRuntimeId must not be blank." }
        require(selectedRendererPluginId.isNotBlank()) { "selectedRendererPluginId must not be blank." }
    }
}

@Serializable
data class MemoryAllocation(
    val minMb: Int = 512,
    val maxMb: Int = 2048
) {
    init {
        require(minMb >= 256) { "Minimum heap allocation must be at least 256 MB." }
        require(maxMb >= minMb) { "Maximum heap allocation ($maxMb MB) must be >= minimum ($minMb MB)." }
    }

    fun toJvmHeapFlags(): List<String> = listOf("-Xms${minMb}M", "-Xmx${maxMb}M")
}

@Serializable
data class ResolutionConfig(
    val width: Int,
    val height: Int,
    val scaleFactor: Float = 1.0f
) {
    init {
        require(width > 0 && height > 0) { "Resolution dimensions must be positive." }
        require(scaleFactor in 0.25f..2.0f) { "Scale factor must be within 0.25..2.0." }
    }
}

/**
 * Filesystem layout for a single isolated SaltOS game instance.
 */
class InstanceDirectoryLayout(
    val instanceRootDir: File
) {
    val configFile: File get() = File(instanceRootDir, "instance.json")
    val gameDir: File get() = File(instanceRootDir, "minecraft")
    val modsDir: File get() = File(gameDir, "mods")
    val configDir: File get() = File(gameDir, "config")
    val savesDir: File get() = File(gameDir, "saves")
    val resourcePacksDir: File get() = File(gameDir, "resourcepacks")
    val shaderPacksDir: File get() = File(gameDir, "shaderpacks")
    val logsDir: File get() = File(gameDir, "logs")
    val nativesDir: File get() = File(instanceRootDir, "natives")

    fun ensureDirectories() {
        listOf(
            instanceRootDir,
            gameDir,
            modsDir,
            configDir,
            savesDir,
            resourcePacksDir,
            shaderPacksDir,
            logsDir,
            nativesDir
        ).forEach { dir ->
            if (!dir.exists()) dir.mkdirs()
        }
    }

    fun modsManager(): ModsDirectoryManager = ModsDirectoryManager(modsDir)
}

/**
 * Thread-safe manager for creating, persisting, updating, duplicating, and isolating
 * Minecraft game instances under [instancesRootDir].
 */
class InstanceManager(
    private val instancesRootDir: File,
    private val json: Json = defaultJson()
) {
    companion object {
        fun defaultJson(): Json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }

    private val lock = Mutex()

    /**
     * Creates a new isolated instance directory tree and atomically writes its `instance.json`.
     */
    suspend fun createInstance(config: InstanceConfig): InstanceHandle = lock.withLock {
        withContext(Dispatchers.IO) {
            val layout = layoutFor(config.id)
            if (layout.configFile.exists()) {
                throw IllegalStateException("Instance '${config.id}' already exists.")
            }
            layout.ensureDirectories()
            writeConfigAtomically(layout.configFile, config)
            InstanceHandle(config = config, layout = layout)
        }
    }

    /**
     * Loads a single instance by ID, or returns `null` if it does not exist.
     */
    suspend fun getInstance(instanceId: String): InstanceHandle? = lock.withLock {
        withContext(Dispatchers.IO) {
            val layout = layoutFor(instanceId)
            if (!layout.configFile.exists()) return@withContext null
            val config = json.decodeFromString<InstanceConfig>(layout.configFile.readText(Charsets.UTF_8))
            InstanceHandle(config = config, layout = layout)
        }
    }

    /**
     * Lists all valid persisted instances sorted by most recently played, then creation time.
     */
    suspend fun listInstances(): List<InstanceHandle> = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!instancesRootDir.exists()) return@withContext emptyList()
            instancesRootDir.listFiles()
                .orEmpty()
                .filter { it.isDirectory }
                .mapNotNull { dir ->
                    val layout = InstanceDirectoryLayout(dir)
                    if (!layout.configFile.exists()) return@mapNotNull null
                    runCatching {
                        val cfg = json.decodeFromString<InstanceConfig>(layout.configFile.readText(Charsets.UTF_8))
                        InstanceHandle(config = cfg, layout = layout)
                    }.getOrNull()
                }
                .sortedWith(
                    compareByDescending<InstanceHandle> { it.config.lastPlayedAtEpochMs ?: 0L }
                        .thenByDescending { it.config.createdAtEpochMs }
                )
        }
    }

    /**
     * Applies a functional update to an existing instance's [InstanceConfig] and persists atomically.
     */
    suspend fun updateInstance(
        instanceId: String,
        transform: (InstanceConfig) -> InstanceConfig
    ): InstanceHandle = lock.withLock {
        withContext(Dispatchers.IO) {
            val layout = layoutFor(instanceId)
            if (!layout.configFile.exists()) {
                throw NoSuchElementException("Instance '$instanceId' not found.")
            }
            val current = json.decodeFromString<InstanceConfig>(layout.configFile.readText(Charsets.UTF_8))
            val updated = transform(current).copy(id = current.id)
            writeConfigAtomically(layout.configFile, updated)
            InstanceHandle(config = updated, layout = layout)
        }
    }

    /**
     * Records a launch timestamp and optional session duration delta for an instance.
     */
    suspend fun recordSessionStats(
        instanceId: String,
        playedAtEpochMs: Long = System.currentTimeMillis(),
        addedPlayTimeSeconds: Long = 0L
    ): InstanceHandle = updateInstance(instanceId) { current ->
        current.copy(
            lastPlayedAtEpochMs = playedAtEpochMs,
            totalPlayTimeSeconds = current.totalPlayTimeSeconds + addedPlayTimeSeconds.coerceAtLeast(0L)
        )
    }

    /**
     * Duplicates an instance's configuration and isolated `mods/` + `config/` directories
     * (excluding `saves/` and `logs/` by default) into a new instance ID.
     */
    suspend fun duplicateInstance(
        sourceInstanceId: String,
        newName: String,
        includeSaves: Boolean = false
    ): InstanceHandle = lock.withLock {
        withContext(Dispatchers.IO) {
            val sourceLayout = layoutFor(sourceInstanceId)
            if (!sourceLayout.configFile.exists()) {
                throw NoSuchElementException("Source instance '$sourceInstanceId' not found.")
            }
            val sourceConfig = json.decodeFromString<InstanceConfig>(
                sourceLayout.configFile.readText(Charsets.UTF_8)
            )
            val newConfig = sourceConfig.copy(
                id = UUID.randomUUID().toString(),
                name = newName,
                createdAtEpochMs = System.currentTimeMillis(),
                lastPlayedAtEpochMs = null,
                totalPlayTimeSeconds = 0L
            )
            val targetLayout = layoutFor(newConfig.id)
            targetLayout.ensureDirectories()

            if (sourceLayout.modsDir.exists()) {
                sourceLayout.modsDir.copyRecursively(targetLayout.modsDir, overwrite = true)
            }
            if (sourceLayout.configDir.exists()) {
                sourceLayout.configDir.copyRecursively(targetLayout.configDir, overwrite = true)
            }
            if (includeSaves && sourceLayout.savesDir.exists()) {
                sourceLayout.savesDir.copyRecursively(targetLayout.savesDir, overwrite = true)
            }

            writeConfigAtomically(targetLayout.configFile, newConfig)
            InstanceHandle(config = newConfig, layout = targetLayout)
        }
    }

    /**
     * Permanently deletes an instance and its isolated directory tree.
     */
    suspend fun deleteInstance(instanceId: String): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            val layout = layoutFor(instanceId)
            if (!layout.instanceRootDir.exists()) return@withContext false
            layout.instanceRootDir.deleteRecursively()
        }
    }

    /**
     * Composes the effective JVM argument list for launching an instance, placing memory bounds
     * first and filtering duplicate `-Xms`/`-Xmx` overrides from custom user flags.
     */
    fun buildEffectiveJvmFlags(config: InstanceConfig): List<String> {
        val sanitizedCustomFlags = config.jvmFlags.filterNot { flag ->
            flag.startsWith("-Xms") || flag.startsWith("-Xmx")
        }
        return config.memoryAllocation.toJvmHeapFlags() + sanitizedCustomFlags
    }

    fun layoutFor(instanceId: String): InstanceDirectoryLayout {
        val safeId = instanceId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return InstanceDirectoryLayout(File(instancesRootDir, safeId))
    }

    private fun writeConfigAtomically(targetFile: File, config: InstanceConfig) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        tmpFile.writeText(json.encodeToString(config), Charsets.UTF_8)
        if (targetFile.exists()) {
            targetFile.delete()
        }
        if (!tmpFile.renameTo(targetFile)) {
            tmpFile.copyTo(targetFile, overwrite = true)
            tmpFile.delete()
            if (!targetFile.exists()) {
                throw IOException("Failed to persist instance configuration to ${targetFile.path}")
            }
        }
    }
}

data class InstanceHandle(
    val config: InstanceConfig,
    val layout: InstanceDirectoryLayout
)
