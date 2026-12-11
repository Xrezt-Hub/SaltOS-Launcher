/*
 * Copyright (c) 2026 Xrezt-Hub. All rights reserved.
 * Proprietary and Confidential - SaltOS Launcher (com.saltos.launcher).
 * Unauthorized copying, distribution, or modification of this file is strictly prohibited.
 */

package com.saltos.mcengine.manifest

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Clean-room Mojang official manifest client, version metadata parser, Android-aware OS/arch
 * rule evaluator, and parallel SHA-1 verified download planner/executor.
 */
class MojangManifestClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val json: Json = defaultJson()
) {
    companion object {
        const val VERSION_MANIFEST_V2_URL =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        const val RESOURCES_BASE_URL =
            "https://resources.download.minecraft.net"
        const val MOJANG_LIBRARIES_BASE_URL =
            "https://libraries.minecraft.net"

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
        }
    }

    /**
     * Fetches the official Mojang v2 version manifest.
     */
    suspend fun fetchVersionManifest(): VersionManifestV2 = withContext(Dispatchers.IO) {
        val body = fetchString(VERSION_MANIFEST_V2_URL)
        json.decodeFromString<VersionManifestV2>(body)
    }

    /**
     * Fetches and parses a specific Minecraft version JSON from its manifest summary entry.
     * Optionally verifies the payload against [VersionSummary.sha1].
     */
    suspend fun fetchVersionMetadata(
        summary: VersionSummary,
        verifySha1: Boolean = true
    ): VersionMetadata = withContext(Dispatchers.IO) {
        val raw = fetchString(summary.url)
        if (verifySha1 && !summary.sha1.isNullOrBlank()) {
            val actual = computeSha1Hex(raw.toByteArray(Charsets.UTF_8))
            if (!actual.equals(summary.sha1, ignoreCase = true)) {
                throw IOException(
                    "Version metadata SHA-1 mismatch for ${summary.id}: expected ${summary.sha1}, got $actual"
                )
            }
        }
        json.decodeFromString<VersionMetadata>(raw)
    }

    /**
     * Fetches and parses a version JSON by ID via the official v2 manifest.
     */
    suspend fun fetchVersionMetadataById(versionId: String): VersionMetadata {
        val manifest = fetchVersionManifest()
        val summary = manifest.versions.firstOrNull { it.id == versionId }
            ?: throw NoSuchElementException("Minecraft version '$versionId' not found in official manifest.")
        return fetchVersionMetadata(summary)
    }

    /**
     * Fetches and parses the asset index JSON referenced by a [VersionMetadata].
     */
    suspend fun fetchAssetIndex(assetIndex: AssetIndexRef): AssetIndexFile = withContext(Dispatchers.IO) {
        val raw = fetchString(assetIndex.url)
        val actual = computeSha1Hex(raw.toByteArray(Charsets.UTF_8))
        if (!actual.equals(assetIndex.sha1, ignoreCase = true)) {
            throw IOException(
                "Asset index SHA-1 mismatch for ${assetIndex.id}: expected ${assetIndex.sha1}, got $actual"
            )
        }
        json.decodeFromString<AssetIndexFile>(raw)
    }

    /**
     * Builds a complete, SHA-1 audited [DownloadPlan] for a resolved [VersionMetadata] and its
     * [AssetIndexFile]. Existing files on disk whose SHA-1 matches are skipped from [DownloadPlan.pendingTasks].
     */
    suspend fun buildDownloadPlan(
        version: VersionMetadata,
        assetIndex: AssetIndexFile?,
        storageLayout: SharedGameStorage,
        platform: TargetPlatform = TargetPlatform.androidArm64()
    ): DownloadPlan = withContext(Dispatchers.IO) {
        val allTasks = mutableListOf<DownloadTask>()

        // 1. Client JAR
        val clientDownload = version.downloads?.client
        if (clientDownload != null) {
            val jarName = version.jar ?: version.id
            val clientJarFile = File(storageLayout.versionsDir, "$jarName/$jarName.jar")
            allTasks += DownloadTask(
                url = clientDownload.url,
                destination = clientJarFile,
                sha1 = clientDownload.sha1,
                size = clientDownload.size,
                category = DownloadCategory.CLIENT_JAR
            )
        }

        // 2. Libraries filtered by OS/arch rules
        val seenPaths = HashSet<String>()
        for (library in version.libraries) {
            if (!RuleEvaluator.isAllowed(library.rules, platform)) continue

            val artifact = resolveLibraryArtifact(library)
            if (artifact != null && seenPaths.add(artifact.path)) {
                allTasks += DownloadTask(
                    url = artifact.url,
                    destination = File(storageLayout.librariesDir, artifact.path),
                    sha1 = artifact.sha1,
                    size = artifact.size,
                    category = DownloadCategory.LIBRARY
                )
            }
        }

        // 3. Asset Index JSON
        val indexRef = version.assetIndex
        if (indexRef != null) {
            val indexFile = File(storageLayout.assetsDir, "indexes/${indexRef.id}.json")
            allTasks += DownloadTask(
                url = indexRef.url,
                destination = indexFile,
                sha1 = indexRef.sha1,
                size = indexRef.size,
                category = DownloadCategory.ASSET_INDEX
            )
        }

        // 4. Asset Objects (deduplicated by hash)
        if (assetIndex != null) {
            val seenHashes = HashSet<String>()
            for ((_, obj) in assetIndex.objects) {
                if (!seenHashes.add(obj.hash)) continue
                val prefix = obj.hash.take(2)
                val dest = File(storageLayout.assetsDir, "objects/$prefix/${obj.hash}")
                allTasks += DownloadTask(
                    url = "$RESOURCES_BASE_URL/$prefix/${obj.hash}",
                    destination = dest,
                    sha1 = obj.hash,
                    size = obj.size,
                    category = DownloadCategory.ASSET_OBJECT
                )
            }
        }

        // 5. Log4j configuration file (if declared)
        val logFile = version.logging?.client?.file
        if (logFile != null) {
            allTasks += DownloadTask(
                url = logFile.url,
                destination = File(storageLayout.assetsDir, "log_configs/${logFile.id}"),
                sha1 = logFile.sha1,
                size = logFile.size,
                category = DownloadCategory.LOG_CONFIG
            )
        }

        // Verify local cache in parallel to determine which files actually need downloading.
        val pending = allTasks.filter { task -> !isFileValidOnDisk(task) }

        DownloadPlan(
            versionId = version.id,
            allTasks = allTasks,
            pendingTasks = pending,
            totalBytes = allTasks.sumOf { it.size.coerceAtLeast(0L) },
            pendingBytes = pending.sumOf { it.size.coerceAtLeast(0L) }
        )
    }

    /**
     * Executes all pending downloads in parallel with bounded concurrency, atomic temp-file writes,
     * exponential backoff retries, and strict SHA-1 verification.
     */
    suspend fun executeDownloadPlan(
        plan: DownloadPlan,
        maxConcurrency: Int = 8,
        maxRetries: Int = 3,
        onProgress: (suspend (DownloadProgress) -> Unit)? = null
    ): DownloadExecutionResult = coroutineScope {
        val semaphore = Semaphore(maxConcurrency.coerceIn(1, 32))
        val completedFiles = AtomicInteger(0)
        val downloadedBytes = AtomicLong(0L)
        val totalFiles = plan.pendingTasks.size
        val totalBytes = plan.pendingBytes

        if (totalFiles == 0) {
            onProgress?.invoke(
                DownloadProgress(
                    completedFiles = 0,
                    totalFiles = 0,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    currentFile = null
                )
            )
            return@coroutineScope DownloadExecutionResult(
                succeededCount = 0,
                failures = emptyList()
            )
        }

        val results = plan.pendingTasks.map { task ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val failure = downloadWithRetry(task, maxRetries)
                    if (failure == null) {
                        val done = completedFiles.incrementAndGet()
                        val bytes = downloadedBytes.addAndGet(task.size.coerceAtLeast(0L))
                        onProgress?.invoke(
                            DownloadProgress(
                                completedFiles = done,
                                totalFiles = totalFiles,
                                downloadedBytes = bytes,
                                totalBytes = totalBytes,
                                currentFile = task.destination.name
                            )
                        )
                    }
                    failure
                }
            }
        }.awaitAll()

        val failures = results.filterNotNull()
        DownloadExecutionResult(
            succeededCount = totalFiles - failures.size,
            failures = failures
        )
    }

    private suspend fun downloadWithRetry(task: DownloadTask, maxRetries: Int): DownloadFailure? {
        var attempt = 0
        var lastError: Throwable? = null
        while (attempt <= maxRetries) {
            try {
                downloadAndVerify(task)
                return null
            } catch (t: Throwable) {
                lastError = t
                attempt++
                if (attempt <= maxRetries) {
                    delay(400L * (1L shl (attempt - 1).coerceAtMost(4)))
                }
            }
        }
        return DownloadFailure(task = task, reason = lastError?.message ?: "Unknown download error")
    }

    private fun downloadAndVerify(task: DownloadTask) {
        val parent = task.destination.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }

        val tempFile = File(task.destination.parentFile, "${task.destination.name}.part")
        val request = Request.Builder().url(task.url).get().build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} downloading ${task.url}")
            }
            val bodyStream = response.body?.byteStream()
                ?: throw IOException("Empty response body for ${task.url}")

            val digest = MessageDigest.getInstance("SHA-1")
            bodyStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }

            if (!task.sha1.isNullOrBlank()) {
                val actualSha1 = bytesToHex(digest.digest())
                if (!actualSha1.equals(task.sha1, ignoreCase = true)) {
                    tempFile.delete()
                    throw IOException(
                        "SHA-1 mismatch for ${task.destination.name}: expected ${task.sha1}, got $actualSha1"
                    )
                }
            }

            if (task.destination.exists()) {
                task.destination.delete()
            }
            if (!tempFile.renameTo(task.destination)) {
                tempFile.copyTo(task.destination, overwrite = true)
                tempFile.delete()
            }
        }
    }

    private fun isFileValidOnDisk(task: DownloadTask): Boolean {
        val file = task.destination
        if (!file.exists() || !file.isFile) return false
        if (task.size > 0L && file.length() != task.size) return false
        if (task.sha1.isNullOrBlank()) return file.length() > 0L
        return computeFileSha1Hex(file).equals(task.sha1, ignoreCase = true)
    }

    private fun fetchString(url: String): String {
        val request = Request.Builder().url(url).get().build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} fetching $url")
            }
            return response.body?.string() ?: throw IOException("Empty body from $url")
        }
    }

    /**
     * Resolves a library entry to its concrete [ArtifactDownload], synthesizing the Maven path
     * and URL when a modloader profile omits the `downloads.artifact` block.
     */
    fun resolveLibraryArtifact(library: LibraryEntry): ArtifactDownload? {
        library.downloads?.artifact?.let { return it }

        val mavenPath = mavenCoordinateToPath(library.name) ?: return null
        val baseUrl = (library.url ?: MOJANG_LIBRARIES_BASE_URL).trimEnd('/')
        return ArtifactDownload(
            path = mavenPath,
            url = "$baseUrl/$mavenPath",
            sha1 = library.sha1,
            size = library.size ?: -1L
        )
    }
}

