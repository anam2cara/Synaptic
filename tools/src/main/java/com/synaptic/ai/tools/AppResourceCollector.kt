package com.synaptic.ai.tools

import org.json.JSONArray
import org.json.JSONObject

object AppResourceCollector {

    data class CollectionResult(
        val output: String,
        val isSuccess: Boolean
    )

    private val packagePattern =
        Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun collect(packageNameInput: String): CollectionResult {
        val packageName = packageNameInput.trim()

        if (!packagePattern.matches(packageName)) {
            return CollectionResult(
                """{"error":"Nama package tidak valid."}""",
                false
            )
        }

        if (!ShizukuHelper.isShizukuAvailable()) {
            return CollectionResult(
                """{"error":"Layanan Shizuku tidak aktif."}""",
                false
            )
        }

        if (!ShizukuHelper.hasPermission()) {
            return CollectionResult(
                """{"error":"Izin Shizuku belum diberikan."}""",
                false
            )
        }

        val shell = ShellExecutor.runWithResult(
            command = buildShellScript(packageName),
            requireShizuku = true,
            timeoutMsOverride = 12_000L
        )

        val fields = parseFields(shell.output)

        fields["ERROR"]?.let {
            return CollectionResult(
                JSONObject()
                    .put("error", it)
                    .put("packageName", packageName)
                    .toString(2),
                false
            )
        }

        if (!shell.isSuccess) {
            return CollectionResult(
                JSONObject()
                    .put("error", "Gagal mengambil snapshot.")
                    .put(
                        "detail",
                        shell.output.ifBlank {
                            if (shell.isTimeout) {
                                "Pengambilan data melewati batas waktu."
                            } else {
                                "Eksekusi Shizuku gagal."
                            }
                        }
                    )
                    .toString(2),
                false
            )
        }

        val uid = fields["APP_UID"]?.toLongOrNull()
            ?: return CollectionResult(
                """{"error":"UID aplikasi tidak ditemukan."}""",
                false
            )

        val pids = fields["APP_PIDS"]
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.all { c -> c.isDigit() } }

