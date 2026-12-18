package com.synaptic.ai.tools

/**
 * Single source of truth untuk tool Synaptic.
 *
 * Fokus Synaptic:
 * - membaca tampilan Android
 * - membaca layar dan informasi perangkat
 * - memantau proses dan histori resource
 * - membaca Logcat dengan scope terbatas
 * - menjalankan tindakan sistem bernama jelas setelah konfirmasi
 * - menyimpan memori jangka panjang
 */
object ToolRegistry {

    enum class Permission {
        NONE,
        SHIZUKU
    }

    data class ToolDefinition(
        val name: String,
        val description: String,
        val argumentExample: String = "{}",
        val permission: Permission = Permission.NONE,
        val requiresConfirmation: Boolean = false,
        val directRoute: Boolean = false
    )

    val tools: List<ToolDefinition> = listOf(
        ToolDefinition(
            name = "read_screen",
            description = "Baca teks yang terlihat pada layar Android menggunakan Accessibility Service.",
            permission = Permission.NONE,
            directRoute = true
        ),
        ToolDefinition(
            name = "device_info",
            description = "Ambil informasi perangkat terkini: CPU, RAM, baterai, penyimpanan, jaringan, status thermal, dan suhu CPU/GPU yang dapat dibaca.",
            permission = Permission.NONE,
            directRoute = false
        ),
        ToolDefinition(
            name = "process_monitor_snapshot",
            description = "Ambil snapshot seluruh proses Android melalui Shizuku dan tampilkan proses dengan penggunaan CPU/RSS tertinggi serta analisis resource perangkat.",
            permission = Permission.SHIZUKU,
            directRoute = false
        ),
        ToolDefinition(
            name = "app_resource_snapshot",
            description = "Ambil snapshot CPU, PSS/RSS/Swap PSS aplikasi tertentu berdasarkan UID dan PID, lalu sertakan analisis deterministik. Membutuhkan Shizuku.",
            argumentExample = """{"packageName":"com.android.chrome"}""",
            permission = Permission.SHIZUKU,
            directRoute = false
        ),
        ToolDefinition(
            name = "device_history",
            description = "Baca histori kondisi perangkat yang tersimpan dan rangkum perubahan CPU, RAM, baterai, suhu, dan thermal pada rentang waktu tertentu.",
            argumentExample = """{"hours":24}""",
            permission = Permission.NONE,
            directRoute = false
        ),
        ToolDefinition(
            name = "logcat_snapshot",
            description = "Baca snapshot Logcat terbatas untuk Synaptic, package tertentu, atau log sistem. Gunakan hanya untuk diagnosis error/crash dan minta persetujuan karena log dapat memuat data sensitif.",
            argumentExample = """{"scope":"system","packageName":"","maxLines":500}""",
            permission = Permission.SHIZUKU,
            requiresConfirmation = true,
            directRoute = false
        ),
        ToolDefinition(
            name = "save_memory",
            description = "Simpan fakta jangka panjang yang layak diingat lintas sesi. Jangan simpan password, OTP, token, atau rahasia.",
            argumentExample = """{"key":"...","value":"...","importance":0.5}""",
            permission = Permission.NONE
        ),
        ToolDefinition(
            name = "force_stop_app",
            description = "Hentikan satu aplikasi yang terpasang dengan paksa. Membutuhkan Shizuku dan persetujuan eksplisit pengguna.",
            argumentExample = """{"packageName":"com.example.app"}""",
            permission = Permission.SHIZUKU,
            requiresConfirmation = true,
            directRoute = false
        )
    )

    private val byName = tools.associateBy { it.name }

    fun get(name: String): ToolDefinition? {
        return byName[name.lowercase()]
    }

    fun exists(name: String): Boolean {
        return get(name) != null
    }

    fun directTools(): List<ToolDefinition> {
        return tools.filter { it.directRoute }
    }

    fun promptDescription(): String {
        return buildString {
            tools.forEach { tool ->
                append("- ${tool.name}|${tool.argumentExample} : ")
                appendLine(tool.description)
            }
        }.trimEnd()
    }

    fun validate(toolName: String, args: String): String? {
        val tool = get(toolName)
            ?: return "Tool tidak dikenal: $toolName"

        if (args.isBlank()) {
            return "Argument tool kosong: ${tool.name}"
        }

        val argumentObject = runCatching {
            com.google.gson.JsonParser.parseString(args)
                .takeIf { it.isJsonObject }
                ?.asJsonObject
        }.getOrNull() ?: return "Argument tool ${tool.name} harus berupa JSON object."

        val requiredStringArguments = when (tool.name) {
            "app_resource_snapshot", "force_stop_app" -> listOf("packageName")
            "logcat_snapshot" -> listOf("scope")
            "save_memory" -> listOf("key", "value")
            else -> emptyList()
        }
        for (argumentName in requiredStringArguments) {
            val value = argumentObject.get(argumentName)
            if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isString || value.asString.isBlank()) {
                return "Argument '$argumentName' wajib diisi untuk tool ${tool.name}."
            }
        }

        return null
    }
}
