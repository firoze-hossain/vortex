package com.vortex.studio.core

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

object YouTubeWebSniffer {
    private data class ItagMeta(
        val label: String,
        val w: Int,
        val h: Int,
        val hasAudio: Boolean,
        val isAudioOnly: Boolean,
    )

    private val itagTable = mapOf(
        "18" to ItagMeta("360p MP4 (Video+Audio)", 640, 360, hasAudio = true, isAudioOnly = false),
        "22" to ItagMeta("720p MP4 (Video+Audio)", 1280, 720, hasAudio = true, isAudioOnly = false),
        "37" to ItagMeta("1080p MP4 (Video+Audio)", 1920, 1080, hasAudio = true, isAudioOnly = false),
        "137" to ItagMeta("1080p MP4 (HD Video)", 1920, 1080, hasAudio = false, isAudioOnly = false),
        "299" to ItagMeta("1080p 60fps MP4", 1920, 1080, hasAudio = false, isAudioOnly = false),
        "399" to ItagMeta("1080p AV1 Video", 1920, 1080, hasAudio = false, isAudioOnly = false),
        "136" to ItagMeta("720p MP4 (HD Video)", 1280, 720, hasAudio = false, isAudioOnly = false),
        "298" to ItagMeta("720p 60fps MP4", 1280, 720, hasAudio = false, isAudioOnly = false),
        "135" to ItagMeta("480p MP4 (Video)", 854, 480, hasAudio = false, isAudioOnly = false),
        "134" to ItagMeta("360p MP4 (Video)", 640, 360, hasAudio = false, isAudioOnly = false),
        "248" to ItagMeta("1080p WebM (HD)", 1920, 1080, hasAudio = false, isAudioOnly = false),
        "247" to ItagMeta("720p WebM (HD)", 1280, 720, hasAudio = false, isAudioOnly = false),
        "271" to ItagMeta("1440p QHD WebM", 2560, 1440, hasAudio = false, isAudioOnly = false),
        "308" to ItagMeta("1440p 60fps WebM", 2560, 1440, hasAudio = false, isAudioOnly = false),
        "313" to ItagMeta("4K 2160p WebM", 3840, 2160, hasAudio = false, isAudioOnly = false),
        "315" to ItagMeta("4K 2160p 60fps WebM", 3840, 2160, hasAudio = false, isAudioOnly = false),
        "401" to ItagMeta("4K 2160p AV1", 3840, 2160, hasAudio = false, isAudioOnly = false),
        "140" to ItagMeta("Audio M4A (128k)", 0, 0, hasAudio = true, isAudioOnly = true),
        "251" to ItagMeta("Audio Opus (160k)", 0, 0, hasAudio = true, isAudioOnly = true),
    )

    private fun cleanGoogleVideoUrl(rawUrl: String): String {
        val uri = Uri.parse(rawUrl)
        val builder = uri.buildUpon().clearQuery()
        for (key in uri.queryParameterNames) {
            if (key in setOf("range", "rn", "rbuf", "ump", "srfvp")) continue
            for (v in uri.getQueryParameters(key)) {
                builder.appendQueryParameter(key, v)
            }
        }
        return builder.build().toString()
    }

