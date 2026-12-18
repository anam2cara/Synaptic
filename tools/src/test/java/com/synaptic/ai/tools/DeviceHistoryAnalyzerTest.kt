package com.synaptic.ai.tools

import com.synaptic.ai.data.model.DeviceTelemetryRecord
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceHistoryAnalyzerTest {
    private fun sample(time: Long, cpu: Double?, battery: Int?) = DeviceTelemetryRecord(
        timestampEpochMs = time,
        deviceModel = "Test device",
        androidVersion = "Android test",
        cpuUsagePercent = cpu,
        ramUsedPercent = 60.0,
        ramAvailableBytes = 1_000L,
        ramTotalBytes = 2_000L,
        batteryPercent = battery,
        batteryTemperatureCelsius = 34.0,
        isCharging = false,
        storageAvailableBytes = 500L,
        storageTotalBytes = 1_000L,
        networkType = "Wi-Fi",
        thermalStatus = 0,
        thermalStatusLabel = "normal",
        cpuTemperatureCelsius = 40.0,
        gpuTemperatureCelsius = null,
        cpuTemperatureSource = "cpu-zone",
        gpuTemperatureSource = ""
    )

    @Test
    fun reportsIncreasingCpuFromSavedSamples() {
        val result = JSONObject(
            DeviceHistoryAnalyzer.analyze(
                listOf(sample(1_000L, 10.0, 90), sample(2_000L, 45.0, 80)),
                24
            )
        )
        val cpu = result.getJSONObject("metrics").getJSONObject("cpuUsagePercent")
        assertEquals("increasing", cpu.getString("trend"))
        assertEquals(35.0, cpu.getDouble("delta"), 0.001)
        assertEquals("unavailable", result.getJSONObject("metrics").getJSONObject("gpuTemperatureCelsius").getString("status"))
    }

    @Test
    fun emptyHistoryDoesNotInventZeroValues() {
        val result = JSONObject(DeviceHistoryAnalyzer.analyze(emptyList(), 24))
        assertEquals("no_data", result.getString("status"))
        assertTrue(result.has("message"))
    }
}
