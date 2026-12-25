import SwiftUI
import UniformTypeIdentifiers

struct ContentView: View {
    @EnvironmentObject var bridge: VortexBridge
    @Environment(\.horizontalSizeClass) private var hSizeClass

    @Binding var incomingUrl: String?
    @Binding var incomingMagnet: String?

    @State private var showAddUrl = false
    @State private var urlText = ""
    @State private var showAddTorrent = false
    @State private var magnetText = ""
    @State private var showSettings = false

    private var selectedTask: VortexTask? {
        bridge.tasks.first { $0.id == bridge.selectedTaskId }
    }

    var body: some View {
        Group {
            if hSizeClass == .regular {
                NavigationSplitView {
                    taskListView
                } detail: {
                    if let task = selectedTask {
                        InspectorView(task: task)
                    } else {
                        Text("Select a download to inspect threads, pieces, and peers.")
                            .foregroundColor(.secondary)
                    }
                }
            } else {
                NavigationStack {
                    taskListView
                        .sheet(item: Binding(
                            get: { selectedTask },
                            set: { bridge.selectedTaskId = $0?.id }
                        )) { task in
                            NavigationStack {
                                InspectorView(task: task)
                                    .toolbar {
                                        ToolbarItem(placement: .confirmationAction) {
                                            Button("Done") { bridge.selectedTaskId = nil }
                                        }
                                    }
                            }
                        }
                }
            }
        }
        .preferredColorScheme(.dark)
        .onChange(of: incomingUrl) { newVal in
            if let u = newVal, !u.isEmpty {
                urlText = u
                showAddUrl = true
                bridge.fetchPreview(url: u)
                incomingUrl = nil
            }
        }
        .onChange(of: incomingMagnet) { newVal in
            if let m = newVal, !m.isEmpty {
                magnetText = m
                showAddTorrent = true
                incomingMagnet = nil
            }
        }
        .sheet(isPresented: $showAddUrl) {
            AddUrlSheet(urlText: $urlText)
                .environmentObject(bridge)
        }
        .sheet(isPresented: $showAddTorrent) {
            AddTorrentSheet(magnetText: $magnetText)
                .environmentObject(bridge)
        }
        .sheet(isPresented: $showSettings) {
            SettingsSheet()
                .environmentObject(bridge)
        }
    }

    private var taskListView: some View {
        VStack(spacing: 0) {
            Picker("Filter", selection: $bridge.filter) {
                ForEach(TaskFilterOption.allCases) { opt in
                    Text(opt.title).tag(opt)
                }
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            .padding(.vertical, 8)

            if bridge.tasks.isEmpty {
                Spacer()
                VStack(spacing: 12) {
                    Image(systemName: "arrow.down.circle.fill")
                        .font(.system(size: 48))
                        .foregroundColor(.cyan)
                    Text("Ready for High-Speed Downloads")
                        .font(.headline)
                    Text("Paste any video/file URL or open a Magnet / .torrent file.")
                        .font(.caption)
                        .foregroundColor(.secondary)
                        .multilineTextAlignment(.center)
                    HStack {
                        Button("+ Add URL") { showAddUrl = true }
                            .buttonStyle(.borderedProminent)
                        Button("+ Torrent") { showAddTorrent = true }
                            .buttonStyle(.bordered)
                    }
                }
                .padding()
                Spacer()
            } else {
                List(bridge.tasks) { task in
                    TaskRowView(task: task)
                        .contentShape(Rectangle())
                        .onTapGesture { bridge.selectedTaskId = task.id }
                }
                .listStyle(.plain)
            }
        }
        .navigationTitle("Vortex Studio")
        .toolbar {
            ToolbarItemGroup(placement: .navigationBarLeading) {
                Text("↓ \(formatSpeed(bridge.totalDownBps))")
                    .font(.caption.monospacedDigit())
                    .foregroundColor(.cyan)
            }
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                Button { showAddTorrent = true } label: { Image(systemName: "dot.radiowaves.left.and.right") }
                Button { showAddUrl = true } label: { Image(systemName: "plus.circle.fill") }
                Button { showSettings = true } label: { Image(systemName: "gearshape") }
            }
        }
    }
}

struct TaskRowView: View {
    @EnvironmentObject var bridge: VortexBridge
    let task: VortexTask

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(task.kind == "torrent" ? "TORRENT" : "STREAM")
                    .font(.caption2.bold())
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background((task.kind == "torrent" ? Color.orange : Color.cyan).opacity(0.2))
                    .foregroundColor(task.kind == "torrent" ? .orange : .cyan)
                    .cornerRadius(4)
                Text(task.name)
                    .font(.subheadline.bold())
                    .lineLimit(1)
                Spacer()
                Button {
                    if task.status == "Paused" { bridge.resumeTask(task.id) }
                    else { bridge.pauseTask(task.id) }
                } label: {
                    Image(systemName: task.status == "Paused" ? "play.fill" : "pause.fill")
                }
                .buttonStyle(.borderless)
            }
            ProgressView(value: Double(min(max(task.progress_pct / 100.0, 0), 1)))
                .tint(task.status == "Error" ? .red : (task.status == "Completed" || task.status == "Seeding" ? .green : .cyan))
            HStack {
                Text("\(String(format: "%.1f", task.progress_pct))% • \(formatBytes(task.downloaded_bytes)) / \(formatBytes(task.total_size))")
                Spacer()
                Text("\(task.status) • \(formatSpeed(task.download_rate_bps))")
            }
            .font(.caption2)
            .foregroundColor(.secondary)
        }
        .padding(.vertical, 4)
    }
}

