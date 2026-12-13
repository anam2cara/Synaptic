package com.synaptic.ai.tools

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object ProcessMonitorCollector {

    data class CollectionResult(
        val output: String,
        val isSuccess: Boolean
    )

    internal data class ProcessRecord(
        val pid: Int,
        val uid: Int,
        val name: String,
        val cpuPercentOneCore: Double?,
        val rssKiB: Long?,
        val nice: Int?,
        val state: String,
        val ppid: Int?,
        val threads: Int?,
        val packages: List<String>,
        val startTimeTicks: Long? = null,
        val oomScoreAdj: Int? = null,
        val priority: Int? = null,
        val cpuDeltaTicks: Long? = null
    )

    fun collect(): CollectionResult {
        if (!ShizukuHelper.isShizukuAvailable()) {
            return failure("Layanan Shizuku tidak aktif.")
        }

        if (!ShizukuHelper.hasPermission()) {
            return failure("Izin Shizuku belum diberikan.")
        }

        val startedAtEpochMs = System.currentTimeMillis()

        val shell = ShellExecutor.runWithResult(
            command = buildShellScript(),
            requireShizuku = true,
            timeoutMsOverride = 25_000L
        )

        val endedAtEpochMs = System.currentTimeMillis()

        if (!shell.isSuccess) {
            return failure(
                if (shell.isTimeout) {
                    "Pengambilan data proses melewati batas waktu."
                } else {
                    "Gagal mengambil data melalui Shizuku: ${shell.output}"
                }
            )
        }

        return try {
            val records = parseRecords(shell.output)
            val meta = taggedFields(shell.output, "META")
            val ram = taggedFields(shell.output, "RAM")
            val gpu = taggedFields(shell.output, "GPU")

            val startedUptime = meta.getOrNull(0)?.toLongOrNull()
            val endedUptime = meta.getOrNull(1)?.toLongOrNull()
            val clkTck = meta.getOrNull(2)?.toLongOrNull()
            val coreCount = meta.getOrNull(3)?.toIntOrNull()
            val listedCount = meta.getOrNull(4)?.toIntOrNull() ?: records.size

            val actualInterval = if (
                startedUptime != null &&
                endedUptime != null &&
                endedUptime >= startedUptime
            ) endedUptime - startedUptime else null

            val cpuAvailable = records.count { it.cpuPercentOneCore != null }
            val rssAvailable = records.count { it.rssKiB != null }
            val rssUnavailable = records.size - rssAvailable

            val processArray = JSONArray()

            records.forEach { process ->
                val cpu = JSONObject()
                    .put("scope", "process")
                    .put("percentOneCore", process.cpuPercentOneCore ?: JSONObject.NULL)
                    .put(
                        "percentDeviceCapacity",
                        if (process.cpuPercentOneCore != null && coreCount != null && coreCount > 0)
                            process.cpuPercentOneCore / coreCount
                        else JSONObject.NULL
                    )
                    .put("deltaTicks", process.cpuDeltaTicks ?: JSONObject.NULL)
                    .put("status", if (process.cpuPercentOneCore != null) "available" else "unavailable")

                val memory = JSONObject()
                    .put("scope", "process_rss")
                    .put("rssKiB", process.rssKiB ?: JSONObject.NULL)
                    .put(
                        "rssMiB",
                        process.rssKiB?.div(1024.0) ?: JSONObject.NULL
                    )
                    .put("status", if (process.rssKiB != null) "available" else "unavailable")

                val identity = JSONObject()
                    .put("startTimeTicks", process.startTimeTicks ?: JSONObject.NULL)

                processArray.put(
                    JSONObject()
                        .put("pid", process.pid)
                        .put("uid", process.uid)
                        .put("name", process.name)
                        .put("packageNames", JSONArray(process.packages))
                        .put(
                            "packageMapping",
                            if (process.packages.isEmpty()) "unresolved" else "mapped"
                        )
                        .put("identity", identity)
                        .put("parentPid", process.ppid ?: JSONObject.NULL)
                        .put("state", process.state)
                        .put("nice", process.nice ?: JSONObject.NULL)
                        .put("priority", process.priority ?: JSONObject.NULL)
                        .put("threadCount", process.threads ?: JSONObject.NULL)
                        .put(
                            "oom",
                            JSONObject()
                                .put("scoreAdj", process.oomScoreAdj ?: JSONObject.NULL)
                                .put(
                                    "status",
                                    if (process.oomScoreAdj != null) "available" else "unavailable"
                                )
                        )
                        .put("cpu", cpu)
                        .put("memory", memory)
                )
            }

            val ramTotal = ram.getOrNull(0)?.toLongOrNull()
            val ramAvailable = ram.getOrNull(1)?.toLongOrNull()
            val ramUsedPercent =
                if (ramTotal != null && ramTotal > 0L && ramAvailable != null) {
                    ((ramTotal - ramAvailable).coerceAtLeast(0L).toDouble() /
                        ramTotal.toDouble()) * 100.0
                } else null

            val gpuBusy = gpu.getOrNull(0)?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 }
            val gpuFrequency = gpu.getOrNull(1)?.toLongOrNull()
                ?.takeIf { it >= 0L }

            val output = JSONObject()
                .put("schemaVersion", "1.0")
                .put("collector", "ProcessMonitorCollector")
                .put(
                    "access",
                    JSONObject()
                        .put("method", "shizuku")
                        .put("available", true)
                        .put("permissionGranted", true)
                    )
                .put(
                    "sampling",
                    JSONObject()
                        .put("startedAtEpochMs", startedAtEpochMs)
                        .put("endedAtEpochMs", endedAtEpochMs)
                        .put("startedAtUptimeMs", startedUptime ?: JSONObject.NULL)
                        .put("endedAtUptimeMs", endedUptime ?: JSONObject.NULL)
                        .put("requestedIntervalMs", 1000)
                        .put("actualIntervalMs", actualInterval ?: JSONObject.NULL)
                        .put("clkTck", clkTck ?: JSONObject.NULL)
                        .put("coreCount", coreCount ?: JSONObject.NULL)
                )
                .put(
                    "processSummary",
                    JSONObject()
                        .put("total", listedCount)
                        .put("returned", records.size)
                        .put("cpuAvailable", cpuAvailable)
                        .put("cpuUnavailable", records.size - cpuAvailable)
                        .put("rssAvailable", rssAvailable)
                        .put("rssUnavailable", rssUnavailable)
                )
                .put("processes", processArray)
                .put(
                    "deviceResources",
                    JSONObject()
                        .put(
                            "ram",
                            JSONObject()
                                .put("scope", "device_global")
                                .put("totalKiB", ramTotal ?: JSONObject.NULL)
                                .put("availableKiB", ramAvailable ?: JSONObject.NULL)
                                .put("usedPercent", ramUsedPercent ?: JSONObject.NULL)
                                .put(
                                    "status",
                                    if (ramTotal != null && ramAvailable != null)
                                        "available" else "unavailable"
                                )
                        )
                        .put(
                            "gpu",
                            JSONObject()
                                .put("scope", "device_global")
                                .put("busyPercent", gpuBusy ?: JSONObject.NULL)
                                .put("frequencyHz", gpuFrequency ?: JSONObject.NULL)
                                .put(
                                    "busySource",
                                    "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage"
                                )
                                .put(
                                    "frequencySource",
                                    "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq"
                                )
                                .put(
                                    "status",
                                    if (gpuBusy != null || gpuFrequency != null)
                                        "partially_available"
                                    else "unavailable"
                                )
                        )
                )
                .put(
                    "limitations",
                    JSONArray()
                        .put("CPU adalah delta utime dan stime per PID selama interval aktual.")
                        .put("CPU satu-core dapat melebihi 100 persen.")
                        .put("PID yang muncul setelah sampel awal tidak memiliki delta CPU.")
                        .put("Identitas proses menggunakan kombinasi PID dan startTimeTicks.")
                        .put("RSS berasal dari VmRSS, bukan PSS atau Swap PSS.")
                        .put("UID dapat dipetakan ke beberapa package pada shared UID.")
                        .put("UID terisolasi dapat tidak memiliki pemetaan package.")
                        .put("RAM dan GPU adalah metrik global perangkat, bukan metrik per proses.")
                        .put("RSS yang tidak tersedia dapat terjadi pada kernel thread atau proses tanpa VmRSS.")
                        .put("oom_score_adj bukan indikator foreground yang definitif.")
                )
                .put("timestampEpochMs", endedAtEpochMs)

            CollectionResult(output.toString(2), true)
        } catch (e: Exception) {
            failure("Gagal memproses data proses: ${e.javaClass.simpleName}: ${e.message.orEmpty()}")
        }
    }

    internal fun parseRecords(raw: String): List<ProcessRecord> {
        val result = mutableListOf<ProcessRecord>()

        raw.lineSequence().forEach { line ->
            if (!line.startsWith("PROC|")) return@forEach

            val fields = line.split("|", limit = 15)
            if (fields.size != 11 && fields.size != 15) return@forEach

            val pid = fields[1].toIntOrNull() ?: return@forEach
            val uid = fields[2].toIntOrNull() ?: return@forEach
            val name = fields[3].takeIf { it.isNotBlank() } ?: return@forEach

            val cpu = fields[4].toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 }

            val rss = fields[5].toLongOrNull()
                ?.takeIf { it >= 0L }

            val packages = fields[10]
                .split(",")
                .map { it.trim() }
                .filter {
                    it.matches(Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$"))
                }
                .distinct()

            result.add(
                ProcessRecord(
                    pid = pid,
                    uid = uid,
                    name = name,
                    cpuPercentOneCore = cpu,
                    rssKiB = rss,
                    nice = fields[6].toIntOrNull(),
                    state = fields[7].ifBlank { "?" },
                    ppid = fields[8].toIntOrNull(),
                    threads = fields[9].toIntOrNull(),
                    packages = packages,
                    startTimeTicks = fields.getOrNull(11)?.toLongOrNull(),
                    oomScoreAdj = fields.getOrNull(12)?.toIntOrNull(),
                    priority = fields.getOrNull(13)?.toIntOrNull(),
                    cpuDeltaTicks = fields.getOrNull(14)?.toLongOrNull()
                )
            )
        }

        return result
    }

    private fun taggedFields(raw: String, tag: String): List<String> {
        val prefix = "$tag|"
        val line = raw.lineSequence().firstOrNull { it.startsWith(prefix) }
            ?: return emptyList()
        return line.split("|").drop(1)
    }

    private fun buildShellScript(): String {
        return """
            set +e

            awk '
            function read_stat(pid, path,line,n,a) {
                path = "/proc/" pid "/stat"
                if ((getline line < path) <= 0) {
                    close(path)
                    return ""
                }
                close(path)
                sub(/^.*\) /, "", line)
                n = split(line, a, /[[:space:]]+/)
                if (n < 20) return ""
                return a[20] "|" (a[12] + a[13]) "|" a[1] "|" a[2] "|" a[16] "|" a[17] "|" a[18]
            }

            function uptime_ms(line,a) {
                if ((getline line < "/proc/uptime") <= 0) {
                    close("/proc/uptime")
                    return 0
                }
                close("/proc/uptime")
                split(line, a, /[[:space:]]+/)
                return int(a[1] * 1000 + 0.5)
            }

            BEGIN {
                "getconf CLK_TCK 2>/dev/null" | getline hz
                close("getconf CLK_TCK 2>/dev/null")
                if (hz !~ /^[0-9]+$/ || hz <= 0) hz = 100

                cpuFile = "/proc/cpuinfo"
                while ((getline line < cpuFile) > 0) {
                    if (line ~ /^processor[[:space:]]*:/) cores++
                }
                close(cpuFile)
                if (cores < 1) cores = 1

                startUp = uptime_ms()

                packageCmd = "pm list packages -U 2>/dev/null"
                while ((packageCmd | getline line) > 0) {
                    n = split(line, p, /[[:space:]]+/)
                    pkg = p[1]
                    uid = p[n]
                    sub(/^package:/, "", pkg)
                    sub(/^uid:/, "", uid)
                    if (pkg != "" && uid ~ /^[0-9]+$/) {
                        if (packageByUid[uid] != "") packageByUid[uid] = packageByUid[uid] "," pkg
                        else packageByUid[uid] = pkg
                    }
                }
                close(packageCmd)

                psCmd = "ps -A -o PID,UID,NAME 2>/dev/null"
                psLine = 0
                while ((psCmd | getline line) > 0) {
                    psLine++
                    if (psLine == 1) continue
                    sub(/^[[:space:]]+/, "", line)
                    n = split(line, p, /[[:space:]]+/)
                    pid = p[1]
                    if (pid !~ /^[0-9]+$/) continue

                    stat = read_stat(pid)
                    if (stat == "") continue
                    split(stat, s, "|")
                    beforeKey = pid SUBSEP s[1]
                    beforeTicks[beforeKey] = s[2]
                }
                close(psCmd)

                system("sleep 1")
                endUp = uptime_ms()
                sampleMs = endUp - startUp
                if (sampleMs < 1) sampleMs = 1

                psCmd = "ps -A -o PID,UID,NAME 2>/dev/null"
                psLine = 0
                while ((psCmd | getline line) > 0) {
                    psLine++
                    if (psLine == 1) continue
                    sub(/^[[:space:]]+/, "", line)
                    n = split(line, p, /[[:space:]]+/)

                    pid = p[1]
                    psUid = p[2]
                    psName = p[3]
                    if (pid !~ /^[0-9]+$/) continue

                    proc = "/proc/" pid
                    stat = read_stat(pid)
                    if (stat == "") continue
                    split(stat, s, "|")

                    startTicks = s[1]
                    currentTicks = s[2]
                    state = s[3]
                    ppid = s[4]
                    priority = s[5]
                    nice = s[6]
                    threads = s[7]

                    uid = psUid
                    rss = "-1"
                    statusPath = proc "/status"

                    while ((getline line < statusPath) > 0) {
                        if (line ~ /^Uid:/) {
                            split(line, v, /[[:space:]]+/)
                            if (v[2] ~ /^[0-9]+$/) uid = v[2]
                        } else if (line ~ /^VmRSS:/) {
                            split(line, v, /[[:space:]]+/)
                            if (v[2] ~ /^[0-9]+$/) rss = v[2]
                        }
                    }
                    close(statusPath)

                    if (uid !~ /^[0-9]+$/) continue

                    namePath = proc "/comm"
                    name = ""
                    if ((getline name < namePath) > 0) {
                        gsub(/[|]/, " ", name)
                    }
                    close(namePath)
                    if (name == "") name = psName
                    if (name == "") name = "unknown"

                    oom = "-1"
                    oomPath = proc "/oom_score_adj"
                    if ((getline value < oomPath) > 0) {
                        if (value ~ /^-?[0-9]+$/) oom = value
                    }
                    close(oomPath)

                    oldKey = pid SUBSEP startTicks
                    cpu = "-1"
                    delta = "-1"

                    if (oldKey in beforeTicks) {
                        delta = currentTicks - beforeTicks[oldKey]
                        if (delta >= 0) {
                            cpu = sprintf("%.2f", delta * 100000 / (hz * sampleMs))
                        } else {
                            delta = "-1"
                        }
                    }

                    packages = packageByUid[uid]
                    if (packages == "") packages = ""

                    gsub(/[|]/, " ", name)
                    gsub(/[\r\n]/, " ", name)

                    total++
                    if (cpu != "-1") cpuCount++
                    if (rss != "-1") rssCount++

                    printf "PROC|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s\n", \
                        pid, uid, name, cpu, rss, nice, state, ppid, threads, \
                        packages, startTicks, oom, priority, delta
                }
                close(psCmd)

                ramTotal = "-1"
                ramAvailable = "-1"
                memFile = "/proc/meminfo"
                while ((getline line < memFile) > 0) {
                    if (line ~ /^MemTotal:/) {
                        split(line, v, /[[:space:]]+/)
                        ramTotal = v[2]
                    } else if (line ~ /^MemAvailable:/) {
                        split(line, v, /[[:space:]]+/)
                        ramAvailable = v[2]
                    }
                }
                close(memFile)

                gpuBusy = "-1"
                gpuFreq = "-1"

                gpuPath = "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage"
                if ((getline value < gpuPath) > 0) {
                    gsub(/[ %]/, "", value)
                    if (value ~ /^[0-9.]+$/) gpuBusy = value
                }
                close(gpuPath)

                gpuPath = "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq"
                if ((getline value < gpuPath) > 0) {
                    gsub(/[[:space:]]/, "", value)
                    if (value ~ /^[0-9]+$/) gpuFreq = value
                }
                close(gpuPath)

                printf "META|%s|%s|%s|%s|%s|%s|%s|%s\n", \
                    startUp, endUp, hz, cores, total, cpuCount, rssCount, total-rssCount

                printf "RAM|%s|%s\n", ramTotal, ramAvailable
                printf "GPU|%s|%s\n", gpuBusy, gpuFreq
            }
            '
        """.trimIndent()
    }

    private fun failure(message: String) = CollectionResult(
        JSONObject()
            .put("schemaVersion", "1.0")
            .put("collector", "ProcessMonitorCollector")
            .put("error", message)
            .toString(2),
        false
    )
}
