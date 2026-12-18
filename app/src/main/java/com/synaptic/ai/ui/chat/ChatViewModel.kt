package com.synaptic.ai.ui.chat

import com.synaptic.ai.llm.SystemPromptBuilder

import android.app.Application
import android.content.pm.ApplicationInfo
import org.json.JSONObject
import android.util.Log
import androidx.lifecycle.*
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.synaptic.ai.AppPreferences
import com.synaptic.ai.SynapticApp
import com.synaptic.ai.data.model.ActionLog
import com.synaptic.ai.data.model.ChatMessage
import com.synaptic.ai.data.model.Memory
import com.synaptic.ai.data.repo.SynapticDatabase
import com.synaptic.ai.llm.LlmManager
import com.synaptic.ai.tools.ToolExecutor
import com.synaptic.ai.tools.ToolRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

// SYNAPTIC_MODEL_LIFECYCLE_STABLE_V1
class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "ChatViewModel"

    enum class UiState { IDLE, LOADING_MODEL, GENERATING, AWAITING_CONFIRM, ERROR }

    private val db: SynapticDatabase = (application as SynapticApp).getDatabase()!!
    private val llmManager: LlmManager = LlmManager.getInstance()
    private val toolExecutor: ToolExecutor = ToolExecutor(application)
    private val prefs: AppPreferences = AppPreferences(application)
    private val gson: Gson = Gson()
    private val backgroundExecutor = Executors.newFixedThreadPool(4)

    private val _sessionId = MutableLiveData<String>()
    val sessionId: LiveData<String> = _sessionId

    private val _uiState = MutableLiveData(UiState.IDLE)
    val uiState: LiveData<UiState> = _uiState

    private val tokenBuffer = StringBuilder()
    private val _outputFlow = MutableStateFlow("")
    val outputFlow: StateFlow<String> = _outputFlow

    private val _generationSpeed = MutableStateFlow<Double?>(null)
    val generationSpeed: StateFlow<Double?> = _generationSpeed
    private val generationStartedAtNanos = AtomicLong(0L)
    private val lastSpeedUpdateNanos = AtomicLong(0L)
    private val generatedTokenCount = AtomicLong(0L)

    private val _errorMessage = MutableLiveData<String?>()
    val errorMessage: LiveData<String?> = _errorMessage

    private val _modelLoadError = MutableLiveData<String?>()
    val modelLoadError: LiveData<String?> = _modelLoadError

    private val _pendingAction = MutableLiveData<PendingAction?>()
    val pendingAction: LiveData<PendingAction?> = _pendingAction

    private val _sessionSummaries = MutableLiveData<List<ChatMessage>>()
    val sessionSummaries: LiveData<List<ChatMessage>> = _sessionSummaries

    private val _llmInfo = MutableStateFlow<LlmManager.ModelInfo?>(null)
    val llmInfo: StateFlow<LlmManager.ModelInfo?> = _llmInfo

    val messages: LiveData<List<ChatMessage>> = _sessionId.switchMap { id ->
        db.chatDao().getMessagesLive(id)
    }

    data class PendingAction(
        val toolName: String,
        val args: String,
        val displayCommand: String
    )

    private data class SystemAction(
        val toolName: String,
        val args: String,
        val displayCommand: String,
        val description: String
    )

    // Konteks agentic yang tersimpan saat menunggu konfirmasi user
    private data class AgenticContext(
        val sessionId: String,
        val userMessage: String,
        val history: List<ChatMessage>,
        val memories: String?,
        val toolCallJson: String,
        val toolName: String,
        val args: String,
        val iteration: Int,
        val requestId: Long,
        val nativeGenerationId: Long
    )
    private var pendingAgenticContext: AgenticContext? = null
    private val generationRequestId = AtomicLong(0L)

    companion object {
        private const val TAG = "ChatViewModel"
        private const val MAX_TOOL_ITERATIONS = 3
        private const val STREAM_UI_UPDATE_INTERVAL_MS = 100L
        private const val SPEED_UPDATE_INTERVAL_NANOS = 250_000_000L
    }
    private data class RoutedRequest(
        val toolName: String,
        val argsJson: String = "{}"
    )

    private fun isRelevantToSystem(text: String): Boolean {
        val keywords = listOf(
            "batre", "baterai", "battery", "ram", "memori", "memory",
            "cpu", "prosesor", "processor", "gpu", "vulkan", "grafik",
            "suhu", "panas", "thermal", "storage", "penyimpanan", "ruang",
            "berjalan", "proses", "process", "app", "aplikasi", "lemot",
            "lambat", "boros", "cepat", "habis", "status", "kondisi",
            "kesehatan", "performa", "kinerja", "analis", "diagnos",
            "log", "error", "crash", "layar", "screen", "system", "sistem"
        )
        val textLower = text.lowercase(Locale("id"))
        return keywords.any { textLower.contains(it) }
    }