struct InspectorView: View {
    @EnvironmentObject var bridge: VortexBridge
    let task: VortexTask

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text(task.name).font(.headline)
                Text("Status: \(task.status) • \(formatBytes(task.downloaded_bytes)) / \(formatBytes(task.total_size))")
                    .font(.caption).foregroundColor(.secondary)

                HStack {
                    Button(task.status == "Paused" ? "Resume" : "Pause") {
                        if task.status == "Paused" { bridge.resumeTask(task.id) }
                        else { bridge.pauseTask(task.id) }
                    }
                    .buttonStyle(.borderedProminent)

                    if task.kind == "torrent" {
                        Button(task.sequential ? "Sequential: ON" : "Rarest-First") {
                            bridge.toggleSequential(task.id)
                        }
                        .buttonStyle(.bordered)
                    }

                    if (task.status == "Completed" || task.status == "Seeding"),
                       FileManager.default.fileExists(atPath: task.save_path) {
                        ShareLink(item: URL(fileURLWithPath: task.save_path)) {
                            Label("Share/Open", systemImage: "square.and.arrow.up")
                        }
                        .buttonStyle(.bordered)
                    }

                    Button("Delete", role: .destructive) {
                        bridge.removeTask(task.id, deleteFiles: true)
                    }
                    .buttonStyle(.bordered)
                }

                if task.kind == "stream" && !task.chunks.isEmpty {
                    Text("IDM Threads (\(task.chunks.count))").font(.subheadline.bold())
                    ForEach(task.chunks) { c in
                        HStack {
                            Text("T\(c.id + 1)").font(.caption2).frame(width: 28, alignment: .leading)
                            ProgressView(value: Double(min(max(c.progress_pct / 100.0, 0), 1)))
                            Text("\(Int(c.progress_pct))%").font(.caption2).frame(width: 36, alignment: .trailing)
                        }
                    }
                }

                if task.kind == "torrent" {
                    Text("Swarm: \(task.seeders) seeders • \(task.leechers) leechers • \(task.peers.count) peers")
                        .font(.subheadline.bold())
                    if !task.peers.isEmpty {
                        ForEach(task.peers.prefix(12)) { p in
                            HStack {
                                Text("\(p.addr) (\(p.client))").font(.caption2).lineLimit(1)
                                Spacer()
                                Text("\(formatSpeed(p.down_bps)) • \(p.state)").font(.caption2).foregroundColor(.cyan)
                            }
                        }
                    }
                }
            }
            .padding()
        }
        .navigationTitle("Inspector")
    }
}

struct AddUrlSheet: View {
    @EnvironmentObject var bridge: VortexBridge
    @Environment(\.dismiss) private var dismiss
    @Binding var urlText: String
    @State private var threads: Double = 8
    @State private var selectedIdx = 0

