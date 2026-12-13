package com.synaptic.ai.llm

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.Environment
import android.util.Log
import com.synaptic.ai.AppPreferences
import com.synaptic.ai.data.model.ChatMessage
import java.io.File
import java.util.ArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
    private const val SYNAPTIC_MODEL_PATH = "/storage/emulated/0/Documents/Berkas_lain/LLM_model/granite-4.0-1b-Q4_K_M.gguf"
    private const val IDLE_UNLOAD_TIMEOUT_MS = 120_000L // 2 menit

class LlmManager private constructor() {
    private var context: Context? = null
    private val jni: NativeBridge = LlamaBridge()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val idleScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private var idleUnloadTask: ScheduledFuture<*>? = null
    
    var isLoading: Boolean = false
        private set

    data class ModelInfo(val name: String, val useGpu: Boolean, val path: String, val role: String = "primary")
    var loadedModelInfo: ModelInfo? = null
        private set

    private val pendingLoadCallbacks = java.util.Collections.synchronizedList(mutableListOf<LoadCallback>())

    interface LoadCallback {
        fun onSuccess()
        fun onError(msg: String)
    }

    interface GenerateCallback {
        fun onResult(result: String)
        fun onToken(token: String)
        fun onComplete(fullResponse: String)
        fun onError(msg: String?)
    }

    private data class ModelProfile(
        val role: String,
        val path: String,
        val label: String,
        val defaultMaxTokens: Int
    )

    private data class LoadResult(
        val success: Boolean,
        val message: String = ""
    )

    private val activeModel = ModelProfile(
        role = "reasoning",
        path = SYNAPTIC_MODEL_PATH,
        label = "Granite 4.0 1B Q4_K_M",
        defaultMaxTokens = 512
    )

    fun init(ctx: Context) {
        this.context = ctx.applicationContext
    }

