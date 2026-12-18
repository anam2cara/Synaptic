package com.synaptic.ai.ui.diagnostics

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import com.synaptic.ai.data.model.DeviceTelemetryRecord
import com.synaptic.ai.data.repo.SynapticDatabase
import com.synaptic.ai.tools.DeviceTelemetryCollector
import com.synaptic.ai.tools.ProcessMonitorAnalyzer
import com.synaptic.ai.tools.ProcessMonitorCollector
import com.synaptic.ai.tools.ShizukuHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class ProcessSummaryRow(
    val pid: Int,
    val name: String,
    val packages: String,
    val cpuOneCorePercent: Double?,
    val rssMiB: Double?
)

class DiagnosticsViewModel(application: Application) : AndroidViewModel(application) {
    private val database = SynapticDatabase.getInstance(application)

    private val _latest = MutableStateFlow<DeviceTelemetryRecord?>(null)
    val latest: StateFlow<DeviceTelemetryRecord?> = _latest

    val history: LiveData<List<DeviceTelemetryRecord>> =
        database.deviceTelemetryDao().observeRecent(30).asLiveData()

    private val _isMonitoring = MutableStateFlow(false)
    val isMonitoring: StateFlow<Boolean> = _isMonitoring

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing

    private val _shizukuReady = MutableStateFlow(false)
    val shizukuReady: StateFlow<Boolean> = _shizukuReady

    private val _topProcesses = MutableStateFlow<List<ProcessSummaryRow>>(emptyList())
    val topProcesses: StateFlow<List<ProcessSummaryRow>> = _topProcesses

    private val _processMessage = MutableStateFlow("Belum ada snapshot proses.")
    val processMessage: StateFlow<String> = _processMessage

    private var samplingJob: Job? = null

    init {
        refreshAccessState()
    }

    fun refreshAccessState() {
        ShizukuHelper.updateState()
        _shizukuReady.value = ShizukuHelper.isShizukuAvailable() && ShizukuHelper.hasPermission()
    }

    fun startMonitoring() {
        if (samplingJob?.isActive == true) return
        _isMonitoring.value = true
        samplingJob = viewModelScope.launch {
            while (isActive) {
                captureTelemetry()
                delay(SAMPLE_INTERVAL_MS)
            }
        }
    }

    fun stopMonitoring() {
        samplingJob?.cancel()
        samplingJob = null
        _isMonitoring.value = false
    }

    fun refreshNow() {
        if (_isRefreshing.value) return
        viewModelScope.launch { captureTelemetry() }
    }

    private suspend fun captureTelemetry() {
        if (_isRefreshing.value) return
        _isRefreshing.value = true
        try {
            val sample = withContext(Dispatchers.IO) {
                DeviceTelemetryCollector.collect(getApplication())
            }
            val record = sample.toRecord()
            withContext(Dispatchers.IO) {
                database.deviceTelemetryDao().insert(record)
                database.deviceTelemetryDao().deleteBefore(
                    System.currentTimeMillis() - HISTORY_RETENTION_MS
                )
            }
            _latest.value = record
        } catch (error: Exception) {
            _processMessage.value = "Pengambilan metrik gagal: " + (error.message ?: error.javaClass.simpleName)
        } finally {
            _isRefreshing.value = false
        }
    }

    fun refreshProcesses() {
        if (!_shizukuReady.value) {
            refreshAccessState()
            _processMessage.value = "Snapshot proses membutuhkan Shizuku aktif dan izin Synaptic."
            return
        }
        if (_isRefreshing.value) return
        _isRefreshing.value = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { ProcessMonitorCollector.collect() }
                if (!result.isSuccess) {
                    _topProcesses.value = emptyList()
                    _processMessage.value = result.output
                    return@launch
                }
                val analysis = JSONObject(ProcessMonitorAnalyzer.analyze(result.output))
                val rows = analysis.optJSONArray("topCpuProcesses")
                val mapped = buildList {
                    if (rows != null) {
                        for (index in 0 until rows.length()) {
                            val row = rows.optJSONObject(index) ?: continue
                            val packages = row.optJSONArray("packages")
                            add(
                                ProcessSummaryRow(
                                    pid = row.optInt("pid", -1),
                                    name = row.optString("name", "unknown"),
                                    packages = packages?.let { array ->
                                        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.joinToString(", ")
                                    }.orEmpty(),
                                    cpuOneCorePercent = row.optDouble("cpuOneCorePercent")
                                        .takeIf { !row.isNull("cpuOneCorePercent") && it.isFinite() },
                                    rssMiB = row.optDouble("rssMiB")
                                        .takeIf { !row.isNull("rssMiB") && it.isFinite() }
                                )
                            )
                        }
                    }
                }
                _topProcesses.value = mapped
                _processMessage.value = "Snapshot selesai: " + analysis.optInt("processCount", 0) + " proses terdeteksi. CPU adalah persentase satu core."
            } catch (error: Exception) {
                _topProcesses.value = emptyList()
                _processMessage.value = "Snapshot proses gagal: " + (error.message ?: error.javaClass.simpleName)
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    override fun onCleared() {
        stopMonitoring()
        super.onCleared()
    }

    companion object {
        private const val SAMPLE_INTERVAL_MS = 60_000L
        private const val HISTORY_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L
    }
}
