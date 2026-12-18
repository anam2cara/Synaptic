package com.synaptic.ai.llm

import org.junit.Assert.assertEquals
import org.junit.Test

class GpuLayerPolicyTest {
    @Test
    fun cpuBackendAlwaysUsesZeroLayers() {
        assertEquals(0, GpuLayerPolicy.resolve(false, 8, 4, 29))
    }

    @Test
    fun manualZeroDisablesGpuOffload() {
        assertEquals(0, GpuLayerPolicy.resolve(true, 0, 4, 29))
    }

    @Test
    fun manualValueIsApplied() {
        assertEquals(7, GpuLayerPolicy.resolve(true, 7, 4, 29))
    }

    @Test
    fun manualValueIsClampedToModelLayerCount() {
        assertEquals(29, GpuLayerPolicy.resolve(true, 40, 4, 29))
    }

    @Test
    fun automaticValueUsesRecommendationAndClampsIt() {
        assertEquals(4, GpuLayerPolicy.resolve(true, GpuLayerPolicy.AUTOMATIC, 4, 29))
        assertEquals(2, GpuLayerPolicy.resolve(true, GpuLayerPolicy.AUTOMATIC, 8, 2))
    }
}
