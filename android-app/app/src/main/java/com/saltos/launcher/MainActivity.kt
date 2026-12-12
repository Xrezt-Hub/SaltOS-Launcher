// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
import java.io.PrintWriter
import java.io.StringWriter

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: LauncherViewModel
    private val crashLogFile: File by lazy { File(filesDir, LAST_CRASH_FILENAME) }
    private var lastDisplayedGameLogMs: Long = 0L
    private var showingDiagnostics: Boolean = false

    private val importPluginLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || !::viewModel.isInitialized) return@registerForActivityResult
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
        if (uri == null || !::viewModel.isInitialized) return@registerForActivityResult
        lifecycleScope.launch {
            val tempJar = copyUriToTempJar(uri)
            if (tempJar == null) {
                Toast.makeText(this@MainActivity, "Unable to read selected mod archive.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            viewModel.installModFromFile(tempJar, deleteSourceAfterCopy = true)
        }
    }

    private val importRuntimeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || !::viewModel.isInitialized) return@registerForActivityResult
        lifecycleScope.launch {
            val copied = copyUriToTempRuntime(uri)
            if (copied == null) {
                Toast.makeText(this@MainActivity, "Unable to read selected JDK archive.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            viewModel.importLocalRuntime(copied.first, copied.second, deleteSourceAfterImport = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashRecorder()
        lastDisplayedGameLogMs = latestGameLogTimestampMs()

        val previousCrash = readAndClearPreviousCrash()
        if (previousCrash != null) {
            showCrashDiagnosticsScreen(
                title = "SaltOS Launcher — Previous Crash Log",
                stackTrace = previousCrash,
                allowContinue = true
            )
            return
        }

        launchLauncherUi()
    }

    override fun onResume() {
        super.onResume()
        if (showingDiagnostics) return
        val recentGameLog = readNewerGameSessionLog() ?: return
        showCrashDiagnosticsScreen(
            title = "SaltOS — Last Game Session Log",
            stackTrace = recentGameLog,
            allowContinue = true
        )
    }

    private fun launchLauncherUi() {
        showingDiagnostics = false
        try {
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
                        onRequestImportRuntime = {
                            importRuntimeLauncher.launch(
                                arrayOf(
                                    "application/x-xz",
                                    "application/gzip",
                                    "application/x-gzip",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        },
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
        } catch (t: Throwable) {
            val trace = formatStackTrace(t)
            persistCrashTrace(trace)
            showCrashDiagnosticsScreen(
                title = "SaltOS Launcher — Startup Error",
                stackTrace = trace,
                allowContinue = false
            )
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            NativeBridge.shutdown()
        }
        super.onDestroy()
    }

    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val trace = "Thread: ${thread.name}\n\n${formatStackTrace(throwable)}"
                persistCrashTrace(trace)
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun persistCrashTrace(trace: String) {
        runCatching {
            crashLogFile.writeText(trace, Charsets.UTF_8)
        }
    }

    private fun readAndClearPreviousCrash(): String? {
        return runCatching {
            if (!crashLogFile.isFile) return@runCatching null
            val content = crashLogFile.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
            crashLogFile.delete()
            content
        }.getOrNull()
    }

    private fun findGameLogFiles(): List<File> {
        val results = mutableListOf<File>()
        val instancesDir = File(filesDir, "instances")
        if (instancesDir.isDirectory) {
            runCatching {
                instancesDir.walkTopDown()
                    .maxDepth(5)
                    .filter { file ->
                        file.isFile && (
                            file.name == "saltos-jvm.log" ||
                                file.name == "latest.log" ||
                                (file.name.startsWith("hs_err") && file.name.endsWith(".log")) ||
                                (file.name.startsWith("crash-") && file.name.endsWith(".txt"))
                            )
                    }
                    .forEach { results += it }
            }
        }
        val launchErr = File(filesDir, "logs/latest-launch-error.txt")
        if (launchErr.isFile) {
            results += launchErr
        }
        return results
    }

    private fun latestGameLogTimestampMs(): Long {
        return findGameLogFiles().maxOfOrNull { it.lastModified() } ?: 0L
    }

    private fun readNewerGameSessionLog(): String? {
        val newerFiles = findGameLogFiles()
            .filter { it.lastModified() > lastDisplayedGameLogMs && it.length() > 0L }
            .sortedWith(
                compareBy<File> { file ->
                    when {
                        file.name.startsWith("crash-") -> 0
                        file.name.startsWith("hs_err") -> 1
                        file.name == "saltos-jvm.log" -> 2
                        file.name == "latest.log" -> 3
                        else -> 4
                    }
                }.thenByDescending { it.lastModified() }
            )
        if (newerFiles.isEmpty()) return null

        val maxModified = newerFiles.maxOf { it.lastModified() }
        lastDisplayedGameLogMs = maxOf(lastDisplayedGameLogMs, maxModified)

        val exitInfoSection = readLatestGameExitInfo()
        val logcatSection = readRecentAppLogcat()
        val fileSections = newerFiles.take(4).mapNotNull { file ->
            runCatching {
                val text = file.readText(Charsets.UTF_8).trim()
                if (text.isBlank()) return@runCatching null
                val tail = if (text.length > MAX_LOG_SECTION_CHARS) {
                    "...(truncated)...\n" + text.takeLast(MAX_LOG_SECTION_CHARS)
                } else {
                    text
                }
                "=== ${file.name} ===\n$tail"
            }.getOrNull()
        }
        val sections = buildList {
            if (!exitInfoSection.isNullOrBlank()) add(exitInfoSection)
            if (!logcatSection.isNullOrBlank()) add(logcatSection)
            addAll(fileSections)
        }
        return sections.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    private fun readLatestGameExitInfo(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val reasons = am.getHistoricalProcessExitReasons(packageName, 0, 8)
            val gameExit = reasons.firstOrNull { it.processName.endsWith(":game") }
                ?: reasons.firstOrNull()
                ?: return null
            val reasonName = when (gameExit.reason) {
                ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
                ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY (OOM/LMK)"
                ApplicationExitInfo.REASON_CRASH -> "CRASH (Java/ART)"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE (SIGSEGV/SIGABRT)"
                ApplicationExitInfo.REASON_ANR -> "ANR"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
                ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
                else -> "REASON_${gameExit.reason}"
            }
            val sb = StringBuilder()
            sb.appendLine("=== Android :game Process Exit Info ===")
            sb.appendLine("Process: ${gameExit.processName} (pid=${gameExit.pid})")
            sb.appendLine("Reason: $reasonName | Status/Signal: ${gameExit.status}")
            sb.appendLine("Memory: PSS=${gameExit.pss / 1024} MB, RSS=${gameExit.rss / 1024} MB")
            if (!gameExit.description.isNullOrBlank()) {
                sb.appendLine("Description: ${gameExit.description}")
            }
            runCatching {
                gameExit.traceInputStream?.bufferedReader()?.use { reader ->
                    val trace = reader.readText().trim()
                    if (trace.isNotBlank()) {
                        sb.appendLine("--- Native/System Trace ---")
                        sb.appendLine(trace.take(6000))
                    }
                }
            }
            sb.toString().trim()
        }.getOrNull()
    }


    private fun readRecentAppLogcat(): String? {
        return runCatching {
            val proc = ProcessBuilder("logcat", "-d", "-v", "brief", "-t", "120")
                .redirectErrorStream(true)
                .start()
            val text = proc.inputStream.bufferedReader().use { it.readText().trim() }
            proc.waitFor()
            if (text.isBlank()) return@runCatching null
            val tail = if (text.length > 8_000) text.takeLast(8_000) else text
            "=== App Logcat (last 120 lines) ===\n$tail"
        }.getOrNull()
    }

    private fun formatStackTrace(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString()
    }

    private fun showCrashDiagnosticsScreen(
        title: String,
        stackTrace: String,
        allowContinue: Boolean
    ) {
        showingDiagnostics = true
        val dp = resources.displayMetrics.density
        val pad = (18 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0D14"))
            setPadding(pad, (44 * dp).toInt(), pad, pad)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val header = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#F87171"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(header)

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (12 * dp).toInt(), 0, (12 * dp).toInt())
        }

        val copyBtn = Button(this).apply {
            text = "Copy Crash Log"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("SaltOS Crash Log", stackTrace))
                Toast.makeText(this@MainActivity, "Crash log copied", Toast.LENGTH_SHORT).show()
            }
        }
        buttonRow.addView(copyBtn)

        if (allowContinue) {
            val continueBtn = Button(this).apply {
                text = if (title.contains("Game Session")) "Return to Launcher" else "Launch Anyway"
                setOnClickListener { launchLauncherUi() }
            }
            buttonRow.addView(continueBtn)
        }
        root.addView(buttonRow)

        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val traceView = TextView(this).apply {
            text = stackTrace
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        scrollView.addView(traceView)
        root.addView(scrollView)

        setContentView(root)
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

    private suspend fun copyUriToTempRuntime(uri: Uri): Pair<File, String>? = withContext(Dispatchers.IO) {
        val rawName = resolveDisplayName(uri) ?: "runtime_${System.currentTimeMillis()}.tar.xz"
        val safeBase = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val stagingDir = File(cacheDir, "runtime_imports").apply { mkdirs() }
        val tempFile = File(stagingDir, safeBase)

        runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext null
            tempFile to rawName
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

    companion object {
        private const val LAST_CRASH_FILENAME = "last_crash.txt"
        private const val MAX_LOG_SECTION_CHARS = 12_000
    }
}