/**
 * Evaluates Mojang `rules` blocks against an Android target platform.
 *
 * Android devices run a Linux kernel and select Linux Java/LWJGL artifacts from Mojang manifests
 * (`os.name == "linux"`), while architecture rules match `arm64`/`aarch64` or `x86_64`/`amd64`.
 */
object RuleEvaluator {

    fun isAllowed(rules: List<Rule>?, platform: TargetPlatform): Boolean {
        if (rules.isNullOrEmpty()) return true
        var allowed = false
        for (rule in rules) {
            if (matchesRule(rule, platform)) {
                allowed = rule.action == "allow"
            }
        }
        return allowed
    }

    fun matchesRule(rule: Rule, platform: TargetPlatform): Boolean {
        rule.os?.let { osRule ->
            if (osRule.name != null && !osRule.name.equals(platform.mojangOsName, ignoreCase = true)) {
                return false
            }
            if (osRule.arch != null && !platform.arch.matchesMojangArch(osRule.arch)) {
                return false
            }
            if (osRule.version != null) {
                val regex = runCatching { Regex(osRule.version) }.getOrNull()
                if (regex != null && !regex.containsMatchIn(platform.osVersion)) {
                    return false
                }
            }
        }

        rule.features?.let { requiredFeatures ->
            for ((featureName, expectedValue) in requiredFeatures) {
                val actualValue = platform.features[featureName] ?: false
                if (actualValue != expectedValue) {
                    return false
                }
            }
        }

        return true
    }

