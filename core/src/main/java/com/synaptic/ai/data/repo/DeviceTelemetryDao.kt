package com.synaptic.ai.data.repo

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.synaptic.ai.data.model.DeviceTelemetryRecord
import kotlinx.coroutines.flow.Flow

@Dao
interface DeviceTelemetryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(record: DeviceTelemetryRecord)

    @Query("SELECT * FROM device_telemetry ORDER BY timestampEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<DeviceTelemetryRecord>>

    @Query("SELECT * FROM device_telemetry WHERE timestampEpochMs >= :cutoffEpochMs ORDER BY timestampEpochMs ASC")
    fun getSince(cutoffEpochMs: Long): List<DeviceTelemetryRecord>

    @Query("DELETE FROM device_telemetry WHERE timestampEpochMs < :cutoffEpochMs")
    fun deleteBefore(cutoffEpochMs: Long): Int
}
