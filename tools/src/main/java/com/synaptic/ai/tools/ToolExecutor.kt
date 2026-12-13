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

    fun execute(toolName: String, args: String): ToolResult {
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
            "shell" -> executeShell(
                extractJsonString(args, "command")
            )


            "app_resource_snapshot" -> executeAppResourceSnapshot(args)
            "device_info" -> executeDeviceInfo(args)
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

    private fun executeShell(command: String?): ToolResult {
        if (command.isNullOrBlank()) {
            return makeResult(false, "Perintah kosong.")
        }

        for (blocked in HARDCODED_BLACKLIST) {
            if (command.contains(blocked, ignoreCase = true)) {
                return makeResult(
                    false,
                    "Perintah diblokir karena berbahaya: $blocked"
                )
            }
        }

        val res = ShellExecutor.runWithResult(command, requireShizuku = true)

        val resultText =
            if (res.output.isNotEmpty()) {
                res.output
            } else if (res.isSuccess) {
                "(Berhasil, tanpa output)"
            } else {
                "(Gagal, tanpa output)"
            }

        return makeResult(
            res.isSuccess,
            resultText,
            "",
            res.exitCode
        )
    }

    private fun executeDeviceInfo(args: String): ToolResult {
        return try {
            val activityManager =
                context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    ?: return makeResult(false, "ActivityManager tidak tersedia.")

            val memoryInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memoryInfo)

            val totalRam = memoryInfo.totalMem
            val availableRam = memoryInfo.availMem
            val usedRamPercent = if (totalRam > 0L) {
                (((totalRam - availableRam).coerceAtLeast(0L).toDouble() /
                    totalRam.toDouble()) * 100.0).roundToInt()
            } else {
                null
            }
            val usedRamText = usedRamPercent?.let { "$it%" } ?: "Tidak tersedia"

            val battery = context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )

            val batteryLevel = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val batteryScale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1

            val batteryPercent = if (batteryLevel >= 0 && batteryScale > 0) {
                "${(batteryLevel.toDouble() / batteryScale * 100.0).roundToInt()}%"
            } else {
                "Tidak tersedia"
            }

            val batteryStatusCode = battery?.getIntExtra(
                BatteryManager.EXTRA_STATUS,
                BatteryManager.BATTERY_STATUS_UNKNOWN
            ) ?: BatteryManager.BATTERY_STATUS_UNKNOWN

            val batteryStatus = when (batteryStatusCode) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "Sedang mengisi"
                BatteryManager.BATTERY_STATUS_FULL -> "Penuh"
                BatteryManager.BATTERY_STATUS_DISCHARGING -> "Tidak mengisi (discharging)"
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Tidak mengisi"
                else -> "Tidak diketahui"
            }

            val temperatureTenths =
                battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1

            val batteryTemperature = if (temperatureTenths >= 0) {
                String.format(Locale.US, "%.1f °C", temperatureTenths / 10.0)
            } else {
                "Tidak tersedia"
            }

            val storage = StatFs(Environment.getExternalStorageDirectory().absolutePath)
            val storageTotal = storage.totalBytes
            val storageAvailable = storage.availableBytes
            val storageUsed = (storageTotal - storageAvailable).coerceAtLeast(0L)

            val connectivityManager =
                context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNetwork = connectivityManager?.activeNetwork

            val capabilities = if (connectivityManager != null && activeNetwork != null) {
                connectivityManager.getNetworkCapabilities(activeNetwork)
            } else {
                null
            }

            val wifiManager =
                context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

            val wifiEnabled = try {
                wifiManager?.isWifiEnabled
            } catch (_: Exception) {
                null
            }

            val wifiStatus = when {
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ->
                    "Aktif dan terhubung"
                wifiEnabled == false ->
                    "Nonaktif"
                wifiEnabled == true &&
                    capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true ->
                    "Aktif, tetapi jaringan utama memakai data seluler"
                wifiEnabled == true ->
                    "Aktif, tetapi belum terdeteksi sebagai jaringan utama"
                else ->
                    "Tidak tersedia"
            }

            val cpuUsage = readCpuUsagePercent()
            val cpuUsageText = cpuUsage?.let {
                String.format(Locale.US, "%.1f%%", it)
            } ?: "Tidak tersedia (statistik sistem tidak dapat dibaca)"

            val manufacturer = Build.MANUFACTURER
            val model = Build.MODEL
            val deviceName = "$manufacturer $model".trim()

            val lines = mutableListOf(
                "Perangkat: $deviceName",
                "Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                "Arsitektur CPU: ${Build.SUPPORTED_ABIS.joinToString(", ")}",
                "CPU: ${Runtime.getRuntime().availableProcessors()} core tersedia; penggunaan sistem: $cpuUsageText",
                "RAM: total ${formatGiB(totalRam)}; tersedia ${formatGiB(availableRam)}; digunakan $usedRamText",
                "Baterai: $batteryPercent; status: $batteryStatus",
                "Suhu baterai: $batteryTemperature",
                "Penyimpanan internal pengguna: total ${formatGiB(storageTotal)}; tersedia ${formatGiB(storageAvailable)}; digunakan ${formatGiB(storageUsed)}",
                "Wi-Fi: $wifiStatus"
            )

            val requested = try {
                org.json.JSONObject(args)
                    .optString("sections", "all")
                    .lowercase(Locale.US)
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
            } catch (_: Exception) {
                setOf("all")
            }

            val validSections = setOf(
                "device", "cpu", "ram", "battery", "storage", "network"
            )
            val sections = if (requested.isEmpty() || "all" in requested) {
                validSections
            } else {
                requested.intersect(validSections)
            }

            if (sections.isEmpty()) {
                return makeResult(false, "Kategori device_info tidak valid.")
            }

            val selected = lines.filter { line ->
                ("device" in sections && (
                    line.startsWith("Perangkat:") ||
                    line.startsWith("Android:") ||
                    line.startsWith("Arsitektur CPU:")
                )) ||
                ("cpu" in sections && line.startsWith("CPU:")) ||
                ("ram" in sections && line.startsWith("RAM:")) ||
                ("battery" in sections && (
                    line.startsWith("Baterai:") ||
                    line.startsWith("Suhu baterai:")
                )) ||
                ("storage" in sections && line.startsWith("Penyimpanan:")) ||
                ("network" in sections && line.startsWith("Wi-Fi:"))
            }

            makeResult(true, selected.joinToString("\n"))
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membaca informasi perangkat", e)
            makeResult(
                false,
                "Gagal membaca informasi perangkat: ${e.javaClass.simpleName}: ${e.message ?: "tidak ada detail"}",
                e.stackTraceToString(),
                1
            )
        }
    }

    
