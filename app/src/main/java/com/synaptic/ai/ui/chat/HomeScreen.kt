package com.synaptic.ai.ui.chat

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.synaptic.ai.AppPreferences
import com.synaptic.ai.ui.SynapticColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private data class DeviceMetrics(
    val ramUsedGb: Float,
    val ramTotalGb: Float,
    val cpuPercent: Int?,
    val batteryPercent: Int?,
    val storageUsedGb: Float,
    val storageTotalGb: Float
)

@Composable
fun HomeScreen(
    viewModel: ChatViewModel,
    onOpenModels: () -> Unit
) {
    val context = LocalContext.current
    val modelInfo by viewModel.llmInfo.collectAsState()
    val metrics by produceState(
        initialValue = DeviceMetrics(0f, 0f, null, null, 0f, 0f),
        context
    ) {
        while (true) {
            value = readDeviceMetrics(context)
            delay(2_500)
        }
    }
    val useGpu = AppPreferences(context).useGpuBackend

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenModels),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = SynapticColors.Surface1)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(shape = RoundedCornerShape(11.dp), color = SynapticColors.AccentDim) {
                    Icon(Icons.Default.Memory, null, tint = SynapticColors.Accent, modifier = Modifier.padding(8.dp).size(24.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        modelInfo?.name?.substringAfterLast('/') ?: "No model loaded",
                        color = SynapticColors.Text1,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (modelInfo != null) "GGUF · ${if (modelInfo?.useGpu == true) "Vulkan" else "CPU"}"
                        else "Select a GGUF model",
                        color = SynapticColors.Text2,
                        fontSize = 11.sp
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Surface(
                        modifier = Modifier.size(7.dp),
                        shape = CircleShape,
                        color = if (modelInfo != null) SynapticColors.Success else SynapticColors.Accent
                    ) {}
                    Text(
                        if (modelInfo != null) "Active" else "Idle",
                        color = if (modelInfo != null) SynapticColors.Success else SynapticColors.Text2,
                        fontSize = 11.sp
                    )
                    Text("›", color = SynapticColors.Text2, fontSize = 18.sp)
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = SynapticColors.Surface1)
        ) {
            Column(modifier = Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(Icons.Default.Memory, null, tint = SynapticColors.Text2, modifier = Modifier.size(18.dp))
                    Text("RAM Usage", color = SynapticColors.Text2, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                val ramFraction = if (metrics.ramTotalGb > 0f) (metrics.ramUsedGb / metrics.ramTotalGb).coerceIn(0f, 1f) else 0f
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "${formatGb(metrics.ramUsedGb)} GB",
                        color = SynapticColors.Text1,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        " / ${formatGb(metrics.ramTotalGb)} GB",
                        color = SynapticColors.Text2,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(start = 3.dp, bottom = 2.dp)
                    )
                    Spacer(Modifier.weight(1f))
                    Text("${(ramFraction * 100).toInt()}%", color = SynapticColors.Text1, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
                LinearProgressIndicator(
                    progress = { ramFraction },
                    modifier = Modifier.fillMaxWidth().height(7.dp),
                    color = SynapticColors.Accent,
                    trackColor = SynapticColors.Surface3
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatusCard(
                title = "CPU Load",
                value = metrics.cpuPercent?.let { "$it%" } ?: "—",
                detail = "Perangkat",
                icon = Icons.Default.Timeline,
                modifier = Modifier.weight(1f)
            )
            StatusCard(
                title = "Battery",
                value = metrics.batteryPercent?.let { "$it%" } ?: "—",
                detail = "Saat ini",
                icon = Icons.Default.BatteryFull,
                modifier = Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatusCard(
                title = "Storage",
                value = "${formatGb(metrics.storageUsedGb)} GB",
                detail = "dari ${formatGb(metrics.storageTotalGb)} GB",
                icon = Icons.Default.Storage,
                modifier = Modifier.weight(1f)
            )
            StatusCard(
                title = "Backend",
                value = if (modelInfo?.useGpu == true || (modelInfo == null && useGpu)) "Vulkan" else "CPU",
                detail = if (modelInfo != null) "Ready" else "Menunggu model",
                icon = Icons.Default.Bolt,
                modifier = Modifier.weight(1f)
            )
        }

    }
}

@Composable
private fun StatusCard(title: String, value: String, detail: String, icon: ImageVector, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SynapticColors.Surface1)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, null, tint = SynapticColors.Accent, modifier = Modifier.size(16.dp))
                Text(title, color = SynapticColors.Text2, fontSize = 10.sp, maxLines = 1)
            }
            Text(value, color = SynapticColors.Text1, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(detail, color = SynapticColors.Text3, fontSize = 10.sp, maxLines = 1)
        }
    }
}

private suspend fun readDeviceMetrics(context: Context): DeviceMetrics {
    val cpuBefore = withContext(Dispatchers.IO) { readCpuTicks() }
    delay(160)
    val cpuAfter = withContext(Dispatchers.IO) { readCpuTicks() }
    val cpuPercent = if (cpuBefore != null && cpuAfter != null) {
        val totalDelta = cpuAfter.first - cpuBefore.first
        val idleDelta = cpuAfter.second - cpuBefore.second
        if (totalDelta > 0) ((totalDelta - idleDelta).toFloat() / totalDelta * 100f).toInt().coerceIn(0, 100) else null
    } else null

    val memory = ActivityManager.MemoryInfo()
    (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
    val battery = (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        .takeIf { it in 0..100 }
    val stat = StatFs(Environment.getDataDirectory().path)
    val totalStorage = stat.totalBytes.toFloat() / 1_000_000_000f
    val freeStorage = stat.availableBytes.toFloat() / 1_000_000_000f

    return DeviceMetrics(
        ramUsedGb = (memory.totalMem - memory.availMem).toFloat() / 1_000_000_000f,
        ramTotalGb = memory.totalMem.toFloat() / 1_000_000_000f,
        cpuPercent = cpuPercent,
        batteryPercent = battery,
        storageUsedGb = totalStorage - freeStorage,
        storageTotalGb = totalStorage
    )
}

private fun readCpuTicks(): Pair<Long, Long>? = runCatching {
    val values = File("/proc/stat").useLines { lines ->
        lines.first().trim().split(Regex("\\s+")).drop(1).map(String::toLong)
    }
    values.sum() to ((values.getOrNull(3) ?: 0L) + (values.getOrNull(4) ?: 0L))
}.getOrNull()

private fun formatGb(value: Float): String = String.format(Locale.US, "%.1f", value)
