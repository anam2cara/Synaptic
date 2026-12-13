package com.synaptic.ai.tools

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProcessMonitorCollectorTest {

    @Test
    fun parseRecords_readsProcessFields() {
        val raw = "PROC|1234|10123|com.example.app|25.50|204800|-2|S|1|12|com.example.app"

        val records = ProcessMonitorCollector.parseRecords(raw)

        assertEquals(1, records.size)
        val process = records.first()

        assertEquals(1234, process.pid)
        assertEquals(10123, process.uid)
        assertEquals("com.example.app", process.name)
        assertEquals(25.50, process.cpuPercentOneCore!!, 0.001)
        assertEquals(204800L, process.rssKiB)
        assertEquals(-2, process.nice)
        assertEquals("S", process.state)
        assertEquals(1, process.ppid)
        assertEquals(12, process.threads)
        assertEquals(listOf("com.example.app"), process.packages)
    }

    @Test
    fun parseRecords_supportsSharedUidPackages() {
        val raw = "PROC|200|10050|shared.proc|0.0|1024|0|R|1|3|com.example.one,com.example.two"

        val process = ProcessMonitorCollector.parseRecords(raw).single()

        assertEquals(
            listOf("com.example.one", "com.example.two"),
            process.packages
        )
    }

    @Test
    fun parseRecords_keepsUnavailableCpuAndRssNull() {
        val raw = "PROC|300|1000|system_server|-1|-1|0|S|1|20|"

        val process = ProcessMonitorCollector.parseRecords(raw).single()

        assertNull(process.cpuPercentOneCore)
        assertNull(process.rssKiB)
        assertTrue(process.packages.isEmpty())
    }

    @Test
    fun parseRecords_ignoresMalformedRows() {
        val raw = """
            header
            PROC|bad|1000|bad|1|2|0|S|1|1|
            PROC|400|1000|valid|10|4096|0|R|1|2|com.example.valid
        """.trimIndent()

        val records = ProcessMonitorCollector.parseRecords(raw)

        assertEquals(1, records.size)
        assertEquals(400, records.single().pid)
    }

    @Test
    fun outputSchema_keepsPerProcessMetricsSeparate() {
        val process = ProcessMonitorCollector.parseRecords(
            "PROC|500|10001|com.example|10.0|8192|1|S|2|4|com.example"
        ).single()

        val json = JSONObject()
            .put("pid", process.pid)
            .put("uid", process.uid)
            .put("cpuPercentOneCore", process.cpuPercentOneCore)
            .put("rssKiB", process.rssKiB)
            .put("nice", process.nice)
            .put("state", process.state)
            .put("ppid", process.ppid)
            .put("threads", process.threads)

        assertEquals(500, json.getInt("pid"))
        assertEquals(10001, json.getInt("uid"))
        assertEquals(10.0, json.getDouble("cpuPercentOneCore"), 0.001)
        assertEquals(8192, json.getLong("rssKiB"))
        assertEquals(1, json.getInt("nice"))
        assertEquals("S", json.getString("state"))
        assertEquals(2, json.getInt("ppid"))
        assertEquals(4, json.getInt("threads"))
    }
}
