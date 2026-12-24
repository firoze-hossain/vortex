package com.vortex.studio.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class ChunkUi(
    val id: Int,
    val progressPct: Float,
    val speedBps: Long,
    val status: String,
)

data class PeerUi(
    val addr: String,
    val client: String,
    val progressPct: Float,
    val downBps: Long,
    val upBps: Long,
    val state: String,
)

data class TaskUi(
    val id: Long,
    val kind: String,
    val name: String,
    val resolution: String,
    val totalSize: Long,
    val downloadedBytes: Long,
    val uploadedBytes: Long,
    val downloadRateBps: Long,
    val uploadRateBps: Long,
    val progressPct: Float,
    val etaSeconds: Long?,
    val status: String,
    val savePath: String,
    val seeders: Int,
    val leechers: Int,
    val sequential: Boolean,
    val message: String?,
    val chunks: List<ChunkUi>,
    val pieceCount: Int,
    val pieceStates: List<Int>,
    val peers: List<PeerUi>,
    val files: List<String>,
)

data class QualityUi(
    val label: String,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val estimatedSizeBytes: Long,
    val url: String,
    val isHls: Boolean,
    val hasAudio: Boolean,
    val isAudioOnly: Boolean,
    val audioUrl: String?,
)

data class MediaPreviewUi(
    val originalUrl: String,
    val kind: String,
    val title: String,
    val author: String?,
    val durationSecs: Long?,
    val sourceDomain: String,
    val suggestedFilename: String,
    val resumable: Boolean,
    val note: String?,
    val thumbnail: Bitmap?,
    val qualities: List<QualityUi>,
)

data class VortexConfigUi(
    val downloadDir: String,
    val defaultThreads: Int,
    val globalDownloadLimitBps: Long,
    val sequentialTorrentsDefault: Boolean,
    val clipboardMonitor: Boolean,
    val autoUpdate: Boolean,
    val rawJson: JSONObject,
)

fun parseTasksResponse(raw: String): Triple<List<TaskUi>, Long, Long> {
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return Triple(emptyList(), 0L, 0L)
    val arr = root.optJSONArray("tasks") ?: JSONArray()
    val list = ArrayList<TaskUi>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val chunksArr = o.optJSONArray("chunks") ?: JSONArray()
        val chunks = (0 until chunksArr.length()).mapNotNull { idx ->
            chunksArr.optJSONObject(idx)?.let { c ->
                ChunkUi(
                    id = c.optInt("id"),
                    progressPct = c.optDouble("progress_pct", 0.0).toFloat(),
                    speedBps = c.optLong("speed_bps", 0L),
                    status = c.optString("status", "Pending"),
                )
            }
        }
        val piecesArr = o.optJSONArray("piece_states") ?: JSONArray()
        val pieceStates = (0 until piecesArr.length()).map { piecesArr.optInt(it, 0) }
        val peersArr = o.optJSONArray("peers") ?: JSONArray()
        val peers = (0 until peersArr.length()).mapNotNull { idx ->
            peersArr.optJSONObject(idx)?.let { p ->
                PeerUi(
                    addr = p.optString("addr"),
                    client = p.optString("client"),
                    progressPct = p.optDouble("progress_pct", 0.0).toFloat(),
                    downBps = p.optLong("down_bps", 0L),
                    upBps = p.optLong("up_bps", 0L),
                    state = p.optString("state"),
                )
            }
        }
        val filesArr = o.optJSONArray("files") ?: JSONArray()
        val files = (0 until filesArr.length()).map { filesArr.optString(it) }

        list.add(
            TaskUi(
                id = o.optLong("id"),
                kind = o.optString("kind", "stream"),
                name = o.optString("name", "Download"),
                resolution = o.optString("resolution", ""),
                totalSize = o.optLong("total_size", 0L),
                downloadedBytes = o.optLong("downloaded_bytes", 0L),
                uploadedBytes = o.optLong("uploaded_bytes", 0L),
                downloadRateBps = o.optLong("download_rate_bps", 0L),
                uploadRateBps = o.optLong("upload_rate_bps", 0L),
                progressPct = o.optDouble("progress_pct", 0.0).toFloat(),
                etaSeconds = if (o.has("eta_seconds") && !o.isNull("eta_seconds")) o.optLong("eta_seconds") else null,
                status = o.optString("status", "Queued"),
                savePath = o.optString("save_path", ""),
                seeders = o.optInt("seeders", 0),
                leechers = o.optInt("leechers", 0),
                sequential = o.optBoolean("sequential", false),
                message = if (o.has("message") && !o.isNull("message")) o.optString("message") else null,
                chunks = chunks,
                pieceCount = o.optInt("piece_count", 0),
                pieceStates = pieceStates,
                peers = peers,
                files = files,
            )
        )
    }
    return Triple(
        list,
        root.optLong("total_download_bps", 0L),
        root.optLong("total_upload_bps", 0L),
    )
}

