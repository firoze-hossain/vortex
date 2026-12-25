package com.vortex.studio.core

import android.app.Application
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

enum class TaskFilterTab(val key: String, val label: String) {
    ALL("all", "All"),
    TORRENTS("torrents", "Torrents"),
    STREAMS("streams", "Streams"),
    ACTIVE("active", "Active"),
    COMPLETED("completed", "Done"),
}

sealed interface PreviewLoadState {
    data object Idle : PreviewLoadState
    data object Loading : PreviewLoadState
    data class Ready(val preview: MediaPreviewUi) : PreviewLoadState
    data class Error(val message: String) : PreviewLoadState
}

class VortexViewModel(app: Application) : AndroidViewModel(app) {
    private val _tasks = MutableStateFlow<List<TaskUi>>(emptyList())
    val tasks: StateFlow<List<TaskUi>> = _tasks.asStateFlow()

    private val _totalDownBps = MutableStateFlow(0L)
    val totalDownBps: StateFlow<Long> = _totalDownBps.asStateFlow()

    private val _totalUpBps = MutableStateFlow(0L)
    val totalUpBps: StateFlow<Long> = _totalUpBps.asStateFlow()

    private val _activeFilter = MutableStateFlow(TaskFilterTab.ALL)
    val activeFilter: StateFlow<TaskFilterTab> = _activeFilter.asStateFlow()

    private val _selectedTaskId = MutableStateFlow<Long?>(null)
    val selectedTaskId: StateFlow<Long?> = _selectedTaskId.asStateFlow()

    private val _previewState = MutableStateFlow<PreviewLoadState>(PreviewLoadState.Idle)
    val previewState: StateFlow<PreviewLoadState> = _previewState.asStateFlow()

    private val _config = MutableStateFlow<VortexConfigUi?>(null)
    val config: StateFlow<VortexConfigUi?> = _config.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _updateMessage = MutableStateFlow<String?>(null)
    val updateMessage: StateFlow<String?> = _updateMessage.asStateFlow()

    init {
        val dataDir = File(app.filesDir, "vortex").apply { mkdirs() }.absolutePath
        val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dlDir = File(publicDownloads, "Vortex").apply { mkdirs() }.absolutePath

        viewModelScope.launch(Dispatchers.IO) {
            VortexNative.init(dataDir, dlDir)
            loadConfigInternal()
            while (true) {
                val raw = VortexNative.getTasksJson(_activeFilter.value.key)
                val (list, dl, ul) = parseTasksResponse(raw)
                _tasks.value = list
                _totalDownBps.value = dl
                _totalUpBps.value = ul
                delay(350)
            }
        }
    }

    fun setFilter(tab: TaskFilterTab) {
        _activeFilter.value = tab
    }

    fun selectTask(id: Long?) {
        _selectedTaskId.value = id
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun resetPreview() {
        _previewState.value = PreviewLoadState.Idle
    }

    fun fetchPreview(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        _previewState.value = PreviewLoadState.Loading
        viewModelScope.launch(Dispatchers.IO) {
            val raw = VortexNative.previewUrl(trimmed)
            val parsed = parsePreviewResponse(raw)
            val prev = parsed.getOrNull()
            val isYoutube = trimmed.contains("youtube.com") || trimmed.contains("youtu.be")
            val hasUnlockedVideo = prev?.qualities?.any {
                !it.isAudioOnly && !it.label.contains("[PO-Token Gated]")
            } == true

            if (isYoutube && !hasUnlockedVideo) {
                val sniffedJson = YouTubeWebSniffer.sniff(getApplication(), trimmed)
                if (!sniffedJson.isNullOrBlank()) {
                    VortexNative.reportSniffedStreams(trimmed, sniffedJson)
                    val refreshed = parsePreviewResponse(VortexNative.previewUrl(trimmed))
                    refreshed.fold(
                        onSuccess = { _previewState.value = PreviewLoadState.Ready(it) },
                        onFailure = { _previewState.value = PreviewLoadState.Error(it.message ?: "Preview failed") },
                    )
                    return@launch
                }
            }

            parsed.fold(
                onSuccess = { _previewState.value = PreviewLoadState.Ready(it) },
                onFailure = { _previewState.value = PreviewLoadState.Error(it.message ?: "Preview failed") },
            )
        }
    }

    fun startStream(
        url: String,
        filename: String,
        resolution: String,
        knownSize: Long,
        threads: Int,
        isHls: Boolean,
        referer: String?,
        audioUrl: String?,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val req = JSONObject().apply {
                put("url", url)
                put("filename", filename)
                put("resolution", resolution)
                put("known_size", knownSize)
                put("threads", threads.coerceIn(1, 16))
                put("is_hls", isHls)
                if (!referer.isNullOrBlank()) put("referer", referer)
                if (!audioUrl.isNullOrBlank()) put("audio_url", audioUrl)
            }
            val resp = runCatching { JSONObject(VortexNative.startStream(req.toString())) }.getOrNull()
            if (resp?.optBoolean("ok") == true) {
                _selectedTaskId.value = resp.optLong("id")
                _statusBanner.value = "Queued: ${resp.optString("filename", filename)}"
            } else {
                _statusBanner.value = resp?.optString("error", "Failed to start download")
            }
        }
    }

