// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.saltos.launcher.nativebridge.CoreInitConfig
import com.saltos.launcher.nativebridge.NativeBridge
import com.saltos.launcher.ui.SaltLauncherApp
import com.saltos.launcher.ui.SaltTheme
import com.saltos.launcher.viewmodel.LauncherViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: LauncherViewModel

    private val importPluginLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val stream = contentResolver.openInputStream(uri)
        if (stream == null) {
            Toast.makeText(this, "Unable to read plugin bundle.", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        viewModel.importPluginBundle(stream)
    }

    private val importModLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val tempJar = copyUriToTempJar(uri)
            if (tempJar == null) {
                Toast.makeText(this@MainActivity, "Unable to read selected mod archive.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            viewModel.installModFromFile(tempJar, deleteSourceAfterCopy = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        viewModel = ViewModelProvider(
            this,
            ViewModelProvider.AndroidViewModelFactory.getInstance(application)
        )[LauncherViewModel::class.java]

        // Initialize Rust core-native safely if libsaltos_core.so is packaged for this ABI
        NativeBridge.initialize(
            CoreInitConfig(
                appFilesDir = filesDir.absolutePath,
                cacheDir = cacheDir.absolutePath
            )
        )

        setContent {
            SaltTheme {
                SaltLauncherApp(
                    viewModel = viewModel,
                    onRequestImportPlugin = {
                        importPluginLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    },
                    onRequestImportMod = {
                        importModLauncher.launch(
                            arrayOf("application/java-archive", "application/octet-stream", "*/*")
                        )
                    },
                    onStartGameActivity = { launchIntent ->
                        startActivity(launchIntent)
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            NativeBridge.shutdown()
        }
        super.onDestroy()
    }

    private suspend fun copyUriToTempJar(uri: Uri): File? = withContext(Dispatchers.IO) {
        val rawName = resolveDisplayName(uri) ?: "mod_${System.currentTimeMillis()}.jar"
        val safeBase = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val jarName = if (safeBase.endsWith(".jar", ignoreCase = true)) safeBase else "$safeBase.jar"

        val stagingDir = File(cacheDir, "mod_imports").apply { mkdirs() }
        val tempFile = File(stagingDir, jarName)

        runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext null
            tempFile
        }.getOrNull()
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }
}