fun parsePreviewResponse(raw: String): Result<MediaPreviewUi> {
    val o = runCatching { JSONObject(raw) }.getOrElse {
        return Result.failure(IllegalStateException("Invalid preview JSON"))
    }
    if (!o.optBoolean("ok", false)) {
        return Result.failure(IllegalStateException(o.optString("error", "Preview failed")))
    }
    val thumbBmp = o.optString("thumbnail_base64", "").takeIf { it.isNotEmpty() }?.let { b64 ->
        runCatching {
            val decoded = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(decoded, 0, decoded.size)
        }.getOrNull()
    }
    val qArr = o.optJSONArray("qualities") ?: JSONArray()
    val qualities = (0 until qArr.length()).mapNotNull { idx ->
        qArr.optJSONObject(idx)?.let { q ->
            val resArr = q.optJSONArray("resolution")
            QualityUi(
                label = q.optString("label", "Stream"),
                width = resArr?.optInt(0, 0) ?: 0,
                height = resArr?.optInt(1, 0) ?: 0,
                mimeType = q.optString("mime_type", "video/mp4"),
                estimatedSizeBytes = q.optLong("estimated_size_bytes", 0L),
                url = q.optString("url", ""),
                isHls = q.optBoolean("is_hls", false),
                hasAudio = q.optBoolean("has_audio", true),
                isAudioOnly = q.optBoolean("is_audio_only", false),
                audioUrl = if (q.has("audio_url") && !q.isNull("audio_url")) q.optString("audio_url") else null,
            )
        }
    }
    return Result.success(
        MediaPreviewUi(
            originalUrl = o.optString("original_url", ""),
            kind = o.optString("kind", "DirectFile"),
            title = o.optString("title", "Download"),
            author = if (o.has("author") && !o.isNull("author")) o.optString("author") else null,
            durationSecs = if (o.has("duration_secs") && !o.isNull("duration_secs")) o.optLong("duration_secs") else null,
            sourceDomain = o.optString("source_domain", ""),
            suggestedFilename = o.optString("suggested_filename", "download.mp4"),
            resumable = o.optBoolean("resumable", true),
            note = if (o.has("note") && !o.isNull("note")) o.optString("note") else null,
            thumbnail = thumbBmp,
            qualities = qualities,
        )
    )
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    return when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%d KB", bytes / 1024L)
        else -> "$bytes B"
    }
}

fun formatSpeed(bps: Long): String = if (bps <= 0L) "0 B/s" else "${formatBytes(bps)}/s"

fun formatEta(secs: Long?): String {
    if (secs == null || secs <= 0L) return "--"
    val h = secs / 3600
    val m = (secs % 3600) / 60
    val s = secs % 60
    return if (h > 0) String.format(Locale.US, "%dh %02dm", h, m)
    else if (m > 0) String.format(Locale.US, "%dm %02ds", m, s)
    else "${s}s"
}
