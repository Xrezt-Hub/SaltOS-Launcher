/*
 * Copyright (c) 2026 Xrezt-Hub. All rights reserved.
 * Proprietary and Confidential - SaltOS Launcher (com.saltos.launcher).
 * Unauthorized copying, distribution, or modification of this file is strictly prohibited.
 */

package com.saltos.mcengine.modloaders

import com.saltos.mcengine.manifest.LibraryEntry
import com.saltos.mcengine.manifest.MojangManifestClient
import com.saltos.mcengine.manifest.RuleEvaluator
import com.saltos.mcengine.manifest.TargetPlatform
import com.saltos.mcengine.manifest.VersionArguments
import com.saltos.mcengine.manifest.VersionMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream

@Serializable
enum class ModloaderType {
    VANILLA,
    FABRIC,
    QUILT,
    NEOFORGE,
    FORGE
}

@Serializable
data class ModloaderVersionInfo(
    val loaderType: ModloaderType,
    val loaderVersion: String,
    val minecraftVersion: String,
    val stable: Boolean = true
)

/**
 * Represents a fully merged launch profile ready for classpath assembly and JVM invocation.
 */
data class ResolvedLaunchProfile(
    val profileId: String,
    val minecraftVersion: String,
    val modloaderType: ModloaderType,
    val modloaderVersion: String?,
    val mergedMetadata: VersionMetadata,
    val resolvedJvmArgs: List<String>,
    val resolvedGameArgs: List<String>,
    val deduplicatedLibraries: List<LibraryEntry>,
    val mainClass: String
)

/**
 * Clean-room modloader resolver & profile merger supporting official Fabric, Quilt, NeoForge,
 * and Forge metadata/Maven endpoints.
 */
