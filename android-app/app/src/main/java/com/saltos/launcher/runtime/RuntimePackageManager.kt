// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.runtime

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Manages runtime-downloaded JDK packages stored exclusively in app-private `filesDir/runtimes/`.
 *
 * Guarantees:
 * - Zero bundled JDK binaries inside the APK.
 * - Streaming HTTP downloads with progress reporting and cancellation support.
 * - Strict SHA-256 verification prior to archive extraction.
 * - Atomic tarball extraction (`.tar.gz` and `.tar.xz`) with path-traversal (Tar-Slip) protection.
 * - Atomic registry manifest persistence (`registry.json`).
 */
class RuntimePackageManager(
    context: Context,
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    private val runtimesRoot: File = File(context.filesDir, RUNTIMES_DIR_NAME).apply { mkdirs() }
    private val stagingRoot: File = File(runtimesRoot, STAGING_DIR_NAME).apply { mkdirs() }
    private val registryFile: File = File(runtimesRoot, REGISTRY_FILE_NAME)
    private val registryMutex = Mutex()

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * Returns the device's primary supported 64-bit ABI (`arm64-v8a` or `x86_64`).
     */
    fun primaryAbi(): String {
        val supported = Build.SUPPORTED_64_BIT_ABIS
        return when {
            supported.contains("arm64-v8a") -> "arm64-v8a"
            supported.contains("x86_64") -> "x86_64"
            else -> supported.firstOrNull() ?: "unsupported"
        }
    }

    /**
     * Lists all installed JDK runtimes recorded in the local registry.
     */
    suspend fun listInstalledRuntimes(): List<InstalledRuntime> = withContext(Dispatchers.IO) {
        registryMutex.withLock {
            readRegistryLocked().runtimes
        }
    }

    /**
     * Looks up a specific installed runtime by ID.
     */
    suspend fun getRuntime(runtimeId: String): InstalledRuntime? =
        listInstalledRuntimes().firstOrNull { it.id == runtimeId }

    /**
     * Resolves the absolute canonical path to `libjvm.so` for an installed runtime,
     * verifying the binary exists on disk before returning.
     */
    suspend fun resolveLibJvmPath(runtimeId: String): File? = withContext(Dispatchers.IO) {
        val runtime = getRuntime(runtimeId) ?: return@withContext null
        val libJvm = File(runtime.installDirPath, runtime.libJvmRelativePath)
        if (libJvm.isFile && libJvm.canRead()) libJvm.canonicalFile else null
    }

    /**
     * Downloads, verifies (SHA-256), and atomically extracts a JDK runtime package.
     * Emits [RuntimeInstallProgress] updates on a background I/O dispatcher.
     */
    fun installRuntime(spec: RuntimeSpec): Flow<RuntimeInstallProgress> = flow {
        require(spec.id.matches(VALID_ID_REGEX)) {
            "Invalid runtime id '${spec.id}'. Only alphanumeric, '.', '-', '_' are permitted."
        }
        val expectedSha = spec.sha256.trim().lowercase()
        require(expectedSha.length == 64 && expectedSha.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Invalid SHA-256 digest format."
        }

        val sessionId = "${spec.id}-${UUID.randomUUID()}"
        val archiveFile = File(stagingRoot, "$sessionId.${spec.archiveFormat.extension}")
        val extractStagingDir = File(stagingRoot, "extract-$sessionId")
        val finalInstallDir = File(runtimesRoot, spec.id)

        try {
            // 1. Streaming download
            emit(RuntimeInstallProgress.Downloading(bytesRead = 0L, totalBytes = spec.sizeBytes))
            val computedSha = downloadAndHash(spec.downloadUrl, archiveFile, spec.sizeBytes) { read, total ->
                emit(RuntimeInstallProgress.Downloading(bytesRead = read, totalBytes = total))
            }

            // 2. SHA-256 integrity check
            emit(RuntimeInstallProgress.Verifying)
            if (!constantTimeEquals(computedSha, expectedSha)) {
                throw SecurityException(
                    "SHA-256 mismatch for ${spec.id}: expected $expectedSha, got $computedSha"
                )
            }

            // 3. Streaming extraction into isolated staging directory
            extractStagingDir.mkdirs()
            val entryCount = extractTarballStreaming(
                archiveFile = archiveFile,
                format = spec.archiveFormat,
                destDir = extractStagingDir
            ) { extracted ->
                emit(RuntimeInstallProgress.Extracting(entriesExtracted = extracted))
            }

            if (entryCount == 0) {
                throw IOException("Runtime archive ${spec.id} contained no extractable entries.")
            }

            // Normalize single top-level directory if archive wraps JDK root
            val normalizedRoot = unwrapSingleTopLevelDir(extractStagingDir)

            // Locate libjvm.so inside the extracted JDK tree
            val libJvmFile = findLibJvm(normalizedRoot)
                ?: throw IOException("Extracted runtime ${spec.id} does not contain libjvm.so.")
            val libJvmRelative = libJvmFile.relativeTo(normalizedRoot).path

            // 4. Atomic swap into final app-private runtime directory
            val installedRuntime = registryMutex.withLock {
                if (finalInstallDir.exists()) {
                    val backupDir = File(stagingRoot, "backup-$sessionId")
                    if (!finalInstallDir.renameTo(backupDir)) {
                        finalInstallDir.deleteRecursively()
                    } else {
                        backupDir.deleteRecursively()
                    }
                }

                if (!normalizedRoot.renameTo(finalInstallDir)) {
                    throw IOException("Atomic move failed from ${normalizedRoot.path} to ${finalInstallDir.path}")
                }

                val record = InstalledRuntime(
                    id = spec.id,
                    displayName = spec.displayName,
                    javaVersion = spec.javaVersion,
                    arch = spec.arch,
                    sha256 = expectedSha,
                    installDirPath = finalInstallDir.canonicalPath,
                    libJvmRelativePath = libJvmRelative,
                    installedAtEpochMs = System.currentTimeMillis()
                )
                val current = readRegistryLocked().runtimes.filterNot { it.id == spec.id }
                writeRegistryLocked(RuntimeRegistryManifest(runtimes = current + record))
                record
            }

            emit(RuntimeInstallProgress.Completed(installedRuntime))
        } catch (t: Throwable) {
            emit(RuntimeInstallProgress.Failed(t.message ?: t::class.java.simpleName))
            throw t
        } finally {
            archiveFile.delete()
            extractStagingDir.deleteRecursively()
        }
    }.flowOn(Dispatchers.IO)


    /**
     * Imports a user-selected local `.tar.gz` or `.tar.xz` JDK runtime archive,
     * computing its SHA-256 digest locally, extracting atomically with Tar-Slip protection,
     * and verifying `libjvm.so` is present before registering it.
     */
    fun installLocalRuntime(
        archiveFile: File,
        originalFileName: String
    ): Flow<RuntimeInstallProgress> = flow {
        val lower = originalFileName.lowercase()
        val header = ByteArray(6)
        val headerRead = FileInputStream(archiveFile).use { it.read(header) }
        val archiveFormat = when {
            headerRead >= 6 &&
                header[0] == 0xFD.toByte() && header[1] == 0x37.toByte() &&
                header[2] == 0x7A.toByte() && header[3] == 0x58.toByte() &&
                header[4] == 0x5A.toByte() && header[5] == 0x00.toByte() -> RuntimeArchiveFormat.TAR_XZ
            headerRead >= 2 &&
                header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte() -> RuntimeArchiveFormat.TAR_GZ
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> RuntimeArchiveFormat.TAR_XZ
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> RuntimeArchiveFormat.TAR_GZ
            else -> throw IOException("Unsupported runtime archive '$originalFileName'. Please select a .tar.gz or .tar.xz file.")
        }

        val javaVersion = when {
            lower.contains("25") -> 25
            lower.contains("21") -> 21
            lower.contains("17") -> 17
            lower.contains("11") -> 11
            lower.contains("8") -> 8
            else -> 21
        }
        val abi = primaryAbi()
        val runtimeId = "saltos.runtime.jre${javaVersion}.${abi}"
        val displayName = "JDK $javaVersion ($abi)"

        val sessionId = "${runtimeId}-${UUID.randomUUID()}"
        val extractStagingDir = File(stagingRoot, "extract-$sessionId")
        val finalInstallDir = File(runtimesRoot, runtimeId)

        try {
            // 1. Compute SHA-256 of the local archive
            emit(RuntimeInstallProgress.Verifying)
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(archiveFile).use { fis ->
                val buffer = ByteArray(IO_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = fis.read(buffer)
                    if (n <= 0) break
                    digest.update(buffer, 0, n)
                }
            }
            val computedSha = digest.digest().joinToString("") { "%02x".format(it) }

            // 2. Streaming extraction into isolated staging directory
            extractStagingDir.mkdirs()
            val entryCount = extractTarballStreaming(
                archiveFile = archiveFile,
                format = archiveFormat,
                destDir = extractStagingDir
            ) { extracted ->
                emit(RuntimeInstallProgress.Extracting(entriesExtracted = extracted))
            }

            if (entryCount == 0) {
                throw IOException("Runtime archive '$originalFileName' contained no extractable entries.")
            }

            val normalizedRoot = unwrapSingleTopLevelDir(extractStagingDir)
            val libJvmFile = findLibJvm(normalizedRoot)
                ?: throw IOException("Extracted archive '$originalFileName' does not contain libjvm.so.")
            val libJvmRelative = libJvmFile.relativeTo(normalizedRoot).path

            // 3. Atomic swap into final app-private runtime directory
            val installedRuntime = registryMutex.withLock {
                if (finalInstallDir.exists()) {
                    val backupDir = File(stagingRoot, "backup-$sessionId")
                    if (!finalInstallDir.renameTo(backupDir)) {
                        finalInstallDir.deleteRecursively()
                    } else {
                        backupDir.deleteRecursively()
                    }
                }

                if (!normalizedRoot.renameTo(finalInstallDir)) {
                    throw IOException("Atomic move failed from ${normalizedRoot.path} to ${finalInstallDir.path}")
                }

                val record = InstalledRuntime(
                    id = runtimeId,
                    displayName = displayName,
                    javaVersion = javaVersion,
                    arch = abi,
                    sha256 = computedSha,
                    installDirPath = finalInstallDir.canonicalPath,
                    libJvmRelativePath = libJvmRelative,
                    installedAtEpochMs = System.currentTimeMillis()
                )
                val current = readRegistryLocked().runtimes.filterNot { it.id == runtimeId }
                writeRegistryLocked(RuntimeRegistryManifest(runtimes = current + record))
                record
            }

            emit(RuntimeInstallProgress.Completed(installedRuntime))
        } catch (t: Throwable) {
            emit(RuntimeInstallProgress.Failed(t.message ?: t::class.java.simpleName))
            throw t
        } finally {
            extractStagingDir.deleteRecursively()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Removes an installed runtime atomically from the registry and disk.
     */
    suspend fun removeRuntime(runtimeId: String): Boolean = withContext(Dispatchers.IO) {
        registryMutex.withLock {
            val existing = readRegistryLocked()
            val target = existing.runtimes.firstOrNull { it.id == runtimeId } ?: return@withContext false
            writeRegistryLocked(
                RuntimeRegistryManifest(runtimes = existing.runtimes.filterNot { it.id == runtimeId })
            )
            File(target.installDirPath).deleteRecursively()
            true
        }
    }

    /**
     * Verifies an installed runtime directory still has a readable `libjvm.so`.
     */
    suspend fun verifyInstalledRuntime(runtimeId: String): Boolean =
        resolveLibJvmPath(runtimeId) != null

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private suspend fun downloadAndHash(
        url: String,
        targetFile: File,
        expectedSizeHint: Long,
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit
    ): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "SaltOS-Launcher/1.0 (Android)")
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} downloading runtime from $url")
            }
            val body = response.body ?: throw IOException("Empty HTTP response body for $url")
            val totalBytes = body.contentLength().takeIf { it > 0 } ?: expectedSizeHint
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(IO_BUFFER_SIZE)
            var bytesReadTotal = 0L
            var lastReportedBytes = 0L

            body.byteStream().use { input ->
                FileOutputStream(targetFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        bytesReadTotal += read

                        if (bytesReadTotal - lastReportedBytes >= PROGRESS_STEP_BYTES) {
                            lastReportedBytes = bytesReadTotal
                            onProgress(bytesReadTotal, totalBytes)
                        }
                    }
                    output.fd.sync()
                }
            }
            onProgress(bytesReadTotal, totalBytes)
            return digest.digest().joinToString(separator = "") { "%02x".format(it) }
        }
    }

    private suspend fun extractTarballStreaming(
        archiveFile: File,
        format: RuntimeArchiveFormat,
        destDir: File,
        onProgress: suspend (entriesExtracted: Int) -> Unit
    ): Int {
        val canonicalDestRoot = destDir.canonicalFile
        val canonicalRootPath = canonicalDestRoot.path + File.separator
        var extractedCount = 0
        val buffer = ByteArray(IO_BUFFER_SIZE)

        BufferedInputStream(FileInputStream(archiveFile), IO_BUFFER_SIZE).use { buffered ->
            val decompressed = when (format) {
                RuntimeArchiveFormat.TAR_GZ -> GZIPInputStream(buffered, IO_BUFFER_SIZE)
                RuntimeArchiveFormat.TAR_XZ -> XZInputStream(buffered)
            }
            TarArchiveInputStream(decompressed).use { tar ->
                var entry: TarArchiveEntry? = tar.nextEntry
                while (entry != null) {
                    currentCoroutineContext().ensureActive()

                    val cleanName = entry.name.removePrefix("./").trimStart('/')
                    if (cleanName.isNotEmpty()) {
                        val outFile = File(canonicalDestRoot, cleanName)
                        val canonicalOut = outFile.canonicalFile
                        if (!canonicalOut.path.startsWith(canonicalRootPath) && canonicalOut != canonicalDestRoot) {
                            throw SecurityException("Tar-Slip path traversal blocked: ${entry.name}")
                        }

                        when {
                            entry.isDirectory -> {
                                canonicalOut.mkdirs()
                            }
                            entry.isSymbolicLink -> {
                                canonicalOut.parentFile?.mkdirs()
                                val linkTarget = File(canonicalOut.parentFile, entry.linkName).canonicalFile
                                if (!linkTarget.path.startsWith(canonicalRootPath) && linkTarget != canonicalDestRoot) {
                                    throw SecurityException("Symlink escape blocked: ${entry.name} -> ${entry.linkName}")
                                }
                                if (canonicalOut.exists()) canonicalOut.delete()
                                Files.createSymbolicLink(canonicalOut.toPath(), Paths.get(entry.linkName))
                            }
                            entry.isFile -> {
                                canonicalOut.parentFile?.mkdirs()
                                FileOutputStream(canonicalOut).use { fos ->
                                    while (true) {
                                        val read = tar.read(buffer)
                                        if (read == -1) break
                                        fos.write(buffer, 0, read)
                                    }
                                }
                                // Preserve owner/group/world execute bits from POSIX tar mode
                                val isExecutable = (entry.mode and 0b001_001_001) != 0
                                if (isExecutable) {
                                    canonicalOut.setExecutable(true, false)
                                }
                            }
                        }
                        extractedCount++
                        if (extractedCount % 25 == 0) {
                            onProgress(extractedCount)
                        }
                    }
                    entry = tar.nextEntry
                }
            }
        }
        onProgress(extractedCount)
        return extractedCount
    }

    private fun unwrapSingleTopLevelDir(extractDir: File): File {
        val children = extractDir.listFiles()?.filterNot { it.name.startsWith(".") }.orEmpty()
        return if (children.size == 1 && children.first().isDirectory) {
            children.first()
        } else {
            extractDir
        }
    }

    private fun findLibJvm(jdkRoot: File): File? {
        val commonCandidates = listOf(
            "lib/server/libjvm.so",
            "lib/aarch64/server/libjvm.so",
            "lib/amd64/server/libjvm.so",
            "jre/lib/aarch64/server/libjvm.so",
            "jre/lib/amd64/server/libjvm.so"
        )
        for (rel in commonCandidates) {
            val candidate = File(jdkRoot, rel)
            if (candidate.isFile) return candidate
        }
        return jdkRoot.walkTopDown()
            .maxDepth(5)
            .firstOrNull { it.isFile && it.name == "libjvm.so" }
    }

    private fun readRegistryLocked(): RuntimeRegistryManifest {
        if (!registryFile.isFile) return RuntimeRegistryManifest()
        return runCatching {
            json.decodeFromString<RuntimeRegistryManifest>(registryFile.readText())
        }.getOrDefault(RuntimeRegistryManifest())
    }

    private fun writeRegistryLocked(manifest: RuntimeRegistryManifest) {
        val tempFile = File(runtimesRoot, "$REGISTRY_FILE_NAME.tmp")
        tempFile.writeText(json.encodeToString(manifest))
        if (!tempFile.renameTo(registryFile)) {
            tempFile.copyTo(registryFile, overwrite = true)
            tempFile.delete()
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    companion object {
        private const val RUNTIMES_DIR_NAME = "runtimes"
        private const val STAGING_DIR_NAME = ".staging"
        private const val REGISTRY_FILE_NAME = "registry.json"
        private const val IO_BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_STEP_BYTES = 256 * 1024L
        private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9._-]{2,64}$")

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}

@Serializable
enum class RuntimeArchiveFormat(val extension: String) {
    TAR_GZ("tar.gz"),
    TAR_XZ("tar.xz")
}

@Serializable
data class RuntimeSpec(
    val id: String,
    val displayName: String,
    val javaVersion: Int,
    val arch: String,
    val downloadUrl: String,
    val sha256: String,
    val archiveFormat: RuntimeArchiveFormat = RuntimeArchiveFormat.TAR_GZ,
    val sizeBytes: Long = -1L
)

@Serializable
data class InstalledRuntime(
    val id: String,
    val displayName: String,
    val javaVersion: Int,
    val arch: String,
    val sha256: String,
    val installDirPath: String,
    val libJvmRelativePath: String,
    val installedAtEpochMs: Long
)

@Serializable
private data class RuntimeRegistryManifest(
    val schemaVersion: Int = 1,
    val runtimes: List<InstalledRuntime> = emptyList()
)

sealed class RuntimeInstallProgress {
    data object Idle : RuntimeInstallProgress()
    data class Downloading(val bytesRead: Long, val totalBytes: Long) : RuntimeInstallProgress() {
        val fraction: Float
            get() = if (totalBytes > 0L) (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else -1f
    }
    data object Verifying : RuntimeInstallProgress()
    data class Extracting(val entriesExtracted: Int) : RuntimeInstallProgress()
    data class Completed(val runtime: InstalledRuntime) : RuntimeInstallProgress()
    data class Failed(val reason: String) : RuntimeInstallProgress()
}
