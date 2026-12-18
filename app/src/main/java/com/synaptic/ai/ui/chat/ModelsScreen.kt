package com.synaptic.ai.ui.chat

import android.content.pm.PackageManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.synaptic.ai.AppPreferences
import com.synaptic.ai.llm.LlmManager
import com.synaptic.ai.ui.SynapticColors
import java.io.File
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ModelsScreen(
    viewModel: ChatViewModel,
    onImportModel: () -> Unit,
    importRefreshKey: Int = 0
) {
    val context = LocalContext.current
    val prefs = remember(context) { AppPreferences(context) }
    val scope = rememberCoroutineScope()
    val modelInfo by viewModel.llmInfo.collectAsState()
    val uiState by viewModel.uiState.observeAsState(ChatViewModel.UiState.IDLE)
    val loadError by viewModel.modelLoadError.observeAsState()
    var requestedLoadPath by remember { mutableStateOf<String?>(null) }
    val isModelLoading =
        uiState == ChatViewModel.UiState.LOADING_MODEL ||
            (requestedLoadPath != null && loadError == null)
    LaunchedEffect(uiState, modelInfo?.path, loadError, requestedLoadPath) {
        val requestedPath = requestedLoadPath
        if (
            requestedPath != null &&
            (loadError != null ||
                (uiState != ChatViewModel.UiState.LOADING_MODEL && modelInfo?.path == requestedPath))
        ) {
            requestedLoadPath = null
        }
    }
    var refreshVersion by remember { mutableIntStateOf(0) }
    var settingsModel by remember { mutableStateOf<File?>(null) }
    var deleteModel by remember { mutableStateOf<File?>(null) }
    var deletingPath by remember { mutableStateOf<String?>(null) }
    val selectedPath = prefs.modelPath
    val modelsDirectory = remember(context) { File(context.filesDir, "models") }
    val modelFiles = remember(refreshVersion, importRefreshKey) {
        modelsDirectory.listFiles()
            ?.filter { it.isFile && it.extension.equals("gguf", ignoreCase = true) }
            .orEmpty()
            .sortedBy { it.name.lowercase() }
    }
    val loadStatusTitle = when {
        isModelLoading -> "Memuat model…"
        loadError != null -> "Gagal memuat model"
        modelInfo?.usedCpuFallback == true -> "Model aktif · fallback CPU"
        modelInfo != null -> "Model aktif · ${if (modelInfo?.useGpu == true) "Vulkan" else "CPU"}"
        else -> "Belum ada model dimuat"
    }
    val loadStatusMessage = when {
        isModelLoading -> "${File(requestedLoadPath ?: selectedPath).name.ifBlank { "Model terpilih" }} sedang disiapkan."
        loadError != null -> loadError.orEmpty()
        modelInfo?.usedCpuFallback == true -> "GPU gagal memuat model. Model berhasil dijalankan lewat CPU; aktifkan Vulkan lagi di pengaturan model untuk mencoba ulang."
        modelInfo != null -> "${modelInfo?.name} siap digunakan untuk chat."
        else -> "Pilih model GGUF lalu tekan Load untuk memulai."
    }

    fun removeModelFile(file: File) {
        runCatching {
            val canonicalFile = file.canonicalFile
            check(canonicalFile.parentFile == modelsDirectory.canonicalFile) { "Berkas berada di luar folder model Synaptic." }
            check(canonicalFile.isFile && canonicalFile.extension.equals("gguf", ignoreCase = true)) { "Berkas model tidak valid." }
            check(canonicalFile.delete()) { "Berkas tidak dapat dihapus." }
            if (prefs.modelPath == canonicalFile.absolutePath) prefs.modelPath = ""
            refreshVersion++
            Toast.makeText(context, "Model dihapus dari perangkat.", Toast.LENGTH_SHORT).show()
        }.onFailure { error ->
            Toast.makeText(context, "Gagal menghapus model: ${error.message}", Toast.LENGTH_LONG).show()
        }
        deletingPath = null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column {
            Text("PENYIMPANAN LOKAL", color = SynapticColors.Text2, fontSize = 12.sp)
            Text("Models", color = SynapticColors.Text1, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }

        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (loadError != null) MaterialTheme.colorScheme.errorContainer else SynapticColors.Surface1
            )
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (isModelLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        Icons.Default.Memory,
                        contentDescription = null,
                        tint = if (loadError != null) MaterialTheme.colorScheme.onErrorContainer else SynapticColors.Accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(
                        loadStatusTitle,
                        color = if (loadError != null) MaterialTheme.colorScheme.onErrorContainer else SynapticColors.Text1,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Text(
                        loadStatusMessage,
                        color = if (loadError != null) MaterialTheme.colorScheme.onErrorContainer else SynapticColors.Text2,
                        fontSize = 11.sp
                    )
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("MODEL TERSEDIA", color = SynapticColors.Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.weight(1f))
            Text("${modelFiles.size} model${if (modelFiles.size == 1) "" else "s"}", color = SynapticColors.Text3, fontSize = 11.sp)
        }

        if (modelFiles.isEmpty()) {
            Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = SynapticColors.Surface1)) {
                Column(modifier = Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("Belum ada model impor", color = SynapticColors.Text1, fontWeight = FontWeight.SemiBold)
                    Text("Synaptic tidak membawa model bawaan. Impor file GGUF kompatibel dari penyimpanan perangkat.", color = SynapticColors.Text2, fontSize = 12.sp)
                }
            }
        }

        modelFiles.forEach { model ->
            val isActive = modelInfo?.path == model.absolutePath
            val isSelected = selectedPath == model.absolutePath
            val isLoading = requestedLoadPath == model.absolutePath ||
                (uiState == ChatViewModel.UiState.LOADING_MODEL && isSelected)
            var detailsExpanded by remember(model.absolutePath) { mutableStateOf(false) }
            val isDeleting = deletingPath == model.absolutePath
            val canMutate = !isDeleting && !isModelLoading

            Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = SynapticColors.Surface1)) {
                Column(modifier = Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(shape = CircleShape, color = SynapticColors.AccentDim) {
                            Icon(Icons.Default.Memory, null, tint = SynapticColors.Accent, modifier = Modifier.padding(9.dp).size(18.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(model.name, color = SynapticColors.Text1, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${formatGb(model.length())} GB · GGUF", color = SynapticColors.Text2, fontSize = 11.sp)
                        }
                        if (isActive) Icon(Icons.Default.CheckCircle, "Model aktif", tint = SynapticColors.Success, modifier = Modifier.size(18.dp))
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Button(
                            onClick = {
                                if (isActive) {
                                    viewModel.offloadModel()
                                } else {
                                    prefs.modelPath = model.absolutePath
                                    requestedLoadPath = model.absolutePath
                                    viewModel.initModel()
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(11.dp),
                            enabled = !isDeleting && !isModelLoading
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else if (isActive) {
                                Icon(Icons.Default.PowerSettingsNew, null, modifier = Modifier.size(16.dp))
                                Text("  Offload")
                            } else {
                                Text(if (isSelected) "Load selected" else "Load")
                            }
                        }
                        IconButton(onClick = { settingsModel = model }, enabled = canMutate) {
                            Icon(Icons.Default.Settings, "Pengaturan model", tint = SynapticColors.Text2, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { deleteModel = model }, enabled = canMutate) {
                            Icon(Icons.Default.DeleteOutline, "Hapus model", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { detailsExpanded = !detailsExpanded }, enabled = canMutate) {
                            Icon(
                                if (detailsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                if (detailsExpanded) "Tutup detail" else "Buka detail",
                                tint = SynapticColors.Text2,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    if (detailsExpanded) {
                        Surface(color = SynapticColors.Surface2, shape = RoundedCornerShape(12.dp)) {
                            Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                DetailRow("Format", "GGUF")
                                DetailRow("Validasi", "Parser native saat Load")
                                DetailRow("Kuantisasi", model.nameWithoutExtension.substringAfterLast('-', "Tidak diketahui").takeIf { it.matches(Regex("Q[0-9].*")) } ?: "Tidak diketahui")
                                DetailRow("Status", when { isActive -> "Aktif di memori"; isSelected -> "Dipilih · belum dimuat"; else -> "Diimpor" })
                                DetailRow("Ukuran berkas", "${formatGb(model.length())} GB")
                            }
                        }
                    }
                }
            }
        }

        OutlinedButton(onClick = onImportModel, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
            Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(18.dp))
            Text("  Import from device storage")
        }
        Text("Model tetap di perangkat. Synaptic menerima berkas GGUF kompatibel tanpa katalog model bawaan.", color = SynapticColors.Text3, fontSize = 11.sp)
    }

    settingsModel?.let { model ->
        ModelSettingsDialog(
            model = model,
            preferences = prefs,
            onDismiss = { settingsModel = null },
            onSave = { contextSize, useVulkan, gpuLayers ->
                prefs.setModelContextSize(model.absolutePath, contextSize)
                prefs.setModelUsesVulkan(model.absolutePath, useVulkan)
                prefs.setModelGpuLayers(model.absolutePath, gpuLayers)
                settingsModel = null
                Toast.makeText(context, "Pengaturan diterapkan saat model dimuat berikutnya.", Toast.LENGTH_LONG).show()
            }
        )
    }

    deleteModel?.let { model ->
        AlertDialog(
            onDismissRequest = { if (deletingPath == null) deleteModel = null },
            title = { Text("Hapus model?") },
            text = { Text("${model.name} akan dihapus permanen dari penyimpanan aplikasi.") },
            confirmButton = {
                TextButton(
                    enabled = deletingPath == null && uiState != ChatViewModel.UiState.LOADING_MODEL,
                    onClick = {
                        deleteModel = null
                        deletingPath = model.absolutePath
                        if (modelInfo?.path == model.absolutePath) {
                            viewModel.offloadModel {
                                scope.launch { removeModelFile(model) }
                            }
                        } else {
                            removeModelFile(model)
                        }
                    }
                ) {
                    if (deletingPath == model.absolutePath) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text("Hapus", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteModel = null }, enabled = deletingPath == null && uiState != ChatViewModel.UiState.LOADING_MODEL) { Text("Batal") }
            }
        )
    }
}

@Composable
private fun ModelSettingsDialog(
    model: File,
    preferences: AppPreferences,
    onDismiss: () -> Unit,
    onSave: (contextSize: Int, useVulkan: Boolean, gpuLayers: Int) -> Unit
) {
    val context = LocalContext.current
    var maxGpuLayers by remember(model.absolutePath) { mutableIntStateOf(0) }
    var metadataLoading by remember(model.absolutePath) { mutableStateOf(true) }
    LaunchedEffect(model.absolutePath) {
        metadataLoading = true
        maxGpuLayers = withContext(Dispatchers.IO) {
            LlmManager.getInstance().getModelLayerCount(model.absolutePath) ?: 0
        }
        metadataLoading = false
    }
    val vulkanSupported = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)
    }
    val configuredContext = preferences.modelContextSize(model.absolutePath)
    var automaticContext by remember(model.absolutePath) { mutableStateOf(configuredContext == 0) }
    var contextSize by remember(model.absolutePath) {
        mutableIntStateOf(configuredContext.takeIf { it > 0 } ?: 2048)
    }
    var useVulkan by remember(model.absolutePath) {
        mutableStateOf(preferences.modelUsesVulkan(model.absolutePath) && vulkanSupported)
    }
    var automaticGpuLayers by remember(model.absolutePath) {
        mutableStateOf(preferences.modelGpuLayers(model.absolutePath) < 0)
    }
    var gpuLayers by remember(model.absolutePath) {
        mutableIntStateOf(preferences.modelGpuLayers(model.absolutePath).coerceAtLeast(0))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pengaturan model", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(model.name, color = SynapticColors.Text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Akselerasi Vulkan", fontWeight = FontWeight.SemiBold)
                        Text(
                            if (vulkanSupported) "Offload sebagian layer ke GPU perangkat."
                            else "Perangkat tidak melaporkan dukungan Vulkan.",
                            color = SynapticColors.Text3,
                            fontSize = 11.sp
                        )
                    }
                    Switch(checked = useVulkan, onCheckedChange = { useVulkan = it }, enabled = vulkanSupported)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Layer GPU", fontWeight = FontWeight.SemiBold)
                        Text(
                            when {
                                !vulkanSupported -> "Vulkan tidak tersedia pada perangkat."
                                metadataLoading -> "Membaca jumlah layer model…"
                                maxGpuLayers <= 0 -> "Metadata jumlah layer tidak tersedia."
                                automaticGpuLayers -> "Otomatis sesuai ukuran model dan RAM."
                                else -> "$gpuLayers dari $maxGpuLayers layer"
                            },
                            color = SynapticColors.Text3,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = automaticGpuLayers,
                        onCheckedChange = { automaticGpuLayers = it },
                        enabled = useVulkan && vulkanSupported && !metadataLoading && maxGpuLayers > 0
                    )
                }
                if (!automaticGpuLayers && maxGpuLayers > 0) {
                    Slider(
                        value = gpuLayers.coerceIn(0, maxGpuLayers).toFloat(),
                        onValueChange = { gpuLayers = it.toInt().coerceIn(0, maxGpuLayers) },
                        valueRange = 0f..maxGpuLayers.toFloat(),
                        steps = (maxGpuLayers - 1).coerceAtLeast(0),
                        enabled = useVulkan && vulkanSupported
                    )
                    Text(
                        "0 = CPU saja. Nilai lebih tinggi memindahkan lebih banyak layer ke GPU dan membutuhkan memori GPU lebih besar.",
                        color = SynapticColors.Text3,
                        fontSize = 11.sp
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Ukuran konteks", fontWeight = FontWeight.SemiBold)
                        Text(if (automaticContext) "Otomatis" else "$contextSize token", color = SynapticColors.Text3, fontSize = 11.sp)
                    }
                    Switch(checked = automaticContext, onCheckedChange = { automaticContext = it })
                }
                if (!automaticContext) {
                    Slider(
                        value = contextSize.toFloat(),
                        onValueChange = { contextSize = (it / 512f).toInt() * 512 },
                        valueRange = 512f..4096f,
                        steps = 6
                    )
                    Text("Konteks lebih besar memakai RAM lebih banyak.", color = SynapticColors.Text3, fontSize = 11.sp)
                }
                Text("Perubahan berlaku ketika model dimuat ulang.", color = SynapticColors.Text3, fontSize = 11.sp)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        if (automaticContext) 0 else contextSize,
                        useVulkan,
                        if (automaticGpuLayers) -1 else gpuLayers.coerceIn(0, maxGpuLayers)
                    )
                }
            ) { Text("Simpan") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = SynapticColors.Text3, fontSize = 11.sp)
        Text(value, color = SynapticColors.Text1, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

private fun formatGb(bytes: Long): String = String.format(Locale.US, "%.2f", bytes / 1_000_000_000.0)
