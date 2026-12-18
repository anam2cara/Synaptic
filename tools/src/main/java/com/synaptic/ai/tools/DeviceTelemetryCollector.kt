package com.synaptic.ai.tools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import com.synaptic.ai.data.model.DeviceTelemetryRecord
import java.io.File
import java.util.Locale
import kotlin.math.abs

data class ThermalSensorReading(
    val type: String,
    val temperatureCelsius: Double
)

data class DeviceTelemetrySnapshot(
    val timestampEpochMs: Long,
    val deviceModel: String,
    val androidVersion: String,
    val cpuUsagePercent: Double?,
    val ramUsedPercent: Double?,
    val ramAvailableBytes: Long?,
    val ramTotalBytes: Long?,
    val batteryPercent: Int?,
    val batteryTemperatureCelsius: Double?,
    val isCharging: Boolean,
    val storageAvailableBytes: Long?,
    val storageTotalBytes: Long?,
    val networkType: String,
    val thermalStatus: Int?,
    val thermalStatusLabel: String,
    val cpuTemperatures: List<ThermalSensorReading>,
    val gpuTemperatures: List<ThermalSensorReading>
) {
    private fun hottest(values: List<ThermalSensorReading>): Double? =
        values.maxOfOrNull { it.temperatureCelsius }

    val cpuTemperatureCelsius: Double? get() = hottest(cpuTemperatures)
    val gpuTemperatureCelsius: Double? get() = hottest(gpuTemperatures)

    fun toRecord(): DeviceTelemetryRecord = DeviceTelemetryRecord(
        timestampEpochMs = timestampEpochMs,
        deviceModel = deviceModel,
        androidVersion = androidVersion,
        cpuUsagePercent = cpuUsagePercent,
        ramUsedPercent = ramUsedPercent,
        ramAvailableBytes = ramAvailableBytes,
        ramTotalBytes = ramTotalBytes,
        batteryPercent = batteryPercent,
        batteryTemperatureCelsius = batteryTemperatureCelsius,
        isCharging = isCharging,
        storageAvailableBytes = storageAvailableBytes,
        storageTotalBytes = storageTotalBytes,
        networkType = networkType,
        thermalStatus = thermalStatus,
        thermalStatusLabel = thermalStatusLabel,
        cpuTemperatureCelsius = cpuTemperatureCelsius,
        gpuTemperatureCelsius = gpuTemperatureCelsius,
        cpuTemperatureSource = cpuTemperatures.joinToString { it.type },
        gpuTemperatureSource = gpuTemperatures.joinToString { it.type }
    )

    fun toReadableString(): String = buildString {
        appendLine("Perangkat: " + deviceModel)
        appendLine("Android: " + androidVersion)
        appendLine("CPU: " + format(cpuUsagePercent, "%"))
        appendLine("RAM terpakai: " + format(ramUsedPercent, "%") +
            "; tersedia " + formatBytes(ramAvailableBytes) + " dari " + formatBytes(ramTotalBytes))
        appendLine("Baterai: " + (batteryPercent?.let { "$it%" } ?: "tidak tersedia") +
            "; " + if (isCharging) "mengisi daya" else "tidak mengisi daya")
        appendLine("Suhu baterai: " + format(batteryTemperatureCelsius, "°C"))
        appendLine("Penyimpanan tersedia: " + formatBytes(storageAvailableBytes) + " dari " + formatBytes(storageTotalBytes))
        appendLine("Jaringan: " + networkType)
        appendLine("Status thermal Android: " + thermalStatusLabel)
        appendLine("Suhu tertinggi CPU/SoC: " + (cpuTemperatureCelsius?.let { format(it, "°C") } ?: "tidak tersedia"))
        appendLine("Sumber suhu CPU: " + cpuTemperatures.joinToString { it.type + " " + format(it.temperatureCelsius, "°C") }.ifBlank { "tidak tersedia" })
        appendLine("Suhu tertinggi GPU: " + (gpuTemperatureCelsius?.let { format(it, "°C") } ?: "tidak tersedia"))
        append("Sumber suhu GPU: " + gpuTemperatures.joinToString { it.type + " " + format(it.temperatureCelsius, "°C") }.ifBlank { "tidak tersedia" })
    }

    private fun format(value: Double?, suffix: String): String =
        value?.let { String.format(Locale.US, "%.1f%s", it, suffix) } ?: "tidak tersedia"

    private fun formatBytes(value: Long?): String =
        value?.let { String.format(Locale.US, "%.2f GiB", it / 1_073_741_824.0) } ?: "tidak tersedia"
}

/**
 * Reads public Android APIs first. Detailed CPU/GPU temperatures are best-effort
 * sysfs reads through Shizuku because detailed hardware temperature access is
 * restricted for ordinary third-party applications.
 */
object DeviceTelemetryCollector {
    fun collect(context: Context): DeviceTelemetrySnapshot {
        val appContext = context.applicationContext
        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val memoryInfo = android.app.ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memoryInfo)

        val totalRam = memoryInfo.totalMem.takeIf { it > 0L }
        val availableRam = memoryInfo.availMem.takeIf { it > 0L }
        val usedRamPercent = if (totalRam != null && availableRam != null) {
            ((totalRam - availableRam).coerceAtLeast(0L).toDouble() / totalRam.toDouble()) * 100.0
        } else null

