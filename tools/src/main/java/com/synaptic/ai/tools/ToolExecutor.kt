package com.synaptic.ai.tools

import android.content.Context
import android.app.ActivityManager
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import android.util.Log
import com.synaptic.ai.accessibility.SynapticAccessibilityService
import com.synaptic.ai.data.model.Memory
import com.synaptic.ai.data.repo.SynapticDatabase

class ToolExecutor(context: Context) {

    private val context: Context = context.applicationContext

    interface ToolResult {
        val output: String
        val isSuccess: Boolean
        val stderr: String
        val exitCode: Int
    }

    fun execute(
        toolName: String,
        args: String,
        approvedByUser: Boolean = false
    ): ToolResult {
        val normalizedName = toolName.trim().lowercase()
        val definition = ToolRegistry.get(normalizedName)

        Log.d(
            TAG,
            "EXECUTE => tool=$normalizedName permission=${definition?.permission}"
        )

        if (definition == null) {
            return makeResult(
                false,
                "Tool tidak dikenal: $normalizedName",
                "",
                -1
            )
        }

        val validationError = ToolRegistry.validate(normalizedName, args)
        if (validationError != null) {
            return makeResult(false, validationError, "", -1)
        }

        if (definition.requiresConfirmation && !approvedByUser) {
            return makeResult(
                false,
                "Persetujuan pengguna wajib diberikan sebelum menjalankan tool: $normalizedName",
                "",
                -1
            )
        }

        if (definition.permission == ToolRegistry.Permission.SHIZUKU) {
            if (!ShizukuHelper.isShizukuAvailable()) {
                return makeResult(
                    false,
                    "Layanan Shizuku tidak aktif.",
                    "",
                    -1
                )
            }

            if (!ShizukuHelper.hasPermission()) {
                return makeResult(
                    false,
                    "Izin Shizuku belum diberikan kepada Synaptic.",
                    "",
                    -1
                )
            }
        }

        return when (normalizedName) {
            "device_info" -> executeDeviceInfo()
            "process_monitor_snapshot" -> executeProcessMonitorSnapshot()
            "app_resource_snapshot" -> executeAppResourceSnapshot(args)
            "device_history" -> executeDeviceHistory(args)
            "logcat_snapshot" -> executeLogcatSnapshot(args)
            "force_stop_app" -> executeForceStopApp(args)
            "read_screen" -> executeReadScreen()
            "save_memory" -> executeSaveMemory(args)

            else -> makeResult(
                false,
                "Tool belum memiliki executor: $normalizedName",
                "",
                -1
            )
        }
    }

    private fun extractJsonString(args: String, key: String): String {
        return try {
            val obj = org.json.JSONObject(args)
            obj.optString(key, "")
        } catch (_: Exception) {
            ""
        }
    }

    fun getToolDefinition(toolName: String): ToolRegistry.ToolDefinition? {
        return ToolRegistry.get(toolName)
    }

    fun requiresConfirmation(toolName: String): Boolean {
        return ToolRegistry.get(toolName)?.requiresConfirmation == true
    }

    fun requiresShizuku(toolName: String): Boolean {
        return ToolRegistry.get(toolName)?.permission ==
            ToolRegistry.Permission.SHIZUKU
    }

    private fun executeSaveMemory(args: String): ToolResult {
        val key = extractJsonString(args, "key").trim()
        val value = extractJsonString(args, "value").trim()

        if (key.isBlank() || value.isBlank()) {
            return makeResult(
                false,
                "save_memory butuh field 'key' dan 'value'.",
                "",
                -1
            )
        }

        val importance = try {
            org.json.JSONObject(args)
                .optDouble("importance", 0.5)
                .toFloat()
                .coerceIn(0f, 1f)
        } catch (_: Exception) {
            0.5f
        }

        return try {
            val dao = SynapticDatabase
                .getInstance(context)
                .memoryDao()

            val existing = dao.getByKey(key)

            if (existing != null) {
                existing.value = value
                existing.importance = importance
                existing.lastUsedAt = System.currentTimeMillis()
                existing.useCount += 1
                dao.update(existing)
            } else {
                dao.insert(Memory(key, value, importance))
            }

            Log.d(TAG, "MEMORY SAVED key=$key")

            makeResult(
                true,
                "Memori disimpan: $key = $value",
                "",
                0
            )
        } catch (e: Exception) {
            makeResult(
                false,
                "Gagal menyimpan memori: ${e.message}",
                e.stackTraceToString(),
                1
            )
        }
    }

    private fun executeDeviceInfo(): ToolResult {
        return try {
            val snapshot = DeviceTelemetryCollector.collect(context)
            makeResult(true, snapshot.toReadableString())
        } catch (error: Exception) {
            Log.e(TAG, "Gagal membaca kondisi perangkat", error)
            makeResult(
                false,
                "Gagal membaca informasi perangkat: ${error.javaClass.simpleName}: ${error.message ?: "tidak ada detail"}",
                error.stackTraceToString(),
                1
            )
        }
    }