class ModloaderEngine(
    private val manifestClient: MojangManifestClient = MojangManifestClient(),
    private val httpClient: OkHttpClient = MojangManifestClient.defaultHttpClient(),
    private val json: Json = MojangManifestClient.defaultJson()
) {
    companion object {
        private const val FABRIC_META_BASE = "https://meta.fabricmc.net/v2"
        private const val QUILT_META_BASE = "https://meta.quiltmc.org/v3"
        private const val NEOFORGE_MAVEN_BASE = "https://maven.neoforged.net/releases"
        private const val FORGE_MAVEN_BASE = "https://maven.minecraftforge.net"
        private const val FORGE_PROMOTIONS_URL =
            "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json"
    }

    /**
     * Lists available loader versions for the given [minecraftVersion] from the official upstream API.
     */
    suspend fun listLoaderVersions(
        loaderType: ModloaderType,
        minecraftVersion: String
    ): List<ModloaderVersionInfo> = withContext(Dispatchers.IO) {
        when (loaderType) {
            ModloaderType.VANILLA -> emptyList()
            ModloaderType.FABRIC -> fetchFabricVersions(minecraftVersion)
            ModloaderType.QUILT -> fetchQuiltVersions(minecraftVersion)
            ModloaderType.NEOFORGE -> fetchNeoForgeVersions(minecraftVersion)
            ModloaderType.FORGE -> fetchForgeVersions(minecraftVersion)
        }
    }

    /**
     * Fetches the child modloader profile JSON, resolves its `inheritsFrom` vanilla parent chain,
     * deduplicates classpath libraries, and merges JVM & game arguments for [platform].
     */
    suspend fun resolveProfile(
        minecraftVersion: String,
        loaderType: ModloaderType,
        loaderVersion: String?,
        platform: TargetPlatform = TargetPlatform.androidArm64()
    ): ResolvedLaunchProfile = withContext(Dispatchers.IO) {
        val vanillaMeta = manifestClient.fetchVersionMetadataById(minecraftVersion)

        if (loaderType == ModloaderType.VANILLA || loaderVersion.isNullOrBlank()) {
            val merged = ProfileMerger.mergeChain(listOf(vanillaMeta))
            return@withContext buildResolvedProfile(
                minecraftVersion = minecraftVersion,
                loaderType = ModloaderType.VANILLA,
                loaderVersion = null,
                merged = merged,
                platform = platform
            )
        }

        val childMeta = when (loaderType) {
            ModloaderType.FABRIC -> fetchFabricProfile(minecraftVersion, loaderVersion)
            ModloaderType.QUILT -> fetchQuiltProfile(minecraftVersion, loaderVersion)
            ModloaderType.NEOFORGE -> fetchNeoForgeProfile(loaderVersion)
            ModloaderType.FORGE -> fetchForgeProfile(minecraftVersion, loaderVersion)
            ModloaderType.VANILLA -> vanillaMeta
        }

        // Resolve parent chain if child specifies an explicit inheritsFrom that differs from vanillaMeta.id
        val parentMeta = if (!childMeta.inheritsFrom.isNullOrBlank() && childMeta.inheritsFrom != vanillaMeta.id) {
            manifestClient.fetchVersionMetadataById(childMeta.inheritsFrom)
        } else {
            vanillaMeta
        }

        val merged = ProfileMerger.mergeChain(listOf(parentMeta, childMeta))
        buildResolvedProfile(
            minecraftVersion = minecraftVersion,
            loaderType = loaderType,
            loaderVersion = loaderVersion,
            merged = merged,
            platform = platform
        )
    }

    private fun buildResolvedProfile(
        minecraftVersion: String,
        loaderType: ModloaderType,
        loaderVersion: String?,
        merged: VersionMetadata,
        platform: TargetPlatform
    ): ResolvedLaunchProfile {
        val activeLibs = merged.libraries.filter { RuleEvaluator.isAllowed(it.rules, platform) }
        val jvmArgs = RuleEvaluator.resolveArguments(merged.arguments?.jvm, platform, json)
        val gameArgs = if (!merged.arguments?.game.isNullOrEmpty()) {
            RuleEvaluator.resolveArguments(merged.arguments?.game, platform, json)
        } else {
            merged.minecraftArguments?.split(" ")?.filter { it.isNotBlank() }.orEmpty()
        }

        return ResolvedLaunchProfile(
            profileId = merged.id,
            minecraftVersion = minecraftVersion,
            modloaderType = loaderType,
            modloaderVersion = loaderVersion,
            mergedMetadata = merged,
            resolvedJvmArgs = jvmArgs,
            resolvedGameArgs = gameArgs,
            deduplicatedLibraries = activeLibs,
            mainClass = merged.mainClass
                ?: throw IllegalStateException("Merged profile '${merged.id}' is missing mainClass.")
        )
    }

    // -------------------------------------------------------------------------
    // Official Fabric (meta.fabricmc.net)
    // -------------------------------------------------------------------------

    private fun fetchFabricVersions(minecraftVersion: String): List<ModloaderVersionInfo> {
        val raw = fetchString("$FABRIC_META_BASE/versions/loader/$minecraftVersion")
        val entries = json.decodeFromString<List<FabricLoaderEntry>>(raw)
        return entries.map { entry ->
            ModloaderVersionInfo(
                loaderType = ModloaderType.FABRIC,
                loaderVersion = entry.loader.version,
                minecraftVersion = minecraftVersion,
                stable = entry.loader.stable
            )
        }
    }

    private fun fetchFabricProfile(minecraftVersion: String, loaderVersion: String): VersionMetadata {
        val raw = fetchString("$FABRIC_META_BASE/versions/loader/$minecraftVersion/$loaderVersion/profile/json")
        return json.decodeFromString<VersionMetadata>(raw)
    }

    // -------------------------------------------------------------------------
    // Official Quilt (meta.quiltmc.org)
    // -------------------------------------------------------------------------

    private fun fetchQuiltVersions(minecraftVersion: String): List<ModloaderVersionInfo> {
        val raw = fetchString("$QUILT_META_BASE/versions/loader/$minecraftVersion")
        val entries = json.decodeFromString<List<QuiltLoaderEntry>>(raw)
        return entries.map { entry ->
            ModloaderVersionInfo(
                loaderType = ModloaderType.QUILT,
                loaderVersion = entry.loader.version,
                minecraftVersion = minecraftVersion,
                stable = !entry.loader.version.contains("beta", ignoreCase = true)
            )
        }
    }

    private fun fetchQuiltProfile(minecraftVersion: String, loaderVersion: String): VersionMetadata {
        val raw = fetchString("$QUILT_META_BASE/versions/loader/$minecraftVersion/$loaderVersion/profile/json")
        return json.decodeFromString<VersionMetadata>(raw)
    }

    // -------------------------------------------------------------------------
    // Official NeoForge (maven.neoforged.net)
    // -------------------------------------------------------------------------

    private fun fetchNeoForgeVersions(minecraftVersion: String): List<ModloaderVersionInfo> {
        val xml = fetchString("$NEOFORGE_MAVEN_BASE/net/neoforged/neoforge/maven-metadata.xml")
        val allVersions = extractMavenVersions(xml)

        // NeoForge versions encode MC minor.patch as prefix: e.g. MC 1.21.1 -> NeoForge 21.1.x
        val mcPrefix = minecraftVersion.removePrefix("1.")
        val matching = allVersions
            .filter { it.startsWith("$mcPrefix.") || it == mcPrefix }
            .reversed()

        return matching.map { ver ->
            ModloaderVersionInfo(
                loaderType = ModloaderType.NEOFORGE,
                loaderVersion = ver,
                minecraftVersion = minecraftVersion,
                stable = !ver.contains("beta", ignoreCase = true) && !ver.contains("alpha", ignoreCase = true)
            )
        }
    }

    private fun fetchNeoForgeProfile(loaderVersion: String): VersionMetadata {
        val installerUrl =
            "$NEOFORGE_MAVEN_BASE/net/neoforged/neoforge/$loaderVersion/neoforge-$loaderVersion-installer.jar"
        val jarBytes = fetchBytes(installerUrl)
        return extractVersionJsonFromInstaller(jarBytes, "NeoForge $loaderVersion")
    }

    // -------------------------------------------------------------------------
    // Official Forge (maven.minecraftforge.net / files.minecraftforge.net)
    // -------------------------------------------------------------------------

    private fun fetchForgeVersions(minecraftVersion: String): List<ModloaderVersionInfo> {
        val promoRaw = runCatching { fetchString(FORGE_PROMOTIONS_URL) }.getOrNull()
        val recommended = promoRaw?.let {
            runCatching {
                json.parseToJsonElement(it).jsonObject["promos"]?.jsonObject
                    ?.get("$minecraftVersion-recommended")?.jsonPrimitive?.content
            }.getOrNull()
        }

        val xml = fetchString("$FORGE_MAVEN_BASE/net/minecraftforge/forge/maven-metadata.xml")
        val prefix = "$minecraftVersion-"
        return extractMavenVersions(xml)
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .reversed()
            .map { forgeVer ->
                ModloaderVersionInfo(
                    loaderType = ModloaderType.FORGE,
                    loaderVersion = forgeVer,
                    minecraftVersion = minecraftVersion,
                    stable = forgeVer == recommended
                )
            }
    }

    private fun fetchForgeProfile(minecraftVersion: String, loaderVersion: String): VersionMetadata {
        val fullVersion = if (loaderVersion.startsWith("$minecraftVersion-")) {
            loaderVersion
        } else {
            "$minecraftVersion-$loaderVersion"
        }
        val installerUrl =
            "$FORGE_MAVEN_BASE/net/minecraftforge/forge/$fullVersion/forge-$fullVersion-installer.jar"
        val jarBytes = fetchBytes(installerUrl)
        return extractVersionJsonFromInstaller(jarBytes, "Forge $fullVersion")
    }

    private fun extractVersionJsonFromInstaller(jarBytes: ByteArray, label: String): VersionMetadata {
        ZipInputStream(ByteArrayInputStream(jarBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "version.json") {
                    val content = zis.readBytes().toString(Charsets.UTF_8)
                    return json.decodeFromString<VersionMetadata>(content)
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        throw IOException("Installer archive for $label does not contain version.json.")
    }

    private fun extractMavenVersions(xml: String): List<String> {
        val regex = Regex("<version>([^<]+)</version>")
        return regex.findAll(xml).map { it.groupValues[1].trim() }.toList()
    }

    private fun fetchString(url: String): String = fetchBytes(url).toString(Charsets.UTF_8)

    private fun fetchBytes(url: String): ByteArray {
        val request = Request.Builder().url(url).get().build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} fetching $url")
            }
            return response.body?.bytes() ?: throw IOException("Empty response body from $url")
        }
    }
}