    fun onTrimMemory(level: Int) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            if (isLoaded() && !isLoading) {
                freeModel()
            }
        }
    }

    fun isLoaded(): Boolean = jni.isLoaded()
    fun clearCache() { jni.clearCache() }
    fun stopGeneration() { jni.stopGeneration() }
    fun freeModel() {
        executor.execute {
            freeModelInternal()
        }
    }

    private fun freeModelInternal() {
        try {

            if (jni.isLoaded()) {
                jni.freeModel()
            }

            loadedModelInfo = null
            Log.i("LlmManager", "Model dibebaskan dari RAM")
        } catch (e: Exception) {
            loadedModelInfo = null
            Log.e("LlmManager", "freeModel gagal", e)
        }
    }

    private fun findModelInCommonFolders(fileName: String): File? {
        val root = Environment.getExternalStorageDirectory().path
        val commonFolders = listOf(
            "$root/Documents/Berkas_lain/LLM_model",
            "$root/Documents/Berkas_lain/LLM model",
            "$root/Download",
            "$root/models"
        )
        for (path in commonFolders) {
            val file = File(path, fileName)
            if (file.exists() && file.canRead()) return file
        }
        return null
    }

    /**
     * Auto Model Manager: Menentukan kelayakan model berdasarkan spesifikasi hardware.
     */
    private object AutoModelManager {
        data class ModelConfig(
            val canRun: Boolean,
            val reason: String,
            val nCtx: Int,
            val nGpuLayers: Int
        )

        fun analyze(context: Context, jni: NativeBridge, fixedModelPath: String, userGpuPref: Boolean): ModelConfig {
            val meta = jni.getModelMetadata(fixedModelPath) ?: return ModelConfig(false, "Gagal membaca metadata model.", 256, 0)
            
            val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            actManager.getMemoryInfo(memInfo)
            
            val totalRamGb = memInfo.totalMem / 1e9
            val availRamGb = memInfo.availMem / 1e9
            val modelSizeGb = meta.totalSize / 1e9
            
            Log.i("AutoModelManager", "Probing Model: ${meta.description}, Size: ${"%.2f".format(modelSizeGb)}GB, Total RAM: ${"%.1f".format(totalRamGb)}GB")

            // Reserve 2.5GB untuk OS + Apps
            if (modelSizeGb > totalRamGb - 2.5) {
                return ModelConfig(false, "Model (${"%.1f".format(modelSizeGb)}GB) terlalu besar untuk RAM HP Anda.", 256, 0)
            }

            var recommendedCtx = 1024
            var gpuLayers = 0

            when {
                modelSizeGb > 2.5 -> { // Model berat (misal 4B)
                    recommendedCtx = if (availRamGb > 1.2) 512 else 256
                    gpuLayers = if (userGpuPref) 2 else 0
                }
                modelSizeGb > 1.0 -> { // Model sedang (misal 1.7B)
                    recommendedCtx = if (availRamGb > 1.8) 1024 else 512
                    gpuLayers = if (userGpuPref) 4 else 0
                }
                else -> { // Model ringan (misal 0.6B)
                    recommendedCtx = if (availRamGb > 2.2) 2048 else 1024
                    gpuLayers = if (userGpuPref) 8 else 0
                }
            }
            
            return ModelConfig(true, "OK", recommendedCtx, gpuLayers)
        }
    }

    private fun resolveActiveProfile(ctx: Context): ModelProfile {
        val rawPath = AppPreferences(ctx).modelPath.trim()
        val targetPath = if (rawPath.isNotEmpty()) rawPath else SYNAPTIC_MODEL_PATH
        val label = if (targetPath == SYNAPTIC_MODEL_PATH) {
            activeModel.label
        } else {
            java.io.File(targetPath).nameWithoutExtension.ifBlank { "Custom Model" }
        }
        return activeModel.copy(path = targetPath, label = label)
    }
    fun loadModel(cb: LoadCallback) {
        Log.i("LlmManager", "Preloading model: ${activeModel.path}")
        val ctx = context ?: run { cb.onError("LlmManager belum diinisialisasi"); return }
        val profile = resolveActiveProfile(ctx)
        val targetPath = profile.path
        val useGpu = AppPreferences(ctx).useGpuBackend

        if (isLoaded() && loadedModelInfo?.path == targetPath && loadedModelInfo?.useGpu == useGpu) {
            cb.onSuccess()
            return
        }

        synchronized(this) {
            pendingLoadCallbacks.add(cb)
            if (isLoading) return
            isLoading = true
            loadedModelInfo = null
        }

        executor.execute {
            try {
                val result = loadProfileInternal(ctx, profile, useGpu)
                if (result.success) {
                    notifyLoadSuccess()
                } else {
                    notifyLoadError(result.message)
                }
            } catch (e: Exception) {
                notifyLoadError("ERROR: ${e.message}")
            } finally {
                synchronized(this) { isLoading = false }
            }
        }
    }

    private fun loadProfileInternal(ctx: Context, profile: ModelProfile, useGpu: Boolean): LoadResult {
        val requestedFile = File(profile.path)
        val modelFile = if (requestedFile.exists() && requestedFile.canRead()) {
            requestedFile
        } else {
            findModelInCommonFolders(requestedFile.name)
                ?: run {
                val isManager = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true
                val msg = if (!isManager) {
                    "AKSES DITOLAK: Aktifkan 'All Files Access' di Settings."
                } else {
                    "MODEL TIDAK DITEMUKAN: ${requestedFile.name}"
                }
                return LoadResult(false, msg)
            }
        }

        if (isLoaded() && loadedModelInfo?.path == modelFile.absolutePath && loadedModelInfo?.useGpu == useGpu) {
            return LoadResult(true)
        }
        freeModelInternal()

        val config = AutoModelManager.analyze(ctx, jni, modelFile.absolutePath, useGpu)
        if (!config.canRun) {
            return LoadResult(false, config.reason)
        }

        Log.i("LlmManager", "Loading ${profile.label}: ctx=${config.nCtx}, gpu=${config.nGpuLayers}")

        val runtimeGpuLayers = if (AppPreferences(ctx).useGpuBackend) 24 else 0
        val runtimeContext = 4096
        var success = jni.loadModel(modelFile.absolutePath, runtimeGpuLayers, runtimeContext)

        if (!success && config.nGpuLayers > 0) {
            Log.w("LlmManager", "GPU load failed for ${profile.label}, falling back to CPU.")
            success = jni.loadModel(modelFile.absolutePath, 0, config.nCtx)
            if (success) AppPreferences(ctx).useGpuBackend = false
        }

        return if (success) {
            loadedModelInfo = ModelInfo(
                name = modelFile.name,
                useGpu = AppPreferences(ctx).useGpuBackend,
                path = modelFile.absolutePath,
                role = profile.role
            )
            LoadResult(true)
        } else {
            LoadResult(false, "ENGINE GAGAL: Hardware HP Anda tidak sanggup memuat ${profile.label}.")
        }
    }

        private fun scheduleIdleUnload() {
        synchronized(this) {
            idleUnloadTask?.cancel(false)
            idleUnloadTask = idleScheduler.schedule({
                Log.i("LlmManager", "Idle timeout reached, unloading model")
                freeModel()
            }, IDLE_UNLOAD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun cancelIdleUnload() {
        synchronized(this) {
            idleUnloadTask?.cancel(false)
            idleUnloadTask = null
        }
    }
private fun notifyLoadSuccess() {
        val callbacks: List<LoadCallback>
        synchronized(this) { callbacks = pendingLoadCallbacks.toList(); pendingLoadCallbacks.clear() }
        callbacks.forEach { it.onSuccess() }
        scheduleIdleUnload()
    }

    private fun notifyLoadError(msg: String) {
        val callbacks: List<LoadCallback>
        synchronized(this) { callbacks = pendingLoadCallbacks.toList(); pendingLoadCallbacks.clear() }
        callbacks.forEach { it.onError(msg) }
    }

    fun generate(userMessage: String, history: List<ChatMessage>?, memories: String? = null, cb: GenerateCallback) {
        cancelIdleUnload()
        val ctx = context ?: run { cb.onError("LlmManager belum diinisialisasi"); return }
        val profile = resolveActiveProfile(ctx)
        executor.execute {
            try {
                val useGpu = AppPreferences(ctx).useGpuBackend
                val loadResult = loadProfileInternal(ctx, profile, useGpu)
                if (!loadResult.success) {
                    cb.onError(loadResult.message)
                    return@execute
                }
                val prompt = buildPrompt(userMessage, history, memories)
                val grammar = SystemPromptBuilder.getToolGrammar()
                val responseBuffer = StringBuilder()
                
                jni.generateStream(prompt, grammar, profile.defaultMaxTokens, object : LlamaJNI.StreamCallback {
                    override fun onToken(token: String) {
                        responseBuffer.append(token)
                        cb.onToken(token)
                    }
                    override fun onComplete() { 
                        val fullResponse = responseBuffer.toString()
                        cb.onComplete(fullResponse)
                    scheduleIdleUnload()
                    }
                    override fun onError(message: String) {
                        executor.execute {

                            freeModelInternal()

                        }
                        loadedModelInfo = null
                        if (message.contains("vk", ignoreCase = true) || message.contains("Device", ignoreCase = true) || message.contains("pipeline", ignoreCase = true)) {
                            context?.let { AppPreferences(it).useGpuBackend = false }
                            cb.onError("GPU LIMIT: Beralih ke CPU (Stabil)...")
                        } else {
                            cb.onError("Generate Native Error: " + message)
                        }
                    }
                })
            } catch (e: Exception) { 
                cb.onError("Generate Error: ${e.message}") 
            }
        }
    }


    private fun buildPrompt(userMessage: String, history: List<ChatMessage>?, memories: String?): String {
        return buildString {
            append("<|start_of_role|>system<|end_of_role|>${SystemPromptBuilder.buildSystemPrompt(memories)}<|end_of_text|>\n")
            // Gunakan riwayat minimal untuk hemat RAM
            val trimmedHistory = (history ?: emptyList()).takeLast(2)
            trimmedHistory.forEach { msg ->
                val role = when(msg.role) { "user"->"user"; "assistant"->"assistant"; "tool_result"->"system"; "tool_call"->"assistant"; else->"user" }
                append("<|start_of_role|>$role<|end_of_role|>${msg.content.take(300)}<|end_of_text|>\n")
            }
            if (userMessage.isNotEmpty()) append("<|start_of_role|>user<|end_of_role|>$userMessage<|end_of_text|>\n")
            append("<|start_of_role|>assistant<|end_of_role|>")
        }
    }

    companion object {
        @Volatile private var instance: LlmManager? = null
        fun getInstance(): LlmManager = instance ?: synchronized(this) { instance ?: LlmManager().also { instance = it } }
    }
}







