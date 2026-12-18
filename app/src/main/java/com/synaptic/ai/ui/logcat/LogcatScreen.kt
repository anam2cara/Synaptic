package com.synaptic.ai.ui.logcat

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.synaptic.ai.tools.LogcatCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class LogEntry(val text: String, val level: LogLevel)
enum class LogLevel(val prefix: String) {
    VERBOSE("V"), DEBUG("D"), INFO("I"), WARN("W"), ERROR("E")
}

class LogcatViewModel(application: Application) : AndroidViewModel(application) {
    var logs by mutableStateOf(listOf<LogEntry>())
        private set
    var isLoading by mutableStateOf(false)
        private set
    var autoRefresh by mutableStateOf(false)
        private set
    var scope by mutableStateOf("synaptic")
        private set
    var packageName by mutableStateOf("")
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set

    private var autoRefreshJob: Job? = null

    fun updateScope(value: String) {
        if (value !in setOf("synaptic", "package", "system")) return
        scope = value
        if (autoRefresh) loadLogs()
    }

    fun updatePackageName(value: String) {
        packageName = value
    }

    fun loadLogs() {
        if (isLoading) return
        if (scope == "package" && packageName.isBlank()) {
            errorMessage = "Isi package name aplikasi yang ingin diperiksa."
            return
        }
        viewModelScope.launch {
            isLoading = true
            errorMessage = null
            try {
                val response = withContext(Dispatchers.IO) {
                    LogcatCollector.collect(
                        context = getApplication(),
                        scopeInput = scope,
                        packageNameInput = packageName,
                        requestedLines = 800
                    )
                }
                if (!response.isSuccess) {
                    val message = runCatching {
                        JSONObject(response.output).optString("error", response.output)
                    }.getOrDefault(response.output)
                    errorMessage = message
                    logs = listOf(LogEntry(message, LogLevel.ERROR))
                } else {
                    val json = JSONObject(response.output)
                    val rawLogs = json.optString("logs", "")
                    logs = rawLogs.lineSequence()
                        .filter { it.isNotBlank() }
                        .map { line -> LogEntry(line, classify(line)) }
                        .toList()
                    errorMessage = null
                }
            } catch (error: Exception) {
                errorMessage = "Gagal membaca Logcat: " + (error.message ?: error.javaClass.simpleName)
                logs = listOf(LogEntry(errorMessage.orEmpty(), LogLevel.ERROR))
            } finally {
                isLoading = false
            }
        }
    }

    fun clearVisibleLogs() {
        logs = emptyList()
        errorMessage = null
    }

    fun toggleAutoRefresh() {
        autoRefresh = !autoRefresh
        if (autoRefresh) {
            autoRefreshJob?.cancel()
            autoRefreshJob = viewModelScope.launch {
                while (autoRefresh) {
                    loadLogs()
                    delay(5_000L)
                }
            }
        } else {
            autoRefreshJob?.cancel()
            autoRefreshJob = null
        }
    }

    fun getFilteredLogs(filter: LogLevel): List<LogEntry> =
        logs.filter { it.level.ordinal >= filter.ordinal }

    private fun classify(line: String): LogLevel = when {
        Regex("\\sE\\s").containsMatchIn(line) -> LogLevel.ERROR
        Regex("\\sW\\s").containsMatchIn(line) -> LogLevel.WARN
        Regex("\\sI\\s").containsMatchIn(line) -> LogLevel.INFO
        Regex("\\sD\\s").containsMatchIn(line) -> LogLevel.DEBUG
        else -> LogLevel.VERBOSE
    }

