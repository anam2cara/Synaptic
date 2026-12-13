package com.synaptic.ai.tools

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object AppResourceAnalyzer {

    data class AnalysisResult(
        val output: String,
        val isSuccess: Boolean
    )

    private const val VERSION = "1.0"

    private const val CPU_MODERATE = 30.0
    private const val CPU_HIGH = 80.0
    private const val PSS_MODERATE_MIB = 512.0
    private const val PSS_HIGH_MIB = 1024.0
    private const val SWAP_MODERATE_MIB = 128.0
    private const val SWAP_HIGH_MIB = 512.0
    private const val RAM_MODERATE = 70.0
    private const val RAM_HIGH = 85.0
    private const val GPU_MODERATE = 40.0
    private const val GPU_HIGH = 80.0

    fun analyze(snapshotJson: String): AnalysisResult {
        return try {
            val snapshot = JSONObject(snapshotJson)
            val packageName = snapshot.optString("packageName", "").trim()

            if (packageName.isBlank()) {
                return failure("Field packageName tidak ditemukan.")
            }

            val processes = snapshot.optJSONObject("processes")
                ?: return failure("Objek processes tidak ditemukan.")

            val processCount = processes.optInt("count", -1)
            if (processCount < 0) {
                return failure("Jumlah proses tidak valid.")
            }

            val cpu = snapshot.optJSONObject("cpu")
            val memory = snapshot.optJSONObject("memory")
            val deviceRam = snapshot.optJSONObject("deviceRam")
            val gpu = snapshot.optJSONObject("gpuGlobal")

            val running = processCount > 0
            val sampledPidCount = cpu?.optInt("sampledPidCount", 0) ?: 0

            val cpuValue = if (running && sampledPidCount > 0) {
                readNumber(cpu, "processPercentOneCore")
            } else null

            val pss = if (running) readNumber(memory, "pssMiB") else null
            val rss = if (running) readNumber(memory, "rssMiB") else null
            val swap = if (running) readNumber(memory, "swapPssMiB") else null

            val ramUsed = readNumber(deviceRam, "usedPercent")
            val gpuBusy = readNumber(gpu, "busyPercent")

            val cpuClass = classify(cpuValue, CPU_MODERATE, CPU_HIGH, "CPU satu-core", "%")
            val pssClass = classify(pss, PSS_MODERATE_MIB, PSS_HIGH_MIB, "PSS aplikasi", "MiB")
            val swapClass = classify(swap, SWAP_MODERATE_MIB, SWAP_HIGH_MIB, "Swap PSS aplikasi", "MiB")
            val ramClass = classify(ramUsed, RAM_MODERATE, RAM_HIGH, "Penggunaan RAM perangkat", "%")
            val gpuClass = classify(gpuBusy, GPU_MODERATE, GPU_HIGH, "GPU Busy perangkat", "%")

            val recommendations = JSONArray()

            if (!running) {
                recommendations.put(recommendation(
                    "info", "process", "Aplikasi tidak berjalan",
                    "Tidak ditemukan proses aplikasi pada saat snapshot.",
                    "Tidak diperlukan tindakan penghentian tambahan. Buka aplikasi kembali hanya jika ingin mengukur kondisi aktif.",
                    "package"
                ))
            } else {
                if (cpuClass.level == "high") {
                    recommendations.put(recommendation(
                        "high", "cpu", "Aktivitas CPU tinggi",
                        "CPU aplikasi mencapai ${format(cpuValue)}% dari kapasitas satu core.",
                        "Periksa aktivitas background, sinkronisasi, pemrosesan berulang, dan layanan yang tidak diperlukan.",
                        "package_uid"
                    ))
                } else if (cpuClass.level == "moderate") {
                    recommendations.put(recommendation(
                        "medium", "cpu", "Pantau aktivitas CPU",
                        "Penggunaan CPU aplikasi berada pada tingkat menengah.",
                        "Ambil beberapa snapshot saat idle untuk memastikan apakah aktivitas CPU berlangsung terus-menerus.",
                        "package_uid"
                    ))
                }

                if (pssClass.level == "high") {
                    recommendations.put(recommendation(
                        "high", "memory", "PSS aplikasi tinggi",
                        "PSS mencapai ${format(pss)} MiB.",
                        "Kurangi beban kerja aplikasi. Untuk aplikasi AI, pertimbangkan model lebih kecil, konteks lebih pendek, atau fitur yang menggunakan memori besar.",
                        "package_meminfo"
                    ))
                } else if (pssClass.level == "moderate") {
                    recommendations.put(recommendation(
                        "medium", "memory", "Pantau penggunaan PSS",
                        "PSS aplikasi mencapai ${format(pss)} MiB.",
                        "Bandingkan PSS saat aktif, idle, dan setelah pekerjaan selesai.",
                        "package_meminfo"
                    ))
                }

                if (swapClass.level == "high") {
                    recommendations.put(recommendation(
                        "high", "swap", "Swap PSS tinggi",
                        "Swap PSS mencapai ${format(swap)} MiB.",
                        "Kurangi kebutuhan memori aplikasi dan tutup beban kerja yang tidak diperlukan.",
                        "package_meminfo"
                    ))
                } else if (swapClass.level == "moderate") {
                    recommendations.put(recommendation(
                        "medium", "swap", "Pantau penggunaan swap",
                        "Swap PSS mencapai ${format(swap)} MiB.",
                        "Bandingkan beberapa snapshot untuk mengetahui apakah penggunaan swap meningkat.",
                        "package_meminfo"
                    ))
                }
            }

            if (ramClass.level == "high" || ramClass.level == "moderate") {
                recommendations.put(recommendation(
                    if (ramClass.level == "high") "high" else "medium",
                    "device_ram",
                    if (ramClass.level == "high") "Tekanan RAM perangkat tinggi" else "Pantau kapasitas RAM perangkat",
                    "Penggunaan RAM seluruh perangkat mencapai ${format(ramUsed)}%.",
                    "Periksa aplikasi lain yang aktif dan kurangi beban yang tidak diperlukan. Data ini tidak menunjukkan aplikasi penyebab.",
                    "device_global"
                ))
            }

            if (gpuClass.level == "high" || gpuClass.level == "moderate") {
                recommendations.put(recommendation(
                    "info", "gpu_global",
                    "Aktivitas GPU perangkat perlu dipantau",
                    "GPU Busy mencapai ${format(gpuBusy)}%.",
                    "Periksa aplikasi grafis atau komputasi yang berjalan. Snapshot ini tidak dapat menentukan aplikasi penyebab beban GPU.",
                    "device_global"
                ))
            }

            if (recommendations.length() == 0) {
                recommendations.put(recommendation(
                    "info", "general", "Belum ada indikasi penggunaan resource tinggi",
                    "Tidak ada metrik yang melewati ambang heuristik analyzer.",
                    "Pantau kondisi aktif dan idle. Satu snapshot belum cukup untuk menilai perilaku jangka panjang.",
                    "mixed"
                ))
            }

            val output = JSONObject()
                .put("analyzerVersion", VERSION)
                .put("packageName", packageName)
                .put("processState", if (running) "running" else "not_running")
                .put("processCount", processCount)
                .put("classifications", JSONObject()
                    .put("cpu", cpuClass.toJson())
                    .put("pss", pssClass.toJson())
                    .put("rss", JSONObject()
                        .put("value", rss ?: JSONObject.NULL)
                        .put("unit", "MiB")
                        .put("scope", "package_meminfo")
                        .put("note", "RSS informasional dan tidak dijumlahkan dengan PSS.")
                    )
                    .put("swapPss", swapClass.toJson())
                    .put("deviceRam", ramClass.toJson())
                    .put("gpuGlobal", gpuClass.toJson())
                )
                .put("recommendations", recommendations)
                .put("thresholds", JSONObject()
                    .put("cpuOneCorePercent", thresholdJson(CPU_MODERATE, CPU_HIGH))
                    .put("pssMiB", thresholdJson(PSS_MODERATE_MIB, PSS_HIGH_MIB))
                    .put("swapPssMiB", thresholdJson(SWAP_MODERATE_MIB, SWAP_HIGH_MIB))
                    .put("deviceRamUsedPercent", thresholdJson(RAM_MODERATE, RAM_HIGH))
                    .put("gpuBusyPercent", thresholdJson(GPU_MODERATE, GPU_HIGH))
                )
                .put("limitations", JSONArray()
                    .put("Ambang klasifikasi merupakan heuristik awal, bukan standar universal.")
                    .put("CPU menggunakan sampel singkat dan dapat berubah menurut beban sesaat.")
                    .put("PSS, RSS, dan Swap PSS hanya tersedia ketika proses aplikasi ditemukan.")
                    .put("RAM perangkat dan GPU Busy merupakan metrik global, bukan atribusi aplikasi.")
                    .put("Analyzer hanya memberikan rekomendasi; tidak menjalankan tindakan optimasi.")
                    .put("Satu snapshot tidak cukup untuk menyimpulkan konsumsi resource jangka panjang.")
                )
                .put("timestampEpochMs", System.currentTimeMillis())

            AnalysisResult(output.toString(2), true)
        } catch (e: Exception) {
            failure("Gagal menganalisis snapshot: ${e.javaClass.simpleName}: ${e.message ?: "tidak ada detail"}")
        }
    }

    private data class Classification(
        val level: String,
        val value: Double?,
        val unit: String,
        val scope: String,
        val reason: String
    ) {
        fun toJson(): JSONObject {
            return JSONObject()
                .put("level", level)
                .put("value", value ?: JSONObject.NULL)
                .put("unit", unit)
                .put("scope", scope)
                .put("reason", reason)
        }
    }

    private fun classify(
        value: Double?,
        moderateAt: Double,
        highAt: Double,
        label: String,
        unit: String
    ): Classification {
        if (value == null) {
            return Classification(
                "unavailable", null, unit, scopeFor(label),
                "$label tidak tersedia atau tidak dapat diukur."
            )
        }

        val level = when {
            value >= highAt -> "high"
            value >= moderateAt -> "moderate"
            else -> "low"
        }

        val reason = when (level) {
            "high" -> "$label melewati ambang tinggi ($highAt $unit)."
            "moderate" -> "$label melewati ambang menengah ($moderateAt $unit)."
            else -> "$label berada di bawah ambang menengah ($moderateAt $unit)."
        }

        return Classification(level, value, unit, scopeFor(label), reason)
    }

    private fun scopeFor(label: String): String = when (label) {
        "CPU satu-core" -> "package_uid"
        "PSS aplikasi", "Swap PSS aplikasi" -> "package_meminfo"
        "Penggunaan RAM perangkat", "GPU Busy perangkat" -> "device_global"
        else -> "unknown"
    }

    private fun readNumber(obj: JSONObject?, key: String): Double? {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null
        val value = obj.optDouble(key, Double.NaN)
        return value.takeIf { it.isFinite() && it >= 0.0 }
    }

    private fun thresholdJson(moderate: Double, high: Double) =
        JSONObject()
            .put("lowBelow", moderate)
            .put("moderateFrom", moderate)
            .put("highFrom", high)

    private fun recommendation(
        priority: String,
        category: String,
        title: String,
        reason: String,
        action: String,
        scope: String
    ) = JSONObject()
        .put("priority", priority)
        .put("category", category)
        .put("title", title)
        .put("reason", reason)
        .put("action", action)
        .put("scope", scope)

    private fun format(value: Double?): String =
        if (value == null) "tidak tersedia"
        else String.format(Locale.US, "%.1f", value)

    private fun failure(message: String) = AnalysisResult(
        JSONObject()
            .put("error", message)
            .put("analyzerVersion", VERSION)
            .toString(2),
        false
    )
}