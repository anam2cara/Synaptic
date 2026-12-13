package com.synaptic.ai.tools

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object AppRecommendationEngine {

    data class EngineResult(
        val output: String,
        val isSuccess: Boolean
    )

    private const val VERSION = "1.0"

    private data class Metric(
        val level: String,
        val value: Double,
        val unit: String,
        val scope: String
    )

    fun generateRecommendations(analyzerOutputJson: String): EngineResult {
        return try {
            val input = JSONObject(analyzerOutputJson)

            val packageName = input.optString("packageName", "").trim()
            if (packageName.isBlank()) {
                return failure("Field packageName tidak ditemukan.")
            }

            val classifications = input.optJSONObject("classifications")
                ?: return failure("Objek classifications tidak ditemukan.")

            val candidates = mutableListOf<Pair<Int, JSONObject>>()

            fun add(rank: Int, recommendation: JSONObject) {
                candidates.add(rank to recommendation)
            }

            val cpu = readMetric(
                classifications, "cpu", "package_uid"
            )

            if (cpu != null && cpu.level in listOf("high", "moderate")) {
                val high = cpu.level == "high"

                add(
                    if (high) 0 else 1,
                    recommendation(
                        id = "cpu_${cpu.level}",
                        priority = if (high) "high" else "medium",
                        category = "cpu",
                        title = if (high) "Aktivitas CPU aplikasi tinggi"
                            else "Pantau aktivitas CPU aplikasi",
                        metric = cpu,
                        action = "Periksa aktivitas background, sinkronisasi, pemrosesan berulang, dan layanan yang tidak diperlukan. Bandingkan beberapa snapshot saat aplikasi idle sebelum membatasi aktivitas.",
                        impact = "Berpotensi mengurangi aktivitas CPU dan konsumsi daya. Besarnya dampak harus diukur ulang.",
                        risk = "Pembatasan aktivitas background dapat menunda sinkronisasi atau notifikasi.",
                        confidence = "medium"
                    )
                )
            }

            val pss = readMetric(
                classifications, "pss", "package_meminfo"
            )

            if (pss != null && pss.level in listOf("high", "moderate")) {
                val high = pss.level == "high"

                add(
                    if (high) 0 else 1,
                    recommendation(
                        id = "memory_pss_${pss.level}",
                        priority = if (high) "high" else "medium",
                        category = "memory",
                        title = if (high) "PSS aplikasi tinggi"
                            else "Pantau penggunaan memori aplikasi",
                        metric = pss,
                        action = "Kurangi beban kerja aplikasi. Untuk aplikasi AI, evaluasi ukuran model, panjang konteks, jumlah proses, dan fitur yang menggunakan memori besar.",
                        impact = "Berpotensi mengurangi penggunaan RAM aplikasi.",
                        risk = "Model lebih kecil atau konteks lebih pendek dapat mengurangi kemampuan atau kualitas hasil.",
                        confidence = "medium"
                    )
                )
            }

            val swap = readMetric(
                classifications, "swapPss", "package_meminfo"
            )

            if (swap != null && swap.level in listOf("high", "moderate")) {
                val high = swap.level == "high"

                add(
                    if (high) 0 else 1,
                    recommendation(
                        id = "swap_${swap.level}",
                        priority = if (high) "high" else "medium",
                        category = "swap",
                        title = if (high) "Swap PSS aplikasi tinggi"
                            else "Pantau penggunaan swap aplikasi",
                        metric = swap,
                        action = "Kurangi beban kerja yang membutuhkan memori besar dan evaluasi penggunaan memori setelah tugas selesai.",
                        impact = "Berpotensi mengurangi tekanan memori dan kebutuhan swap.",
                        risk = "Multitasking atau beban kerja bersamaan mungkin berkurang.",
                        confidence = "medium"
                    )
                )
            }

            val ram = readMetric(
                classifications, "deviceRam", "device_global"
            )

            if (ram != null && ram.level in listOf("high", "moderate")) {
                val high = ram.level == "high"

                add(
                    if (high) 0 else 1,
                    recommendation(
                        id = "device_ram_${ram.level}",
                        priority = if (high) "high" else "medium",
                        category = "device_ram",
                        title = if (high) "Tekanan RAM perangkat tinggi"
                            else "Pantau kapasitas RAM perangkat",
                        metric = ram,
                        action = "Periksa aplikasi yang aktif dan ambil snapshot PSS beberapa aplikasi untuk menemukan penyumbang penggunaan memori. Jangan menghentikan proses sistem secara membabi buta.",
                        impact = "Berpotensi mengurangi tekanan RAM setelah penyebab penggunaan ditemukan.",
                        risk = "Menutup aplikasi dapat mengganggu pekerjaan atau menghentikan aktivitas background.",
                        confidence = "medium"
                    )
                )
            }

            val gpu = readMetric(
                classifications, "gpuGlobal", "device_global"
            )

            if (gpu != null && gpu.level in listOf("high", "moderate")) {
                add(
                    3,
                    recommendation(
                        id = "gpu_global_${gpu.level}",
                        priority = "info",
                        category = "gpu_global",
                        title = "Aktivitas GPU perangkat perlu diperiksa",
                        metric = gpu,
                        action = "Identifikasi aplikasi grafis atau komputasi yang sedang aktif. Evaluasi resolusi, frame rate, dan beban inferensi jika relevan. Bandingkan dengan snapshot saat perangkat idle.",
                        impact = "Berpotensi mengurangi aktivitas GPU dan konsumsi daya perangkat.",
                        risk = "Pengurangan beban grafis dapat menurunkan kualitas visual atau performa.",
                        confidence = "low"
                    )
                )
            }

            if (candidates.isEmpty()) {
                add(
                    3,
                    JSONObject()
                        .put("id", "general_no_high_usage")
                        .put("priority", "info")
                        .put("category", "general")
                        .put("title", "Belum ada indikasi resource tinggi")
                        .put("evidence", JSONObject())
                        .put("action", "Pantau beberapa snapshot dalam kondisi aktif dan idle untuk menemukan pola penggunaan resource.")
                        .put("expectedImpact", "Belum ada tindakan khusus yang dapat dibenarkan oleh data saat ini.")
                        .put("risk", "Tidak ada tindakan optimasi yang dijalankan.")
                        .put("confidence", "low")
                        .put("requiresApproval", true)
                        .put("actionType", "manual_review")
                        .put("executionStatus", "not_executed")
                        .put("scope", "mixed")
                )
            }

            val sorted = candidates.sortedBy { it.first }
            val recommendations = JSONArray()

            sorted.forEach { recommendations.put(it.second) }

            val highestPriority = sorted.firstOrNull()
                ?.second?.optString("priority", "info") ?: "info"

            val output = JSONObject()
                .put("engineVersion", VERSION)
                .put("source", "AppResourceAnalyzer")
                .put("packageName", packageName)
                .put("summary", JSONObject()
                    .put("recommendationCount", recommendations.length())
                    .put("highestPriority", highestPriority)
                )
                .put("recommendations", recommendations)
                .put("executionPolicy", "advisory_only")
                .put("limitations", JSONArray()
                    .put("Rekomendasi berasal dari klasifikasi Analyzer dan bukan diagnosis penyebab yang pasti.")
                    .put("Metrik device_global tidak dapat diatribusikan ke satu aplikasi.")
                    .put("Estimasi dampak bersifat kualitatif dan harus divalidasi dengan pengukuran sebelum dan sesudah.")
                    .put("Engine tidak menjalankan tindakan optimasi.")
                )
                .put("timestampEpochMs", System.currentTimeMillis())

            EngineResult(output.toString(2), true)
        } catch (e: Exception) {
            failure(
                "Gagal membuat rekomendasi: ${e.javaClass.simpleName}: ${e.message ?: "tidak ada detail"}"
            )
        }
    }

    private fun readMetric(
        classifications: JSONObject,
        key: String,
        expectedScope: String
    ): Metric? {
        val obj = classifications.optJSONObject(key) ?: return null

        val level = obj.optString("level", "")
        if (level !in listOf("high", "moderate", "low", "unavailable")) {
            return null
        }

        if (level == "unavailable" || level == "low") {
            return null
        }

        val scope = obj.optString("scope", "")
        if (scope != expectedScope) return null

        if (!obj.has("value") || obj.isNull("value")) return null

        val value = obj.optDouble("value", Double.NaN)
        if (!value.isFinite() || value < 0.0) return null

        val unit = obj.optString("unit", "")
        if (unit.isBlank()) return null

        return Metric(level, value, unit, scope)
    }

    private fun recommendation(
        id: String,
        priority: String,
        category: String,
        title: String,
        metric: Metric,
        action: String,
        impact: String,
        risk: String,
        confidence: String
    ): JSONObject {
        val evidence = JSONObject()
            .put("level", metric.level)
            .put("value", metric.value)
            .put("unit", metric.unit)
            .put("scope", metric.scope)

        return JSONObject()
            .put("id", id)
            .put("priority", priority)
            .put("category", category)
            .put("title", title)
            .put("evidence", evidence)
            .put("action", action)
            .put("expectedImpact", impact)
            .put("risk", risk)
            .put("confidence", confidence)
            .put("requiresApproval", true)
            .put("actionType", "manual_review")
            .put("executionStatus", "not_executed")
            .put("scope", metric.scope)
    }

    private fun failure(message: String) = EngineResult(
        JSONObject()
            .put("error", message)
            .put("engineVersion", VERSION)
            .toString(2),
        false
    )
}
