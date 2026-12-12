// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.game

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.saltos.launcher.BuildConfig
import com.saltos.launcher.nativebridge.NativeBridge
import com.saltos.launcher.plugins.PluginValidationStatus
import com.saltos.launcher.plugins.RendererPluginDescriptor
import com.saltos.launcher.plugins.RendererPluginRegistry
import com.saltos.launcher.runtime.InstalledRuntime
import com.saltos.launcher.runtime.RuntimePackageManager
import com.saltos.mcengine.auth.MinecraftSession
import com.saltos.mcengine.instance.InstanceConfig
import com.saltos.mcengine.instance.InstanceDirectoryLayout
import com.saltos.mcengine.instance.InstanceManager
import com.saltos.mcengine.manifest.MojangManifestClient
import com.saltos.mcengine.manifest.SharedGameStorage
import com.saltos.mcengine.manifest.TargetPlatform
import com.saltos.mcengine.modloaders.ModloaderEngine
import com.saltos.mcengine.modloaders.ResolvedLaunchProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.ZipFile

/**
 * Coordinates all pre-launch resolution across `:mc-engine`, [RuntimePackageManager], and
 * [RendererPluginRegistry], producing a validated [LaunchSpec] and [Intent] to start
 * [GameActivity] in its isolated `:game` process.
 */
