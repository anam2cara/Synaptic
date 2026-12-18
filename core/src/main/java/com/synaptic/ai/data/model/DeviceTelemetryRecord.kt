package com.synaptic.ai.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Snapshot lokal kondisi perangkat. Nilai nullable berarti sensor/API tidak
 * menyediakan data, bukan nilai nol.
 */
@Entity(tableName = "device_telemetry")
data class DeviceTelemetryRecord(
    @PrimaryKey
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
    val cpuTemperatureCelsius: Double?,
    val gpuTemperatureCelsius: Double?,
    val cpuTemperatureSource: String,
    val gpuTemperatureSource: String
)