/**
 * Merges ordered inheritance chains `[parent, child, ...]` into a single canonical [VersionMetadata],
 * deduplicating classpath libraries by Maven `group:artifact[:classifier]` (child wins) and
 * merging JVM/game argument lists cleanly.
 */
object ProfileMerger {

    fun mergeChain(chain: List<VersionMetadata>): VersionMetadata {
        require(chain.isNotEmpty()) { "Profile inheritance chain cannot be empty." }
        return chain.reduce { parent, child -> mergeTwo(parent, child) }
    }

    fun mergeTwo(parent: VersionMetadata, child: VersionMetadata): VersionMetadata {
        val mergedLibraries = deduplicateLibraries(parent.libraries, child.libraries)
        val mergedJvmArgs = mergeArgumentElements(parent.arguments?.jvm, child.arguments?.jvm)
        val mergedGameArgs = mergeArgumentElements(
            parentGameElements(parent),
            parentGameElements(child)
        )

        return VersionMetadata(
            id = child.id,
            type = child.type.ifBlank { parent.type },
            mainClass = child.mainClass ?: parent.mainClass,
            inheritsFrom = null,
            jar = child.jar ?: parent.jar ?: parent.id,
            assets = child.assets ?: parent.assets,
            assetIndex = child.assetIndex ?: parent.assetIndex,
            downloads = child.downloads ?: parent.downloads,
            libraries = mergedLibraries,
            arguments = VersionArguments(game = mergedGameArgs, jvm = mergedJvmArgs),
            minecraftArguments = child.minecraftArguments ?: parent.minecraftArguments,
            javaVersion = child.javaVersion ?: parent.javaVersion,
            logging = child.logging ?: parent.logging,
            releaseTime = child.releaseTime ?: parent.releaseTime,
            time = child.time ?: parent.time
        )
    }

