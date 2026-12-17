package com.synaptic.ai

import android.app.Application
import android.content.SharedPreferences
import com.synaptic.ai.data.repo.SynapticDatabase
import com.synaptic.ai.llm.LlmManager
import com.synaptic.ai.tools.ShizukuHelper

class SynapticApp : Application() {
    // SYNAPTIC_MODEL_LIFECYCLE_STABLE_V1

    private var securePrefs: SharedPreferences? = null
    private var database: SynapticDatabase? = null

    override fun onCreate() {
        super.onCreate()
        instance = this

        database = SynapticDatabase.getInstance(this)
        pruneOldMemoriesAsync()

        // Inisialisasi LLM lokal.
        LlmManager.getInstance().init(this)

        // Inisialisasi akses Shizuku untuk tool Android
        // yang memang membutuhkan hak elevated.
        ShizukuHelper.init()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        LlmManager.getInstance().onTrimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        // Do not unload the process-wide model automatically on this callback.
        // Android may still reclaim the process if system memory is critically low.
    }


    fun getSecurePrefs(): SharedPreferences? = securePrefs

    fun getDatabase(): SynapticDatabase? = database

    private fun pruneOldMemoriesAsync() {
        Thread {
            try {
                val cutoff =
                    System.currentTimeMillis() - (30L * 24 * 60 * 60 * 1000)

                database?.memoryDao()?.pruneOldLowImportance(cutoff)
            } catch (_: Exception) {
            }
        }.start()
    }

    companion object {
        private lateinit var instance: SynapticApp

        @JvmStatic
        fun getInstance(): SynapticApp = instance
    }
}
