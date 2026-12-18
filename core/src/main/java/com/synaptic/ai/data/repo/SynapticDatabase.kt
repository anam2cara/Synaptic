package com.synaptic.ai.data.repo

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.synaptic.ai.data.model.ActionLog
import com.synaptic.ai.data.model.ChatMessage
import com.synaptic.ai.data.model.Memory
import com.synaptic.ai.data.model.DeviceTelemetryRecord

@Database(
    entities = [
        ChatMessage::class,
        Memory::class,
        ActionLog::class,
        DeviceTelemetryRecord::class
    ],
    version = 6,
    exportSchema = false
)
abstract class SynapticDatabase : RoomDatabase() {

    abstract fun chatDao(): ChatDao

    abstract fun memoryDao(): MemoryDao

    abstract fun actionLogDao(): ActionLogDao

    abstract fun deviceTelemetryDao(): DeviceTelemetryDao

    companion object {
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS device_telemetry (
                        timestampEpochMs INTEGER NOT NULL PRIMARY KEY,
                        deviceModel TEXT NOT NULL,
                        androidVersion TEXT NOT NULL,
                        cpuUsagePercent REAL,
                        ramUsedPercent REAL,
                        ramAvailableBytes INTEGER,
                        ramTotalBytes INTEGER,
                        batteryPercent INTEGER,
                        batteryTemperatureCelsius REAL,
                        isCharging INTEGER NOT NULL,
                        storageAvailableBytes INTEGER,
                        storageTotalBytes INTEGER,
                        networkType TEXT NOT NULL,
                        thermalStatus INTEGER,
                        thermalStatusLabel TEXT NOT NULL,
                        cpuTemperatureCelsius REAL,
                        gpuTemperatureCelsius REAL,
                        cpuTemperatureSource TEXT NOT NULL,
                        gpuTemperatureSource TEXT NOT NULL
                    )
                """.trimIndent())
            }
        }

        @Volatile
        private var instance: SynapticDatabase? = null

        fun getInstance(context: Context): SynapticDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    SynapticDatabase::class.java,
                    "synaptic_db"
                )
                    .addMigrations(MIGRATION_5_6)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
    }
}
