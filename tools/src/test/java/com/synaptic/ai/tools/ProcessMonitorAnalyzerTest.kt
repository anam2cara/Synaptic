package com.synaptic.ai.tools

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessMonitorAnalyzerTest {
    @Test
    fun ranksProcessesByCpuAndDoesNotAssignGlobalGpuToAProcess() {
        val snapshot = """
            {
              "processSummary":{"total":2,"cpuAvailable":2},
              "processes":[
                {"pid":101,"name":"low","packageNames":["com.example.low"],"state":"S","cpu":{"percentOneCore":12.0},"memory":{"rssMiB":80.0}},
                {"pid":202,"name":"busy","packageNames":["com.example.busy"],"state":"R","cpu":{"percentOneCore":95.0},"memory":{"rssMiB":240.0}}
              ],
              "deviceResources":{
                "ram":{"usedPercent":88.0},
                "gpu":{"busyPercent":91.0}
              }
            }
        """.trimIndent()

        val result = JSONObject(ProcessMonitorAnalyzer.analyze(snapshot))
        assertEquals(202, result.getJSONArray("topCpuProcesses").getJSONObject(0).getInt("pid"))
        assertEquals(91.0, result.getDouble("deviceGpuBusyPercent"), 0.001)
        assertTrue(result.getJSONArray("recommendations").length() >= 2)
        assertTrue(result.getJSONArray("limitations").toString().contains("bukan atribusi per proses"))
    }

    @Test
    fun invalidSnapshotReturnsReadableError() {
        val result = JSONObject(ProcessMonitorAnalyzer.analyze("not-json"))
        assertTrue(result.has("error"))
    }
}
