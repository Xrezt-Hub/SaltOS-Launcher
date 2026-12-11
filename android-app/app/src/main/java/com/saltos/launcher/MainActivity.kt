// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying or distribution is strictly prohibited.

package com.saltos.launcher

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.saltos.launcher.nativebridge.CoreInitConfig
import com.saltos.launcher.nativebridge.NativeBridge
import com.saltos.launcher.plugins.RendererPluginRegistry
import com.saltos.launcher.runtime.RuntimePackageManager
import com.saltos.launcher.ui.SaltLauncherApp
import com.saltos.launcher.ui.SaltTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var runtimeManager: RuntimePackageManager
    private lateinit var pluginRegistry: RendererPluginRegistry

    private val importPluginLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val stream = contentResolver.openInputStream(uri)
            if (stream == null) {
                Toast.makeText(this@MainActivity, "Unable to read plugin bundle.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            stream.use { input ->
                pluginRegistry.importPluginBundle(input)
                    .onSuccess { descriptor ->
                        Toast.makeText(
                            this@MainActivity,
                            "Imported plugin: ${descriptor.displayName}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    .onFailure { err ->
                        Toast.makeText(
                            this@MainActivity,
                            "Import failed: ${err.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        runtimeManager = RuntimePackageManager(applicationContext)
        pluginRegistry = RendererPluginRegistry(applicationContext)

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
                    runtimeManager = runtimeManager,
                    pluginRegistry = pluginRegistry,
                    onRequestImportPlugin = {
                        importPluginLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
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
}