        val battery = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) {
            ((level.toDouble() / scale) * 100.0).toInt().coerceIn(0, 100)
        } else null
        val batteryTempRaw = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val batteryTemp = batteryTempRaw.takeIf { it >= 0 }?.div(10.0)
        val batteryStatus = battery?.getIntExtra(
            BatteryManager.EXTRA_STATUS,
            BatteryManager.BATTERY_STATUS_UNKNOWN
        ) ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val charging = batteryStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
            batteryStatus == BatteryManager.BATTERY_STATUS_FULL

        val storage = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val storageTotal = storage?.totalBytes
        val storageAvailable = storage?.availableBytes

        val thermalStatus = readThermalStatus(appContext)
        val sensors = readThermalSensors()
        val cpuSensors = sensors.filter {
            val type = it.type.lowercase(Locale.US)
            type.contains("cpu") || type.contains("soc") || type.contains("apc")
        }
        val gpuSensors = sensors.filter { it.type.contains("gpu", ignoreCase = true) }

        return DeviceTelemetrySnapshot(
            timestampEpochMs = System.currentTimeMillis(),
            deviceModel = (Build.MANUFACTURER + " " + Build.MODEL).trim(),
            androidVersion = "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")",
            cpuUsagePercent = readCpuUsagePercent(),
            ramUsedPercent = usedRamPercent,
            ramAvailableBytes = availableRam,
            ramTotalBytes = totalRam,
            batteryPercent = batteryPercent,
            batteryTemperatureCelsius = batteryTemp,
            isCharging = charging,
            storageAvailableBytes = storageAvailable,
            storageTotalBytes = storageTotal,
            networkType = readNetworkType(appContext),
            thermalStatus = thermalStatus,
            thermalStatusLabel = thermalStatus?.let(::thermalStatusName) ?: "tidak tersedia",
            cpuTemperatures = cpuSensors,
            gpuTemperatures = gpuSensors
        )
    }

    private fun readCpuUsagePercent(): Double? = runCatching {
        fun sample(): Pair<Long, Long> {
            val values = File("/proc/stat").useLines { lines ->
                val line = lines.firstOrNull { it.startsWith("cpu ") } ?: error("CPU counters unavailable")
                line.trim().split(Regex("\\s+")).drop(1).map { it.toLong() }
            }
            val total = values.sum()
            val idle = (values.getOrNull(3) ?: 0L) + (values.getOrNull(4) ?: 0L)
            return total to idle
        }
        val first = sample()
        Thread.sleep(200)
        val second = sample()
        val totalDelta = second.first - first.first
        val idleDelta = second.second - first.second
        if (totalDelta <= 0L) null
        else (((totalDelta - idleDelta).coerceAtLeast(0L).toDouble() / totalDelta) * 100.0).coerceIn(0.0, 100.0)
    }.getOrNull()

    private fun readNetworkType(context: Context): String {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "tidak tersedia"
        val network = manager.activeNetwork ?: return "tidak terhubung"
        val caps = manager.getNetworkCapabilities(network) ?: return "tidak diketahui"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "data seluler"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "jaringan lain"
        }
    }

    private fun readThermalStatus(context: Context): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
        }.getOrNull()
    }

    private fun thermalStatusName(status: Int): String = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "normal"
        PowerManager.THERMAL_STATUS_LIGHT -> "ringan"
        PowerManager.THERMAL_STATUS_MODERATE -> "sedang"
        PowerManager.THERMAL_STATUS_SEVERE -> "berat"
        PowerManager.THERMAL_STATUS_CRITICAL -> "kritis"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "darurat"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
        else -> "tidak diketahui (" + status + ")"
    }

    private fun readThermalSensors(): List<ThermalSensorReading> {
        if (!ShizukuHelper.isShizukuAvailable() || !ShizukuHelper.hasPermission()) return emptyList()
        val script = """
            for zone in /sys/class/thermal/thermal_zone*; do
                [ -r "${'$'}zone/type" ] || continue
                [ -r "${'$'}zone/temp" ] || continue
                sensor_type=$(cat "${'$'}zone/type" 2>/dev/null)
                sensor_value=$(cat "${'$'}zone/temp" 2>/dev/null)
                case "${'$'}sensor_type" in
                    *[Cc][Pp][Uu]*|*[Ss][Oo][Cc]*|*[Aa][Pp][Cc]*|*[Gg][Pp][Uu]*)
                        case "${'$'}sensor_value" in
                            ''|*[!0-9-]*) continue ;;
                        esac
                        printf 'SENSOR|%s|%s\n' "${'$'}sensor_type" "${'$'}sensor_value"
                        ;;
                esac
            done
        """.trimIndent()
        val result = ShellExecutor.runWithResult(
            command = script,
            requireShizuku = true,
            timeoutMsOverride = 2_500L
        )
        if (!result.isSuccess) return emptyList()

        return result.output.lineSequence().mapNotNull { line ->
            val fields = line.split("|", limit = 3)
            if (fields.size != 3 || fields[0] != "SENSOR") return@mapNotNull null
            val rawValue = fields[2].toDoubleOrNull() ?: return@mapNotNull null
            val celsius = if (abs(rawValue) >= 1_000.0) rawValue / 1_000.0 else rawValue
            if (celsius !in -20.0..150.0) return@mapNotNull null
            ThermalSensorReading(fields[1].take(64), celsius)
        }.distinctBy { it.type }.take(12).toList()
    }
}
