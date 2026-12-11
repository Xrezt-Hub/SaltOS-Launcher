// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.game

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Stages the bundled `saltos-lwjgl-bridge.jar` from Android APK assets into private app storage
 * (`filesDir/bridge/saltos-lwjgl-bridge.jar`) using SHA-256 content verification and atomic
 * `.tmp` + rename replacement.
 */
class SaltBridgeAssetStager(
    private val context: Context
) {
    /**
     * Ensures `filesDir/bridge/saltos-lwjgl-bridge.jar` exists and matches the SHA-256 digest of
     * the bundled `bridge/saltos-lwjgl-bridge.jar` APK asset, extracting it atomically when
     * missing or outdated.
     *
     * @return The canonical [File] pointing to the staged bridge JAR on disk.
     * @throws IOException If the bundled asset is missing, unreadable, or cannot be staged cleanly.
     */
    @Throws(IOException::class)
    fun stageBridgeJar(): File = synchronized(stagingLock) {
        val targetFile = File(context.filesDir, RELATIVE_TARGET_PATH)
        val parentDir = targetFile.parentFile
            ?: throw IOException("Unable to resolve staging parent directory for ${targetFile.path}")

        if (!parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            throw IOException("Failed to create bridge staging directory: ${parentDir.path}")
        }

        val bundledDigest = computeAssetSha256(ASSET_PATH)

        if (targetFile.isFile && targetFile.length() > 0L) {
            val stagedDigest = computeFileSha256(targetFile)
            if (MessageDigest.isEqual(stagedDigest, bundledDigest)) {
                return targetFile.canonicalFile
            }
        }

        val tempFile = File(parentDir, "${targetFile.name}.tmp")
        try {
            val writtenDigest = extractAssetToTemp(ASSET_PATH, tempFile)
            if (!MessageDigest.isEqual(writtenDigest, bundledDigest)) {
                throw IOException("SHA-256 verification failed while staging $ASSET_PATH.")
            }
            tempFile.setReadable(true, true)
            atomicReplace(tempFile, targetFile)
        } catch (t: Throwable) {
            tempFile.delete()
            if (t is IOException) throw t
            throw IOException("Failed to stage $ASSET_PATH into ${targetFile.path}", t)
        }

        return targetFile.canonicalFile
    }

    private fun computeAssetSha256(assetPath: String): ByteArray {
        return context.assets.open(assetPath).use { input ->
            computeStreamSha256(input)
        }
    }

    private fun computeFileSha256(file: File): ByteArray {
        return FileInputStream(file).use { input ->
            computeStreamSha256(input)
        }
    }

    private fun computeStreamSha256(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance(SHA_256)
        val buffer = ByteArray(IO_BUFFER_BYTES)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest()
    }

    private fun extractAssetToTemp(assetPath: String, tempFile: File): ByteArray {
        if (tempFile.exists() && !tempFile.delete()) {
            throw IOException("Unable to clear stale temporary bridge file: ${tempFile.path}")
        }
        val digest = MessageDigest.getInstance(SHA_256)
        val buffer = ByteArray(IO_BUFFER_BYTES)

        context.assets.open(assetPath).use { input ->
            FileOutputStream(tempFile).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
                output.flush()
                runCatching { output.fd.sync() }
            }
        }
        return digest.digest()
    }

    private fun atomicReplace(tempFile: File, targetFile: File) {
        try {
            Files.move(
                tempFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Fall through to standard rename replacement below.
        }

        if (!tempFile.renameTo(targetFile)) {
            if (targetFile.exists() && !targetFile.delete()) {
                throw IOException("Unable to remove outdated bridge file: ${targetFile.path}")
            }
            if (!tempFile.renameTo(targetFile)) {
                throw IOException("Unable to atomically rename ${tempFile.path} to ${targetFile.path}")
            }
        }
    }

    companion object {
        const val ASSET_PATH = "bridge/saltos-lwjgl-bridge.jar"
        const val RELATIVE_TARGET_PATH = "bridge/saltos-lwjgl-bridge.jar"

        private const val SHA_256 = "SHA-256"
        private const val IO_BUFFER_BYTES = 16 * 1024
        private val stagingLock = Any()
    }
}