class GameLaunchCoordinator(
    private val context: Context,
    private val instanceManager: InstanceManager,
    private val runtimeManager: RuntimePackageManager,
    private val pluginRegistry: RendererPluginRegistry,
    private val sharedStorage: SharedGameStorage,
    private val manifestClient: MojangManifestClient = MojangManifestClient(),
    private val modloaderEngine: ModloaderEngine = ModloaderEngine(manifestClient = manifestClient),
    private val bridgeAssetStager: SaltBridgeAssetStager = SaltBridgeAssetStager(context)
) {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /**
     * Resolves the target JDK runtime, external renderer plugin, modloader profile, classpath,
     * JVM arguments, and game arguments for [instanceConfig], returning a validated [LaunchPlan]
     * containing both the [LaunchSpec] and a ready-to-start [Intent] for [GameActivity].
     *
     * @param instanceConfig The instance configuration to launch.
     * @param session Optional authenticated [MinecraftSession]; if omitted, a local offline
     *   identity is substituted when [allowOfflineFallback] is `true`.
     * @param preResolvedProfile Optional already-resolved [ResolvedLaunchProfile] to skip
     *   redundant upstream manifest/modloader resolution.
     * @param allowOfflineFallback Permits launching without an authenticated Microsoft session.
     * @param requireClasspathFilesOnDisk When `true`, verifies the client JAR and all resolved
     *   library JARs exist on disk before building the launch [Intent].
     * @param logLevel Native core log verbosity (`trace`, `debug`, `info`, `warn`, `error`).
     * @param targetFps Target frame pacing rate forwarded to `CoreInitConfig`.
     */
    suspend fun prepareLaunch(
        instanceConfig: InstanceConfig,
        session: MinecraftSession? = null,
        preResolvedProfile: ResolvedLaunchProfile? = null,
        allowOfflineFallback: Boolean = false,
        requireClasspathFilesOnDisk: Boolean = true,
        logLevel: String = "info",
        enableFramePacing: Boolean = true,
        targetFps: Int = 60
    ): Result<LaunchPlan> = withContext(Dispatchers.IO) {
        runCatching {
            val identity = resolveIdentity(session, allowOfflineFallback)

            // 1. Ensure isolated instance directories exist
            val layout = instanceManager.layoutFor(instanceConfig.id)
            layout.ensureDirectories()

            // 2. Resolve runtime-downloaded JDK (libjvm.so + runtime root)
            val (runtime, libJvmFile) = resolveRuntime(instanceConfig.selectedRuntimeId)

            // 3. Resolve and validate external renderer extension plugin (.so)
            val (plugin, pluginSoFile) = resolveRendererPlugin(instanceConfig.selectedRendererPluginId)

            // 4. Resolve Mojang / modloader profile for this device's 64-bit ABI
            val platform = buildTargetPlatform(instanceConfig)
            val profile = preResolvedProfile ?: modloaderEngine.resolveProfile(
                minecraftVersion = instanceConfig.minecraftVersion,
                loaderType = instanceConfig.modloaderType,
                loaderVersion = instanceConfig.modloaderVersion,
                platform = platform
            )

            // 5. Stage SaltOS LWJGL bridge JAR and assemble deduplicated classpath
            //    (bridge JAR prepended first, followed by libraries + client JAR)
            val bridgeJarFile = bridgeAssetStager.stageBridgeJar()
            val classpathEntries = assembleClasspath(
                bridgeJarFile = bridgeJarFile,
                profile = profile,
                requireFilesOnDisk = requireClasspathFilesOnDisk
            )
            val classpathString = classpathEntries.joinToString(separator = File.pathSeparator)

            // 6. Stage APK-bundled Bionic natives (e.g. libjnidispatch.so) for HotSpot dlopen
            //    and collect ordered native library search paths
            val stagedApkNativesDir = stageBundledApkNatives()
            val libraryPaths = collectLibrarySearchPaths(
                stagedApkNativesDir = stagedApkNativesDir,
                runtimeRoot = File(runtime.installDirPath),
                libJvmFile = libJvmFile,
                layout = layout,
                pluginSoFile = pluginSoFile
            )

            // 7. Build placeholder map and substitute JVM + game arguments
            val placeholders = buildPlaceholderMap(
                config = instanceConfig,
                layout = layout,
                profile = profile,
                identity = identity,
                classpathString = classpathString
            )

            val effectiveJvmArgs = composeJvmArguments(
                config = instanceConfig,
                runtime = runtime,
                plugin = plugin,
                libraryPaths = libraryPaths,
                profile = profile,
                placeholders = placeholders,
                classpathString = classpathString
            )

            val effectiveGameArgs = composeGameArguments(
                config = instanceConfig,
                profile = profile,
                placeholders = placeholders
            )

            val spec = LaunchSpec(
                instanceId = instanceConfig.id,
                instanceName = instanceConfig.name,
                minecraftVersion = instanceConfig.minecraftVersion,
                profileId = profile.profileId,
                runtimeId = runtime.id,
                runtimeRootPath = File(runtime.installDirPath).canonicalPath,
                libJvmPath = libJvmFile.canonicalPath,
                rendererPluginId = plugin.id,
                rendererPluginSoPath = pluginSoFile.canonicalPath,
                rendererPluginAbiVersion = plugin.abiVersion,
                libraryPaths = libraryPaths,
                jvmArgs = effectiveJvmArgs,
                mainClass = profile.mainClass,
                gameArgs = effectiveGameArgs,
                workingDir = layout.gameDir.canonicalPath,
                resolutionScaleFactor = instanceConfig.resolution?.scaleFactor ?: 1.0f,
                logLevel = logLevel,
                enableFramePacing = enableFramePacing,
                targetFps = targetFps.coerceIn(30, 240)
            )

            val intent = buildGameActivityIntent(spec)
            LaunchPlan(
                spec = spec,
                intent = intent,
                resolvedProfile = profile,
                installedRuntime = runtime,
                rendererPlugin = plugin
            )
        }
    }

    /**
     * Convenience wrapper that prepares the launch and starts [GameActivity] immediately,
     * recording the launch timestamp in [InstanceManager].
     */
    suspend fun launchInstance(
        instanceConfig: InstanceConfig,
        session: MinecraftSession? = null,
        preResolvedProfile: ResolvedLaunchProfile? = null,
        allowOfflineFallback: Boolean = false,
        requireClasspathFilesOnDisk: Boolean = true
    ): Result<LaunchPlan> {
        val planResult = prepareLaunch(
            instanceConfig = instanceConfig,
            session = session,
            preResolvedProfile = preResolvedProfile,
            allowOfflineFallback = allowOfflineFallback,
            requireClasspathFilesOnDisk = requireClasspathFilesOnDisk
        )
        return planResult.onSuccess { plan ->
            runCatching { instanceManager.recordSessionStats(instanceConfig.id) }
            withContext(Dispatchers.Main) {
                context.startActivity(plan.intent)
            }
        }
    }

    /**
     * Builds a validated [Intent] targeting [GameActivity] with the serialized [LaunchSpec] extra.
     */
    fun buildGameActivityIntent(spec: LaunchSpec): Intent {
        require(spec.libJvmPath.isNotBlank()) { "LaunchSpec.libJvmPath must not be blank." }
        require(spec.rendererPluginSoPath.isNotBlank()) { "LaunchSpec.rendererPluginSoPath must not be blank." }
        require(spec.mainClass.isNotBlank()) { "LaunchSpec.mainClass must not be blank." }
        require(spec.workingDir.isNotBlank()) { "LaunchSpec.workingDir must not be blank." }

        return Intent(context, GameActivity::class.java).apply {
            putExtra(GameActivity.EXTRA_LAUNCH_SPEC_JSON, json.encodeToString(spec))
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Preflight & Resolution Steps
    // -------------------------------------------------------------------------

    private fun resolveIdentity(
        session: MinecraftSession?,
        allowOfflineFallback: Boolean
    ): PlayerLaunchIdentity {
        if (session != null) {
            return PlayerLaunchIdentity(
                username = session.profile.username,
                uuid = session.profile.uuid,
                accessToken = session.minecraftAccessToken,
                xboxUserHash = session.xboxUserHash,
                userType = "msa"
            )
        }
        if (!allowOfflineFallback) {
            throw LaunchValidationException.AuthenticationRequired(
                "An authenticated Microsoft account session is required to launch this instance."
            )
        }
        return PlayerLaunchIdentity(
            username = "SaltPlayer",
            uuid = "00000000000000000000000000000000",
            accessToken = "0",
            xboxUserHash = "",
            userType = "legacy"
        )
    }

    private suspend fun resolveRuntime(runtimeId: String): Pair<InstalledRuntime, File> {
        val runtime = runtimeManager.getRuntime(runtimeId)
            ?: throw LaunchValidationException.RuntimeNotInstalled(
                runtimeId = runtimeId,
                message = "JDK runtime '$runtimeId' is not installed. Download a compatible runtime first."
            )
        val libJvm = runtimeManager.resolveLibJvmPath(runtimeId)
            ?: throw LaunchValidationException.RuntimeCorrupted(
                runtimeId = runtimeId,
                message = "Installed runtime '${runtime.displayName}' is missing a readable libjvm.so."
            )
        return runtime to libJvm
    }

    private suspend fun resolveRendererPlugin(pluginId: String): Pair<RendererPluginDescriptor, File> {
        val discovered = pluginRegistry.discoverPlugins()
        val effectiveId = pluginId.ifBlank { pluginRegistry.getActivePluginId().orEmpty() }
        val plugin = discovered.firstOrNull { it.id == effectiveId }
            ?: throw LaunchValidationException.RendererPluginMissing(
                pluginId = effectiveId,
                message = "Renderer extension plugin '$effectiveId' is not installed."
            )

        if (plugin.validationStatus != PluginValidationStatus.VALID) {
            throw LaunchValidationException.RendererPluginInvalid(
                pluginId = plugin.id,
                status = plugin.validationStatus,
                message = "Renderer plugin '${plugin.displayName}' failed validation (${plugin.validationStatus})."
            )
        }

        if (plugin.abiVersion != NativeBridge.RENDERER_PLUGIN_ABI_VERSION) {
            throw LaunchValidationException.RendererPluginInvalid(
                pluginId = plugin.id,
                status = PluginValidationStatus.ABI_VERSION_MISMATCH,
                message = "Renderer plugin '${plugin.displayName}' ABI ${plugin.abiVersion} does not match expected ABI ${NativeBridge.RENDERER_PLUGIN_ABI_VERSION}."
            )
        }

        val soPath = plugin.resolvedSoPath
        val soFile = soPath?.let { File(it) }
        if (soFile == null || !soFile.isFile || !soFile.canRead()) {
            throw LaunchValidationException.RendererPluginInvalid(
                pluginId = plugin.id,
                status = PluginValidationStatus.BINARY_MISSING,
                message = "Renderer plugin '${plugin.displayName}' shared library is missing or unreadable."
            )
        }

        return plugin to soFile.canonicalFile
    }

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

    private fun assembleClasspath(
        bridgeJarFile: File,
        profile: ResolvedLaunchProfile,
        requireFilesOnDisk: Boolean
    ): List<String> {
        val entries = LinkedHashSet<String>()
        val missingFiles = mutableListOf<String>()

        // Prepend saltos-lwjgl-bridge.jar as the FIRST classpath entry so
        // com.saltos.lwjgl.SaltGlfwBridge is always resolvable by the game JVM.
        if (requireFilesOnDisk && !bridgeJarFile.isFile) {
            missingFiles += bridgeJarFile.path
        }
        entries += bridgeJarFile.canonicalPath

        for (library in profile.deduplicatedLibraries) {
            val artifact = manifestClient.resolveLibraryArtifact(library) ?: continue
            val jarFile = File(sharedStorage.librariesDir, artifact.path)
            if (requireFilesOnDisk && !jarFile.isFile) {
                missingFiles += jarFile.path
            }
            entries += jarFile.canonicalPath
        }

        val jarName = profile.mergedMetadata.jar ?: profile.minecraftVersion
        val clientJar = File(sharedStorage.versionsDir, "$jarName/$jarName.jar")
        if (requireFilesOnDisk && !clientJar.isFile) {
            missingFiles += clientJar.path
        }
        entries += clientJar.canonicalPath

        if (missingFiles.isNotEmpty()) {
            throw LaunchValidationException.GameFilesMissing(
                missingPaths = missingFiles,
                message = "Missing ${missingFiles.size} required game/library JAR(s). Run asset/library sync before launching."
            )
        }

        return entries.toList()
    }

    /**
     * Stages APK-packaged Android Bionic `.so` libraries (such as `libjnidispatch.so`) into
     * `filesDir/saltos_natives/<abi>` so the in-process HotSpot JVM can `dlopen` them even when
     * `useLegacyPackaging = false` keeps native libraries uncompressed inside the APK.
     */
    private fun stageBundledApkNatives(): File {
        val abi = runtimeManager.primaryAbi()
        val outDir = File(context.filesDir, "saltos_natives/$abi").apply { mkdirs() }
        val apkPaths = buildList {
            context.applicationInfo?.sourceDir?.let(::add)
            context.applicationInfo?.splitSourceDirs?.forEach(::add)
        }
        val prefix = "lib/$abi/"
        for (apkPath in apkPaths) {
            runCatching {
                ZipFile(apkPath).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory || !entry.name.startsWith(prefix)) continue
                        val fileName = entry.name.removePrefix(prefix)
                        if (fileName.contains('/') || !fileName.endsWith(".so")) continue
                        if (fileName == "libsaltos_core.so") continue
                        val dest = File(outDir, fileName)
                        if (!dest.isFile || dest.length() != entry.size) {
                            zip.getInputStream(entry).use { input ->
                                dest.outputStream().use { output ->
                                    input.copyTo(output)
                                }
                            }
                            dest.setReadable(true, false)
                        }
                    }
                }
            }
        }
        return outDir
    }

    private fun collectLibrarySearchPaths(
        stagedApkNativesDir: File,
        runtimeRoot: File,
        libJvmFile: File,
        layout: InstanceDirectoryLayout,
        pluginSoFile: File
    ): List<String> {
        val candidates = listOfNotNull(
            stagedApkNativesDir,
            context.applicationInfo?.nativeLibraryDir?.let(::File),
            libJvmFile.parentFile,
            libJvmFile.parentFile?.parentFile,
            File(runtimeRoot, "lib"),
            File(runtimeRoot, "lib/jli"),
            layout.nativesDir,
            pluginSoFile.parentFile
        )
        return candidates
            .filter { it.isDirectory }
            .map { it.canonicalPath }
            .distinct()
    }

    private fun buildPlaceholderMap(
        config: InstanceConfig,
        layout: InstanceDirectoryLayout,
        profile: ResolvedLaunchProfile,
        identity: PlayerLaunchIdentity,
        classpathString: String
    ): Map<String, String> {
        val assetsIndexName = profile.mergedMetadata.assetIndex?.id
            ?: profile.mergedMetadata.assets
            ?: config.minecraftVersion

        return buildMap {
            put("auth_player_name", identity.username)
            put("version_name", profile.profileId)
            put("game_directory", layout.gameDir.canonicalPath)
            put("assets_root", sharedStorage.assetsDir.canonicalPath)
            put("assets_index_name", assetsIndexName)
            put("auth_uuid", identity.uuid)
            put("auth_access_token", identity.accessToken)
            put("clientid", "")
            put("auth_xuid", identity.xboxUserHash)
            put("user_type", identity.userType)
            put("version_type", profile.mergedMetadata.type)
            put("natives_directory", layout.nativesDir.canonicalPath)
            put("launcher_name", LAUNCHER_NAME)
            put("launcher_version", BuildConfig.VERSION_NAME)
            put("classpath", classpathString)
            put("classpath_separator", File.pathSeparator)
            put("library_directory", sharedStorage.librariesDir.canonicalPath)
            config.resolution?.let { res ->
                put("resolution_width", res.width.toString())
                put("resolution_height", res.height.toString())
            }
        }
    }

    private fun composeJvmArguments(
        config: InstanceConfig,
        runtime: InstalledRuntime,
        plugin: RendererPluginDescriptor,
        libraryPaths: List<String>,
        profile: ResolvedLaunchProfile,
        placeholders: Map<String, String>,
        classpathString: String
    ): List<String> {
        val args = mutableListOf<String>()

        // Instance heap bounds & sanitized user JVM flags
        args += instanceManager.buildEffectiveJvmFlags(config)

        // Core Android/SaltOS runtime properties
        val runtimeRoot = File(runtime.installDirPath).canonicalPath
        val nativeSearchPaths = libraryPaths.joinToString(File.pathSeparator)
        val jvmTmpDir = File(context.cacheDir, "jvm_tmp").apply { mkdirs() }.canonicalPath
        args += "-Djava.home=$runtimeRoot"
        args += "-Djava.io.tmpdir=$jvmTmpDir"
        // Use copy-on-write fork() instead of posix_spawn (libandroid-spawn.so vfork),
        // which shares memory with the parent and wipes HotSpot's SIGSEGV handler in ART libsigchain.
        args += "-Djdk.lang.Process.launchMechanism=FORK"
        args += "-Djava.library.path=$nativeSearchPaths"
        args += "-Dorg.lwjgl.librarypath=$nativeSearchPaths"
        args += "-Dorg.lwjgl.system.allocator=system"
        args += "-Dorg.lwjgl.opengl.contextAPI=native"
        args += "-Dorg.lwjgl.opengl.libname=libSDL3.so"
        args += "-Dorg.lwjgl.egl.libname=libEGL.so"
        args += "-Dorg.lwjgl.vulkan.libname=libvulkan.so"
        args += "-Djna.tmpdir=$jvmTmpDir"
        args += "-Djna.boot.library.path=$nativeSearchPaths"
        args += "-Djna.nosys=false"
        args += "-Djna.nounpack=true"
        args += "--enable-native-access=ALL-UNNAMED"
        args += "-Duser.dir=${placeholders["game_directory"]}"
        args += "-Dsaltos.instance.id=${config.id}"
        args += "-Dsaltos.renderer.plugin=${plugin.id}"
        args += "-Dsaltos.lwjgl.bridge=true"
        args += "-XX:ErrorFile=${placeholders["game_directory"]}/hs_err_saltos.log"

        // Profile-defined JVM arguments with placeholder substitution.
        // Translate CLI-only flags (-cp / -classpath / -p / --module-path) into
        // JNI_CreateJavaVM-compatible -D properties since HotSpot's Invocation API
        // rejects standalone -cp tokens.
        val substitutedProfileArgs = profile.resolvedJvmArgs.map { substitutePlaceholders(it, placeholders) }
        var hasClassPathProp = false
        var idx = 0
        while (idx < substitutedProfileArgs.size) {
            val token = substitutedProfileArgs[idx]
            when {
                (token == "-cp" || token == "-classpath") && idx + 1 < substitutedProfileArgs.size -> {
                    val cpVal = substitutedProfileArgs[idx + 1]
                    args += "-Djava.class.path=$cpVal"
                    hasClassPathProp = true
                    idx += 2
                }
                token.startsWith("-Djava.class.path=") -> {
                    args += token
                    hasClassPathProp = true
                    idx += 1
                }
                (token == "-p" || token == "--module-path") && idx + 1 < substitutedProfileArgs.size -> {
                    args += "-Djdk.module.path=${substitutedProfileArgs[idx + 1]}"
                    idx += 2
                }
                token.startsWith("-Djava.library.path=") -> {
                    // Preserve SaltOS ordered nativeSearchPaths (staged APK natives + JDK + plugin)
                    idx += 1
                }
                else -> {
                    args += token
                    idx += 1
                }
            }
        }

        // Ensure -Djava.class.path is always set for JNI_CreateJavaVM
        if (!hasClassPathProp) {
            args += "-Djava.class.path=$classpathString"
        }

        return args
    }

    private fun composeGameArguments(
        config: InstanceConfig,
        profile: ResolvedLaunchProfile,
        placeholders: Map<String, String>
    ): List<String> {
        val substituted = profile.resolvedGameArgs.map { substitutePlaceholders(it, placeholders) }
        val extra = config.extraGameArgs.map { substitutePlaceholders(it, placeholders) }
        return substituted + extra
    }

    private fun substitutePlaceholders(token: String, values: Map<String, String>): String {
        if (!token.contains("\${")) return token
        return PLACEHOLDER_REGEX.replace(token) { match ->
            val key = match.groupValues[1]
            values[key] ?: match.value
        }
    }

    private data class PlayerLaunchIdentity(
        val username: String,
        val uuid: String,
        val accessToken: String,
        val xboxUserHash: String,
        val userType: String
    )

    companion object {
        private const val LAUNCHER_NAME = "SaltOS Launcher"
        private val PLACEHOLDER_REGEX = Regex("\\$\\{([a-zA-Z0-9_]+)\\}")
    }
}