    /**
     * Flattens Mojang's polymorphic argument list (plain strings or `{ rules, value }` objects)
     * into concrete CLI tokens for the given [TargetPlatform].
     */
    fun resolveArguments(
        elements: List<JsonElement>?,
        platform: TargetPlatform,
        json: Json = MojangManifestClient.defaultJson()
    ): List<String> {
        if (elements.isNullOrEmpty()) return emptyList()
        val resolved = mutableListOf<String>()

        for (element in elements) {
            when (element) {
                is JsonPrimitive -> resolved += element.content
                is JsonObject -> {
                    val rulesEl = element["rules"]
                    val rules = rulesEl?.let { json.decodeFromJsonElement<List<Rule>>(it) }
                    if (!isAllowed(rules, platform)) continue

                    when (val valueEl = element["value"]) {
                        is JsonPrimitive -> resolved += valueEl.content
                        is JsonArray -> valueEl.forEach { item ->
                            if (item is JsonPrimitive) resolved += item.content
                        }
                        else -> Unit
                    }
                }
                else -> Unit
            }
        }
        return resolved
    }
}

enum class TargetArch(private val aliases: Set<String>) {
    ARM64(setOf("arm64", "aarch64", "arm64-v8a")),
    X86_64(setOf("x86_64", "amd64", "x64")),
    ARM32(setOf("arm", "arm32", "armeabi-v7a")),
    X86(setOf("x86", "i386", "i686"));

