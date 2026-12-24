import SwiftUI

@main
struct VortexStudioApp: App {
    @StateObject private var bridge = VortexBridge()
    @Environment(\.scenePhase) private var scenePhase
    @State private var incomingUrl: String?
    @State private var incomingMagnet: String?
    @State private var lastSeenClip = ""

    var body: some Scene {
        WindowGroup {
            ContentView(incomingUrl: $incomingUrl, incomingMagnet: $incomingMagnet)
                .environmentObject(bridge)
                .onOpenURL { url in
                    if url.scheme == "magnet" {
                        bridge.startMagnet(uri: url.absoluteString, sequential: bridge.config?.sequential_torrents_default ?? false)
                    } else if url.isFileURL {
                        if url.startAccessingSecurityScopedResource() {
                            defer { url.stopAccessingSecurityScopedResource() }
                            if let data = try? Data(contentsOf: url) {
                                bridge.startTorrentData(data, sequential: bridge.config?.sequential_torrents_default ?? false)
                            }
                        }
                    }
                }
                .onChange(of: scenePhase) { phase in
                    if phase == .active, bridge.config?.clipboard_monitor != false {
                        if let str = UIPasteboard.general.string?.trimmingCharacters(in: .whitespacesAndNewlines),
                           !str.isEmpty, str != lastSeenClip {
                            lastSeenClip = str
                            if str.starts(with: "magnet:?") {
                                incomingMagnet = str
                            } else if str.starts(with: "http://") || str.starts(with: "https://") {
                                incomingUrl = str
                            }
                        }
                    }
                }
        }
    }
}
