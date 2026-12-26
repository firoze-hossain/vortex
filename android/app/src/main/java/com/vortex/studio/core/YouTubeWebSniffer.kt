package com.vortex.studio.core

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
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
    const val IPHONE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.3 Mobile/15E148 Safari/604.1"

    private const val MEDIA_SOURCE_DISABLE_SCRIPT =
        "<script>try{Object.defineProperty(window,'MediaSource',{get:function(){return undefined;}});Object.defineProperty(window,'ManagedMediaSource',{get:function(){return undefined;}});}catch(e){window.MediaSource=undefined;window.ManagedMediaSource=undefined;}</script>"

    private const val SABR_STRIP_SCRIPT =
        "<script>(function(){try{var op=JSON.parse;JSON.parse=function(){var r=op.apply(this,arguments);if(r&&r.streamingData&&r.streamingData.serverAbrStreamingUrl){delete r.streamingData.serverAbrStreamingUrl;}return r;};}catch(e){}})();</script>"

    fun interceptWatchHtmlForDirectStreams(rawUrl: String, disableMediaSource: Boolean = true): WebResourceResponse? {
        return runCatching {
            val conn = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", IPHONE_UA)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                val cookies = runCatching { CookieManager.getInstance().getCookie(rawUrl) }.getOrNull()
                if (!cookies.isNullOrBlank()) {
                    setRequestProperty("Cookie", cookies)
                }
                connectTimeout = 6000
                readTimeout = 6000
            }
            if (conn.responseCode !in 200..299) return null
            var html = conn.inputStream.bufferedReader().readText()
            if (!disableMediaSource) {
                html = html.replace("\"serverAbrStreamingUrl\":", "\"_vortexDisabledSabr\":")
            }
            val inject = if (disableMediaSource) MEDIA_SOURCE_DISABLE_SCRIPT else SABR_STRIP_SCRIPT
            val headRegex = Regex("<head[^>]*>", RegexOption.IGNORE_CASE)
            val match = headRegex.find(html)
            val patched = if (match != null) {
                html.substring(0, match.range.last + 1) + inject + html.substring(match.range.last + 1)
            } else {
                inject + html
            }
            WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(patched.toByteArray(Charsets.UTF_8)))
        }.getOrNull()
    }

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
        "133" to ItagMeta("240p MP4 (Video)", 426, 240, hasAudio = false, isAudioOnly = false),
        "160" to ItagMeta("144p MP4 (Video)", 256, 144, hasAudio = false, isAudioOnly = false),
        "398" to ItagMeta("720p AV1 Video", 1280, 720, hasAudio = false, isAudioOnly = false),
        "397" to ItagMeta("480p AV1 Video", 854, 480, hasAudio = false, isAudioOnly = false),
        "396" to ItagMeta("360p AV1 Video", 640, 360, hasAudio = false, isAudioOnly = false),
        "248" to ItagMeta("1080p WebM (HD)", 1920, 1080, hasAudio = false, isAudioOnly = false),
        "247" to ItagMeta("720p WebM (HD)", 1280, 720, hasAudio = false, isAudioOnly = false),
        "244" to ItagMeta("480p WebM", 854, 480, hasAudio = false, isAudioOnly = false),
        "243" to ItagMeta("360p WebM", 640, 360, hasAudio = false, isAudioOnly = false),
        "271" to ItagMeta("1440p QHD WebM", 2560, 1440, hasAudio = false, isAudioOnly = false),
        "308" to ItagMeta("1440p 60fps WebM", 2560, 1440, hasAudio = false, isAudioOnly = false),
        "313" to ItagMeta("4K 2160p WebM", 3840, 2160, hasAudio = false, isAudioOnly = false),
        "315" to ItagMeta("4K 2160p 60fps WebM", 3840, 2160, hasAudio = false, isAudioOnly = false),
        "401" to ItagMeta("4K 2160p AV1", 3840, 2160, hasAudio = false, isAudioOnly = false),
        "139" to ItagMeta("Audio M4A (48k)", 0, 0, hasAudio = true, isAudioOnly = true),
        "140" to ItagMeta("Audio M4A (128k)", 0, 0, hasAudio = true, isAudioOnly = true),
        "249" to ItagMeta("Audio Opus (50k)", 0, 0, hasAudio = true, isAudioOnly = true),
        "250" to ItagMeta("Audio Opus (70k)", 0, 0, hasAudio = true, isAudioOnly = true),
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

    fun buildMobileWatchUrl(pageUrl: String): String =
        extractVideoId(pageUrl)?.let { "https://m.youtube.com/watch?v=$it" } ?: pageUrl

    fun parseStreamJson(raw: String): Pair<String, JSONObject>? {
        val low = raw.lowercase()
        if (low.contains(".m3u8")) {
            return raw to JSONObject().apply {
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
        }
        if (!low.contains("googlevideo.com/videoplayback")) return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val itag = uri.getQueryParameter("itag").orEmpty()
        if (itag.isEmpty()) return null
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
        return cleaned to JSONObject().apply {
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

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(context: Context, pageUrl: String): String? = suspendCancellableCoroutine { cont ->
        val mainHandler = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        val finishScheduled = AtomicBoolean(false)
        val disableMediaSource = AtomicBoolean(false)
        val captured = ConcurrentHashMap<String, JSONObject>()
        val targetUrl = buildMobileWatchUrl(pageUrl)

        mainHandler.post {
            val hostActivity = activityRef?.get()
            val webView = WebView(hostActivity ?: context.applicationContext).apply {
                alpha = 0.01f
                isFocusable = false
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            runCatching {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
            }
            val decor = hostActivity?.window?.decorView as? ViewGroup
            decor?.addView(webView, ViewGroup.LayoutParams(360, 240))

            fun recordStreamUrl(raw: String) {
                val parsed = parseStreamJson(raw) ?: return
                captured[parsed.first] = parsed.second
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
                userAgentString = IPHONE_UA
            }
            webView.webChromeClient = WebChromeClient()

            fun maybeFinishSoon() {
                val hasMuxedOrHls = captured.values.any { !it.optBoolean("is_audio_only") && it.optBoolean("has_audio") }
                val hasVideo = captured.values.any { !it.optBoolean("is_audio_only") }
                val hasAudio = captured.values.any { it.optBoolean("has_audio") }
                if (hasMuxedOrHls || (hasVideo && hasAudio)) {
                    if (finishScheduled.compareAndSet(false, true)) {
                        // Give quality cycling a short window to also capture 1080p/720p/480p before finishing
                        mainHandler.postDelayed({ finishNow() }, 1800)
                    }
                } else if (hasVideo) {
                    mainHandler.postDelayed({
                        if (captured.values.any { !it.optBoolean("is_audio_only") }) {
                            finishNow()
                        }
                    }, 2800)
                }
            }

            val jsBridge = object {
                @JavascriptInterface
                fun onVideoSrc(src: String) {
                    if (src.startsWith("http")) {
                        recordStreamUrl(src)
                        maybeFinishSoon()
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

                    if (request.isForMainFrame && low.contains("youtube.com/watch")) {
                        interceptWatchHtmlForDirectStreams(raw, disableMediaSource.get())?.let { return it }
                    }

                    if (low.contains("googlevideo.com/videoplayback") || low.contains(".m3u8")) {
                        recordStreamUrl(raw)
                        maybeFinishSoon()
                    }
                    return null
                }
            }

            fun dispatchCenterTap() {
                if (finished.get() || captured.isNotEmpty()) return
                val downTime = SystemClock.uptimeMillis()
                val x = 180f
                val y = 110f
                val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
                val up = MotionEvent.obtain(downTime, downTime + 60, MotionEvent.ACTION_UP, x, y, 0)
                webView.dispatchTouchEvent(down)
                webView.dispatchTouchEvent(up)
                down.recycle()
                up.recycle()
            }

            // Periodically nudge muted playback, cycle qualities for HD capture, and hook fetch/XHR/performance + <video src>
            val pollTask = object : Runnable {
                override fun run() {
                    if (finished.get()) return
                    webView.evaluateJavascript(
                        "(function(){try{if(!window.__vortexHooked){window.__vortexHooked=1;var of=window.fetch;window.fetch=function(i){try{var u=typeof i==='string'?i:(i&&i.url);if(u&&(u.indexOf('googlevideo.com/videoplayback')!==-1||u.indexOf('.m3u8')!==-1))VortexSniffBridge.onVideoSrc(u);}catch(e){}return of.apply(this,arguments);};var ox=XMLHttpRequest.prototype.open;XMLHttpRequest.prototype.open=function(m,u){try{if(u&&(u.indexOf('googlevideo.com/videoplayback')!==-1||u.indexOf('.m3u8')!==-1))VortexSniffBridge.onVideoSrc(u);}catch(e){}return ox.apply(this,arguments);};}if(window.performance&&performance.getEntriesByType){var entries=performance.getEntriesByType('resource');for(var i=0;i<entries.length;i++){var n=entries[i].name;if(n&&(n.indexOf('googlevideo.com/videoplayback')!==-1||n.indexOf('.m3u8')!==-1))VortexSniffBridge.onVideoSrc(n);}}var cb=document.querySelector('form[action*=\"consent\"] button,button[aria-label*=\"Accept all\"]');if(cb)cb.click();var mp=document.getElementById('movie_player');if(mp&&mp.mute&&mp.playVideo){try{mp.mute();mp.playVideo();if(mp.setPlaybackQualityRange){var qs=['hd1080','hd720','large','medium'];window.__vq=(window.__vq||0);var q=qs[window.__vq%qs.length];window.__vq++;mp.setPlaybackQualityRange(q,q);}}catch(e){}}var v=document.querySelector('video');if(v){v.muted=true;if(v.paused){v.play().catch(function(){});var btn=document.querySelector('.ytp-large-play-button,.player-control-play-pause-icon,button[aria-label*=\"Play\"]');if(btn)btn.click();}if(v.currentSrc&&v.currentSrc.indexOf('http')===0){VortexSniffBridge.onVideoSrc(v.currentSrc);}}}catch(e){}})();",
                        null,
                    )
                    mainHandler.postDelayed(this, 450)
                }
            }
            mainHandler.postDelayed(pollTask, 600)
            mainHandler.postDelayed({ dispatchCenterTap() }, 2000)
            mainHandler.postDelayed({ dispatchCenterTap() }, 3500)
            mainHandler.postDelayed({
                if (!finished.get() && captured.isEmpty()) {
                    disableMediaSource.set(true)
                    webView.loadUrl(targetUrl)
                }
            }, 6500)
            mainHandler.postDelayed({ dispatchCenterTap() }, 8500)
            mainHandler.postDelayed({ finishNow() }, 12500)
            webView.loadUrl(targetUrl)

            cont.invokeOnCancellation {
                finishNow()
            }
        }
    }
}