    fun matchesMojangArch(mojangArch: String): Boolean {
        return mojangArch.lowercase() in aliases
    }

    companion object {
        fun fromAndroidAbi(abi: String): TargetArch = when (abi.lowercase()) {
            "arm64-v8a", "aarch64", "arm64" -> ARM64
            "x86_64", "amd64" -> X86_64
            "armeabi-v7a", "arm" -> ARM32
            "x86" -> X86
            else -> ARM64
        }
    }
}

data class TargetPlatform(
    val mojangOsName: String = "linux",
    val arch: TargetArch = TargetArch.ARM64,
    val osVersion: String = "android",
    val features: Map<String, Boolean> = emptyMap()
) {
    companion object {
        fun androidArm64(features: Map<String, Boolean> = emptyMap()) =
            TargetPlatform(mojangOsName = "linux", arch = TargetArch.ARM64, features = features)

        fun androidX86_64(features: Map<String, Boolean> = emptyMap()) =
            TargetPlatform(mojangOsName = "linux", arch = TargetArch.X86_64, features = features)
    }
}

data class SharedGameStorage(
    val rootDir: File
) {
    val versionsDir: File get() = File(rootDir, "versions")
    val librariesDir: File get() = File(rootDir, "libraries")
    val assetsDir: File get() = File(rootDir, "assets")
}

// -----------------------------------------------------------------------------
// Official Mojang JSON Models
// -----------------------------------------------------------------------------

@Serializable
data class VersionManifestV2(
    val latest: LatestVersions,
    val versions: List<VersionSummary>
)

@Serializable
data class LatestVersions(
    val release: String,
    val snapshot: String
)

@Serializable
data class VersionSummary(
    val id: String,
    val type: String,
    val url: String,
    val time: String,
    val releaseTime: String,
    val sha1: String? = null,
    val complianceLevel: Int = 0
)

@Serializable
data class VersionMetadata(
    val id: String,
    val type: String = "release",
    val mainClass: String? = null,
    val inheritsFrom: String? = null,
    val jar: String? = null,
    val assets: String? = null,
    val assetIndex: AssetIndexRef? = null,
    val downloads: VersionDownloads? = null,
    val libraries: List<LibraryEntry> = emptyList(),
    val arguments: VersionArguments? = null,
    val minecraftArguments: String? = null,
    val javaVersion: JavaVersionRequirement? = null,
    val logging: LoggingConfig? = null,
    val releaseTime: String? = null,
    val time: String? = null
)

@Serializable
data class AssetIndexRef(
    val id: String,
    val sha1: String,
    val size: Long,
    val totalSize: Long = 0L,
    val url: String
)

@Serializable
data class AssetIndexFile(
    val objects: Map<String, AssetObject> = emptyMap()
)

@Serializable
data class AssetObject(
    val hash: String,
    val size: Long
)

