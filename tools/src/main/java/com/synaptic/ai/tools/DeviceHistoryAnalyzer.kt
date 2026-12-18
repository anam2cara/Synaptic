package com.synaptic.ai.tools

import com.synaptic.ai.data.model.DeviceTelemetryRecord
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Builds a transparent summary from saved samples; trends are omitted when evidence is insufficient. */
object DeviceHistoryAnalyzer {
    fun analyze(recordsInput: List<DeviceTelemetryRecord>, hours: Int): String {
        val records = recordsInput.sortedBy { it.timestampEpochMs }
        if (records.isEmpty()) {
            return JSONObject()
                .put("status", "no_data")
                .put("message", "Belum ada histori pada rentang waktu yang diminta. Aktifkan pemantauan di layar Diagnostik.")
                .put("hours", hours)
                .toString(2)
        }

        val metrics = listOf(
            "cpuUsagePercent" to records.mapNotNull { it.cpuUsagePercent },
            "ramUsedPercent" to records.mapNotNull { it.ramUsedPercent },
            "batteryPercent" to records.mapNotNull { it.batteryPercent?.toDouble() },
            "batteryTemperatureCelsius" to records.mapNotNull { it.batteryTemperatureCelsius },
            "cpuTemperatureCelsius" to records.mapNotNull { it.cpuTemperatureCelsius },
            "gpuTemperatureCelsius" to records.mapNotNull { it.gpuTemperatureCelsius }
        )

        val summaries = JSONObject()
        metrics.forEach { (name, values) ->
            if (values.isEmpty()) {
                summaries.put(name, JSONObject().put("status", "unavailable"))
            } else {
                val first = values.first()
                val last = values.last()
                val delta = last - first
                val trend = if (values.size < 2) {
                    "insufficient_samples"
                } else if (kotlin.math.abs(delta) < 1.0) {
                    "stable"
                } else if (delta > 0) {
                    "increasing"
                } else {
                    "decreasing"
                }
                summaries.put(name, JSONObject()
                    .put("status", "available")
                    .put("sampleCount", values.size)
                    .put("minimum", round(values.minOrNull()!!))
                    .put("maximum", round(values.maxOrNull()!!))
                    .put("average", round(values.average()))
                    .put("first", round(first))
                    .put("last", round(last))
                    .put("delta", round(delta))
                    .put("trend", trend)
                )
            }
        }

        val timeline = JSONArray()
        records.takeLast(24).takeLast(8).forEach { record ->
            timeline.put(JSONObject()
                .put("timestampEpochMs", record.timestampEpochMs)
                .put("cpuPercent", record.cpuUsagePercent ?: JSONObject.NULL)
                .put("ramPercent", record.ramUsedPercent ?: JSONObject.NULL)
                .put("batteryPercent", record.batteryPercent ?: JSONObject.NULL)
                .put("batteryTemperatureCelsius", record.batteryTemperatureCelsius ?: JSONObject.NULL)
                .put("cpuTemperatureCelsius", record.cpuTemperatureCelsius ?: JSONObject.NULL)
                .put("gpuTemperatureCelsius", record.gpuTemperatureCelsius ?: JSONObject.NULL)
                .put("thermalStatus", record.thermalStatusLabel)
            )
        }

        return JSONObject()
            .put("status", "available")
            .put("hoursRequested", hours)
            .put("sampleCount", records.size)
            .put("firstSampleEpochMs", records.first().timestampEpochMs)
            .put("lastSampleEpochMs", records.last().timestampEpochMs)
            .put("metrics", summaries)
            .put("timeline", timeline)
            .put("limitations", JSONArray()
                .put("Histori hanya merekam ketika pemantauan Synaptic berjalan di layar Diagnostik.")
                .put("Sensor yang tidak tersedia pada perangkat tidak dihitung sebagai nol.")
                .put("Tren adalah perbandingan sampel pertama dan terakhir, bukan diagnosis medis atau prediksi.")
            )
            .toString(2)
    }

    private fun round(value: Double): Double =
        String.format(Locale.US, "%.2f", value).toDouble()
}