    private fun executeProcessMonitorSnapshot(): ToolResult {
        val snapshot = ProcessMonitorCollector.collect()
        if (!snapshot.isSuccess) return makeResult(false, snapshot.output, snapshot.output, 1)
        return try {
            // Pass only the deterministic analysis to the LLM, not the full raw process dump.
            val analysis = ProcessMonitorAnalyzer.analyze(snapshot.output)
            makeResult(true, analysis)
        } catch (error: Exception) {
            makeResult(false, "Snapshot proses diterima tetapi gagal dianalisis: ${error.message}", error.stackTraceToString(), 1)
        }
    }

    private fun executeAppResourceSnapshot(args: String): ToolResult {
        val packageName = extractJsonString(args, "packageName").trim()
        val snapshot = AppResourceCollector.collect(packageName)
        if (!snapshot.isSuccess) return makeResult(false, snapshot.output, snapshot.output, 1)
        return try {
            // Keep measured metrics, classifications and recommendations compact for LLM context.
            val analysis = AppResourceAnalyzer.analyze(snapshot.output)
            makeResult(analysis.isSuccess, analysis.output, if (analysis.isSuccess) "" else analysis.output, if (analysis.isSuccess) 0 else 1)
        } catch (error: Exception) {
            makeResult(false, "Snapshot aplikasi diterima tetapi gagal dianalisis: ${error.message}", error.stackTraceToString(), 1)
        }
    }

    private fun executeDeviceHistory(args: String): ToolResult {
        return try {
            val requestedHours = runCatching { org.json.JSONObject(args).optInt("hours", 24) }.getOrDefault(24)
            val hours = requestedHours.coerceIn(1, 168)
            val cutoff = System.currentTimeMillis() - hours.toLong() * 60L * 60L * 1000L
            val records = SynapticDatabase.getInstance(context).deviceTelemetryDao().getSince(cutoff)
            makeResult(true, DeviceHistoryAnalyzer.analyze(records, hours))
        } catch (error: Exception) {
            makeResult(false, "Gagal membaca histori perangkat: ${error.message}", error.stackTraceToString(), 1)
        }
    }

    private fun executeLogcatSnapshot(args: String): ToolResult {
        return try {
            val json = org.json.JSONObject(args)
            val scope = json.optString("scope", "synaptic")
            val packageName = json.optString("packageName", "")
            val maxLines = json.optInt("maxLines", 500)
            val result = LogcatCollector.collect(context, scope, packageName, maxLines)
            makeResult(result.isSuccess, result.output, if (result.isSuccess) "" else result.output, if (result.isSuccess) 0 else 1)
        } catch (error: Exception) {
            makeResult(false, "Argumen Logcat tidak valid: ${error.message}", error.stackTraceToString(), 1)
        }
    }

    private fun executeForceStopApp(args: String): ToolResult {
        val packageName = extractJsonString(args, "packageName").trim()
        if (!Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$").matches(packageName)) {
            return makeResult(false, "Nama package aplikasi tidak valid.")
        }
        if (packageName == context.packageName) {
            return makeResult(false, "Synaptic tidak dapat menghentikan prosesnya sendiri.")
        }
        val installed = runCatching {
            context.packageManager.getApplicationInfo(packageName, 0)
        }.isSuccess
        if (!installed) return makeResult(false, "Aplikasi tidak ditemukan: $packageName")

        val result = ShellExecutor.runWithResult(
            command = "am force-stop --user current $packageName",
            requireShizuku = true,
            timeoutMsOverride = 5_000L
        )
        return if (result.isSuccess) {
            makeResult(true, "Perintah penghentian aplikasi berhasil dikirim untuk $packageName.")
        } else {
            makeResult(false, "Gagal menghentikan $packageName: ${result.output}", result.output, result.exitCode)
        }
    }

    private fun executeReadScreen(): ToolResult {
        Log.d(TAG, "executeReadScreen CALLED")

        val service = SynapticAccessibilityService.instance

        if (service == null) {
            Log.d(TAG, "Accessibility Service NULL")
            return makeResult(
                false,
                "Accessibility Service belum aktif."
            )
        }

        val dump = service.dumpCurrentScreen()

        Log.d(TAG, "SCREEN_DUMP length=${dump.length}")

        return makeResult(true, dump)
    }

    private fun makeResult(
        success: Boolean,
        outputText: String,
        stderrText: String = "",
        exitCodeVal: Int = if (success) 0 else 1
    ): ToolResult {
        return object : ToolResult {
            override val output: String = outputText
            override val isSuccess: Boolean = success
            override val stderr: String = stderrText
            override val exitCode: Int = exitCodeVal
        }
    }

    companion object {
        private const val TAG = "ToolExecutor"

        private val HARDCODED_BLACKLIST = setOf(
            "rm -rf /",
            "rm -rf /*",
            "mkfs",
            "dd if=",
            ":(){ :|:& };:",
            "chmod 777 /",
            "reboot",
            "shutdown"
        )
    }
}
