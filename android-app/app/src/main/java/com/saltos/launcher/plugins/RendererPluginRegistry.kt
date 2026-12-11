// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.plugins

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import com.saltos.launcher.nativebridge.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Dynamic Extension Plugin discovery, validation, and activation registry for external renderers.
 *
 * Architecture:
 * - SaltOS Launcher never bundles any open-source renderer inside its APK.
 * - External renderer plugins are discovered at runtime from:
 *   1. Installed Android plugin APKs advertising intent action `com.saltos.launcher.RENDERER_PLUGIN`
 *      with standardized `<meta-data>` descriptors.
 *   2. User-imported plugin bundles stored in app-private `filesDir/plugins/<pluginId>/`.
 * - Before passing any `.so` path to [NativeBridge.attachRendererPlugin], this registry verifies:
 *   - Plugin ABI version matches [NativeBridge.RENDERER_PLUGIN_ABI_VERSION].
 *   - Shared object exists, is readable, and its 64-bit ELF header (`e_machine`) matches the host
 *     architecture (`arm64-v8a` / `x86_64`).
 */
class RendererPluginRegistry(
    private val context: Context
) {
    private val pluginsRoot: File = File(context.filesDir, PLUGINS_DIR_NAME).apply { mkdirs() }
    private val activeStateFile: File = File(pluginsRoot, ACTIVE_STATE_FILE)
    private val mutex = Mutex()

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * Discovers all external renderer plugins from both installed Android packages and
     * user-imported plugin bundles, validating ABI version and ELF architecture for each.
     */
    suspend fun discoverPlugins(): List<RendererPluginDescriptor> = withContext(Dispatchers.IO) {
        val hostAbi = resolveHostAbi()
        val packagePlugins = discoverFromAndroidPackages(hostAbi)
        val importedPlugins = discoverFromImportedBundles(hostAbi)

        // Deduplicate by plugin ID, preferring installed Android packages when both exist
        val merged = LinkedHashMap<String, RendererPluginDescriptor>()
        for (plugin in packagePlugins) merged[plugin.id] = plugin
        for (plugin in importedPlugins) merged.putIfAbsent(plugin.id, plugin)
        merged.values.toList()
    }

    /**
     * Imports a user-supplied renderer plugin bundle (`.zip` containing `plugin.json` and
     * `<abi>/<libraryName>.so`) into app-private `filesDir/plugins/` with Tar/Zip-Slip protection.
     */
    suspend fun importPluginBundle(bundleStream: InputStream): Result<RendererPluginDescriptor> =
        withContext(Dispatchers.IO) {
            runCatching {
                val stagingDir = File(pluginsRoot, ".staging-${UUID.randomUUID()}").apply { mkdirs() }
                try {
                    extractZipSafely(bundleStream, stagingDir)
                    var effectiveRoot = stagingDir

                    // Auto-unwrap GitHub Actions artifact wrapper (.zip containing a single inner .zip)
                    if (!File(effectiveRoot, BUNDLE_MANIFEST_FILE).isFile) {
                        val children = effectiveRoot.listFiles()?.filterNot { it.name.startsWith(".") }.orEmpty()
                        if (children.size == 1 && children[0].isFile && children[0].name.endsWith(".zip", ignoreCase = true)) {
                            val nestedDir = File(stagingDir, ".nested-${UUID.randomUUID()}").apply { mkdirs() }
                            children[0].inputStream().use { innerStream ->
                                extractZipSafely(innerStream, nestedDir)
                            }
                            effectiveRoot = nestedDir
                        }
                    }

                    // Auto-unwrap a single top-level directory if the archive wraps the bundle in a folder
                    if (!File(effectiveRoot, BUNDLE_MANIFEST_FILE).isFile) {
                        val children = effectiveRoot.listFiles()?.filterNot { it.name.startsWith(".") }.orEmpty()
                        if (children.size == 1 && children[0].isDirectory && File(children[0], BUNDLE_MANIFEST_FILE).isFile) {
                            effectiveRoot = children[0]
                        }
                    }

                    val manifestFile = File(effectiveRoot, BUNDLE_MANIFEST_FILE)
                    if (!manifestFile.isFile) {
                        throw IOException("Plugin bundle is missing required $BUNDLE_MANIFEST_FILE")
                    }
                    val manifest = json.decodeFromString<ImportedPluginManifest>(manifestFile.readText())
                    require(manifest.id.matches(VALID_PLUGIN_ID_REGEX)) {
                        "Invalid plugin ID '${manifest.id}'"
                    }

                    val finalDir = File(pluginsRoot, manifest.id)
                    mutex.withLock {
                        if (finalDir.exists()) finalDir.deleteRecursively()
                        if (!effectiveRoot.renameTo(finalDir)) {
                            throw IOException("Failed to move imported plugin bundle into ${finalDir.path}")
                        }
                    }

                    val hostAbi = resolveHostAbi()
                    buildImportedDescriptor(finalDir, manifest, hostAbi)
                } finally {
                    if (stagingDir.exists()) stagingDir.deleteRecursively()
                }
            }
        }

    /**
     * Validates the selected plugin and hands its resolved `.so` path to [NativeBridge].
     */
    suspend fun activatePlugin(pluginId: String): Result<RendererPluginDescriptor> =
        withContext(Dispatchers.IO) {
            val plugin = discoverPlugins().firstOrNull { it.id == pluginId }
                ?: return@withContext Result.failure(IllegalArgumentException("Renderer plugin '$pluginId' not found"))

            if (plugin.validationStatus != PluginValidationStatus.VALID) {
                return@withContext Result.failure(
                    IllegalStateException("Renderer plugin '${plugin.displayName}' failed validation: ${plugin.validationStatus}")
                )
            }

            val resolvedPath = plugin.resolvedSoPath
                ?: return@withContext Result.failure(IllegalStateException("Resolved .so path is missing"))

            val bridgeResult = NativeBridge.attachRendererPlugin(
                pluginSoPath = resolvedPath,
                expectedAbiVersion = NativeBridge.RENDERER_PLUGIN_ABI_VERSION
            )

            bridgeResult.fold(
                onSuccess = {
                    saveActivePluginId(plugin.id)
                    Result.success(plugin)
                },
                onFailure = { error ->
                    Result.failure(error)
                }
            )
        }

    /**
     * Returns the persisted active plugin ID, if one has been selected.
     */
    suspend fun getActivePluginId(): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!activeStateFile.isFile) return@withLock null
            runCatching {
                json.decodeFromString<ActivePluginState>(activeStateFile.readText()).activePluginId
            }.getOrNull()
        }
    }

    /**
     * Removes a user-imported plugin bundle from app-private storage.
     */
    suspend fun removeImportedPlugin(pluginId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val dir = File(pluginsRoot, pluginId)
            if (!dir.isDirectory) return@withLock false
            val deleted = dir.deleteRecursively()
            if (deleted && activeStateFile.isFile) {
                val current = runCatching {
                    json.decodeFromString<ActivePluginState>(activeStateFile.readText()).activePluginId
                }.getOrNull()
                if (current == pluginId) activeStateFile.delete()
            }
            deleted
        }
    }

    // -------------------------------------------------------------------------
    // Discovery Implementations
    // -------------------------------------------------------------------------

    private fun discoverFromAndroidPackages(hostAbi: String): List<RendererPluginDescriptor> {
        val pm = context.packageManager
        val intent = Intent(ACTION_RENDERER_PLUGIN)
        val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
        }

        val results = mutableListOf<RendererPluginDescriptor>()
        for (resolveInfo in services) {
            val serviceInfo = resolveInfo.serviceInfo ?: continue
            val appInfo = serviceInfo.applicationInfo ?: continue
            val meta: Bundle = serviceInfo.metaData ?: appInfo.metaData ?: continue

            val id = meta.getString(META_PLUGIN_ID)?.takeIf { it.isNotBlank() } ?: continue
            val name = meta.getString(META_PLUGIN_NAME)?.takeIf { it.isNotBlank() } ?: id
            val version = meta.getString(META_PLUGIN_VERSION) ?: "1.0.0"
            val abiVersion = meta.getInt(META_PLUGIN_ABI_VERSION, -1)
            val libName = meta.getString(META_PLUGIN_LIB_NAME)?.takeIf { it.isNotBlank() } ?: continue
            val apisRaw = meta.getString(META_PLUGIN_SUPPORTED_APIS).orEmpty()
            val supportedApis = apisRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }

            val sanitizedLibName = File(libName).name
            val nativeDir = appInfo.nativeLibraryDir
            val soFile = if (!nativeDir.isNullOrBlank()) File(nativeDir, sanitizedLibName) else null

            val status = validatePluginBinary(
                abiVersion = abiVersion,
                soFile = soFile,
                hostAbi = hostAbi
            )

            results += RendererPluginDescriptor(
                id = id,
                displayName = name,
                version = version,
                abiVersion = abiVersion,
                source = PluginSource.ANDROID_PACKAGE,
                packageName = serviceInfo.packageName,
                architecture = hostAbi,
                supportedApis = supportedApis,
                resolvedSoPath = soFile?.takeIf { it.isFile }?.canonicalPath,
                validationStatus = status
            )
        }
        return results
    }

    private fun discoverFromImportedBundles(hostAbi: String): List<RendererPluginDescriptor> {
        val dirs = pluginsRoot.listFiles { f -> f.isDirectory && !f.name.startsWith(".") } ?: return emptyList()
        val results = mutableListOf<RendererPluginDescriptor>()
        for (dir in dirs) {
            val manifestFile = File(dir, BUNDLE_MANIFEST_FILE)
            if (!manifestFile.isFile) continue
            val manifest = runCatching {
                json.decodeFromString<ImportedPluginManifest>(manifestFile.readText())
            }.getOrNull() ?: continue
            results += buildImportedDescriptor(dir, manifest, hostAbi)
        }
        return results
    }

    private fun buildImportedDescriptor(
        pluginDir: File,
        manifest: ImportedPluginManifest,
        hostAbi: String
    ): RendererPluginDescriptor {
        val sanitizedLibName = File(manifest.libraryName).name
        val soFile = File(File(pluginDir, hostAbi), sanitizedLibName)
        val status = validatePluginBinary(
            abiVersion = manifest.abiVersion,
            soFile = soFile,
            hostAbi = hostAbi
        )
        return RendererPluginDescriptor(
            id = manifest.id,
            displayName = manifest.displayName,
            version = manifest.version,
            abiVersion = manifest.abiVersion,
            source = PluginSource.IMPORTED_BUNDLE,
            packageName = null,
            architecture = hostAbi,
            supportedApis = manifest.supportedApis,
            resolvedSoPath = soFile.takeIf { it.isFile }?.canonicalPath,
            validationStatus = status
        )
    }

    // -------------------------------------------------------------------------
    // Binary & ABI Validation
    // -------------------------------------------------------------------------

    private fun validatePluginBinary(
        abiVersion: Int,
        soFile: File?,
        hostAbi: String
    ): PluginValidationStatus {
        if (hostAbi !in SUPPORTED_ABIS) {
            return PluginValidationStatus.UNSUPPORTED_HOST_ARCH
        }
        if (abiVersion != NativeBridge.RENDERER_PLUGIN_ABI_VERSION) {
            return PluginValidationStatus.ABI_VERSION_MISMATCH
        }
        if (soFile == null || !soFile.isFile || !soFile.canRead()) {
            return PluginValidationStatus.BINARY_MISSING
        }
        val elfMachine = readElf64Machine(soFile) ?: return PluginValidationStatus.INVALID_ELF_BINARY
        val expectedMachine = when (hostAbi) {
            "arm64-v8a" -> ELF_MACHINE_AARCH64
            "x86_64" -> ELF_MACHINE_X86_64
            else -> return PluginValidationStatus.UNSUPPORTED_HOST_ARCH
        }
        return if (elfMachine == expectedMachine) {
            PluginValidationStatus.VALID
        } else {
            PluginValidationStatus.ARCH_MISMATCH
        }
    }

    /**
     * Parses the first 20 bytes of an ELF header to confirm 64-bit little-endian ELF
     * and return `e_machine` (`EM_AARCH64 = 183`, `EM_X86_64 = 62`).
     */
    private fun readElf64Machine(file: File): Int? {
        val header = ByteArray(20)
        val bytesRead = runCatching {
            FileInputStream(file).use { it.read(header) }
        }.getOrDefault(-1)
        if (bytesRead < 20) return null

        // Magic: 0x7F 'E' 'L' 'F'
        if (header[0] != 0x7F.toByte() ||
            header[1] != 'E'.code.toByte() ||
            header[2] != 'L'.code.toByte() ||
            header[3] != 'F'.code.toByte()
        ) {
            return null
        }
        // EI_CLASS == ELFCLASS64 (2), EI_DATA == ELFDATA2LSB (1)
        if (header[4] != 2.toByte() || header[5] != 1.toByte()) {
            return null
        }
        return ByteBuffer.wrap(header, 18, 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .short
            .toInt() and 0xFFFF
    }

    private fun resolveHostAbi(): String {
        val abis = Build.SUPPORTED_64_BIT_ABIS
        return when {
            abis.contains("arm64-v8a") -> "arm64-v8a"
            abis.contains("x86_64") -> "x86_64"
            else -> abis.firstOrNull() ?: "unknown"
        }
    }

    private suspend fun saveActivePluginId(pluginId: String) {
        mutex.withLock {
            val tmp = File(pluginsRoot, "$ACTIVE_STATE_FILE.tmp")
            tmp.writeText(json.encodeToString(ActivePluginState(activePluginId = pluginId)))
            if (!tmp.renameTo(activeStateFile)) {
                tmp.copyTo(activeStateFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun extractZipSafely(input: InputStream, destDir: File) {
        val canonicalRoot = destDir.canonicalFile
        val rootPrefix = canonicalRoot.path + File.separator
        val buffer = ByteArray(32 * 1024)

        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val outFile = File(canonicalRoot, entry.name).canonicalFile
                if (!outFile.path.startsWith(rootPrefix) && outFile != canonicalRoot) {
                    throw SecurityException("Zip-Slip traversal blocked: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        while (true) {
                            val read = zip.read(buffer)
                            if (read == -1) break
                            fos.write(buffer, 0, read)
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    companion object {
        const val ACTION_RENDERER_PLUGIN = "com.saltos.launcher.RENDERER_PLUGIN"

        const val META_PLUGIN_ID = "com.saltos.launcher.plugin.ID"
        const val META_PLUGIN_NAME = "com.saltos.launcher.plugin.NAME"
        const val META_PLUGIN_VERSION = "com.saltos.launcher.plugin.VERSION"
        const val META_PLUGIN_ABI_VERSION = "com.saltos.launcher.plugin.ABI_VERSION"
        const val META_PLUGIN_LIB_NAME = "com.saltos.launcher.plugin.LIB_NAME"
        const val META_PLUGIN_SUPPORTED_APIS = "com.saltos.launcher.plugin.SUPPORTED_APIS"

        private const val PLUGINS_DIR_NAME = "plugins"
        private const val BUNDLE_MANIFEST_FILE = "plugin.json"
        private const val ACTIVE_STATE_FILE = "active_plugin.json"
        private const val ELF_MACHINE_X86_64 = 62
        private const val ELF_MACHINE_AARCH64 = 183
        private val SUPPORTED_ABIS = setOf("arm64-v8a", "x86_64")
        private val VALID_PLUGIN_ID_REGEX = Regex("^[a-zA-Z0-9._-]{2,64}$")
    }
}

enum class PluginSource {
    ANDROID_PACKAGE,
    IMPORTED_BUNDLE
}

enum class PluginValidationStatus {
    VALID,
    ABI_VERSION_MISMATCH,
    ARCH_MISMATCH,
    UNSUPPORTED_HOST_ARCH,
    BINARY_MISSING,
    INVALID_ELF_BINARY
}

data class RendererPluginDescriptor(
    val id: String,
    val displayName: String,
    val version: String,
    val abiVersion: Int,
    val source: PluginSource,
    val packageName: String?,
    val architecture: String,
    val supportedApis: List<String>,
    val resolvedSoPath: String?,
    val validationStatus: PluginValidationStatus
)

@Serializable
data class ImportedPluginManifest(
    val id: String,
    val displayName: String,
    val version: String,
    val abiVersion: Int,
    val libraryName: String,
    val supportedApis: List<String> = emptyList()
)

@Serializable
private data class ActivePluginState(
    val activePluginId: String? = null
)
