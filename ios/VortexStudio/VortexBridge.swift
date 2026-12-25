import Foundation
import SwiftUI

struct VortexChunk: Identifiable, Decodable {
    let id: Int
    let progress_pct: Float
    let speed_bps: UInt64
    let status: String
}

struct VortexPeer: Identifiable, Decodable {
    var id: String { addr }
    let addr: String
    let client: String
    let progress_pct: Float
    let down_bps: UInt64
    let up_bps: UInt64
    let state: String
}

struct VortexTask: Identifiable, Decodable {
    let id: UInt64
    let kind: String
    let name: String
    let resolution: String
    let total_size: UInt64
    let downloaded_bytes: UInt64
    let uploaded_bytes: UInt64
    let download_rate_bps: UInt64
    let upload_rate_bps: UInt64
    let progress_pct: Float
    let eta_seconds: UInt64?
    let status: String
    let save_path: String
    let seeders: UInt32
    let leechers: UInt32
    let sequential: Bool
    let message: String?
    let chunks: [VortexChunk]
    let piece_count: Int
    let piece_states: [UInt8]
    let peers: [VortexPeer]
    let files: [String]
}

struct VortexTasksResponse: Decodable {
    let tasks: [VortexTask]
    let total_download_bps: UInt64
    let total_upload_bps: UInt64
}

struct VortexQuality: Identifiable, Decodable {
    var id: String { url + label }
    let label: String
    let resolution: [UInt32]
    let mime_type: String
    let estimated_size_bytes: UInt64
    let url: String
    let is_hls: Bool
    let has_audio: Bool
    let is_audio_only: Bool
    let audio_url: String?
}

struct VortexPreview: Decodable {
    let ok: Bool
    let error: String?
    let original_url: String?
    let kind: String?
    let title: String?
    let author: String?
    let duration_secs: UInt64?
    let suggested_filename: String?
    let note: String?
    let thumbnail_base64: String?
    let qualities: [VortexQuality]?
}

struct VortexConfig: Codable {
    var download_dir: String
    var default_threads: Int
    var global_download_limit_bps: UInt64
    var global_upload_limit_bps: UInt64
    var bridge_port: UInt16
    var sequential_torrents_default: Bool
    var clipboard_monitor: Bool
    var auto_update: Bool
}

enum TaskFilterOption: String, CaseIterable, Identifiable {
    case all, torrents, streams, active, completed
    var id: String { rawValue }
    var title: String {
        switch self {
        case .all: return "All"
        case .torrents: return "Torrents"
        case .streams: return "Streams"
        case .active: return "Active"
        case .completed: return "Done"
        }
    }
}

final class VortexBridge: ObservableObject {
    @Published var tasks: [VortexTask] = []
    @Published var totalDownBps: UInt64 = 0
    @Published var totalUpBps: UInt64 = 0
    @Published var filter: TaskFilterOption = .all
    @Published var selectedTaskId: UInt64?
    @Published var config: VortexConfig?
    @Published var statusBanner: String?
    @Published var previewLoading = false
    @Published var previewResult: VortexPreview?
    @Published var previewError: String?
    @Published var updateStatus: String?

    private var timer: Timer?

    init() {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
        let dataDir = docs.appendingPathComponent(".vortex", isDirectory: true)
        let dlDir = docs.appendingPathComponent("VortexDownloads", isDirectory: true)
        try? FileManager.default.createDirectory(at: dataDir, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: dlDir, withIntermediateDirectories: true)

        _ = Self.takeCString(vortex_init(dataDir.path, dlDir.path))
        loadConfig()
        startPolling()
    }

    deinit {
        timer?.invalidate()
    }

    private static func takeCString(_ ptr: UnsafeMutablePointer<CChar>?) -> String {
        guard let ptr = ptr else { return "{}" }
        let str = String(cString: ptr)
        vortex_free_string(ptr)
        return str
    }

    private func startPolling() {
        timer = Timer.scheduledTimer(withTimeInterval: 0.35, repeats: true) { [weak self] _ in
            guard let self else { return }
            let raw = Self.takeCString(vortex_get_tasks_json(self.filter.rawValue))
            if let data = raw.data(using: .utf8),
               let decoded = try? JSONDecoder().decode(VortexTasksResponse.self, from: data) {
                DispatchQueue.main.async {
                    self.tasks = decoded.tasks
                    self.totalDownBps = decoded.total_download_bps
                    self.totalUpBps = decoded.total_upload_bps
                }
            }
        }
    }

    func fetchPreview(url: String) {
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        previewLoading = true
        previewError = nil
        previewResult = nil

        DispatchQueue.global(qos: .userInitiated).async {
            let raw = Self.takeCString(vortex_preview_url(trimmed))
            let isYoutube = trimmed.contains("youtube.com") || trimmed.contains("youtu.be")
            if let data = raw.data(using: .utf8),
               let prev = try? JSONDecoder().decode(VortexPreview.self, from: data),
               prev.ok {
                let hasUnlocked = (prev.qualities ?? []).contains { !$0.is_audio_only && !$0.label.contains("[PO-Token Gated]") }
                if isYoutube && !hasUnlocked {
                    YouTubeWebSniffer.sniff(url: trimmed) { sniffedJson in
                        if let json = sniffedJson, !json.isEmpty {
                            _ = Self.takeCString(vortex_report_sniffed_streams(trimmed, json))
                            DispatchQueue.global(qos: .userInitiated).async {
                                let refreshed = Self.takeCString(vortex_preview_url(trimmed))
                                DispatchQueue.main.async {
                                    self.applyPreviewJson(refreshed)
                                }
                            }
                        } else {
                            DispatchQueue.main.async {
                                self.applyPreviewJson(raw)
                            }
                        }
                    }
                    return
                }
            }
            DispatchQueue.main.async {
                self.applyPreviewJson(raw)
            }
        }
    }

