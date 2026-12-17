package com.synaptic.ai.llm

interface NativeBridge {
    fun getModelMetadata(modelPath: String): LlamaJNI.ModelMetadata?
    fun loadModel(modelPath: String, nGpuLayers: Int, nCtx: Int): Boolean
    fun applyChatTemplate(roles: Array<String>, contents: Array<String>): String?
    fun generateStream(prompt: String, grammar: String?, maxTokens: Int, generationId: Long, callback: LlamaJNI.StreamCallback)
    fun freeModel()
    fun isLoaded(): Boolean
    fun clearCache()
    fun beginGeneration(): Long
    fun stopGeneration()
}