private fun routeRequest(userMessage: String): RoutedRequest? {
        val text = userMessage.lowercase(Locale("id")).trim()

        if (containsAny(
                text,
                "cek proses", "lihat proses", "daftar proses", "proses berjalan",
                "proses android", "monitor proses", "process monitor", "process list",
                "running processes", "top process", "proses mana", "proses paling"
            )
        ) {
            return RoutedRequest("process_monitor_snapshot", "{}")
        }

        if (containsAny(
                text, "logcat", "log sistem", "log aplikasi", "log error", "log crash"
            )
        ) {
            val scope = if (containsAny(text, "log sistem", "logcat sistem", "system log", "system-wide")) "system" else "synaptic"
            return RoutedRequest(
                "logcat_snapshot",
                JSONObject().put("scope", scope).put("maxLines", 500).toString()
            )
        }

        if (containsAny(text, "riwayat perangkat", "histori perangkat", "riwayat kondisi",
                "histori kondisi", "tren ram", "tren cpu", "tren baterai", "tren suhu",
                "perubahan suhu", "riwayat suhu", "riwayat ram", "riwayat baterai")) {
            val hours = Regex("\\b(\\d{1,3})\\s*(?:jam|hours|hour)\\b")
                .find(text)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 168) ?: 24
            return RoutedRequest("device_history", JSONObject().put("hours", hours).toString())
        }
        if (
            text.contains("app_resource_snapshot") ||
            text.contains("snapshot sumber daya aplikasi")
        ) {
            val packageName = Regex(
                """(?:packageName|package(?:\s+name)?)\s*[:=]\s*([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+)""",
                RegexOption.IGNORE_CASE
            ).find(userMessage)?.groupValues?.get(1)
                ?: Regex(
                    """\b[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+\b"""
                ).find(userMessage)?.value

            if (packageName.isNullOrBlank()) {
                return null
            }

            val args = JSONObject()
                .put("packageName", packageName)
                .toString()

            return RoutedRequest(
                toolName = "app_resource_snapshot",
                argsJson = args
            )
        }


        if (containsAny(
                text, "layar", "screen", "tampilan", "apa di layar",
                "lihat layar", "baca layar"
            )
        ) {
            return RoutedRequest("read_screen", "{}")
        }

        val hasReadIntent = containsAny(
            text, "periksa", "cek", "check", "tampilkan", "berapa",
            "status", "kondisi", "informasi", "info", "lihat", "baca"
        )
        if (!hasReadIntent) return null

        val sections = mutableListOf<String>()

        if (containsAny(text, "penggunaan cpu", "core cpu", "inti cpu",
                "cpu", "prosesor", "processor", "gpu", "thermal", "suhu", "temperatur", "panas")) {
            sections.add("cpu")
        }

        if (containsAny(text, "ram", "memori", "memory")) {
            sections.add("ram")
        }

        if (containsAny(text, "baterai", "batre", "battery",
                "pengisian", "suhu baterai")) {
            sections.add("battery")
        }

        if (containsAny(text, "penyimpanan", "storage",
                "ruang tersisa", "ruang penyimpanan", "ruang kosong")) {
            sections.add("storage")
        }

        if (containsAny(text, "wifi", "wi-fi", "jaringan",
                "data seluler", "seluler")) {
            sections.add("network")
        }

        if (containsAny(text, "model samsung", "model hp", "versi android",
                "arsitektur", "perangkat android", "model perangkat")) {
            sections.add("device")
        }

        if (sections.isEmpty()) return null

        val args = JSONObject()
            .put("sections", sections.distinct().joinToString(","))
            .toString()

        return RoutedRequest(
            toolName = "device_info",
            argsJson = args
        )
    }

    private fun containsAny(text: String, vararg needles: String): Boolean {
        return needles.any { text.contains(it) }
    }


    /**
     * Menentukan apakah permintaan cukup sederhana untuk bypass LLM.
     * Jika mengandung kata tanya atau instruksi detil, biarkan LLM yang berpikir.
     */
    private fun isVerySimpleRequest(text: String): Boolean {
        val complexKeywords = listOf(
            "apa", "kenapa", "mengapa", "bagaimana", "gimana", "tampilkan", 
            "detail", "analisis", "analisa", "aplikasi", "app", "yang mana",
            "siapa", "kapan", "jelaskan", "info lengkap"
        )
        val textLower = text.lowercase(Locale("id"))
        
        // Jika ada kata tanya/analisis, bukan permintaan sederhana
        if (complexKeywords.any { textLower.contains(it) }) return false
        
        // Contoh permintaan sederhana: "cek ram", "status batre", "suhu hp"
        val simplePatterns = listOf(
            "cek ", "status ", "kondisi ", "info "
        )
        
        return textLower.length < 25 && (simplePatterns.any { textLower.contains(it) } || textLower.split(" ").size <= 2)
    }

    private fun shouldBypassLlmForTool(toolName: String): Boolean {
        return ToolRegistry.get(toolName)?.directRoute == true
    }

    private fun routeSystemAction(userMessage: String): SystemAction? {
        val text = userMessage.lowercase(Locale("id"))
        if (!isForceStopRequest(text)) return null

        val targetPackage = resolveAppPackage(userMessage) ?: return null
        val args = JSONObject()
            .put("packageName", targetPackage)
            .toString()

        return SystemAction(
            toolName = "force_stop_app",
            args = args,
            displayCommand = "Paksa berhenti $targetPackage",
            description = "Saya akan menghentikan aplikasi $targetPackage. Synaptic akan meminta persetujuan sebelum menjalankan tindakan ini."
        )
    }

    private fun isForceStopRequest(text: String): Boolean {
        return listOf(
            "force stop",
            "forcestop",
            "paksa berhenti",
            "hentikan aplikasi",
            "stop aplikasi",
            "matikan aplikasi",
            "tutup aplikasi"
        ).any { text.contains(it) }
    }

    private fun resolveAppPackage(userMessage: String): String? {
        val text = normalizeAppName(userMessage)
        val packageManager = getApplication<Application>().packageManager
        val installedApps = packageManager.getInstalledApplications(0)

        val aliases = linkedMapOf(
            "dana" to listOf("id.dana"),
            "sd maid" to listOf("eu.darken.sdmse", "eu.thedarken.sdm"),
            "sdmaid" to listOf("eu.darken.sdmse", "eu.thedarken.sdm"),
            "sd maid se" to listOf("eu.darken.sdmse"),
            "droidify" to listOf("com.looker.droidify"),
            "droid ify" to listOf("com.looker.droidify"),
            "droid-ify" to listOf("com.looker.droidify"),
            "mixplorer" to listOf("com.mixplorer.silver", "com.mixplorer"),
            "mixplorer silver" to listOf("com.mixplorer.silver"),
            "mi xplorer" to listOf("com.mixplorer.silver", "com.mixplorer"),
            "calendar" to listOf("com.samsung.android.calendar", "com.google.android.calendar", "com.android.calendar"),
            "calender" to listOf("com.samsung.android.calendar", "com.google.android.calendar", "com.android.calendar"),
            "kalender" to listOf("com.samsung.android.calendar", "com.google.android.calendar", "com.android.calendar"),
            "tiktok" to listOf("com.zhiliaoapp.musically"),
            "tik tok" to listOf("com.zhiliaoapp.musically"),
            "whatsapp" to listOf("com.whatsapp"),
            "wa" to listOf("com.whatsapp"),
            "instagram" to listOf("com.instagram.android"),
            "ig" to listOf("com.instagram.android"),
            "facebook" to listOf("com.facebook.katana"),
            "fb" to listOf("com.facebook.katana"),
            "youtube" to listOf("com.google.android.youtube"),
            "chrome" to listOf("com.android.chrome"),
            "telegram" to listOf("org.telegram.messenger"),
            "shopee" to listOf("com.shopee.id"),
            "gojek" to listOf("com.gojek.app"),
            "grab" to listOf("com.grabtaxi.passenger")
        )

        aliases.firstNotNullOfOrNull { (name, packageNames) ->
            if (!text.contains(normalizeAppName(name))) {
                null
            } else {
                packageNames.firstOrNull { packageName ->
                    installedApps.any { it.packageName == packageName }
                } ?: packageNames.first()
            }
        }?.let { return it }

        val requestedName = extractRequestedAppName(text)
        val requestedCompact = requestedName.replace(" ", "")

        installedApps.firstOrNull { app ->
            app.packageName.equals(requestedName, ignoreCase = true)
        }?.let { return it.packageName }

        if (requestedName.isNotBlank()) {
            installedApps
                .sortedBy { if ((it.flags and ApplicationInfo.FLAG_SYSTEM) == 0) 0 else 1 }
                .firstOrNull { app ->
                    val label = normalizeAppName(packageManager.getApplicationLabel(app).toString())
                    val labelTokens = label.split(" ").filter { it.isNotBlank() }.toSet()
                    val requestedTokens = requestedName.split(" ").filter { it.length > 1 }
                    val labelCompact = label.replace(" ", "")
                    val packageCompact = app.packageName.lowercase(Locale.US).replace(".", "")

                    label == requestedName ||
                        labelCompact == requestedCompact ||
                        labelCompact.startsWith(requestedCompact) ||
                        requestedTokens.isNotEmpty() && requestedTokens.all { it in labelTokens } ||
                        packageCompact.endsWith(requestedCompact)
                }?.let {
                    return it.packageName
                }

            installedApps.firstOrNull { app ->
                app.packageName.equals(requestedName, ignoreCase = true) ||
                    app.packageName.lowercase(Locale.US).endsWith(".$requestedName")
            }?.let { return it.packageName }
        }

        return null
    }

    private fun extractRequestedAppName(text: String): String {
        val markers = listOf(
            "force stop",
            "forcestop",
            "paksa berhenti",
            "hentikan aplikasi",
            "stop aplikasi",
            "matikan aplikasi",
            "tutup aplikasi"
        )

        val marker = markers.firstOrNull { text.contains(it) } ?: return ""
        return text.substringAfter(marker)
            .replace(Regex("\\b(dong|tolong|please|ya|aplikasi|app)\\b"), " ")
            .replace(Regex("[^a-z0-9._ ]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    private fun normalizeAppName(value: String): String {
        return value.lowercase(Locale("id"))
            .replace(Regex("[^a-z0-9._ ]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    private fun formatDirectToolResponse(
        result: ToolExecutor.ToolResult
    ): String {
        return result.output.trim().ifBlank {
            if (result.isSuccess) {
                "(Berhasil, tanpa output)"
            } else {
                "Gagal menjalankan tool."
            }
        }
    }

    // Execute tool directly without LLM roundtrip
    private fun executeToolDirect(request: RoutedRequest, currentId: String, userMessage: String) {
        Log.d(TAG, "HYBRID ROUTE: Direct execution of ${request.toolName}")
        _uiState.postValue(UiState.GENERATING)
        
        backgroundExecutor.execute {
            db.chatDao().insert(ChatMessage(currentId, "user", userMessage.trim()))
            refreshSessions()

            val result = toolExecutor.execute(request.toolName, request.argsJson)

val log = ActionLog("${request.toolName}: ${request.argsJson}", result.output, result.isSuccess, currentId)
            db.actionLogDao().insert(log)
            
            val responseText = formatDirectToolResponse(result)
            
            saveAssistantMessage(responseText)
            _uiState.postValue(UiState.IDLE)
        }
    }



    private var lastSanitizedLength = 0
    private var cachedSanitizedOutput = ""
    

    init {
        val app = application as SynapticApp
        val savedId = app.getSecurePrefs()?.getString("current_session_id", null)
        val initialId = savedId ?: UUID.randomUUID().toString().substring(0, 8)
        if (savedId == null) {
            app.getSecurePrefs()?.edit()?.putString("current_session_id", initialId)?.apply()
        }
        _sessionId.value = initialId
        refreshSessions()
        
        viewModelScope.launch {
            while (isActive) {
                val interval = if (_uiState.value == UiState.GENERATING) STREAM_UI_UPDATE_INTERVAL_MS else 500L
                delay(interval)
                

                // Update LLM Info real-time
                if (_llmInfo.value != llmManager.loadedModelInfo) {
                    _llmInfo.value = llmManager.loadedModelInfo
                }
                
                synchronized(tokenBuffer) {
                    if (tokenBuffer.isNotEmpty()) {
                        // Optimasi: Hanya sanitize jika panjang buffer berubah signifikan
                        if (tokenBuffer.length != lastSanitizedLength) {
                            val rawContent = tokenBuffer.toString()
                            cachedSanitizedOutput = sanitizeAssistantOutput(rawContent)
                            lastSanitizedLength = tokenBuffer.length
                        }
                        
                        if (_outputFlow.value != cachedSanitizedOutput) {
                            _outputFlow.value = cachedSanitizedOutput
                        }
                    } else if (_outputFlow.value.isNotEmpty()) {
                        _outputFlow.value = ""
                        lastSanitizedLength = 0
                        cachedSanitizedOutput = ""
                    }
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        // Model dikelola oleh LlmManager singleton; perubahan ViewModel tidak melepas model.
        Log.d(TAG, "[MODEL_LIFECYCLE] ViewModel cleared; keep process-wide model resident")
        backgroundExecutor.shutdown()
    }


    fun clearError() { _errorMessage.value = null }

    fun initModel() {
        _modelLoadError.value = null
        _uiState.postValue(UiState.LOADING_MODEL)
        llmManager.loadModel(object : LlmManager.LoadCallback {
            override fun onSuccess() {
                _llmInfo.value = llmManager.loadedModelInfo
                _modelLoadError.postValue(null)
                _errorMessage.postValue(null)
                _uiState.postValue(UiState.IDLE)
            }
            override fun onError(msg: String) {
                _uiState.postValue(UiState.IDLE)
                Log.w(TAG, "Model load failed: $msg")
                val message = "Gagal memuat model: $msg"
                _modelLoadError.postValue(message)
                _errorMessage.postValue(message)
            }
        })
    }

    fun offloadModel(onComplete: (() -> Unit)? = null) {
        llmManager.freeModel(onComplete)
        _llmInfo.value = null
    }

    private fun isCurrentGeneration(requestId: Long): Boolean = generationRequestId.get() == requestId

    private fun startGenerationRequest(): Pair<Long, Long> {
        val requestId = generationRequestId.incrementAndGet()
        val nativeGenerationId = llmManager.beginGeneration()
        val nowNanos = System.nanoTime()
        generationStartedAtNanos.set(nowNanos)
        lastSpeedUpdateNanos.set(nowNanos)
        generatedTokenCount.set(0L)
        _generationSpeed.value = null
        return requestId to nativeGenerationId
    }

    fun stopGeneration() {
        generationRequestId.incrementAndGet()
        pendingAgenticContext = null
        _pendingAction.postValue(null)
        llmManager.stopGeneration()
        _uiState.postValue(UiState.IDLE)
    }

    fun regenerateLastMessage() {
        if (_uiState.value == UiState.GENERATING || _uiState.value == UiState.LOADING_MODEL) return
        val currentId = _sessionId.value ?: return
        val (requestId, nativeGenerationId) = startGenerationRequest()
        
        backgroundExecutor.execute {
            if (!isCurrentGeneration(requestId)) return@execute
            val history = db.chatDao().getMessagesSync(currentId)
            val lastUserIndex = history.findLastIndex { it.role == "user" }
            if (lastUserIndex != -1) {
                val lastUserMsg = history[lastUserIndex]
                db.chatDao().deleteMessagesAfter(currentId, lastUserMsg.timestamp + 1)
                
                synchronized(tokenBuffer) { tokenBuffer.setLength(0); _outputFlow.value = "" }
                _uiState.postValue(UiState.GENERATING)
                generateAiResponse(currentId, lastUserMsg.content, requestId, nativeGenerationId)
            }
        }
    }

    private fun <T> List<T>.findLastIndex(predicate: (T) -> Boolean): Int {
        for (i in size - 1 downTo 0) {
            if (predicate(this[i])) return i
        }
        return -1
    }

    fun sendMessage(text: String) {
        if (text.isBlank()) return
        if (_uiState.value == UiState.GENERATING || _uiState.value == UiState.LOADING_MODEL) return
        
        // Point 9: Cek Shizuku jika user minta perintah admin
        if (text.contains("admin", ignoreCase = true) || text.contains("shizuku", ignoreCase = true)) {
            if (!com.synaptic.ai.tools.ShizukuHelper.isShizukuAvailable()) {
                _errorMessage.value = "Peringatan: Shizuku tidak terdeteksi. Beberapa fitur admin mungkin terbatas."
            }
        }

        val currentId = _sessionId.value ?: return

        routeSystemAction(text)?.let { action ->
            val userMsg = ChatMessage(currentId, "user", text.trim())
            backgroundExecutor.execute {
                db.chatDao().insert(userMsg)
                saveAssistantMessage(action.description)
                refreshSessions()
            }
            pendingAgenticContext = null
            _pendingAction.value = PendingAction(action.toolName, action.args, action.displayCommand)
            _uiState.value = UiState.AWAITING_CONFIRM
            return
        }

        if (isForceStopRequest(text.lowercase(Locale("id")))) {
            val requestedName = extractRequestedAppName(text.lowercase(Locale("id")))
            val userMsg = ChatMessage(currentId, "user", text.trim())
            backgroundExecutor.execute {
                db.chatDao().insert(userMsg)
                saveAssistantMessage(
                    "Saya belum menemukan package untuk aplikasi ${requestedName.ifBlank { "tersebut" }}. Coba pakai nama aplikasi yang tampil di launcher atau package name langsung."
                )
                refreshSessions()
            }
            _uiState.value = UiState.IDLE
            return
        }
        

        routeRequest(text)?.let { request ->
            if (shouldBypassLlmForTool(request.toolName) && isVerySimpleRequest(text)) {
                synchronized(tokenBuffer) { tokenBuffer.setLength(0); _outputFlow.value = "" }
                executeToolDirect(request, currentId, text)
                return
            }
        }

        val (requestId, nativeGenerationId) = startGenerationRequest()
        synchronized(tokenBuffer) { tokenBuffer.setLength(0); _outputFlow.value = "" }
        _uiState.value = UiState.GENERATING
        
        backgroundExecutor.execute {
            if (!isCurrentGeneration(requestId)) return@execute
            // Panggil loadModel() untuk memastikan model terbaru sesuai Settings aktif
            _uiState.postValue(UiState.LOADING_MODEL)
            llmManager.loadModel(object : LlmManager.LoadCallback {
                override fun onSuccess() {
                    if (!isCurrentGeneration(requestId)) return
                    _modelLoadError.postValue(null)
                    _uiState.postValue(UiState.GENERATING)
                    val userMsg = ChatMessage(currentId, "user", text.trim())
                    db.chatDao().insert(userMsg)
                    refreshSessions()
                    generateAiResponse(currentId, text, requestId, nativeGenerationId)
                }
                override fun onError(msg: String) {
                    if (!isCurrentGeneration(requestId)) return
                    _uiState.postValue(UiState.ERROR)
                    val message = "Gagal memuat model: $msg"
                    _modelLoadError.postValue(message)
                    _errorMessage.postValue(message)
                }
            })
        }
    }

    fun editMessage(message: ChatMessage, newText: String) {
        if (newText.isBlank()) return
        if (_uiState.value == UiState.GENERATING || _uiState.value == UiState.LOADING_MODEL) return
        val currentId = _sessionId.value ?: return
        val (requestId, nativeGenerationId) = startGenerationRequest()
        synchronized(tokenBuffer) { tokenBuffer.setLength(0); _outputFlow.value = "" }
        _uiState.postValue(UiState.GENERATING)
        backgroundExecutor.execute {
            if (!isCurrentGeneration(requestId)) return@execute
            db.chatDao().deleteMessagesAfter(currentId, message.timestamp)
            val updatedMsg = ChatMessage(currentId, "user", newText.trim(), timestamp = message.timestamp)
            db.chatDao().insert(updatedMsg)
            refreshSessions()
            generateAiResponse(currentId, newText, requestId, nativeGenerationId)
        }
    }

    // dropLast(1) mengecualikan pesan user yang baru saja diinsert
    // supaya tidak muncul dua kali di buildPrompt (sekali dari history, sekali dari userMessage)
    private fun generateAiResponse(currentId: String, text: String, requestId: Long, nativeGenerationId: Long) {
        if (!isCurrentGeneration(requestId)) return
        val history = db.chatDao().getMessagesSync(currentId).dropLast(1).takeLast(12)
        val memories = loadMemoriesAsText()
        generateWithHistory(currentId, text, history, memories, 0, requestId, nativeGenerationId)
    }

    private fun generateWithHistory(
        currentId: String,
        userMessage: String,
        history: List<ChatMessage>,
        memories: String?,
        iteration: Int,
        requestId: Long,
        nativeGenerationId: Long
    ) {
        if (!isCurrentGeneration(requestId)) return
        llmManager.generate(userMessage, history, memories, nativeGenerationId, object : LlmManager.GenerateCallback {
            override fun onResult(result: String) {}

            override fun onToken(token: String) {
                if (!isCurrentGeneration(requestId)) return
                synchronized(tokenBuffer) { tokenBuffer.append(token) }
                val count = generatedTokenCount.incrementAndGet()
                val nowNanos = System.nanoTime()
                val elapsedSeconds = (nowNanos - generationStartedAtNanos.get()) / 1_000_000_000.0
                val lastUpdate = lastSpeedUpdateNanos.get()
                if (
                    elapsedSeconds > 0.0 &&
                    nowNanos - lastUpdate >= SPEED_UPDATE_INTERVAL_NANOS &&
                    lastSpeedUpdateNanos.compareAndSet(lastUpdate, nowNanos)
                ) {
                    _generationSpeed.value = count / elapsedSeconds
                }
            }

            override fun onFallbackToCpu() {
                if (!isCurrentGeneration(requestId)) return
                synchronized(tokenBuffer) {
                    tokenBuffer.setLength(0)
                    _outputFlow.value = ""
                    lastSanitizedLength = 0
                    cachedSanitizedOutput = ""
                }
                generatedTokenCount.set(0L)
                val nowNanos = System.nanoTime()
                generationStartedAtNanos.set(nowNanos)
                lastSpeedUpdateNanos.set(nowNanos)
                _generationSpeed.value = null
            }

            override fun onComplete(fullResponse: String) {
                if (!isCurrentGeneration(requestId)) return
                // Gunakan postValue agar aman dari thread background
                _uiState.postValue(UiState.IDLE)
                processLlmResponse(fullResponse, currentId, userMessage, history, memories, iteration, requestId, nativeGenerationId)
            }

            override fun onError(msg: String?) {
                if (!isCurrentGeneration(requestId)) return
                _uiState.postValue(UiState.IDLE) // Pastikan progress bar mati jika error
                _errorMessage.postValue(msg ?: "Gagal menghasilkan respon")
            }
        })
    }

    private fun parseJsonToolCall(response: String): SystemPromptBuilder.ToolCall? {

        val normalizedResponse = response.trim()

        val startTag = "<tool_call>"
        val endTag = "</tool_call>"

        val startIndex = normalizedResponse.indexOf(startTag, ignoreCase = true)

        if (startIndex >= 0) {
            val endIndex = normalizedResponse.indexOf(
                endTag,
                startIndex + startTag.length,
                ignoreCase = true
            )

            val body = if (endIndex > startIndex) {
                normalizedResponse.substring(
                    startIndex + startTag.length,
                    endIndex
                ).trim()
            } else {
                normalizedResponse.substring(
                    startIndex + startTag.length
                ).trim()
            }

            val jsonStart = body.indexOf('{')
            val jsonEnd = body.lastIndexOf('}')

            if (jsonStart >= 0 && jsonEnd > jsonStart) {
                val jsonStr = body.substring(jsonStart, jsonEnd + 1)

                try {
                    val obj = gson.fromJson(
                        jsonStr,
                        com.google.gson.JsonObject::class.java
                    )

                    val toolName = obj.get("name")
                        ?.takeIf { !it.isJsonNull }
                        ?.asString
                        ?.trim()
                        ?.lowercase()
                        ?: return null

                    val argumentsElement = obj.get("arguments")
                        ?: return null

                    if (!argumentsElement.isJsonObject) {
                        return null
                    }

                    if (!ToolRegistry.exists(toolName)) {
                        return null
                    }

                    return SystemPromptBuilder.ToolCall(
                        toolName,
                        argumentsElement.toString()
                    )
                } catch (_: Exception) {
                    return null
                }
            }
        }

        val legacyStartTag = "<|tool_call|>"
        val legacyStart = normalizedResponse.indexOf(legacyStartTag, ignoreCase = true)

        if (legacyStart >= 0) {
            val body = normalizedResponse.substring(
                legacyStart + legacyStartTag.length
            ).trim()

            val jsonStart = body.indexOf('{')
            val jsonEnd = body.lastIndexOf('}')

            if (jsonStart >= 0 && jsonEnd > jsonStart) {
                val jsonStr = body.substring(jsonStart, jsonEnd + 1)

                try {
                    val obj = gson.fromJson(
                        jsonStr,
                        com.google.gson.JsonObject::class.java
                    )

                    val toolName = obj.get("name")
                        ?.takeIf { !it.isJsonNull }
                        ?.asString
                        ?.trim()
                        ?.lowercase()
                        ?: return null

                    val argumentsElement = obj.get("arguments")
                        ?: return null

                    if (!argumentsElement.isJsonObject) {
                        return null
                    }

                    if (!ToolRegistry.get(toolName).let { it != null }) {
                        return null
                    }

                    return SystemPromptBuilder.ToolCall(
                        toolName,
                        argumentsElement.toString()
                    )
                } catch (_: Exception) {
                    return null
                }
            }
        }

        return null
    }
    private fun processLlmResponse(
        rawResponse: String,
        currentId: String,
        userMessage: String,
        history: List<ChatMessage>,
        memories: String?,
        iteration: Int,
        requestId: Long,
        nativeGenerationId: Long
    ) {
        if (!isCurrentGeneration(requestId)) return
        val response = rawResponse.trim()

        val responseForParsing = response.replace(Regex("(?s)<think>.*?</think>"), "").trim()
        val toolCall = SystemPromptBuilder.parseToolCall(responseForParsing)
        // Also check for legacy JSON format
        val finalToolCall = toolCall ?: parseJsonToolCall(responseForParsing)
        if (finalToolCall != null && iteration < MAX_TOOL_ITERATIONS) {
            val toolName = finalToolCall.toolName
            val args = finalToolCall.argsJson
            Log.d(TAG, "Detected TOOL: call: name=$toolName args=$args")

            val validationError = ToolRegistry.validate(toolName, args)
            if (validationError != null) {
                // Return malformed arguments through the same tool-result path,
                // but never ask for confirmation or execute a privileged action.
                _uiState.postValue(UiState.GENERATING)
                backgroundExecutor.execute {
                    executeToolAgentic(toolName, args, currentId, userMessage, history, memories, response, iteration, requestId, nativeGenerationId)
                }
                return
            }

            val readOnlyTools = setOf(
                "read_screen",
                "device_info",
                "process_monitor_snapshot",
                "app_resource_snapshot",
                "device_history"
            )
            val requiresExplicitConfirmation =
                com.synaptic.ai.tools.ToolRegistry.get(toolName)?.requiresConfirmation == true ||
                    (!readOnlyTools.contains(toolName) && prefs.isConfirmBeforeExec && iteration == 0)

            if (requiresExplicitConfirmation) {
                pendingAgenticContext = AgenticContext(currentId, userMessage, history, memories, response, toolName, args, iteration, requestId, nativeGenerationId)
                _uiState.postValue(UiState.AWAITING_CONFIRM)
                _pendingAction.postValue(PendingAction(toolName, args, "<$toolName/>"))
                return
            }

            _uiState.postValue(UiState.GENERATING)
            backgroundExecutor.execute {
                executeToolAgentic(toolName, args, currentId, userMessage, history, memories, response, iteration, requestId, nativeGenerationId)
            }
            return
        }

        if (SystemPromptBuilder.containsToolCallMarkup(responseForParsing)) {
            val message = if (iteration >= MAX_TOOL_ITERATIONS) {
                "Batas pemanggilan tool tercapai. Tidak ada tindakan tambahan yang dijalankan. Silakan coba permintaan yang lebih sederhana."
            } else {
                "Model meminta tool dengan format yang belum valid. Tidak ada tindakan yang dijalankan. Coba ulangi permintaan."
            }
            Log.w(TAG, "Rejected malformed or unsupported tool call response")
            saveAssistantMessage(message)
            _uiState.postValue(UiState.IDLE)
            return
        }

        if (response.contains("\"tool\"") && iteration >= MAX_TOOL_ITERATIONS) {
            saveAssistantMessage("Maaf, saya tidak berhasil menyelesaikan permintaan ini setelah beberapa percobaan.")
        } else if (response.isBlank()) {
            saveAssistantMessage("Model tidak menghasilkan jawaban. Coba ulangi dengan pertanyaan yang lebih spesifik, atau gunakan pertanyaan realtime seperti status baterai/RAM.")
        } else {
            saveAssistantMessage(response)
        }
        _uiState.postValue(UiState.IDLE)
    }

    private fun executeToolAgentic(
        toolName: String,
        args: String,
        currentId: String,
        userMessage: String,
        history: List<ChatMessage>,
        memories: String?,
        toolCallJson: String,
        iteration: Int,
        requestId: Long,
        nativeGenerationId: Long,
        approvedByUser: Boolean = false
    ) {
        if (!isCurrentGeneration(requestId)) return
        _uiState.postValue(UiState.GENERATING)
        val result = toolExecutor.execute(toolName, args, approvedByUser = approvedByUser)
        if (!isCurrentGeneration(requestId)) return
        Log.d(TAG, "Tool exec start: tool=$toolName argsLen=${args.length}")
        
        // Optimasi ala Hermes: Potong output yang terlalu besar sebelum masuk ke memori LLM
        val prunedOutput = com.synaptic.ai.llm.ContextEngine.pruneToolResult(toolName, result.output)
        
        val log = ActionLog("$toolName: $args", prunedOutput, result.isSuccess, currentId)
        Log.d(TAG, "Tool exec done: tool=$toolName success=${result.isSuccess} outLen=${prunedOutput.length}")
        db.actionLogDao().insert(log)

        // Keep the completed action as plain context; replaying raw call markup
        // can make models emit the same call again on the follow-up turn.
        val cleanToolCall = "Tool yang dijalankan: $toolName\nArgumen: $args"

                // bukan ditampilkan mentah ke chat.
        val status = if (result.isSuccess) "OK" else "GAGAL"
        // userMessage dimasukkan ke extHistory supaya tidak di-append dua kali di buildPrompt
        val extHistory = history.toMutableList().apply {
            if (userMessage.isNotEmpty()) {
                add(ChatMessage(currentId, "user", userMessage))
            }
            add(ChatMessage(currentId, "tool_call", cleanToolCall))
            add(ChatMessage(currentId, "tool_result", "[$toolName] $status\n$prunedOutput"))
        }

        synchronized(tokenBuffer) { tokenBuffer.setLength(0); _outputFlow.value = "" }
        // userMessage="" karena sudah ada di extHistory, hindari duplikasi
        generateWithHistory(currentId, "", extHistory, memories, iteration + 1, requestId, nativeGenerationId)
    }

    fun confirmAction() {
        val ctx = pendingAgenticContext
        if (ctx != null) {
            pendingAgenticContext = null
            _pendingAction.value = null
            _uiState.value = UiState.GENERATING
            backgroundExecutor.execute {
                executeToolAgentic(
                    ctx.toolName, ctx.args, ctx.sessionId,
                    ctx.userMessage, ctx.history, ctx.memories,
                    ctx.toolCallJson, ctx.iteration, ctx.requestId, ctx.nativeGenerationId,
                    approvedByUser = true
                )
            }
        } else {
            val action = _pendingAction.value ?: return
            _pendingAction.value = null
            _uiState.value = UiState.GENERATING
            executeTool(action.toolName, action.args)
        }
    }

    fun rejectAction() {
        generationRequestId.incrementAndGet()
        pendingAgenticContext = null
        _pendingAction.value = null
        saveAssistantMessage("Oke, saya batalkan tindakan tersebut.")
        _uiState.value = UiState.IDLE
    }

    // Dipakai sebagai fallback jika confirmAction dipanggil tanpa AgenticContext
    private fun executeTool(toolName: String, args: String) {
        val currentId = _sessionId.value ?: ""
        backgroundExecutor.execute {
            val result = toolExecutor.execute(toolName, args, approvedByUser = true)
            val log = ActionLog("$toolName: $args", result.output, result.isSuccess, currentId)
            db.actionLogDao().insert(log)
            val responseText = if (result.isSuccess) "✅ " + result.output else "❌ Gagal: " + result.output
            saveAssistantMessage(responseText)
            _uiState.postValue(UiState.IDLE)
        }
    }

    private fun saveAssistantMessage(content: String) {
        val currentId = _sessionId.value ?: ""
        val sanitized = sanitizeAssistantOutput(content).ifBlank {
            "Tidak ada output yang bisa ditampilkan."
        }
        val msg = ChatMessage(currentId, "assistant", sanitized)
        backgroundExecutor.execute {
            db.chatDao().insert(msg)
            synchronized(tokenBuffer) { tokenBuffer.setLength(0) }
            _outputFlow.value = ""
            refreshSessions()
        }
    }

    private fun sanitizeLlmOutput(text: String): String {
        var clean = text
        
        // Sembunyikan isi <think> jika belum ditutup
        if (clean.contains("<think>") && !clean.contains("</think>")) {
            val before = clean.substringBefore("<think>").trim()
            return before.ifBlank {
                "Jawaban terpotong sebelum selesai (kemungkinan batas token tercapai). Coba pertanyaan yang lebih singkat/spesifik."
            }
        }
        
        // Buang isi <think>...</think> sepenuhnya jika sudah ditutup
        clean = clean.replace(Regex("(?s)<think>.*?</think>"), "")

        // Bersihkan tag teknis lainnya
        return clean
            .replace(Regex("TOOL:\\w+\\|\\{.*?\\}", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<\\|im_start\\|>.*?\\n", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<\\|im_end\\|>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<\\|endoftext\\|>", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    /** Remove internal tool-call syntax from user-visible output, including partial streams. */
    private fun sanitizeAssistantOutput(text: String): String {
        return sanitizeLlmOutput(text)
            .replace(Regex("(?is)<tool_call>.*?(?:</tool_call>|$)"), "")
            .replace(Regex("(?is)<\\|tool_call\\|>.*$"), "")
            .trim()
    }

    private fun loadMemoriesAsText(): String? {
        return try {
            val memories = db.memoryDao().getTopMemories(5)
            if (memories.isEmpty()) null
            else memories.joinToString("\n") { "- ${it.key}: ${it.value}" }
        } catch (e: Exception) {
            Log.w(TAG, "Memori tidak tersedia: ${e.message}")
            null
        }
    }

    fun startNewSession() {
        val newId = UUID.randomUUID().toString().substring(0, 8)
        (getApplication() as SynapticApp).getSecurePrefs()?.edit()?.putString("current_session_id", newId)?.apply()
        _sessionId.postValue(newId)
        llmManager.clearCache()
        synchronized(tokenBuffer) { tokenBuffer.setLength(0); _outputFlow.value = "" }
        refreshSessions()
    }

    fun loadSession(id: String) {
        (getApplication() as SynapticApp).getSecurePrefs()?.edit()?.putString("current_session_id", id)?.apply()
        _sessionId.postValue(id)
        llmManager.clearCache()
        synchronized(tokenBuffer) { tokenBuffer.setLength(0); _outputFlow.value = "" }
    }

    fun renameSession(id: String, newTitle: String) {
        backgroundExecutor.execute {
            db.chatDao().renameSession(id, newTitle)
            refreshSessions()
        }
    }

    fun deleteSession(id: String) {
        backgroundExecutor.execute {
            db.chatDao().deleteSession(id)
            if (_sessionId.value == id) startNewSession() else refreshSessions()
        }
    }

    fun refreshSessions() {
        backgroundExecutor.execute {
            val list = db.chatDao().getSessionSummariesSync()
            _sessionSummaries.postValue(list)
        }
    }

    }














