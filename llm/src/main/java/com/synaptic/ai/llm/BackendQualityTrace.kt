package com.synaptic.ai.llm

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Local-only inference trace. Raw model output stays in the app-private files directory. */
internal object BackendQualityTrace {
    private const val TAG = "BackendQualityTrace"
    private const val MAX_FILE_BYTES = 2L * 1024L * 1024L
    private const val MAX_OUTPUT_CHARS = 65536
    private val lock = Any()

    fun append(
        context: Context,
        model: String,
        backend: String,
        stopReason: String,
        promptTokens: Int,
        generatedTokens: Int,
        requestedMaxTokens: Int,
        durationMs: Long,
        rawOutput: String
    ) {
        try {
            synchronized(lock) {
                val dir = File(context.applicationContext.filesDir, "diagnostics")
                if (!dir.exists() && !dir.mkdirs()) error("Cannot create diagnostics directory")
                val file = File(dir, "backend_quality.jsonl")
                val previous = File(dir, "backend_quality.previous.jsonl")

                val outputTruncated = rawOutput.length > MAX_OUTPUT_CHARS
                val storedOutput = if (outputTruncated) rawOutput.substring(0, MAX_OUTPUT_CHARS) else rawOutput
                val durationSeconds = durationMs.coerceAtLeast(1L).toDouble() / 1000.0
                val hash = MessageDigest.getInstance("SHA-256")
                    .digest(rawOutput.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }

                val record = JSONObject()
                    .put("schema_version", 1)
                    .put("timestamp_ms", System.currentTimeMillis())
                    .put("model", model)
                    .put("backend", backend)
                    .put("finish_reason", stopReason)
                    .put("prompt_tokens", promptTokens)
                    .put("generated_tokens", generatedTokens)
                    .put("requested_max_tokens", requestedMaxTokens)
                    .put("duration_ms", durationMs)
                    .put("tokens_per_second", generatedTokens / durationSeconds)
                    .put("raw_output_chars", rawOutput.length)
                    .put("raw_output_sha256", hash)
                    .put("raw_output_truncated_in_trace", outputTruncated)
                    .put("raw_output", storedOutput)
                val line = record.toString() + "\n"
                val lineBytes = line.toByteArray(Charsets.UTF_8).size.toLong()

                if (file.exists() && file.length() + lineBytes > MAX_FILE_BYTES) {
                    if (previous.exists()) previous.delete()
                    if (file.exists() && !file.renameTo(previous)) {
                        file.delete()
                    }
                }
                file.appendText(line, Charsets.UTF_8)
                Log.w(TAG, "QUALITY_TRACE_WRITTEN model=$model backend=$backend finish=$stopReason prompt_tokens=$promptTokens generated_tokens=$generatedTokens duration_ms=$durationMs raw_chars=${rawOutput.length} file=${file.name}")
            }
        } catch (error: Exception) {
            Log.e(TAG, "Failed to persist backend quality trace", error)
        }
    }
}