private fun formatGiB(bytes: Long): String {
        return String.format(Locale.US, "%.2f GiB", bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))
    }

    private fun readCpuUsagePercent(): Double? {
        return try {
            // Total jiffies proses ini sendiri (utime+stime) dari /proc/self/stat.
            fun readSelfTicks(): Long? {
                return try {
                    val raw = File("/proc/self/stat").readText()
                    val rest = raw.substringAfterLast(')').trim().split(Regex("\\s+"))
                    // Setelah ')' field dimulai dari state (field ke-3): utime=14 -> idx 11, stime=15 -> idx 12
                    rest[11].toLong() + rest[12].toLong()
                } catch (_: Exception) {
                    null
                }
            }

            fun readSnapshot(label: String): LongArray? {
                val result = ShellExecutor.runWithResult("head -n 1 /proc/stat")
                Log.i(
                    TAG,
                    "CPU_DIAG snap=$label ok=${result.isSuccess} exit=${result.exitCode} " +
                        "timeout=${result.isTimeout} shizuku=${ShizukuHelper.isShizukuAvailable() && ShizukuHelper.hasPermission()} raw=[${result.output.take(160).replace("\n", "\\n")}]"
                )
                if (!result.isSuccess) return null
                val line = result.output.lineSequence()
                    .firstOrNull { it.trim().startsWith("cpu ") }
                    ?: return null

                val fields = line.trim().split(Regex("\\s+"))
                if (fields.firstOrNull() != "cpu") return null

                val counters = fields.drop(1).take(8).mapNotNull { it.toLongOrNull() }
                if (counters.size < 4) return null

                val total = counters.sum()
                val idle = counters[3] + (counters.getOrNull(4) ?: 0L)
                return longArrayOf(total, idle)
            }

            val onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
            val before = readSnapshot("before") ?: return null
            val tBefore = System.currentTimeMillis()
            val selfBefore = readSelfTicks()
            Thread.sleep(1000)
            val after = readSnapshot("after") ?: return null
            val tAfter = System.currentTimeMillis()
            val selfAfter = readSelfTicks()

            val totalDelta = after[0] - before[0]
            val idleDelta = after[1] - before[1]
            val selfDelta = if (selfBefore != null && selfAfter != null) selfAfter - selfBefore else -1L
            val selfShare = if (selfDelta >= 0L && totalDelta > 0L) selfDelta.toDouble() / totalDelta.toDouble() * 100.0 else -1.0
            val pct = if (totalDelta <= 0L) null else
                (((totalDelta - idleDelta).coerceAtLeast(0L).toDouble() / totalDelta.toDouble()) * 100.0).coerceIn(0.0, 100.0)

            Log.i(
                TAG,
                "CPU_DIAG result pct=$pct tBefore=$tBefore tAfter=$tAfter wallMs=${tAfter - tBefore} " +
                    "before=${before.contentToString()} after=${after.contentToString()} " +
                    "totalDelta=$totalDelta idleDelta=$idleDelta selfTicksDelta=$selfDelta " +
                    "selfSharePct=${String.format(Locale.US, "%.1f", selfShare)} " +
                    "thread=${Thread.currentThread().name} mainThread=$onMain"
            )
            pct
        } catch (e: Exception) {
            Log.e(TAG, "CPU_DIAG exception ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }
    private fun executeAppResourceSnapshot(args: String): ToolResult {
        val packageName = extractJsonString(args, "packageName").trim()
        val result = AppResourceCollector.collect(packageName)

        return makeResult(
            result.isSuccess,
            result.output,
            if (result.isSuccess) "" else result.output,
            if (result.isSuccess) 0 else 1
        )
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