/**
 * Serializable launch contract passed from [GameLaunchCoordinator] to [GameActivity] across the
 * `:game` process boundary.
 */
@Serializable
data class LaunchSpec(
    val instanceId: String,
    val instanceName: String,
    val minecraftVersion: String,
    val profileId: String,
    val runtimeId: String,
    val runtimeRootPath: String,
    val libJvmPath: String,
    val rendererPluginId: String,
    val rendererPluginSoPath: String,
    val rendererPluginAbiVersion: Int = NativeBridge.RENDERER_PLUGIN_ABI_VERSION,
    val libraryPaths: List<String>,
    val jvmArgs: List<String>,
    val mainClass: String,
    val gameArgs: List<String>,
    val workingDir: String,
    val resolutionScaleFactor: Float = 1.0f,
    val logLevel: String = "info",
    val enableFramePacing: Boolean = true,
    val targetFps: Int = 60
)

/**
 * Result of a successful launch preflight containing the validated [LaunchSpec], ready-to-start
 * [Intent], and resolved metadata snapshots.
 */
data class LaunchPlan(
    val spec: LaunchSpec,
    val intent: Intent,
    val resolvedProfile: ResolvedLaunchProfile,
    val installedRuntime: InstalledRuntime,
    val rendererPlugin: RendererPluginDescriptor
)

/**
 * Structured preflight validation errors raised by [GameLaunchCoordinator].
 */
sealed class LaunchValidationException(message: String) : IllegalStateException(message) {
    class AuthenticationRequired(message: String) : LaunchValidationException(message)
    class RuntimeNotInstalled(val runtimeId: String, message: String) : LaunchValidationException(message)
    class RuntimeCorrupted(val runtimeId: String, message: String) : LaunchValidationException(message)
    class RendererPluginMissing(val pluginId: String, message: String) : LaunchValidationException(message)
    class RendererPluginInvalid(
        val pluginId: String,
        val status: PluginValidationStatus,
        message: String
    ) : LaunchValidationException(message)
    class GameFilesMissing(val missingPaths: List<String>, message: String) : LaunchValidationException(message)
}
