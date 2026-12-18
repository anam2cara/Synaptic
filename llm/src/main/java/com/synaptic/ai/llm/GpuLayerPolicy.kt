package com.synaptic.ai.llm

/** Resolves explicit per-model GPU layer settings without silently exceeding model metadata. */
object GpuLayerPolicy {
    const val AUTOMATIC = -1

    fun resolve(
        useVulkan: Boolean,
        configuredLayers: Int,
        recommendedLayers: Int,
        modelLayerCount: Int
    ): Int {
        if (!useVulkan || modelLayerCount <= 0) return 0
        val requested = if (configuredLayers < 0) recommendedLayers else configuredLayers
        return requested.coerceIn(0, modelLayerCount)
    }
}
