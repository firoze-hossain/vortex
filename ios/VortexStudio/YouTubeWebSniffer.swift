import Foundation
import UIKit
import WebKit

final class YouTubeWebSniffer: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
    private var webView: WKWebView?
    private var completion: ((String?) -> Void)?
    private var captured: [String: [String: Any]] = [:]
    private var timeoutWork: DispatchWorkItem?

    static func sniff(url: String, completion: @escaping (String?) -> Void) {
        DispatchQueue.main.async {
            let sniffer = YouTubeWebSniffer()
            sniffer.start(url: url, completion: completion)
        }
    }

    private func start(url: String, completion: @escaping (String?) -> Void) {
        self.completion = completion

        let js = """
        (function() {
          try {
            Object.defineProperty(window, 'MediaSource', { get: function() { return undefined; } });
            Object.defineProperty(window, 'ManagedMediaSource', { get: function() { return undefined; } });
          } catch(e) {
            window.MediaSource = undefined;
            window.ManagedMediaSource = undefined;
          }
          function report(u) {
            if (typeof u === 'string' && (u.indexOf('googlevideo.com/videoplayback') !== -1 || u.indexOf('.m3u8') !== -1)) {
              try { window.webkit.messageHandlers.vortexSniff.postMessage(u); } catch(e) {}
            }
          }
          var origFetch = window.fetch;
          window.fetch = function(input) {
            try { report(typeof input === 'string' ? input : (input && input.url)); } catch(e) {}
            return origFetch.apply(this, arguments);
          };
          var origOpen = XMLHttpRequest.prototype.open;
          XMLHttpRequest.prototype.open = function(m, u) {
            try { report(u); } catch(e) {}
            return origOpen.apply(this, arguments);
          };
          setInterval(function() {
            if (window.performance && performance.getEntriesByType) {
              var entries = performance.getEntriesByType('resource');
              for (var i = 0; i < entries.length; i++) { report(entries[i].name); }
            }
            var mp = document.getElementById('movie_player');
            if (mp && mp.mute && mp.playVideo) {
              try {
                mp.mute();
                mp.playVideo();
                if (mp.setPlaybackQualityRange) {
                  var qs = ['hd1080', 'hd720', 'large', 'medium'];
                  window.__vq = (window.__vq || 0);
                  var q = qs[window.__vq % qs.length];
                  window.__vq++;
                  mp.setPlaybackQualityRange(q, q);
                }
              } catch(e) {}
            }
            var v = document.querySelector('video');
            if (v) {
              v.muted = true;
              if (v.paused) {
                v.play().catch(function(){});
                var btn = document.querySelector('.ytp-large-play-button,.player-control-play-pause-icon,button[aria-label*="Play"]');
                if (btn) btn.click();
              }
              if (v.currentSrc && v.currentSrc.indexOf('http') === 0) { report(v.currentSrc); }
            }
          }, 500);
        })();
        """

        let ucc = WKUserContentController()
        ucc.add(self, name: "vortexSniff")
        ucc.addUserScript(WKUserScript(source: js, injectionTime: .atDocumentStart, forMainFrameOnly: false))

        let cfg = WKWebViewConfiguration()
        cfg.userContentController = ucc
        cfg.allowsInlineMediaPlayback = true
        cfg.mediaTypesRequiringUserActionForPlayback = []

        let wv = WKWebView(frame: CGRect(x: 0, y: 0, width: 2, height: 2), configuration: cfg)
        wv.alpha = 0.01
        wv.navigationDelegate = self
        if let win = UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene })
            .flatMap({ $0.windows })
            .first(where: { $0.isKeyWindow }) ?? UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene })
            .flatMap({ $0.windows })
            .first {
            win.addSubview(wv)
        }
        self.webView = wv

        let timeout = DispatchWorkItem { [weak self] in
            self?.finish()
        }
        self.timeoutWork = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 12.0, execute: timeout)

        let loadStr = Self.extractVideoId(url).map { "https://m.youtube.com/watch?v=\($0)" } ?? url
        if let target = URL(string: loadStr) {
            wv.load(URLRequest(url: target))
        } else {
            finish()
        }
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let raw = message.body as? String else { return }
        if raw.lowercased().contains(".m3u8") {
            captured[raw] = [
                "label": "HLS Stream [Browser Auth]",
                "resolution": [1920, 1080],
                "mime_type": "application/x-mpegURL",
                "estimated_size_bytes": 0,
                "url": raw,
                "bitrate_kbps": 0,
                "is_audio_only": false,
                "is_hls": true,
                "has_audio": true,
            ]
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { [weak self] in self?.finish() }
            return
        }

        guard let comps = URLComponents(string: raw) else { return }
        let items = comps.queryItems ?? []
        let itag = items.first(where: { $0.name == "itag" })?.value ?? ""
        if itag.isEmpty { return }
        let mime = (items.first(where: { $0.name == "mime" })?.value ?? "video/mp4").components(separatedBy: ";").first ?? "video/mp4"
        let clen = UInt64(items.first(where: { $0.name == "clen" })?.value ?? "0") ?? 0

        let cleaned: String
        if let qIdx = raw.firstIndex(of: "?") {
            let base = String(raw[..<qIdx])
            let query = String(raw[raw.index(after: qIdx)...])
            let drop: Set<String> = ["range", "rn", "rbuf", "ump", "srfvp"]
            let kept = query.split(separator: "&").filter { part in
                let key = part.split(separator: "=", maxSplits: 1).first.map { String($0).lowercased() } ?? ""
                return !part.isEmpty && !drop.contains(key)
            }
            cleaned = kept.isEmpty ? base : "\(base)?\(kept.joined(separator: "&"))"
        } else {
            cleaned = raw
        }
        let meta = Self.metaForItag(itag, mime: mime)

        captured[cleaned] = [
            "label": "\(meta.label) [Browser Auth]",
            "resolution": [meta.w, meta.h],
            "mime_type": mime,
            "estimated_size_bytes": clen,
            "url": cleaned,
            "bitrate_kbps": 0,
            "is_audio_only": meta.isAudioOnly,
            "is_hls": false,
            "has_audio": meta.hasAudio,
        ]

        let hasVideo = captured.values.contains { ($0["is_audio_only"] as? Bool) == false }
        let hasAudio = captured.values.contains { ($0["has_audio"] as? Bool) == true }
        if hasVideo && hasAudio {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.7) { [weak self] in self?.finish() }
        }
    }

    private func finish() {
        guard let cb = completion else { return }
        completion = nil
        timeoutWork?.cancel()
        timeoutWork = nil
        webView?.stopLoading()
        webView?.removeFromSuperview()
        webView?.configuration.userContentController.removeScriptMessageHandler(forName: "vortexSniff")
        webView = nil

        if captured.isEmpty {
            cb(nil)
            return
        }
        let list = Array(captured.values)
        if let data = try? JSONSerialization.data(withJSONObject: list),
           let json = String(data: data, encoding: .utf8) {
            cb(json)
        } else {
            cb(nil)
        }
    }

    private static func extractVideoId(_ url: String) -> String? {
        guard let comps = URLComponents(string: url) else { return nil }
        if (comps.host ?? "").lowercased().contains("youtu.be") {
            let seg = comps.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            return seg.isEmpty ? nil : String(seg.prefix(11))
        }
        if let v = comps.queryItems?.first(where: { $0.name == "v" })?.value, v.count >= 11 {
            return String(v.prefix(11))
        }
        return nil
    }

    private static func metaForItag(_ itag: String, mime: String) -> (label: String, w: Int, h: Int, hasAudio: Bool, isAudioOnly: Bool) {
        switch itag {
        case "18": return ("360p MP4 (Video+Audio)", 640, 360, true, false)
        case "22": return ("720p MP4 (Video+Audio)", 1280, 720, true, false)
        case "37": return ("1080p MP4 (Video+Audio)", 1920, 1080, true, false)
        case "137": return ("1080p MP4 (HD Video)", 1920, 1080, false, false)
        case "299": return ("1080p 60fps MP4", 1920, 1080, false, false)
        case "136": return ("720p MP4 (HD Video)", 1280, 720, false, false)
        case "135": return ("480p MP4 (Video)", 854, 480, false, false)
        case "134": return ("360p MP4 (Video)", 640, 360, false, false)
        case "248": return ("1080p WebM (HD)", 1920, 1080, false, false)
        case "271": return ("1440p QHD WebM", 2560, 1440, false, false)
        case "313": return ("4K 2160p WebM", 3840, 2160, false, false)
        case "140": return ("Audio M4A (128k)", 0, 0, true, true)
        case "251": return ("Audio Opus (160k)", 0, 0, true, true)
        default:
            let isAudio = mime.contains("audio")
            let lbl = isAudio ? (itag.isEmpty ? "Audio Stream" : "Audio (\(itag))") : (itag.isEmpty ? "Video Stream" : "MP4 (\(itag))")
            return (lbl, isAudio ? 0 : 1280, isAudio ? 0 : 720, isAudio, isAudio)
        }
    }
}