@Serializable
data class VersionDownloads(
    val client: DownloadEntry? = null,
    @SerialName("client_mappings") val clientMappings: DownloadEntry? = null,
    val server: DownloadEntry? = null
)

@Serializable
data class DownloadEntry(
    val sha1: String? = null,
    val size: Long = -1L,
    val url: String
)

@Serializable
data class LibraryEntry(
    val name: String,
    val downloads: LibraryDownloads? = null,
    val url: String? = null,
    val sha1: String? = null,
    val size: Long? = null,
    val rules: List<Rule>? = null,
    val natives: Map<String, String>? = null
)

@Serializable
data class LibraryDownloads(
    val artifact: ArtifactDownload? = null,
    val classifiers: Map<String, ArtifactDownload>? = null
)

@Serializable
data class ArtifactDownload(
    val path: String,
    val url: String,
    val sha1: String? = null,
    val size: Long = -1L
)

@Serializable
data class Rule(
    val action: String,
    val os: OsRule? = null,
    val features: Map<String, Boolean>? = null
)

@Serializable
data class OsRule(
    val name: String? = null,
    val arch: String? = null,
    val version: String? = null
)

@Serializable
data class VersionArguments(
    val game: List<JsonElement> = emptyList(),
    val jvm: List<JsonElement> = emptyList()
)

@Serializable
data class JavaVersionRequirement(
    val component: String = "java-runtime-delta",
    val majorVersion: Int = 21
)

@Serializable
data class LoggingConfig(
    val client: ClientLogging? = null
)

@Serializable
data class ClientLogging(
    val argument: String,
    val file: LoggingFile,
    val type: String
)

@Serializable
data class LoggingFile(
    val id: String,
    val sha1: String,
    val size: Long,
    val url: String
)

// -----------------------------------------------------------------------------
// Download Planner Models & Utilities
// -----------------------------------------------------------------------------

enum class DownloadCategory {
    CLIENT_JAR,
    LIBRARY,
    ASSET_INDEX,
    ASSET_OBJECT,
    LOG_CONFIG
}

data class DownloadTask(
    val url: String,
    val destination: File,
    val sha1: String?,
    val size: Long,
    val category: DownloadCategory
)

data class DownloadPlan(
    val versionId: String,
    val allTasks: List<DownloadTask>,
    val pendingTasks: List<DownloadTask>,
    val totalBytes: Long,
    val pendingBytes: Long
)

data class DownloadProgress(
    val completedFiles: Int,
    val totalFiles: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val currentFile: String?
)

data class DownloadFailure(
    val task: DownloadTask,
    val reason: String
)

data class DownloadExecutionResult(
    val succeededCount: Int,
    val failures: List<DownloadFailure>
) {
    val isSuccess: Boolean get() = failures.isEmpty()
}

/**
 * Converts a Maven coordinate (`group:artifact:version[:classifier][@ext]`) to a relative
 * repository path (e.g. `org/ow2/asm/asm/9.7/asm-9.7.jar`).
 */
fun mavenCoordinateToPath(coordinate: String): String? {
    val extSplit = coordinate.split("@", limit = 2)
    val extension = extSplit.getOrElse(1) { "jar" }
    val parts = extSplit[0].split(":")
    if (parts.size < 3) return null

    val groupPath = parts[0].replace('.', '/')
    val artifact = parts[1]
    val version = parts[2]
    val classifier = parts.getOrNull(3)?.takeIf { it.isNotBlank() }

    val fileName = if (classifier != null) {
        "$artifact-$version-$classifier.$extension"
    } else {
        "$artifact-$version.$extension"
    }
    return "$groupPath/$artifact/$version/$fileName"
}

internal fun computeSha1Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-1").digest(bytes)
    return bytesToHex(digest)
}

internal fun computeFileSha1Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-1")
    FileInputStream(file).use { input ->
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            digest.update(buffer, 0, read)
        }
    }
    return bytesToHex(digest.digest())
}

private fun bytesToHex(bytes: ByteArray): String {
    val chars = CharArray(bytes.size * 2)
    val hex = "0123456789abcdef"
    for (i in bytes.indices) {
        val v = bytes[i].toInt() and 0xFF
        chars[i * 2] = hex[v ushr 4]
        chars[i * 2 + 1] = hex[v and 0x0F]
    }
    return String(chars)
}
