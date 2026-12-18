package com.synaptic.ai.tools

import android.content.Context
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads bounded logcat snapshots through Shizuku's shell identity. System-wide
 * logs are never read with the app UID and are limited to an explicit request.
 */
object LogcatCollector {
    data class Result(val output: String, val isSuccess: Boolean)

    private val packagePattern = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun collect(
        context: Context,
        scopeInput: String,
        packageNameInput: String = "",
        requestedLines: Int = 500
    ): Result {
        val scope = scopeInput.trim().lowercase()
        if (scope !in setOf("synaptic", "package", "system")) {
            return failure("Cakupan Logcat tidak valid. Gunakan synaptic, package, atau system.")
        }
        if (!ShizukuHelper.isShizukuAvailable() || !ShizukuHelper.hasPermission()) {
            return failure("Logcat sistem memerlukan Shizuku aktif dan izinnya sudah diberikan.")
        }

        val pidArgument = when (scope) {
            "synaptic" -> Process.myPid().toString()
            "package" -> {
                val packageName = packageNameInput.trim()
                if (!packagePattern.matches(packageName)) return failure("Nama package tidak valid.")
                val installed = runCatching {
                    context.packageManager.getApplicationInfo(packageName, 0)
                }.isSuccess
                if (!installed) return failure("Package tidak ditemukan pada perangkat: $packageName")
                val processList = ShellExecutor.runWithResult(
                    command = "ps -A -o PID,NAME",
                    requireShizuku = true,
                    timeoutMsOverride = 2_500L
                )
                if (!processList.isSuccess) return failure("Tidak dapat membaca daftar proses untuk $packageName.")
                val pids = processList.output.lineSequence().mapNotNull { line ->
                    val fields = line.trim().split(Regex("\\s+"), limit = 2)
                    val pid = fields.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
                    val processName = fields.getOrNull(1) ?: return@mapNotNull null
                    if (processName == packageName || processName.startsWith(packageName + ":")) pid.toString() else null
                }.distinct().toList()
                if (pids.isEmpty()) return failure("Tidak ada proses berjalan untuk aplikasi $packageName.")
                pids.joinToString(",")
            }
            else -> null
        }

        val maxLines = requestedLines.coerceIn(50, 1_000)
        val command = buildString {
            append("logcat -d -v threadtime -t ")
            append(maxLines)
            append(" -b main -b system -b crash")
            if (!pidArgument.isNullOrBlank()) {
                append(" --pid=")
                append(pidArgument)
            }
        }

        val shell = ShellExecutor.runWithResult(
            command = command,
            requireShizuku = true,
            timeoutMsOverride = 7_000L
        )
        if (!shell.isSuccess) {
            return failure(
                if (shell.isTimeout) "Pembacaan Logcat melewati batas waktu."
                else "Gagal membaca Logcat melalui Shizuku: " + shell.output.take(500)
            )
        }

        val redactedLines = shell.output.lineSequence()
            .filter { it.isNotBlank() }
            .map(::redactSensitiveValues)
            .toList()
        val limited = redactedLines.takeLast(maxLines)
        val logText = limited.joinToString("\n").takeLast(48_000)
        val result = JSONObject()
            .put("scope", scope)
            .put("packageName", if (scope == "package") packageNameInput.trim() else JSONObject.NULL)
            .put("pidFilter", pidArgument ?: JSONObject.NULL)
            .put("lineCount", limited.size)
            .put("capturedAtEpochMs", System.currentTimeMillis())
            .put("logs", logText)
            .put("limitations", JSONArray()
                .put("Logcat adalah buffer melingkar; tidak semua kejadian historis masih tersimpan.")
                .put("Log sistem dapat berisi data sensitif; hasil dibatasi, disamarkan, dan tetap berada di perangkat.")
                .put("Akses system-wide bergantung pada Shizuku shell dan kebijakan vendor/Android.")
            )
        return Result(result.toString(2), true)
    }

    private fun redactSensitiveValues(line: String): String {
        return line
            .replace(Regex("(?i)(authorization|access[_-]?token|refresh[_-]?token|api[_-]?key|password)\\s*[:=]\\s*[^\\s,;]+"), "$1=[REDACTED]")
            .replace(Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/-]+=*"), "Bearer [REDACTED]")
    }

    private fun failure(message: String) = Result(
        JSONObject().put("error", message).toString(),
        false
    )
}