    private func applyPreviewJson(_ raw: String) {
        self.previewLoading = false
        guard let data = raw.data(using: .utf8),
              let prev = try? JSONDecoder().decode(VortexPreview.self, from: data) else {
            self.previewError = "Failed to parse preview"
            return
        }
        if prev.ok {
            self.previewResult = prev
        } else {
            self.previewError = prev.error ?? "Preview failed"
        }
    }

    func startStream(url: String, filename: String, resolution: String, knownSize: UInt64, threads: Int, isHls: Bool, referer: String?, audioUrl: String?) {
        var payload: [String: Any] = [
            "url": url,
            "filename": filename,
            "resolution": resolution,
            "known_size": knownSize,
            "threads": max(1, min(16, threads)),
            "is_hls": isHls,
        ]
        if let referer, !referer.isEmpty { payload["referer"] = referer }
        if let audioUrl, !audioUrl.isEmpty { payload["audio_url"] = audioUrl }
        guard let data = try? JSONSerialization.data(withJSONObject: payload),
              let jsonStr = String(data: data, encoding: .utf8) else { return }

        DispatchQueue.global(qos: .userInitiated).async {
            let raw = Self.takeCString(vortex_start_stream(jsonStr))
            DispatchQueue.main.async {
                self.handleActionResponse(raw, successMsg: "Queued download")
            }
        }
    }

    func startMagnet(uri: String, sequential: Bool) {
        DispatchQueue.global(qos: .userInitiated).async {
            let raw = Self.takeCString(vortex_start_magnet(uri.trimmingCharacters(in: .whitespacesAndNewlines), sequential))
            DispatchQueue.main.async {
                self.handleActionResponse(raw, successMsg: "Started Magnet swarm")
            }
        }
    }

    func startTorrentData(_ data: Data, sequential: Bool) {
        DispatchQueue.global(qos: .userInitiated).async {
            let raw = data.withUnsafeBytes { buf -> String in
                guard let base = buf.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return "{}" }
                return Self.takeCString(vortex_start_torrent_bytes(base, UInt(buf.count), sequential))
            }
            DispatchQueue.main.async {
                self.handleActionResponse(raw, successMsg: "Started Torrent")
            }
        }
    }

    private func handleActionResponse(_ raw: String, successMsg: String) {
        guard let data = raw.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
        if (obj["ok"] as? Bool) == true {
            if let id = obj["id"] as? UInt64 { selectedTaskId = id }
            statusBanner = successMsg
        } else {
            statusBanner = (obj["error"] as? String) ?? "Action failed"
        }
    }

    func pauseTask(_ id: UInt64) { _ = vortex_pause_task(id) }
    func resumeTask(_ id: UInt64) { _ = vortex_resume_task(id) }
    func toggleSequential(_ id: UInt64) { _ = vortex_toggle_sequential(id) }
    func removeTask(_ id: UInt64, deleteFiles: Bool) {
        _ = vortex_remove_task(id, deleteFiles)
        if selectedTaskId == id { selectedTaskId = nil }
    }

    func loadConfig() {
        let raw = Self.takeCString(vortex_get_config_json())
        if let data = raw.data(using: .utf8),
           let cfg = try? JSONDecoder().decode(VortexConfig.self, from: data) {
            self.config = cfg
        }
    }

    func saveConfig(_ cfg: VortexConfig) {
        guard let data = try? JSONEncoder().encode(cfg),
              let str = String(data: data, encoding: .utf8) else { return }
        _ = Self.takeCString(vortex_update_config(str))
        self.config = cfg
        self.statusBanner = "Settings saved"
    }

    func checkUpdates() {
        let cur = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
        updateStatus = "Checking GitHub Releases..."
        DispatchQueue.global(qos: .utility).async {
            let raw = Self.takeCString(vortex_check_update(cur))
            DispatchQueue.main.async {
                guard let data = raw.data(using: .utf8),
                      let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                    self.updateStatus = "Update check failed"
                    return
                }
                if (obj["ok"] as? Bool) != true {
                    self.updateStatus = (obj["error"] as? String) ?? "Update check failed"
                } else if (obj["update_available"] as? Bool) == true {
                    let latest = obj["latest_version"] as? String ?? ""
                    self.updateStatus = "Update available: v\(latest)"
                } else {
                    self.updateStatus = "Vortex Studio v\(cur) is up to date"
                }
            }
        }
    }
}

func formatBytes(_ bytes: UInt64) -> String {
    ByteCountFormatter.string(fromByteCount: Int64(bytes), countStyle: .file)
}

func formatSpeed(_ bps: UInt64) -> String {
    bps == 0 ? "0 B/s" : "\(formatBytes(bps))/s"
}
