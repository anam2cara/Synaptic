package com.synaptic.ai.llm

/** JNI bridge ke llama.cpp native library */
class LlamaJNI {

    interface StreamCallback {
        fun onToken(token: String)
        fun onComplete(stopReason: String, promptTokens: Int, generatedTokens: Int, durationMs: Long)
        fun onError(message: String)
    }

    companion object {
        init {
            System.loadLibrary("llamajni")
        }

        @JvmStatic
        fun addBreadcrumb(event: String, metadata: String?) {
            // Dipertahankan sebagai API kompatibilitas.
            // Diagnostic subsystem sudah dihapus.
        }
    }

    data class ModelMetadata(
        val totalSize: Long,
        val nParams: Long,
        val description: String,
        val nLayer: Int,
        val nCtxTrain: Int
    )

    external fun getModelMetadata(modelPath: String): ModelMetadata?
    external fun loadModel(modelPath: String, nGpuLayers: Int, nCtx: Int): Boolean
    external fun applyChatTemplate(roles: Array<String>, contents: Array<String>): String?
    external fun generateStream(prompt: String, grammar: String?, maxTokens: Int, generationId: Long, callback: StreamCallback)
    external fun freeModel()
    external fun isLoaded(): Boolean
    external fun clearCache()
    external fun beginGeneration(): Long
    external fun stopGeneration()
}