    /**
     * Deduplicates libraries by `group:artifact[:classifier]` so child modloader libraries
     * (e.g., newer ASM, Mixin, or Guava) cleanly override vanilla versions without classpath collisions.
     */
    fun deduplicateLibraries(
        parentLibs: List<LibraryEntry>,
        childLibs: List<LibraryEntry>
    ): List<LibraryEntry> {
        val orderedByKey = LinkedHashMap<String, LibraryEntry>()
        // Insert child libraries first or overwrite parent keys so child version takes precedence.
        for (lib in parentLibs) {
            orderedByKey[libraryDeduplicationKey(lib.name)] = lib
        }
        for (lib in childLibs) {
            orderedByKey[libraryDeduplicationKey(lib.name)] = lib
        }
        return orderedByKey.values.toList()
    }

    private fun libraryDeduplicationKey(mavenName: String): String {
        val withoutExt = mavenName.substringBefore("@")
        val parts = withoutExt.split(":")
        return when {
            parts.size >= 4 -> "${parts[0]}:${parts[1]}:${parts[3]}"
            parts.size >= 2 -> "${parts[0]}:${parts[1]}"
            else -> mavenName
        }
    }

    private fun parentGameElements(meta: VersionMetadata): List<JsonElement> {
        if (!meta.arguments?.game.isNullOrEmpty()) {
            return meta.arguments!!.game
        }
        return meta.minecraftArguments
            ?.split(" ")
            ?.filter { it.isNotBlank() }
            ?.map { JsonPrimitive(it) }
            .orEmpty()
    }

