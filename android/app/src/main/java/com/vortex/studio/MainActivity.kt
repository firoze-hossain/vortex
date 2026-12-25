package com.vortex.studio

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.FileProvider
import com.vortex.studio.core.VortexViewModel
import com.vortex.studio.ui.VortexApp
import java.io.File

class MainActivity : ComponentActivity() {
    private val vm: VortexViewModel by viewModels()
    private val pendingUrl = mutableStateOf<String?>(null)
    private val pendingMagnet = mutableStateOf<String?>(null)
    private var pendingTorrentSequential = false
    private var lastClipboardText = ""

    private val torrentPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            contentResolver.openInputStream(uri)?.use { stream ->
                vm.startTorrentBytes(stream.readBytes(), pendingTorrentSequential)
            }
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.vortex.studio.core.YouTubeWebSniffer.registerActivity(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        handleIncomingIntent(intent)

        setContent {
            VortexApp(
                vm = vm,
                initialUrlToPreview = pendingUrl.value,
                initialMagnetToOpen = pendingMagnet.value,
                onConsumeInitialInputs = {
                    pendingUrl.value = null
                    pendingMagnet.value = null
                },
                onPickTorrentFile = { seq ->
                    pendingTorrentSequential = seq
                    torrentPickerLauncher.launch(arrayOf("application/x-bittorrent", "*/*"))
                },
                onOpenDownloadedFile = { path -> openLocalFile(path) },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        val cfg = vm.config.value
        if (cfg?.clipboardMonitor == false) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (clip.isNotEmpty() && clip != lastClipboardText) {
            lastClipboardText = clip
            if (clip.startsWith("magnet:?")) {
                pendingMagnet.value = clip
            } else if (clip.startsWith("http://") || clip.startsWith("https://")) {
                pendingUrl.value = clip
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return
                if (data.scheme == "magnet") {
                    vm.startMagnet(data.toString(), vm.config.value?.sequentialTorrentsDefault ?: false)
                } else {
                    contentResolver.openInputStream(data)?.use { stream ->
                        vm.startTorrentBytes(stream.readBytes(), vm.config.value?.sequentialTorrentsDefault ?: false)
                    }
                }
            }
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: return
                if (text.startsWith("magnet:?")) {
                    pendingMagnet.value = text
                } else if (text.startsWith("http://") || text.startsWith("https://")) {
                    pendingUrl.value = text
                }
            }
        }
    }

    private fun openLocalFile(path: String) {
        val file = File(path)
        if (!file.exists()) return
        val target = if (file.isDirectory) {
            file.listFiles()?.firstOrNull { it.isFile } ?: return
        } else {
            file
        }
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", target)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, contentResolver.getType(uri) ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(viewIntent, "Open with")) }
    }
}