    override fun onCleared() {
        autoRefreshJob?.cancel()
        super.onCleared()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogcatScreen(
    onBack: () -> Unit,
    viewModel: LogcatViewModel = viewModel()
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var filter by remember { mutableStateOf(LogLevel.VERBOSE) }
    var searchQuery by remember { mutableStateOf("") }
    var scopeMenuExpanded by remember { mutableStateOf(false) }
    val filteredLogs = viewModel.getFilteredLogs(filter).let { list ->
        if (searchQuery.isBlank()) list else list.filter { it.text.contains(searchQuery, ignoreCase = true) }
    }

    LaunchedEffect(filteredLogs.size) {
        if (filteredLogs.isNotEmpty()) listState.animateScrollToItem(filteredLogs.size - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Logcat perangkat") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.loadLogs() }, enabled = !viewModel.isLoading) {
                        Icon(Icons.Default.Refresh, contentDescription = "Muat ulang")
                    }
                    IconButton(onClick = { viewModel.clearVisibleLogs() }) {
                        Icon(Icons.Default.Clear, contentDescription = "Bersihkan tampilan")
                    }
                    IconButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(
                            ClipData.newPlainText("Synaptic Logcat", filteredLogs.joinToString("\n") { it.text })
                        )
                    }, enabled = filteredLogs.isNotEmpty()) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Salin")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = { scopeMenuExpanded = true }) {
                    Text(
                        when (viewModel.scope) {
                            "package" -> "Aplikasi tertentu"
                            "system" -> "Log sistem"
                            else -> "Log Synaptic"
                        }
                    )
                    DropdownMenu(expanded = scopeMenuExpanded, onDismissRequest = { scopeMenuExpanded = false }) {
                        DropdownMenuItem(text = { Text("Synaptic saja") }, onClick = { viewModel.updateScope("synaptic"); scopeMenuExpanded = false })
                        DropdownMenuItem(text = { Text("Aplikasi tertentu") }, onClick = { viewModel.updateScope("package"); scopeMenuExpanded = false })
                        DropdownMenuItem(text = { Text("Sistem Android") }, onClick = { viewModel.updateScope("system"); scopeMenuExpanded = false })
                    }
                }
                FilterChip(
                    selected = viewModel.autoRefresh,
                    onClick = { viewModel.toggleAutoRefresh() },
                    label = { Text(if (viewModel.autoRefresh) "Auto ON" else "Auto OFF") }
                )
            }

            if (viewModel.scope == "package") {
                OutlinedTextField(
                    value = viewModel.packageName,
                    onValueChange = { viewModel.updatePackageName(it) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    placeholder = { Text("Contoh: com.android.chrome") },
                    singleLine = true
                )
            }

            Text(
                when (viewModel.scope) {
                    "system" -> "Membaca log Android system/main/crash melalui Shizuku. Data dapat bersifat sensitif."
                    "package" -> "Membaca PID aplikasi terpilih. Aplikasi harus sedang berjalan."
                    else -> "Hanya membaca PID proses Synaptic."
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = { viewModel.loadLogs() }, enabled = !viewModel.isLoading) {
                    Text("Muat log")
                }
                Text("Baris: " + filteredLogs.size, style = MaterialTheme.typography.bodySmall)
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                placeholder = { Text("Cari keyword atau tag…") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Cari") },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Hapus pencarian")
                        }
                    }
                },
                singleLine = true
            )

            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LogLevel.values().forEach { level ->
                    FilterChip(
                        selected = filter == level,
                        onClick = { filter = level },
                        label = { Text(level.prefix) }
                    )
                }
            }

            viewModel.errorMessage?.let {
                Text(it, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error)
            }
            if (viewModel.isLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(8.dp)
            ) {
                items(filteredLogs) { log ->
                    Text(
                        text = log.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = when (log.level) {
                            LogLevel.ERROR -> MaterialTheme.colorScheme.error
                            LogLevel.WARN -> MaterialTheme.colorScheme.tertiary
                            LogLevel.INFO -> MaterialTheme.colorScheme.primary
                            LogLevel.DEBUG -> MaterialTheme.colorScheme.secondary
                            LogLevel.VERBOSE -> MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.padding(vertical = 1.dp)
                    )
                    HorizontalDivider(thickness = 0.5.dp)
                }
            }
        }
    }
}
