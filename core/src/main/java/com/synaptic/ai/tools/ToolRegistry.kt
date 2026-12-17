package com.synaptic.ai.tools

/**
 * Single source of truth untuk tool Synaptic.
 *
 * Fokus Synaptic:
 * - membaca tampilan Android
 * - menjalankan aksi/perintah Android
 * - menyimpan memori jangka panjang
 *
 * Tool monitoring, telemetry, backend-status,
 * database eksternal dan automation eksternal tidak lagi
 * menjadi bagian dari agent toolset.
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
            description = "Baca isi dan tampilan layar Android menggunakan Accessibility Service.",
            permission = Permission.NONE,
            directRoute = true
        ),

        ToolDefinition(
            name = "device_info",
            description = "Baca status perangkat Android terkini: model, versi Android, arsitektur CPU, RAM, baterai, penyimpanan dan Wi-Fi melalui Android API.",
            argumentExample = """{}""",
            permission = Permission.NONE,
            requiresConfirmation = false,
            directRoute = true
        ),

        ToolDefinition(
            name = "save_memory",
            description = "Simpan fakta jangka panjang yang layak diingat lintas sesi seperti preferensi, kebiasaan, atau konteks penting. Jangan simpan password, OTP, token, atau rahasia.",
            argumentExample = """{"key":"...","value":"...","importance":0.5}""",
            permission = Permission.NONE,
            requiresConfirmation = false,
            directRoute = false
        ),

        ToolDefinition(
            name = "app_resource_snapshot",
            description = "Ambil snapshot CPU dan RAM aplikasi berdasarkan UID dan seluruh PID terkait, RAM perangkat, serta GPU global. Membutuhkan Shizuku.",
            argumentExample = """{"packageName":"com.google.ai.edge.gallery"}""",
            permission = Permission.SHIZUKU,
            requiresConfirmation = false,
            directRoute = true
        ),

        ToolDefinition(
            name = "shell",
            description = "Jalankan perintah shell Android untuk berinteraksi dengan perangkat. Perintah memerlukan konfirmasi pengguna.",
            argumentExample = """{"command":"..."}""",
            permission = Permission.SHIZUKU,
            requiresConfirmation = true,
            directRoute = false
        ),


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
            "shell" -> listOf("command")
            "app_resource_snapshot" -> listOf("packageName")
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
