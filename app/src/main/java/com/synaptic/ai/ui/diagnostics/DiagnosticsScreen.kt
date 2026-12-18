package com.synaptic.ai.ui.diagnostics

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.synaptic.ai.data.model.DeviceTelemetryRecord
import com.synaptic.ai.ui.SynapticColors
import com.synaptic.ai.ui.logcat.LogcatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DiagnosticsScreen(viewModel: DiagnosticsViewModel = viewModel()) {
    val context = LocalContext.current
    val latest by viewModel.latest.collectAsState()
    val history by viewModel.history.observeAsState(emptyList())
    val isMonitoring by viewModel.isMonitoring.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val shizukuReady by viewModel.shizukuReady.collectAsState()
    val topProcesses by viewModel.topProcesses.collectAsState()
    val processMessage by viewModel.processMessage.collectAsState()

    DisposableEffect(viewModel) {
        viewModel.startMonitoring()
        onDispose { viewModel.stopMonitoring() }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshAccessState()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("DIAGNOSTIK ANDROID", color = SynapticColors.Text2, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("Kondisi perangkat", color = SynapticColors.Text1, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Text(
                if (isMonitoring) "Pemantauan aktif saat layar ini terbuka. Snapshot disimpan lokal setiap 60 detik."
                else "Pemantauan berhenti.",
                color = SynapticColors.Text3,
                fontSize = 12.sp
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = SynapticColors.Surface1),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Akses Shizuku", color = SynapticColors.Text1, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (shizukuReady) "Terhubung dan diizinkan" else "Belum aktif atau izin belum diberikan",
                            color = if (shizukuReady) SynapticColors.Success else SynapticColors.Text3,
                            fontSize = 12.sp
                        )
                    }
                    Text(if (shizukuReady) "AKTIF" else "NONAKTIF", color = if (shizukuReady) SynapticColors.Success else SynapticColors.Text3, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    "Tanpa Shizuku, Synaptic tetap membaca metrik dasar Android. Pemantauan proses, suhu hardware, dan log sistem membutuhkan akses Shizuku dan dapat tetap dibatasi vendor.",
                    color = SynapticColors.Text3,
                    fontSize = 11.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { viewModel.refreshAccessState() }, modifier = Modifier.weight(1f)) {
                        Text("Periksa akses")
                    }
                    OutlinedButton(onClick = { context.startActivity(Intent(context, LogcatActivity::class.java)) }, modifier = Modifier.weight(1f)) {
                        Text("Buka Logcat")
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Snapshot terbaru", color = SynapticColors.Text1, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (isRefreshing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Button(onClick = { viewModel.refreshNow() }, enabled = !isRefreshing) {
                Text("Ambil sekarang")
            }
        }

        if (latest == null) {
            Card(colors = CardDefaults.cardColors(containerColor = SynapticColors.Surface1)) {
                Text("Menunggu snapshot pertama…", modifier = Modifier.padding(16.dp), color = SynapticColors.Text3)
            }
        } else {
            TelemetryCards(latest!!)
        }

        Card(colors = CardDefaults.cardColors(containerColor = SynapticColors.Surface1), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Proses Android", color = SynapticColors.Text1, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Button(onClick = { viewModel.refreshProcesses() }, enabled = shizukuReady && !isRefreshing) {
                        Text("Snapshot proses")
                    }
                }
                Text(processMessage, color = SynapticColors.Text3, fontSize = 11.sp)
                if (topProcesses.isEmpty()) {
                    Text("Belum ada data proses. Tekan Snapshot proses untuk mengambilnya melalui Shizuku.", color = SynapticColors.Text3, fontSize = 12.sp)
                } else {
                    topProcesses.take(8).forEach { row ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(row.name, color = SynapticColors.Text1, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "PID " + row.pid +
                                    " · CPU " + (row.cpuOneCorePercent?.let { String.format(Locale.US, "%.1f%% satu core", it) } ?: "—") +
                                    " · RSS " + (row.rssMiB?.let { String.format(Locale.US, "%.1f MiB", it) } ?: "—"),
                                color = SynapticColors.Text3,
                                fontSize = 10.sp
                            )
                            if (row.packages.isNotBlank()) {
                                Text(row.packages, color = SynapticColors.Text3, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Text(
                        "CPU proses memakai persentase satu core; RAM dan GPU global tidak dapat dianggap sebagai penggunaan milik satu proses.",
                        color = SynapticColors.Text3,
                        fontSize = 10.sp
                    )
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = SynapticColors.Surface1), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Histori lokal", color = SynapticColors.Text1, fontWeight = FontWeight.Bold)
                Text("Retensi maksimum 7 hari. Pengumpulan berjalan hanya ketika layar Diagnostik terbuka.", color = SynapticColors.Text3, fontSize = 11.sp)
                if (history.isEmpty()) {
                    Text("Belum ada sampel tersimpan.", color = SynapticColors.Text3, fontSize = 12.sp)
                } else {
                    history.take(12).forEach { record -> HistoryRow(record) }
                    Text("Menampilkan " + history.size.coerceAtMost(12) + " dari " + history.size + " sampel terbaru.", color = SynapticColors.Text3, fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun TelemetryCards(record: DeviceTelemetryRecord) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MetricRow(
            "CPU",
            record.cpuUsagePercent?.let { String.format(Locale.US, "%.1f%%", it) } ?: "Tidak tersedia",
            "RAM",
            record.ramUsedPercent?.let { String.format(Locale.US, "%.1f%%", it) } ?: "Tidak tersedia"
        )
        MetricRow(
            "Baterai",
            record.batteryPercent?.let { "$it%" } ?: "Tidak tersedia",
            "Suhu baterai",
            record.batteryTemperatureCelsius?.let { String.format(Locale.US, "%.1f°C", it) } ?: "Tidak tersedia"
        )
        MetricRow(
            "Suhu CPU/SoC",
            record.cpuTemperatureCelsius?.let { String.format(Locale.US, "%.1f°C", it) } ?: "Tidak tersedia",
            "Suhu GPU",
            record.gpuTemperatureCelsius?.let { String.format(Locale.US, "%.1f°C", it) } ?: "Tidak tersedia"
        )
        MetricRow(
            "Thermal Android",
            record.thermalStatusLabel,
            "Jaringan",
            record.networkType
        )
        Text(
            "Sumber CPU: " + record.cpuTemperatureSource.ifBlank { "tidak tersedia" } +
                " · Sumber GPU: " + record.gpuTemperatureSource.ifBlank { "tidak tersedia" },
            color = SynapticColors.Text3,
            fontSize = 10.sp
        )
    }
}

@Composable
private fun MetricRow(label1: String, value1: String, label2: String, value2: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MetricCell(label1, value1, Modifier.weight(1f))
        MetricCell(label2, value2, Modifier.weight(1f))
    }
}

@Composable
private fun MetricCell(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, color = SynapticColors.Surface1, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, color = SynapticColors.Text3, fontSize = 10.sp)
            Text(value, color = SynapticColors.Text1, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun HistoryRow(record: DeviceTelemetryRecord) {
    val time = remember(record.timestampEpochMs) {
        SimpleDateFormat("dd MMM HH:mm:ss", Locale.getDefault()).format(Date(record.timestampEpochMs))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(time, color = SynapticColors.Text3, fontSize = 10.sp, modifier = Modifier.weight(1f))
        Text(
            "CPU " + (record.cpuUsagePercent?.let { String.format(Locale.US, "%.0f%%", it) } ?: "—") +
                " · RAM " + (record.ramUsedPercent?.let { String.format(Locale.US, "%.0f%%", it) } ?: "—") +
                " · Bat " + (record.batteryPercent?.let { "$it%" } ?: "—"),
            color = SynapticColors.Text2,
            fontSize = 10.sp
        )
    }
}
