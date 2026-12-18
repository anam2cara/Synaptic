package com.synaptic.ai.tools

import org.json.JSONArray
import org.json.JSONObject

/** Deterministic summary of the device-wide process snapshot; no LLM guesses are used for metrics. */
object ProcessMonitorAnalyzer {
    fun analyze(snapshotJson: String): String {
        return runCatching {
            val root = JSONObject(snapshotJson)
            val processes = root.optJSONArray("processes") ?: JSONArray()
            val processRows = (0 until processes.length()).mapNotNull { index ->
                val process = processes.optJSONObject(index) ?: return@mapNotNull null
                val cpuObject = process.optJSONObject("cpu")
                val memoryObject = process.optJSONObject("memory")
                val cpu = readNumber(cpuObject, "percentOneCore")
                val rss = readNumber(memoryObject, "rssMiB")
                JSONObject()
                    .put("pid", process.optInt("pid", -1))
                    .put("name", process.optString("name", "unknown"))
                    .put("packages", process.optJSONArray("packageNames") ?: JSONArray())
                    .put("state", process.optString("state", "unknown"))
                    .put("cpuOneCorePercent", cpu ?: JSONObject.NULL)
                    .put("rssMiB", rss ?: JSONObject.NULL)
                    .put("threadCount", process.optInt("threadCount", -1))
            }

            val topCpu = processRows
                .filter { !it.isNull("cpuOneCorePercent") }
                .sortedByDescending { it.optDouble("cpuOneCorePercent") }
                .take(10)
            val topMemory = processRows
                .filter { !it.isNull("rssMiB") }
                .sortedByDescending { it.optDouble("rssMiB") }
                .take(10)

            val ram = root.optJSONObject("deviceResources")?.optJSONObject("ram")
            val gpu = root.optJSONObject("deviceResources")?.optJSONObject("gpu")
            val ramUsed = readNumber(ram, "usedPercent")
            val gpuBusy = readNumber(gpu, "busyPercent")
            val recommendations = JSONArray()
            val maxCpu = topCpu.firstOrNull()?.optDouble("cpuOneCorePercent")
            val maxRss = topMemory.firstOrNull()?.optDouble("rssMiB")

            if (maxCpu != null && maxCpu >= 80.0) {
                recommendations.put("Ada proses dengan penggunaan CPU tinggi pada sampel ini. Ambil sampel ulang untuk memastikan beban berkelanjutan.")
            } else if (maxCpu != null && maxCpu >= 30.0) {
                recommendations.put("Aktivitas CPU tertinggi berada pada tingkat menengah; bandingkan dengan sampel saat perangkat idle.")
            }
            if (ramUsed != null && ramUsed >= 85.0) {
                recommendations.put("Penggunaan RAM perangkat tinggi. Data RAM bersifat global dan tidak mengidentifikasi penyebab tunggal.")
            } else if (ramUsed != null && ramUsed >= 70.0) {
                recommendations.put("Penggunaan RAM perangkat perlu dipantau dari beberapa sampel.")
            }
            if (gpuBusy != null && gpuBusy >= 80.0) {
                recommendations.put("Aktivitas GPU global tinggi. Snapshot ini tidak dapat mengatribusikan GPU ke proses tertentu.")
            }

            JSONObject()
                .put("analysisVersion", "1.0")
                .put("processCount", processRows.size)
                .put("cpuSampledCount", root.optJSONObject("processSummary")?.optInt("cpuAvailable", 0) ?: 0)
                .put("topCpuProcesses", JSONArray(topCpu))
                .put("topMemoryProcesses", JSONArray(topMemory))
                .put("deviceRamUsedPercent", ramUsed ?: JSONObject.NULL)
                .put("deviceGpuBusyPercent", gpuBusy ?: JSONObject.NULL)
                .put("highestCpuOneCorePercent", maxCpu ?: JSONObject.NULL)
                .put("highestProcessRssMiB", maxRss ?: JSONObject.NULL)
                .put("recommendations", recommendations)
                .put("limitations", JSONArray()
                    .put("CPU proses dinyatakan sebagai persentase satu core dan dapat melebihi 100%.")
                    .put("RAM dan GPU merupakan metrik global perangkat; bukan atribusi per proses.")
                    .put("Snapshot satu kali tidak membuktikan beban berlangsung terus-menerus.")
                    .put("Sebagian proses sistem dapat tidak menyediakan RSS atau pemetaan package.")
                )
                .toString(2)
        }.getOrElse {
            JSONObject().put("error", "Snapshot proses tidak dapat dianalisis: " + (it.message ?: it.javaClass.simpleName)).toString()
        }
    }

    private fun readNumber(json: JSONObject?, key: String): Double? {
        if (json == null || !json.has(key) || json.isNull(key)) return null
        val value = json.optDouble(key, Double.NaN)
        return value.takeIf { it.isFinite() && it >= 0.0 }
    }
}