    fun startMagnet(uri: String, sequential: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val resp = runCatching { JSONObject(VortexNative.startMagnet(uri.trim(), sequential)) }.getOrNull()
            if (resp?.optBoolean("ok") == true) {
                _selectedTaskId.value = resp.optLong("id")
                _statusBanner.value = "Started Magnet swarm"
            } else {
                _statusBanner.value = resp?.optString("error", "Invalid magnet URI")
            }
        }
    }

    fun startTorrentBytes(bytes: ByteArray, sequential: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val resp = runCatching { JSONObject(VortexNative.startTorrentBytes(bytes, sequential)) }.getOrNull()
            if (resp?.optBoolean("ok") == true) {
                _selectedTaskId.value = resp.optLong("id")
                _statusBanner.value = "Started Torrent download"
            } else {
                _statusBanner.value = resp?.optString("error", "Invalid .torrent file")
            }
        }
    }

    fun pauseTask(id: Long) = viewModelScope.launch(Dispatchers.IO) { VortexNative.pauseTask(id) }
    fun resumeTask(id: Long) = viewModelScope.launch(Dispatchers.IO) { VortexNative.resumeTask(id) }
    fun removeTask(id: Long, deleteFiles: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        VortexNative.removeTask(id, deleteFiles)
        if (_selectedTaskId.value == id) _selectedTaskId.value = null
    }
    fun toggleSequential(id: Long) = viewModelScope.launch(Dispatchers.IO) { VortexNative.toggleSequential(id) }

    fun saveConfig(
        threads: Int,
        downloadLimitKbps: Long,
        sequentialDefault: Boolean,
        clipboardMonitor: Boolean,
        autoUpdate: Boolean,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val base = _config.value?.rawJson ?: JSONObject(VortexNative.getConfigJson())
            base.put("default_threads", threads.coerceIn(1, 16))
            base.put("global_download_limit_bps", downloadLimitKbps.coerceAtLeast(0L) * 1024L)
            base.put("sequential_torrents_default", sequentialDefault)
            base.put("clipboard_monitor", clipboardMonitor)
            base.put("auto_update", autoUpdate)
            VortexNative.updateConfig(base.toString())
            loadConfigInternal()
            _statusBanner.value = "Settings saved"
        }
    }

    fun checkForUpdates(currentVersion: String) {
        _updateMessage.value = "Checking GitHub Releases..."
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching { JSONObject(VortexNative.checkUpdate(currentVersion)) }.getOrNull()
            _updateMessage.value = when {
                res == null -> "Update check failed"
                !res.optBoolean("ok") -> res.optString("error", "Update check failed")
                res.optBoolean("update_available") -> "Update available: v${res.optString("latest_version")} (${res.optString("release_url")})"
                else -> "Vortex Studio v$currentVersion is up to date"
            }
        }
    }

    private fun loadConfigInternal() {
        val raw = runCatching { JSONObject(VortexNative.getConfigJson()) }.getOrNull() ?: return
        _config.value = VortexConfigUi(
            downloadDir = raw.optString("download_dir", ""),
            defaultThreads = raw.optInt("default_threads", 8),
            globalDownloadLimitBps = raw.optLong("global_download_limit_bps", 0L),
            sequentialTorrentsDefault = raw.optBoolean("sequential_torrents_default", false),
            clipboardMonitor = raw.optBoolean("clipboard_monitor", true),
            autoUpdate = raw.optBoolean("auto_update", true),
            rawJson = raw,
        )
    }
}