    var body: some View {
        NavigationStack {
            Form {
                Section("URL") {
                    TextField("https://...", text: $urlText)
                        .textInputAutocapitalization(.never)
                        .keyboardType(.URL)
                    HStack {
                        Button("Get Preview") { bridge.fetchPreview(url: urlText) }
                            .disabled(urlText.trimmingCharacters(in: .whitespaces).isEmpty)
                        Spacer()
                        Button("Direct") {
                            bridge.startStream(url: urlText, filename: "", resolution: "Direct", knownSize: 0, threads: Int(threads), isHls: urlText.contains(".m3u8"), referer: nil, audioUrl: nil)
                            dismiss()
                        }
                        .disabled(!urlText.starts(with: "http"))
                    }
                }

                Section("Acceleration") {
                    Stepper("IDM Threads: \(Int(threads))", value: $threads, in: 1...16)
                }

                if bridge.previewLoading {
                    Section { ProgressView("Resolving video qualities...") }
                } else if let err = bridge.previewError {
                    Section { Text(err).foregroundColor(.red) }
                } else if let prev = bridge.previewResult {
                    Section(prev.title ?? "Qualities") {
                        if let b64 = prev.thumbnail_base64,
                           let data = Data(base64Encoded: b64),
                           let uiImg = UIImage(data: data) {
                            Image(uiImage: uiImg)
                                .resizable()
                                .aspectRatio(contentMode: .fill)
                                .frame(height: 150)
                                .clipped()
                                .cornerRadius(8)
                        }
                        if let rawQs = prev.qualities {
                            let unlocked = rawQs.filter { !$0.label.contains("[PO-Token Gated]") }
                            let qs = unlocked.isEmpty ? rawQs : unlocked
                            ForEach(Array(qs.enumerated()), id: \.offset) { idx, q in
                                let isGated = q.label.contains("[PO-Token Gated]")
                                HStack {
                                    VStack(alignment: .leading) {
                                        Text(q.label)
                                            .font(.subheadline)
                                            .foregroundColor(isGated ? .secondary : .primary)
                                        Text(isGated ? "Blocked by YouTube PO-Token" : (q.estimated_size_bytes > 0 ? formatBytes(q.estimated_size_bytes) : q.mime_type))
                                            .font(.caption)
                                            .foregroundColor(isGated ? .orange : .secondary)
                                    }
                                    Spacer()
                                    if idx == selectedIdx {
                                        Image(systemName: "checkmark.circle.fill").foregroundColor(.cyan)
                                    }
                                }
                                .contentShape(Rectangle())
                                .onTapGesture { selectedIdx = idx }
                            }
                        }
                    }
                }
            }
            .navigationTitle("Add URL / Video")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Download") {
                        if let prev = bridge.previewResult, let rawQs = prev.qualities, !rawQs.isEmpty {
                            let unlocked = rawQs.filter { !$0.label.contains("[PO-Token Gated]") }
                            let qs = unlocked.isEmpty ? rawQs : unlocked
                            let q = qs[min(selectedIdx, qs.count - 1)]
                            bridge.startStream(
                                url: q.url,
                                filename: prev.suggested_filename ?? "video.mp4",
                                resolution: q.label,
                                knownSize: q.estimated_size_bytes,
                                threads: Int(threads),
                                isHls: q.is_hls,
                                referer: prev.original_url,
                                audioUrl: q.audio_url
                            )
                            dismiss()
                        }
                    }
                    .disabled({
                        let rawQs = bridge.previewResult?.qualities ?? []
                        let unlocked = rawQs.filter { !$0.label.contains("[PO-Token Gated]") }
                        let qs = unlocked.isEmpty ? rawQs : unlocked
                        if qs.isEmpty { return true }
                        return qs[min(selectedIdx, qs.count - 1)].label.contains("[PO-Token Gated]")
                    }())
                }
            }
        }
    }
}

struct AddTorrentSheet: View {
    @EnvironmentObject var bridge: VortexBridge
    @Environment(\.dismiss) private var dismiss
    @Binding var magnetText: String
    @State private var sequential = false
    @State private var showFileImporter = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Magnet URI") {
                    TextField("magnet:?xt=urn:btih:...", text: $magnetText)
                        .textInputAutocapitalization(.never)
                }
                Section {
                    Button("Browse .torrent file...") { showFileImporter = true }
                    Toggle("Sequential Streaming Mode", isOn: $sequential)
                }
            }
            .navigationTitle("Add Torrent / Magnet")
            .fileImporter(isPresented: $showFileImporter, allowedContentTypes: [UTType.data]) { res in
                if case .success(let url) = res,
                   url.startAccessingSecurityScopedResource() {
                    defer { url.stopAccessingSecurityScopedResource() }
                    if let data = try? Data(contentsOf: url) {
                        bridge.startTorrentData(data, sequential: sequential)
                        dismiss()
                    }
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Start") {
                        bridge.startMagnet(uri: magnetText, sequential: sequential)
                        dismiss()
                    }
                    .disabled(!magnetText.trimmingCharacters(in: .whitespaces).starts(with: "magnet:"))
                }
            }
        }
    }
}

struct SettingsSheet: View {
    @EnvironmentObject var bridge: VortexBridge
    @Environment(\.dismiss) private var dismiss
    @State private var threads = 8
    @State private var seqDefault = false
    @State private var clipMonitor = true
    @State private var autoUpdate = true

    var body: some View {
        NavigationStack {
            Form {
                Section("Engine") {
                    Stepper("Default Threads: \(threads)", value: $threads, in: 1...16)
                    Toggle("Sequential Torrents Default", isOn: $seqDefault)
                    Toggle("Clipboard Auto-Capture", isOn: $clipMonitor)
                    Toggle("Check GitHub Updates", isOn: $autoUpdate)
                }
                Section("Updates") {
                    Button("Check for Updates Now") { bridge.checkUpdates() }
                    if let msg = bridge.updateStatus {
                        Text(msg).font(.caption).foregroundColor(.cyan)
                    }
                }
            }
            .navigationTitle("Settings")
            .onAppear {
                if let cfg = bridge.config {
                    threads = cfg.default_threads
                    seqDefault = cfg.sequential_torrents_default
                    clipMonitor = cfg.clipboard_monitor
                    autoUpdate = cfg.auto_update
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        if var cfg = bridge.config {
                            cfg.default_threads = threads
                            cfg.sequential_torrents_default = seqDefault
                            cfg.clipboard_monitor = clipMonitor
                            cfg.auto_update = autoUpdate
                            bridge.saveConfig(cfg)
                        }
                        dismiss()
                    }
                }
            }
        }
    }
}
