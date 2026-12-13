package com.synaptic.ai.tools

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AppRecommendationEngineTest {

    private val realSnapshot = """
    {
      "packageName": "com.google.ai.edge.gallery",
      "processes": {"count": 1, "pids": ["8347"]},
      "cpu": {
        "scope": "package_uid",
        "sampleIntervalMs": 1060,
        "sampledPidCount": 1,
        "coreCount": 8,
        "processPercentOneCore": 93.4,
        "deviceCapacityPercent": 11.7
      },
      "memory": {
        "scope": "package_meminfo",
        "pssMiB": 723.8798828125,
        "rssMiB": 818.2109375,
        "swapPssMiB": 4.4150390625
      },
      "deviceRam": {
        "totalKiB": 7529432,
        "availableKiB": 1935724,
        "usedPercent": 74.2912347173067
      },
      "gpuGlobal": {
        "scope": "device_global",
        "busyPercent": 92,
        "frequencyMHz": 1010
      },
      "limitations": [],
      "timestampEpochMs": 1795828291865
    }
    """.trimIndent()

    @Test
    fun realSnapshot_generatesEvidenceBasedRecommendations() {
        val analysis = AppResourceAnalyzer.analyze(realSnapshot)
        assertTrue("Analyzer harus berhasil", analysis.isSuccess)

        val result = AppRecommendationEngine.generateRecommendations(
            analysis.output
        )

        assertTrue("Recommendation Engine harus berhasil", result.isSuccess)

        val output = JSONObject(result.output)
        val recommendations = output.getJSONArray("recommendations")

        assertEquals("com.google.ai.edge.gallery", output.getString("packageName"))
        assertEquals("AppResourceAnalyzer", output.getString("source"))
        assertEquals("advisory_only", output.getString("executionPolicy"))

        assertEquals(4, recommendations.length())

        assertEquals("cpu", recommendations.getJSONObject(0).getString("category"))
        assertEquals("high", recommendations.getJSONObject(0).getString("priority"))

        val categories = (0 until recommendations.length()).map {
            recommendations.getJSONObject(it).getString("category")
        }

        assertTrue(categories.contains("memory"))
        assertTrue(categories.contains("device_ram"))
        assertTrue(categories.contains("gpu_global"))
        assertFalse(categories.contains("swap"))
    }

    @Test
    fun globalGpuRecommendation_isNotAttributedToApplication() {
        val analysis = AppResourceAnalyzer.analyze(realSnapshot)
        val result = AppRecommendationEngine.generateRecommendations(analysis.output)

        val recommendations = JSONObject(result.output)
            .getJSONArray("recommendations")

        val gpu = (0 until recommendations.length())
            .map { recommendations.getJSONObject(it) }
            .first { it.getString("category") == "gpu_global" }

        assertEquals("device_global", gpu.getString("scope"))
        assertEquals("low", gpu.getString("confidence"))
        assertEquals("info", gpu.getString("priority"))
        assertEquals("not_executed", gpu.getString("executionStatus"))
    }

    @Test
    fun rssDoesNotGenerateIndependentRecommendation() {
        val analysis = AppResourceAnalyzer.analyze(realSnapshot)
        val result = AppRecommendationEngine.generateRecommendations(analysis.output)

        val recommendations = JSONObject(result.output)
            .getJSONArray("recommendations")

        val categories = (0 until recommendations.length()).map {
            recommendations.getJSONObject(it).getString("category")
        }

        assertFalse(categories.contains("rss"))
    }

    @Test
    fun missingClassifications_returnsFailure() {
        val result = AppRecommendationEngine.generateRecommendations(
            """{"packageName":"com.example.test"}"""
        )

        assertFalse(result.isSuccess)
        assertTrue(JSONObject(result.output).has("error"))
    }

    @Test
    fun lowMetrics_generateOnlyGeneralInformation() {
        val analyzerOutput = """
        {
          "packageName": "com.example.test",
          "classifications": {
            "cpu": {
              "level": "low",
              "value": 5.0,
              "unit": "%",
              "scope": "package_uid"
            },
            "pss": {
              "level": "low",
              "value": 100.0,
              "unit": "MiB",
              "scope": "package_meminfo"
            },
            "swapPss": {
              "level": "low",
              "value": 0.0,
              "unit": "MiB",
              "scope": "package_meminfo"
            },
            "deviceRam": {
              "level": "low",
              "value": 40.0,
              "unit": "%",
              "scope": "device_global"
            },
            "gpuGlobal": {
              "level": "low",
              "value": 10.0,
              "unit": "%",
              "scope": "device_global"
            }
          }
        }
        """.trimIndent()

        val result = AppRecommendationEngine.generateRecommendations(analyzerOutput)

        assertTrue(result.isSuccess)

        val recommendations = JSONObject(result.output)
            .getJSONArray("recommendations")

        assertEquals(1, recommendations.length())
        assertEquals(
            "general",
            recommendations.getJSONObject(0).getString("category")
        )
    }
}