    private fun extractVideoId(url: String): String? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (host.contains("youtu.be")) {
            return uri.lastPathSegment?.take(11)
        }
        uri.getQueryParameter("v")?.let { if (it.length >= 11) return it.take(11) }
        val segs = uri.pathSegments
        val idx = segs.indexOfFirst { it == "shorts" || it == "embed" || it == "live" }
        if (idx >= 0 && idx + 1 < segs.size) return segs[idx + 1].take(11)
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(context: Context, pageUrl: String): String? = suspendCancellableCoroutine { cont ->
        val mainHandler = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        val captured = ConcurrentHashMap<String, JSONObject>()
        val targetUrl = extractVideoId(pageUrl)?.let {
            "https://m.youtube.com/watch?v=$it"
        } ?: pageUrl

        mainHandler.post {
            val webView = WebView(context.applicationContext)
            fun finishNow() {
                if (!finished.compareAndSet(false, true)) return
                mainHandler.post {
                    runCatching {
                        webView.stopLoading()
                        webView.loadUrl("about:blank")
                        webView.destroy()
                    }
                    if (captured.isEmpty()) {
                        if (cont.isActive) cont.resume(null)
                    } else {
                        val arr = JSONArray()
                        captured.values.forEach { arr.put(it) }
                        if (cont.isActive) cont.resume(arr.toString())
                    }
                }
            }

            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                // Match vortex-core http.rs DEFAULT_USER_AGENT so YouTube PO-Token & session bind identically
                userAgentString = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            }

            webView.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    view?.evaluateJavascript(
                        "try{Object.defineProperty(window,'MediaSource',{get:function(){return undefined;}});Object.defineProperty(window,'ManagedMediaSource',{get:function(){return undefined;}});}catch(e){window.MediaSource=undefined;window.ManagedMediaSource=undefined;}",
                        null,
                    )
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    // Mute & trigger playback so YouTube falls back to progressive MP4 with PO-Token
                    view?.evaluateJavascript(
                        "(function(){try{window.MediaSource=undefined;window.ManagedMediaSource=undefined;}catch(e){}var v=document.querySelector('video');if(v){v.muted=true;v.play().catch(function(){});}})();",
                        null,
                    )
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val raw = request?.url?.toString() ?: return null
                    val low = raw.lowercase()
                    val isGv = low.contains("googlevideo.com/videoplayback")
                    val isHls = low.contains(".m3u8")
                    if (!isGv && !isHls) return null

                    if (isHls) {
                        captured[raw] = JSONObject().apply {
                            put("label", "HLS Stream [Browser Auth]")
                            put("resolution", JSONArray().put(1920).put(1080))
                            put("mime_type", "application/x-mpegURL")
                            put("estimated_size_bytes", 0L)
                            put("url", raw)
                            put("bitrate_kbps", 0)
                            put("is_audio_only", false)
                            put("is_hls", true)
                            put("has_audio", true)
                        }
                        mainHandler.postDelayed({ finishNow() }, 900)
                        return null
                    }

                    val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
                    val itag = uri.getQueryParameter("itag").orEmpty()
                    // Skip SABR / UMP control chunks that lack an itag (cannot be downloaded via plain HTTP GET)
                    if (itag.isEmpty()) return null
                    val mime = (uri.getQueryParameter("mime") ?: "video/mp4").substringBefore(';')
                    val clen = uri.getQueryParameter("clen")?.toLongOrNull() ?: 0L
                    val cleaned = cleanGoogleVideoUrl(raw)
                    val meta = itagTable[itag] ?: ItagMeta(
                        label = when {
                            mime.contains("audio") -> if (itag.isNotEmpty()) "Audio ($itag)" else "Audio Stream"
                            itag.isNotEmpty() -> "MP4 ($itag)"
                            else -> "Video Stream"
                        },
                        w = if (mime.contains("audio")) 0 else 1280,
                        h = if (mime.contains("audio")) 0 else 720,
                        hasAudio = mime.contains("audio"),
                        isAudioOnly = mime.contains("audio"),
                    )

                    captured[cleaned] = JSONObject().apply {
                        put("label", "${meta.label} [Browser Auth]")
                        put("resolution", JSONArray().put(meta.w).put(meta.h))
                        put("mime_type", mime)
                        put("estimated_size_bytes", clen)
                        put("url", cleaned)
                        put("bitrate_kbps", 0)
                        put("is_audio_only", meta.isAudioOnly)
                        put("is_hls", false)
                        put("has_audio", meta.hasAudio)
                    }

                    val hasVideo = captured.values.any { !it.optBoolean("is_audio_only") }
                    val hasAudio = captured.values.any { it.optBoolean("has_audio") }
                    if (hasVideo && hasAudio) {
                        mainHandler.postDelayed({ finishNow() }, 700)
                    }
                    return null
                }
            }

            mainHandler.postDelayed({ finishNow() }, 6500)
            webView.loadUrl(targetUrl)

            cont.invokeOnCancellation {
                finishNow()
            }
        }
    }
}