        val uidPackages = fields["APP_UID_PACKAGES"]
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(packageName) }

        val cpuCount = fields["APP_CPU_PID_COUNT"]?.toIntOrNull() ?: 0
        val cpuOneCore = fields["APP_CPU_ONE_CORE_PERCENT"]?.toDoubleOrNull()
        val cpuDevice = fields["APP_CPU_DEVICE_PERCENT"]?.toDoubleOrNull()
        val cores = fields["CPU_CORE_COUNT"]?.toIntOrNull()

        val pss = fields["APP_PSS_KIB"]?.toLongOrNull() ?: -1L
        val rss = fields["APP_RSS_KIB"]?.toLongOrNull() ?: -1L
        val swap = fields["APP_SWAP_PSS_KIB"]?.toLongOrNull() ?: -1L

        val ramTotal = fields["RAM_TOTAL_KIB"]?.toLongOrNull() ?: -1L
        val ramAvailable = fields["RAM_AVAILABLE_KIB"]?.toLongOrNull() ?: -1L

        val gpuBusy = fields["GPU_BUSY_PERCENT"]
            ?.toDoubleOrNull()
            ?.takeIf { it >= 0.0 }

        val gpuHz = fields["GPU_FREQUENCY_HZ"]
            ?.toLongOrNull()
            ?.takeIf { it >= 0L }

        val ramUsed =
            if (ramTotal > 0L && ramAvailable >= 0L) {
                ((ramTotal - ramAvailable).coerceAtLeast(0L).toDouble() /
                    ramTotal.toDouble()) * 100.0
            } else {
                null
            }

        val output = JSONObject()
            .put("packageName", packageName)
            .put("uid", uid)
            .put("sharedUid", uidPackages.size > 1)
            .put(
                "packagesWithSameUid",
                JSONArray().apply {
                    uidPackages.forEach { put(it) }
                }
            )
            .put(
                "processes",
                JSONObject()
                    .put("count", pids.size)
                    .put(
                        "pids",
                        JSONArray().apply {
                            pids.forEach { put(it) }
                        }
                    )
            )
            .put(
                "cpu",
                JSONObject()
                    .put("scope", "package_uid")
                    .put(
                        "sampleIntervalMs",
                        fields["APP_SAMPLE_MS"]?.toLongOrNull() ?: JSONObject.NULL
                    )
                    .put("sampledPidCount", cpuCount)
                    .put("coreCount", cores ?: JSONObject.NULL)
                    .put(
                        "processPercentOneCore",
                        if (cpuCount > 0 && cpuOneCore != null && cpuOneCore >= 0)
                            cpuOneCore else JSONObject.NULL
                    )
                    .put(
                        "deviceCapacityPercent",
                        if (cpuCount > 0 && cpuDevice != null && cpuDevice >= 0)
                            cpuDevice else JSONObject.NULL
                    )
            )
            .put(
                "memory",
                JSONObject()
                    .put("scope", "package_meminfo")
                    .put("pssKiB", if (pss >= 0) pss else JSONObject.NULL)
                    .put("pssMiB", if (pss >= 0) pss / 1024.0 else JSONObject.NULL)
                    .put("rssKiB", if (rss >= 0) rss else JSONObject.NULL)
                    .put("rssMiB", if (rss >= 0) rss / 1024.0 else JSONObject.NULL)
                    .put("swapPssKiB", if (swap >= 0) swap else JSONObject.NULL)
                    .put("swapPssMiB", if (swap >= 0) swap / 1024.0 else JSONObject.NULL)
            )
            .put(
                "deviceRam",
                JSONObject()
                    .put("totalKiB", if (ramTotal >= 0) ramTotal else JSONObject.NULL)
                    .put(
                        "availableKiB",
                        if (ramAvailable >= 0) ramAvailable else JSONObject.NULL
                    )
                    .put("usedPercent", ramUsed ?: JSONObject.NULL)
            )
            .put(
                "gpuGlobal",
                JSONObject()
                    .put("scope", "device_global")
                    .put("busyPercent", gpuBusy ?: JSONObject.NULL)
                    .put("frequencyHz", gpuHz ?: JSONObject.NULL)
                    .put(
                        "frequencyMHz",
                        gpuHz?.div(1_000_000.0) ?: JSONObject.NULL
                    )
            )
            .put(
                "limitations",
                JSONArray()
                    .put("CPU menghitung delta utime dan stime seluruh PID dengan UID aplikasi yang sama.")
                    .put("CPU satu-core dapat melebihi 100%; deviceCapacityPercent dinormalisasi terhadap jumlah core.")
                    .put("PID baru yang muncul setelah sampel pertama tidak masuk delta CPU sampel tersebut.")
                    .put("Proses terisolasi dengan UID berbeda tidak otomatis masuk.")
                    .put("GPU Busy dan frekuensi adalah metrik global perangkat, bukan GPU per aplikasi.")
                    .put("PSS package dibaca dari dumpsys meminfo untuk package yang diminta.")
            )
            .put("timestampEpochMs", System.currentTimeMillis())

        return CollectionResult(output.toString(2), true)
    }

    private fun parseFields(output: String): Map<String, String> {
        val fields = linkedMapOf<String, String>()

        output.lineSequence().forEach { line ->
            val index = line.indexOf('=')

            if (index > 0) {
                fields[
                    line.substring(0, index).trim()
                ] = line.substring(index + 1).trim()
            }
        }

        return fields
    }

    private fun buildShellScript(packageName: String): String {
        return """
            PKG='§PACKAGE§'

            PACKAGE_LIST="§(pm list packages -U 2>/dev/null)"
            PACKAGE_LINE="§(printf '%s\n' "§PACKAGE_LIST" | grep -F "package:§PKG uid:" | head -n 1)"

            if [ -z "§PACKAGE_LINE" ]; then
                echo "ERROR=package_not_found"
                exit 2
            fi

            UID_VALUE="§(printf '%s\n' "§PACKAGE_LINE" | sed -n 's/.*uid:\([0-9][0-9]*\).*/\1/p')"

            if [ -z "§UID_VALUE" ]; then
                echo "ERROR=uid_not_found"
                exit 3
            fi

            UID_PACKAGES="§(printf '%s\n' "§PACKAGE_LIST" | awk -v wanted="uid:§UID_VALUE" '§2 == wanted { n=§1; sub(/^package:/, "", n); if (count++) printf ","; printf "%s", n }')"

            if [ -z "§UID_PACKAGES" ]; then
                UID_PACKAGES="§PKG"
            fi

            get_pids() {
                printf '%s\n' "§1" | awk -v uid="§UID_VALUE" '
                    function normalize(v, a) {
                        if (v ~ /^[0-9]+§/) return v + 0

                        if (v ~ /^u[0-9]+_a[0-9]+§/) {
                            split(v, a, "_a")
                            return substr(a[1], 2) * 100000 + 10000 + a[2]
                        }

                        return -1
                    }

                    NR > 1 && normalize(§2) == uid {
                        print §1
                    }
                '
            }

            read_stats() {
                for pid in §1; do
                    ticks="§(awk '{ sub(/^.*\) /, ""); printf "%.0f\n", (§12 + §13) }' "/proc/§pid/stat" 2>/dev/null)"

                    case "§ticks" in
                        ''|*[!0-9]*) continue ;;
                    esac

                    printf '%s:%s\n' "§pid" "§ticks"
                done
            }

            PS_BEFORE="§(ps -A -o PID,UID,NAME 2>/dev/null)"
            PIDS_BEFORE="§(get_pids "§PS_BEFORE")"
            STATS_BEFORE="§(read_stats "§PIDS_BEFORE")"

            CPU_HZ="§(getconf CLK_TCK 2>/dev/null)"
            case "§CPU_HZ" in
                ''|*[!0-9]*) CPU_HZ=100 ;;
            esac

            CPU_CORES="§(grep -c '^processor' /proc/cpuinfo 2>/dev/null)"
            case "§CPU_CORES" in
                ''|*[!0-9]*|0) CPU_CORES=1 ;;
            esac

            START_MS="§(awk '{printf "%.0f", §1 * 1000}' /proc/uptime 2>/dev/null)"
            sleep 1
            END_MS="§(awk '{printf "%.0f", §1 * 1000}' /proc/uptime 2>/dev/null)"
            SAMPLE_MS="§((END_MS - START_MS))"

            if [ "§SAMPLE_MS" -le 0 ] 2>/dev/null; then
                SAMPLE_MS=1000
            fi

            PS_AFTER="§(ps -A -o PID,UID,NAME 2>/dev/null)"
            PIDS_AFTER="§(get_pids "§PS_AFTER")"

            CPU_DELTA=0
            CPU_MATCHED_PIDS=0

            for entry in §STATS_BEFORE; do
                pid="§{entry%%:*}"
                old="§{entry#*:}"

                if ! printf '%s\n' "§PIDS_AFTER" | grep -Fxq "§pid"; then
                    continue
                fi

                current_entry="§(read_stats "§pid")"
                current="§{current_entry#*:}"

                case "§old" in
                    ''|*[!0-9]*) continue ;;
                esac

                case "§current" in
                    ''|*[!0-9]*) continue ;;
                esac

                difference="§((current - old))"

                if [ "§difference" -ge 0 ]; then
                    CPU_DELTA="§((CPU_DELTA + difference))"
                    CPU_MATCHED_PIDS="§((CPU_MATCHED_PIDS + 1))"
                fi
            done

            if [ "§CPU_MATCHED_PIDS" -gt 0 ]; then
                CPU_ONE_CORE="§(awk -v d="§CPU_DELTA" -v h="§CPU_HZ" -v ms="§SAMPLE_MS" 'BEGIN { if (h>0 && ms>0) printf "%.1f", d*100000/(h*ms); else print "-1" }')"

                CPU_DEVICE="§(awk -v p="§CPU_ONE_CORE" -v c="§CPU_CORES" 'BEGIN { if (c>0 && p>=0) printf "%.1f", p/c; else print "-1" }')"
            else
                CPU_ONE_CORE=-1
                CPU_DEVICE=-1
            fi

            PID_COUNT="§(printf '%s\n' "§PIDS_AFTER" | awk 'NF { n++ } END { print n+0 }')"

            PIDS_CSV="§(printf '%s\n' "§PIDS_AFTER" | awk 'NF { if(n++) printf ","; printf "%s", §1 }')"

            MEM_DUMP="§(dumpsys meminfo "§PKG" 2>/dev/null)"

            APP_PSS_KIB="§(printf '%s\n' "§MEM_DUMP" | awk '/TOTAL PSS:/ { v=§3 } END { if(v=="") print -1; else print v }')"

            APP_RSS_KIB="§(printf '%s\n' "§MEM_DUMP" | awk '/TOTAL RSS:/ { v=§6 } END { if(v=="") print -1; else print v }')"

            APP_SWAP_PSS_KIB="§(printf '%s\n' "§MEM_DUMP" | awk '/TOTAL SWAP PSS:/ { v=§10 } END { if(v=="") print -1; else print v }')"

            RAM_TOTAL_KIB="§(awk '/^MemTotal:/ { print §2; exit }' /proc/meminfo 2>/dev/null)"

            RAM_AVAILABLE_KIB="§(awk '/^MemAvailable:/ { print §2; exit }' /proc/meminfo 2>/dev/null)"

            GPU_BUSY="§(cat /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage 2>/dev/null | tr -d ' %')"

            GPU_FREQUENCY="§(cat /sys/class/kgsl/kgsl-3d0/devfreq/cur_freq 2>/dev/null | tr -d ' ')"

            case "§GPU_BUSY" in
                ''|*[!0-9.]*) GPU_BUSY=-1 ;;
            esac

            case "§GPU_FREQUENCY" in
                ''|*[!0-9]*) GPU_FREQUENCY=-1 ;;
            esac

            printf 'APP_UID=%s\n' "§UID_VALUE"
            printf 'APP_UID_PACKAGES=%s\n' "§UID_PACKAGES"
            printf 'APP_PIDS=%s\n' "§PIDS_CSV"
            printf 'APP_PID_COUNT=%s\n' "§PID_COUNT"
            printf 'APP_CPU_PID_COUNT=%s\n' "§CPU_MATCHED_PIDS"
            printf 'APP_CPU_ONE_CORE_PERCENT=%s\n' "§CPU_ONE_CORE"
            printf 'APP_CPU_DEVICE_PERCENT=%s\n' "§CPU_DEVICE"
            printf 'APP_SAMPLE_MS=%s\n' "§SAMPLE_MS"
            printf 'CPU_CORE_COUNT=%s\n' "§CPU_CORES"
            printf 'APP_PSS_KIB=%s\n' "§APP_PSS_KIB"
            printf 'APP_RSS_KIB=%s\n' "§APP_RSS_KIB"
            printf 'APP_SWAP_PSS_KIB=%s\n' "§APP_SWAP_PSS_KIB"
            printf 'RAM_TOTAL_KIB=%s\n' "§RAM_TOTAL_KIB"
            printf 'RAM_AVAILABLE_KIB=%s\n' "§RAM_AVAILABLE_KIB"
            printf 'GPU_BUSY_PERCENT=%s\n' "§GPU_BUSY"
            printf 'GPU_FREQUENCY_HZ=%s\n' "§GPU_FREQUENCY"
        """.trimIndent()
            .replace("§PACKAGE§", packageName)
            .replace('§', '$')
    }
}
