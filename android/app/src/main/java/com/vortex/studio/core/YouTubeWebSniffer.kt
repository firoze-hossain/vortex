package com.vortex.studio.core

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

object YouTubeWebSniffer {
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private var activityRef: WeakReference<Activity>? = null

    fun registerActivity(activity: Activity) {
        activityRef = WeakReference(activity)
    }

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

    private fun cleanGoogleVideoUrl(rawUrl: String): String {
        val qIdx = rawUrl.indexOf('?')
        if (qIdx < 0) return rawUrl
        val base = rawUrl.substring(0, qIdx)
        val query = rawUrl.substring(qIdx + 1)
        val drop = setOf("range", "rn", "rbuf", "ump", "srfvp")
        val kept = query.split('&').filter { part ->
            val key = part.substringBefore('=').lowercase()
            part.isNotEmpty() && key !in drop
        }
        return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(context: Context, pageUrl: String): String? = suspendCancellableCoroutine { cont ->
        val mainHandler = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        val captured = ConcurrentHashMap<String, JSONObject>()
        val targetUrl = extractVideoId(pageUrl)?.let {
            "https://www.youtube.com/watch?v=$it"
        } ?: pageUrl

        mainHandler.post {
            val hostActivity = activityRef?.get()
            val webView = WebView(hostActivity ?: context.applicationContext).apply {
                alpha = 0.01f
            }
            val decor = hostActivity?.window?.decorView as? ViewGroup
            decor?.addView(webView, ViewGroup.LayoutParams(2, 2))

            fun recordStreamUrl(raw: String) {
                val low = raw.lowercase()
                if (low.contains(".m3u8")) {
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
                    return
                }
                if (!low.contains("googlevideo.com/videoplayback")) return
                val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return
                val itag = uri.getQueryParameter("itag").orEmpty()
                if (itag.isEmpty()) return
                val mime = (uri.getQueryParameter("mime") ?: "video/mp4").substringBefore(';')
                val clen = uri.getQueryParameter("clen")?.toLongOrNull() ?: 0L
                val cleaned = cleanGoogleVideoUrl(raw)
                val meta = itagTable[itag] ?: ItagMeta(
                    label = when {
                        mime.contains("audio") -> "Audio ($itag)"
                        else -> "MP4 ($itag)"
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
            }

            fun finishNow() {
                if (!finished.compareAndSet(false, true)) return
                mainHandler.post {
                    runCatching {
                        webView.stopLoading()
                        webView.loadUrl("about:blank")
                        (webView.parent as? ViewGroup)?.removeView(webView)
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
                userAgentString = DESKTOP_UA
            }

            val jsBridge = object {
                @JavascriptInterface
                fun onVideoSrc(src: String) {
                    if (src.startsWith("http")) {
                        recordStreamUrl(src)
                        mainHandler.postDelayed({ finishNow() }, 400)
                    }
                }
            }
            webView.addJavascriptInterface(jsBridge, "VortexSniffBridge")

            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val raw = request?.url?.toString() ?: return null
                    val low = raw.lowercase()

                    // Inject MediaSource=undefined into main YouTube watch HTML BEFORE base.js runs!
                    if (request.isForMainFrame && low.contains("youtube.com/watch")) {
                        runCatching {
                            val conn = (URL(raw).openConnection() as HttpURLConnection).apply {
                                setRequestProperty("User-Agent", DESKTOP_UA)
                                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                                connectTimeout = 5000
                                readTimeout = 5000
                            }
                            val html = conn.inputStream.bufferedReader().readText()
                            val inject = "<script>try{Object.defineProperty(window,'MediaSource',{get:function(){return undefined;}});Object.defineProperty(window,'ManagedMediaSource',{get:function(){return undefined;}});}catch(e){window.MediaSource=undefined;}</script>"
                            val patched = if (html.contains("<head>")) {
                                html.replaceFirst("<head>", "<head>$inject")
                            } else {
                                inject + html
                            }
                            return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(patched.toByteArray(Charsets.UTF_8)))
                        }
                    }

                    if (low.contains("googlevideo.com/videoplayback") || low.contains(".m3u8")) {
                        recordStreamUrl(raw)
                        val hasMuxedOrHls = captured.values.any { !it.optBoolean("is_audio_only") && it.optBoolean("has_audio") }
                        val hasVideoAndAudio = captured.values.any { !it.optBoolean("is_audio_only") } &&
                            captured.values.any { it.optBoolean("has_audio") }
                        if (hasMuxedOrHls || hasVideoAndAudio) {
                            mainHandler.postDelayed({ finishNow() }, 700)
                        }
                    }
                    return null
                }
            }

            // Periodically nudge muted playback and read direct <video src>
            val pollTask = object : Runnable {
                override fun run() {
                    if (finished.get()) return
                    webView.evaluateJavascript(
                        "(function(){var v=document.querySelector('video');if(v){v.muted=true;if(v.paused){v.play().catch(function(){});}if(v.currentSrc&&v.currentSrc.indexOf('http')===0){VortexSniffBridge.onVideoSrc(v.currentSrc);}}})();",
                        null,
                    )
                    mainHandler.postDelayed(this, 600)
                }
            }
            mainHandler.postDelayed(pollTask, 800)
            mainHandler.postDelayed({ finishNow() }, 8500)
            webView.loadUrl(targetUrl)

            cont.invokeOnCancellation {
                finishNow()
            }
        }
    }
}
