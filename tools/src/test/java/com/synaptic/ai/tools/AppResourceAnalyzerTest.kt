package com.synaptic.ai.tools

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AppResourceAnalyzerTest {

    private val realSnapshot = """
    {
      "packageName": "com.google.ai.edge.gallery",
      "uid": 10663,
      "sharedUid": false,
      "packagesWithSameUid": ["com.google.ai.edge.gallery"],
      "processes": {
        "count": 1,
        "pids": ["8347"]
      },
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
        "pssKiB": 741253,
        "pssMiB": 723.8798828125,
        "rssKiB": 837848,
        "rssMiB": 818.2109375,
        "swapPssKiB": 4521,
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
        "frequencyHz": 1010000000,
        "frequencyMHz": 1010
      },
      "limitations": [],
      "timestampEpochMs": 1795828291865
    }
    """.trimIndent()

    @Test
    fun realSnapshot_isClassifiedCorrectly() {
        val result = AppResourceAnalyzer.analyze(realSnapshot)

        assertTrue("Analyzer harus berhasil", result.isSuccess)

        val output = JSONObject(result.output)
        val classes = output.getJSONObject("classifications")

        assertEquals(
            "com.google.ai.edge.gallery",
            output.getString("packageName")
        )

        assertEquals("running", output.getString("processState"))

        assertEquals("high", classes.getJSONObject("cpu").getString("level"))
        assertEquals(93.4, classes.getJSONObject("cpu").getDouble("value"), 0.01)

        assertEquals("moderate", classes.getJSONObject("pss").getString("level"))
        assertEquals(723.88, classes.getJSONObject("pss").getDouble("value"), 0.1)

        assertEquals(818.21, classes.getJSONObject("rss").getDouble("value"), 0.1)

        assertEquals("low", classes.getJSONObject("swapPss").getString("level"))
        assertEquals("moderate", classes.getJSONObject("deviceRam").getString("level"))
        assertEquals("high", classes.getJSONObject("gpuGlobal").getString("level"))

        assertEquals(
            "device_global",
            classes.getJSONObject("gpuGlobal").getString("scope")
        )

        val recommendations = output.getJSONArray("recommendations")
        assertTrue("Rekomendasi tidak boleh kosong", recommendations.length() > 0)
    }

    @Test
    fun missingPackageName_returnsFailure() {
        val result = AppResourceAnalyzer.analyze("""{"processes":{"count":1}}""")

        assertFalse(result.isSuccess)

        val output = JSONObject(result.output)
        assertTrue(output.has("error"))
    }

    @Test
    fun zeroProcesses_doesNotInventAppCpuOrMemory() {
        val snapshot = """
        {
          "packageName": "com.example.test",
          "processes": {"count": 0},
          "cpu": {"sampledPidCount": 0},
          "memory": {},
          "deviceRam": {"usedPercent": 50},
          "gpuGlobal": {"busyPercent": 10}
        }
        """.trimIndent()

        val result = AppResourceAnalyzer.analyze(snapshot)

        assertTrue(result.isSuccess)

        val output = JSONObject(result.output)
        val classes = output.getJSONObject("classifications")

        assertEquals("not_running", output.getString("processState"))
        assertEquals("unavailable", classes.getJSONObject("cpu").getString("level"))
        assertEquals("unavailable", classes.getJSONObject("pss").getString("level"))
    }
}