    private fun mergeArgumentElements(
        parentArgs: List<JsonElement>?,
        childArgs: List<JsonElement>?
    ): List<JsonElement> {
        val merged = mutableListOf<JsonElement>()
        val seenPrimitives = HashSet<String>()

        fun appendAll(source: List<JsonElement>?) {
            if (source.isNullOrEmpty()) return
            for (el in source) {
                if (el is JsonPrimitive) {
                    val text = el.content
                    // Deduplicate standalone flags (e.g. -DFabricMcEmu=...) while preserving key-value pairs
                    if (text.startsWith("-D") || text.startsWith("-XX:")) {
                        if (!seenPrimitives.add(text)) continue
                    }
                }
                merged += el
            }
        }

        appendAll(parentArgs)
        appendAll(childArgs)
        return merged
    }
}

/**
 * Manages per-instance `mods/` directories with isolated install, enable/disable toggle,
 * removal, and SHA-256 integrity listing.
 */
class ModsDirectoryManager(
    val modsDir: File
) {
    companion object {
        private const val JAR_SUFFIX = ".jar"
        private const val DISABLED_SUFFIX = ".jar.disabled"
    }

    fun ensureExists(): File {
        if (!modsDir.exists()) {
            modsDir.mkdirs()
        }
        return modsDir
    }

    fun listMods(): List<InstalledMod> {
        if (!modsDir.exists()) return emptyList()
        return modsDir.listFiles()
            .orEmpty()
            .filter { file ->
                file.isFile && (
                    file.name.endsWith(JAR_SUFFIX, ignoreCase = true) ||
                        file.name.endsWith(DISABLED_SUFFIX, ignoreCase = true)
                    )
            }
            .sortedBy { it.name.lowercase() }
            .map { file ->
                val enabled = file.name.endsWith(JAR_SUFFIX, ignoreCase = true)
                InstalledMod(
                    fileName = file.name,
                    file = file,
                    enabled = enabled,
                    sizeBytes = file.length(),
                    sha256 = computeSha256(file)
                )
            }
    }

    fun installMod(sourceJar: File, overwrite: Boolean = true): InstalledMod {
        require(sourceJar.exists() && sourceJar.isFile) { "Source mod file does not exist: ${sourceJar.path}" }
        require(sourceJar.name.endsWith(JAR_SUFFIX, ignoreCase = true)) {
            "Mod file must be a .jar archive: ${sourceJar.name}"
        }
        ensureExists()
        val dest = File(modsDir, sourceJar.name)
        sourceJar.copyTo(dest, overwrite = overwrite)
        return InstalledMod(
            fileName = dest.name,
            file = dest,
            enabled = true,
            sizeBytes = dest.length(),
            sha256 = computeSha256(dest)
        )
    }

    fun setModEnabled(fileName: String, enabled: Boolean): InstalledMod {
        val current = File(modsDir, fileName)
        require(current.exists() && current.isFile) { "Mod not found: $fileName" }

        val targetName = when {
            enabled && fileName.endsWith(DISABLED_SUFFIX, ignoreCase = true) ->
                fileName.removeSuffix(".disabled")
            !enabled && fileName.endsWith(JAR_SUFFIX, ignoreCase = true) ->
                "$fileName.disabled"
            else -> fileName
        }

        val target = File(modsDir, targetName)
        if (current != target && !current.renameTo(target)) {
            throw IOException("Failed to rename mod '$fileName' to '$targetName'.")
        }

        return InstalledMod(
            fileName = target.name,
            file = target,
            enabled = enabled,
            sizeBytes = target.length(),
            sha256 = computeSha256(target)
        )
    }

    fun removeMod(fileName: String): Boolean {
        val target = File(modsDir, fileName)
        return target.exists() && target.isFile && target.delete()
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

data class InstalledMod(
    val fileName: String,
    val file: File,
    val enabled: Boolean,
    val sizeBytes: Long,
    val sha256: String
)

// -----------------------------------------------------------------------------
// Upstream Fabric / Quilt Metadata DTOs
// -----------------------------------------------------------------------------

@Serializable
private data class FabricLoaderEntry(
    val loader: FabricLoaderMeta
)

@Serializable
private data class FabricLoaderMeta(
    val version: String,
    val stable: Boolean = true
)

@Serializable
private data class QuiltLoaderEntry(
    val loader: QuiltLoaderMeta
)

@Serializable
private data class QuiltLoaderMeta(
    val version: String
)
