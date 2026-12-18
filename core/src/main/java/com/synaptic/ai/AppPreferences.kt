package com.synaptic.ai

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest

class AppPreferences(context: Context) {

    companion object {
        const val KEY_MODEL_PATH = "model_path"
        const val KEY_DEBUG_LOGS = "debug_logs"
        const val KEY_CONFIRM_BEFORE_EXEC = "confirm_before_exec"
        const val KEY_USE_GPU_BACKEND = "use_gpu_backend"
        const val KEY_PGVECTOR_URL = "pgvector_url"
        const val KEY_PGVECTOR_API_KEY = "pgvector_api_key"
        const val KEY_N8N_WEBHOOK_URL = "n8n_webhook_url"
        const val KEY_N8N_API_KEY = "n8n_api_key"
    }

    private val prefs: SharedPreferences? = context.getSharedPreferences("synaptic_prefs", Context.MODE_PRIVATE)

    var modelPath: String
        get() = sanitizePath(prefs?.getString(KEY_MODEL_PATH, "") ?: "")
        set(path) {
            prefs?.edit()?.putString(KEY_MODEL_PATH, sanitizePath(path))?.apply()
        }

    private fun sanitizePath(raw: String): String =
        raw.replace("\r", "").replace("\n", "")
            .removeSurrounding("\"").removeSurrounding("'")
            .trim()

    var isConfirmBeforeExec: Boolean
        get() = prefs?.getBoolean(KEY_CONFIRM_BEFORE_EXEC, true) ?: true
        set(value) {
            prefs?.edit()?.putBoolean(KEY_CONFIRM_BEFORE_EXEC, value)?.apply()
        }

    var debugLogs: String
        get() = prefs?.getString(KEY_DEBUG_LOGS, "") ?: ""
        set(value) {
            prefs?.edit()?.putString(KEY_DEBUG_LOGS, value)?.apply()
        }

    var useGpuBackend: Boolean
        get() = prefs?.getBoolean(KEY_USE_GPU_BACKEND, false) ?: false
        set(value) {
            prefs?.edit()?.putBoolean(KEY_USE_GPU_BACKEND, value)?.apply()
        }

    fun modelContextSize(modelPath: String): Int =
        prefs?.getInt(modelSettingKey(modelPath, "context"), 0) ?: 0

    fun setModelContextSize(modelPath: String, value: Int) {
        prefs?.edit()?.putInt(modelSettingKey(modelPath, "context"), value.coerceIn(0, 8192))?.apply()
    }

    fun modelUsesVulkan(modelPath: String): Boolean =
        prefs?.getBoolean(modelSettingKey(modelPath, "vulkan"), useGpuBackend) ?: useGpuBackend

    fun setModelUsesVulkan(modelPath: String, value: Boolean) {
        prefs?.edit()?.putBoolean(modelSettingKey(modelPath, "vulkan"), value)?.apply()
    }

    /** -1 means automatic layer selection; 0 means CPU-only; positive values are manual Vulkan layers. */
    fun modelGpuLayers(modelPath: String): Int =
        prefs?.getInt(modelSettingKey(modelPath, "gpu_layers"), -1) ?: -1

    fun setModelGpuLayers(modelPath: String, value: Int) {
        prefs?.edit()
            ?.putInt(modelSettingKey(modelPath, "gpu_layers"), value.coerceIn(-1, 256))
            ?.apply()
    }

    private fun modelSettingKey(modelPath: String, setting: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(modelPath.toByteArray(Charsets.UTF_8))
        val pathKey = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "model_${setting}_$pathKey"
    }

    var pgVectorUrl: String
        get() = sanitizePath(prefs?.getString(KEY_PGVECTOR_URL, "") ?: "")
        set(value) {
            prefs?.edit()?.putString(KEY_PGVECTOR_URL, sanitizePath(value))?.apply()
        }

    var pgVectorApiKey: String
        get() = sanitizePath(prefs?.getString(KEY_PGVECTOR_API_KEY, "") ?: "")
        set(value) {
            prefs?.edit()?.putString(KEY_PGVECTOR_API_KEY, sanitizePath(value))?.apply()
        }

    var n8nWebhookUrl: String
        get() = sanitizePath(prefs?.getString(KEY_N8N_WEBHOOK_URL, "") ?: "")
        set(value) {
            prefs?.edit()?.putString(KEY_N8N_WEBHOOK_URL, sanitizePath(value))?.apply()
        }

    var n8nApiKey: String
        get() = sanitizePath(prefs?.getString(KEY_N8N_API_KEY, "") ?: "")
        set(value) {
            prefs?.edit()?.putString(KEY_N8N_API_KEY, sanitizePath(value))?.apply()
        }
}





