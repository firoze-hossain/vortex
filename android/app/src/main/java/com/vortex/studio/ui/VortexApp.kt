package com.vortex.studio.ui

import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.vortex.studio.BuildConfig
import com.vortex.studio.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

private val BgDark = Color(0xFF0B1120)
private val SurfaceDark = Color(0xFF111827)
private val CardDark = Color(0xFF1E293B)
private val AccentBlue = Color(0xFF38BDF8)
private val AccentGreen = Color(0xFF22C55E)
private val AccentAmber = Color(0xFFF59E0B)
private val AccentRed = Color(0xFFEF4444)

private val VortexColorScheme = darkColorScheme(
    primary = AccentBlue,
    secondary = AccentGreen,
    background = BgDark,
    surface = SurfaceDark,
    surfaceVariant = CardDark,
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VortexApp(
    vm: VortexViewModel,
    initialUrlToPreview: String?,
    initialMagnetToOpen: String?,
    onConsumeInitialInputs: () -> Unit,
    onPickTorrentFile: (sequential: Boolean) -> Unit,
    onOpenDownloadedFile: (String) -> Unit,
) {
    MaterialTheme(colorScheme = VortexColorScheme) {
        val tasks by vm.tasks.collectAsState()
        val downBps by vm.totalDownBps.collectAsState()
        val upBps by vm.totalUpBps.collectAsState()
        val activeFilter by vm.activeFilter.collectAsState()
        val selectedId by vm.selectedTaskId.collectAsState()
        val config by vm.config.collectAsState()
        val banner by vm.statusBanner.collectAsState()

        var showAddUrl by remember { mutableStateOf(false) }
        var urlInput by remember { mutableStateOf("") }
        var showAddTorrent by remember { mutableStateOf(false) }
        var magnetInput by remember { mutableStateOf("") }
        var showSettings by remember { mutableStateOf(false) }

        LaunchedEffect(initialUrlToPreview) {
            if (!initialUrlToPreview.isNullOrBlank()) {
                urlInput = initialUrlToPreview
                showAddUrl = true
                vm.fetchPreview(initialUrlToPreview)
                onConsumeInitialInputs()
            }
        }
        LaunchedEffect(initialMagnetToOpen) {
            if (!initialMagnetToOpen.isNullOrBlank()) {
                magnetInput = initialMagnetToOpen
                showAddTorrent = true
                onConsumeInitialInputs()
            }
        }

        val selectedTask = tasks.firstOrNull { it.id == selectedId }
        val snackbarHostState = remember { SnackbarHostState() }
        LaunchedEffect(banner) {
            if (!banner.isNullOrBlank()) {
                snackbarHostState.showSnackbar(banner!!)
                vm.clearBanner()
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(BgDark)
        ) {
            val isExpanded = maxWidth >= 840.dp
            val isMedium = maxWidth >= 600.dp

            Scaffold(
                containerColor = BgDark,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = SurfaceDark),
                        title = {
                            Column {
                                Text("Vortex Studio", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                Text(
                                    "↓ ${formatSpeed(downBps)}   ↑ ${formatSpeed(upBps)}   • ${tasks.size} tasks",
                                    fontSize = 12.sp,
                                    color = AccentBlue,
                                )
                            }
                        },
                        actions = {
                            TextButton(onClick = { showAddTorrent = true }) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Torrent")
                            }
                            TextButton(onClick = { showAddUrl = true }) {
                                Icon(Icons.Default.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("URL")
                            }
                            IconButton(onClick = { showSettings = true }) {
                                Icon(Icons.Default.Settings, contentDescription = "Settings")
                            }
                        },
                    )
                },
                bottomBar = {
                    if (!isMedium) {
                        NavigationBar(containerColor = SurfaceDark) {
                            TaskFilterTab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = activeFilter == tab,
                                    onClick = { vm.setFilter(tab) },
                                    icon = { Icon(iconForTab(tab), contentDescription = tab.label) },
                                    label = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    if (isMedium) {
                        NavigationRail(containerColor = SurfaceDark) {
                            Spacer(Modifier.height(8.dp))
                            TaskFilterTab.entries.forEach { tab ->
                                NavigationRailItem(
                                    selected = activeFilter == tab,
                                    onClick = { vm.setFilter(tab) },
                                    icon = { Icon(iconForTab(tab), contentDescription = tab.label) },
                                    label = { Text(tab.label) },
                                )
                            }
                        }
                    }

                    // Task list pane
                    Box(
                        modifier = Modifier
                            .weight(if (isExpanded) 1.15f else 1f)
                            .fillMaxHeight()
                    ) {
                        if (tasks.isEmpty()) {
                            EmptyState(
                                onAddUrl = { showAddUrl = true },
                                onAddTorrent = { showAddTorrent = true },
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                items(tasks, key = { it.id }) { task ->
                                    TaskCard(
                                        task = task,
                                        selected = task.id == selectedId,
                                        onClick = { vm.selectTask(task.id) },
                                        onPauseResume = {
                                            if (task.status == "Paused") vm.resumeTask(task.id)
                                            else vm.pauseTask(task.id)
                                        },
                                        onDelete = { vm.removeTask(task.id, false) },
                                    )
                                }
                            }
                        }
                    }

                    // Expanded / Tablet right-hand Inspector pane
                    if (isExpanded) {
                        VerticalDivider(color = Color(0xFF1E293B))
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .padding(12.dp)
                        ) {
                            if (selectedTask != null) {
                                TaskInspector(
                                    task = selectedTask,
                                    onPauseResume = {
                                        if (selectedTask.status == "Paused") vm.resumeTask(selectedTask.id)
                                        else vm.pauseTask(selectedTask.id)
                                    },
                                    onToggleSequential = { vm.toggleSequential(selectedTask.id) },
                                    onOpenFile = { onOpenDownloadedFile(selectedTask.savePath) },
                                    onDelete = { delFiles -> vm.removeTask(selectedTask.id, delFiles) },
                                )
                            } else {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("Select a download to inspect threads, pieces, and peers.", color = Color.Gray)
                                }
                            }
                        }
                    }
                }
            }

            // Compact / Medium modal sheet for Inspector
            if (!isExpanded && selectedTask != null) {
                ModalBottomSheet(
                    onDismissRequest = { vm.selectTask(null) },
                    containerColor = SurfaceDark,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 560.dp)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        TaskInspector(
                            task = selectedTask,
                            onPauseResume = {
                                if (selectedTask.status == "Paused") vm.resumeTask(selectedTask.id)
                                else vm.pauseTask(selectedTask.id)
                            },
                            onToggleSequential = { vm.toggleSequential(selectedTask.id) },
                            onOpenFile = { onOpenDownloadedFile(selectedTask.savePath) },
                            onDelete = { delFiles -> vm.removeTask(selectedTask.id, delFiles) },
                        )
                    }
                }
            }
        }

        if (showAddUrl) {
            AddUrlDialog(
                vm = vm,
                initialUrl = urlInput,
                defaultThreads = config?.defaultThreads ?: 8,
                onDismiss = {
                    showAddUrl = false
                    vm.resetPreview()
                },
            )
        }

        if (showAddTorrent) {
            AddTorrentDialog(
                initialInput = magnetInput,
                defaultSequential = config?.sequentialTorrentsDefault ?: false,
                onStartMagnet = { uri, seq ->
                    vm.startMagnet(uri, seq)
                    showAddTorrent = false
                },
                onPickTorrent = { seq ->
                    showAddTorrent = false
                    onPickTorrentFile(seq)
                },
                onDismiss = { showAddTorrent = false },
            )
        }

        if (showSettings && config != null) {
            SettingsDialog(
                config = config!!,
                vm = vm,
                onDismiss = { showSettings = false },
            )
        }
    }
}

private fun iconForTab(tab: TaskFilterTab) = when (tab) {
    TaskFilterTab.ALL -> Icons.Default.List
    TaskFilterTab.TORRENTS -> Icons.Default.Hub
    TaskFilterTab.STREAMS -> Icons.Default.Movie
    TaskFilterTab.ACTIVE -> Icons.Default.Downloading
    TaskFilterTab.COMPLETED -> Icons.Default.CheckCircle
}

@Composable
private fun EmptyState(onAddUrl: () -> Unit, onAddTorrent: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Default.CloudDownload, contentDescription = null, tint = AccentBlue, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(12.dp))
        Text("Ready for High-Speed Downloads", fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Spacer(Modifier.height(6.dp))
        Text(
            "Paste any video/file URL (1–16 IDM threads) or open a Magnet / .torrent file.",
            color = Color(0xFF94A3B8),
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onAddUrl) { Text("+ Add URL / Video") }
            OutlinedButton(onClick = onAddTorrent) { Text("+ Magnet / .torrent") }
        }
    }
}

@Composable
private fun TaskCard(
    task: TaskUi,
    selected: Boolean,
    onClick: () -> Unit,
    onPauseResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val badgeColor = if (task.kind == "torrent") AccentAmber else AccentBlue
    val statusColor = when (task.status) {
        "Completed", "Seeding" -> AccentGreen
        "Error" -> AccentRed
        "Paused" -> AccentAmber
        else -> AccentBlue
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = if (selected) Color(0xFF1E3A5F) else CardDark),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(color = badgeColor.copy(alpha = 0.18f), shape = RoundedCornerShape(6.dp)) {
                    Text(
                        if (task.kind == "torrent") "TORRENT" else "STREAM",
                        color = badgeColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    task.name,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onPauseResume, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (task.status == "Paused") Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = "Pause/Resume",
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Remove", tint = AccentRed)
                }
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (task.progressPct / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = statusColor,
                trackColor = Color(0xFF0F172A),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "${String.format(java.util.Locale.US, "%.1f", task.progressPct)}% • ${formatBytes(task.downloadedBytes)} / ${formatBytes(task.totalSize)}",
                    fontSize = 12.sp,
                    color = Color(0xFFCBD5E1),
                )
                Text(
                    "${task.status} • ${formatSpeed(task.downloadRateBps)} • ETA ${formatEta(task.etaSeconds)}",
                    fontSize = 12.sp,
                    color = statusColor,
                )
            }
            if (!task.message.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(task.message, fontSize = 11.sp, color = Color(0xFF94A3B8), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun TaskInspector(
    task: TaskUi,
    onPauseResume: () -> Unit,
    onToggleSequential: () -> Unit,
    onOpenFile: () -> Unit,
    onDelete: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(task.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text("Status: ${task.status} • ${formatBytes(task.downloadedBytes)} / ${formatBytes(task.totalSize)}", color = Color(0xFF94A3B8), fontSize = 12.sp)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onPauseResume) {
                Text(if (task.status == "Paused") "Resume" else "Pause")
            }
            if (task.kind == "torrent") {
                OutlinedButton(onClick = onToggleSequential) {
                    Text(if (task.sequential) "Sequential: ON" else "Rarest-First")
                }
            }
            if (task.status == "Completed" || task.status == "Seeding") {
                OutlinedButton(onClick = onOpenFile) { Text("Open") }
            }
            OutlinedButton(
                onClick = { onDelete(true) },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AccentRed),
            ) {
                Text("Delete + Files")
            }
        }

        if (task.kind == "stream" && task.chunks.isNotEmpty()) {
            Text("Multi-Thread Chunks (${task.chunks.size} threads)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            task.chunks.forEach { c ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("T${c.id + 1}", fontSize = 11.sp, modifier = Modifier.width(28.dp), color = AccentBlue)
                    LinearProgressIndicator(
                        progress = { (c.progressPct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .weight(1f)
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = if (c.status == "Completed") AccentGreen else AccentBlue,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("${c.progressPct.toInt()}%", fontSize = 11.sp, modifier = Modifier.width(36.dp))
                }
            }
        }

        if (task.kind == "torrent") {
            Text("Swarm: ${task.seeders} seeders • ${task.leechers} leechers • ${task.peers.size} connected", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            if (task.pieceStates.isNotEmpty()) {
                Text("Piece Map (${task.pieceCount} pieces)", fontSize = 12.sp, color = Color(0xFF94A3B8))
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF0F172A))
                        .padding(4.dp)
                ) {
                    val cols = 24
                    val rows = ((task.pieceStates.size + cols - 1) / cols).coerceAtLeast(1)
                    val cellW = size.width / cols
                    val cellH = size.height / rows
                    task.pieceStates.forEachIndexed { idx, state ->
                        val r = idx / cols
                        val c = idx % cols
                        val color = when (state) {
                            2 -> AccentGreen
                            1 -> AccentAmber
                            else -> Color(0xFF334155)
                        }
                        drawRect(
                            color = color,
                            topLeft = Offset(c * cellW + 1f, r * cellH + 1f),
                            size = Size((cellW - 2f).coerceAtLeast(1f), (cellH - 2f).coerceAtLeast(1f)),
                        )
                    }
                }
            }
            if (task.peers.isNotEmpty()) {
                Text("Connected Peers", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                task.peers.take(10).forEach { p ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${p.addr} (${p.client})", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text("${formatSpeed(p.downBps)} • ${p.state}", fontSize = 11.sp, color = AccentBlue)
                    }
                }
            }
        }
    }
}

@Composable
private fun AddUrlDialog(
    vm: VortexViewModel,
    initialUrl: String,
    defaultThreads: Int,
    onDismiss: () -> Unit,
) {
    var url by remember(initialUrl) { mutableStateOf(initialUrl) }
    var threads by remember { mutableStateOf(defaultThreads.toFloat()) }
    val previewState by vm.previewState.collectAsState()
    var selectedQualityIdx by remember { mutableStateOf(0) }
    var showBrowserUnlock by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        title = { Text("Add URL / Video Download") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Video or File URL (https://...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.fetchPreview(url) }, enabled = url.isNotBlank()) {
                        Text("Get Preview")
                    }
                    OutlinedButton(
                        onClick = {
                            vm.startStream(url.trim(), "", "Direct", 0L, threads.toInt(), url.contains(".m3u8"), null, null)
                            onDismiss()
                        },
                        enabled = url.startsWith("http"),
                    ) {
                        Text("Direct Download")
                    }
                }

                Text("IDM Threads: ${threads.toInt()}", fontSize = 12.sp)
                Slider(value = threads, onValueChange = { threads = it }, valueRange = 1f..16f, steps = 14)

                when (val st = previewState) {
                    PreviewLoadState.Idle -> {}
                    PreviewLoadState.Loading -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("Resolving video metadata & qualities...", fontSize = 12.sp)
                        }
                    }
                    is PreviewLoadState.Error -> Text(st.message, color = AccentRed, fontSize = 12.sp)
                    is PreviewLoadState.Ready -> {
                        val prev = st.preview
                        if (prev.thumbnail != null) {
                            Image(
                                bitmap = prev.thumbnail.asImageBitmap(),
                                contentDescription = prev.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(110.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                            )
                        }
                        Text(prev.title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        if (!prev.note.isNullOrBlank()) {
                            Text(prev.note, fontSize = 11.sp, color = AccentBlue)
                        }
                        val unlocked = prev.qualities.filter { !it.label.contains("[PO-Token Gated]") }
                        val displayQualities = if (unlocked.isNotEmpty()) unlocked else prev.qualities
                        if (unlocked.isEmpty() && (url.contains("youtube.com") || url.contains("youtu.be"))) {
                            OutlinedButton(
                                onClick = { showBrowserUnlock = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Unlock in Browser (Tap Play)", fontSize = 12.sp)
                            }
                        }
                        displayQualities.forEachIndexed { idx, q ->
                            val isGated = q.label.contains("[PO-Token Gated]")
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        when {
                                            idx == selectedQualityIdx -> Color(0xFF1E3A5F)
                                            isGated -> Color(0xFF131A26)
                                            else -> CardDark
                                        }
                                    )
                                    .clickable { selectedQualityIdx = idx }
                                    .padding(8.dp),
                            ) {
                                RadioButton(selected = idx == selectedQualityIdx, onClick = { selectedQualityIdx = idx })
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        q.label,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (isGated) Color(0xFF64748B) else Color(0xFFF8FAFC),
                                    )
                                    Text(
                                        if (isGated) "Blocked by YouTube PO-Token" else if (q.estimatedSizeBytes > 0) formatBytes(q.estimatedSizeBytes) else q.mimeType,
                                        fontSize = 11.sp,
                                        color = if (isGated) AccentAmber else Color(0xFF94A3B8),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val ready = previewState as? PreviewLoadState.Ready
            val unlocked = ready?.preview?.qualities?.filter { !it.label.contains("[PO-Token Gated]") }.orEmpty()
            val displayQualities = if (unlocked.isNotEmpty()) unlocked else ready?.preview?.qualities.orEmpty()
            val selectedQ = displayQualities.getOrNull(selectedQualityIdx)
            val isGated = selectedQ?.label?.contains("[PO-Token Gated]") == true
            Button(
                enabled = ready != null && displayQualities.isNotEmpty() && !isGated,
                onClick = {
                    val prev = ready!!.preview
                    val q = displayQualities[selectedQualityIdx.coerceIn(0, displayQualities.lastIndex)]
                    vm.startStream(
                        url = q.url,
                        filename = prev.suggestedFilename,
                        resolution = q.label,
                        knownSize = q.estimatedSizeBytes,
                        threads = threads.toInt(),
                        isHls = q.isHls,
                        referer = prev.originalUrl,
                        audioUrl = q.audioUrl,
                    )
                    onDismiss()
                },
            ) {
                Text("Download Selected")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )

    if (showBrowserUnlock) {
        val captured = remember(url) { ConcurrentHashMap<String, JSONObject>() }
        var delivered by remember(url) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showBrowserUnlock = false },
            containerColor = SurfaceDark,
            title = { Text("Tap Play to Unlock Streams", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Tap Play on the video below. Vortex will capture the unlocked resolutions automatically.",
                        fontSize = 11.sp,
                        color = Color(0xFF94A3B8),
                    )
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mediaPlaybackRequiresUserGesture = false
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                runCatching {
                                    CookieManager.getInstance().setAcceptCookie(true)
                                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                }
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldInterceptRequest(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): WebResourceResponse? {
                                        val raw = request?.url?.toString() ?: return null
                                        val parsed = YouTubeWebSniffer.parseStreamJson(raw)
                                        if (parsed != null) {
                                            captured[parsed.first] = parsed.second
                                            val hasMuxedOrHls = captured.values.any { !it.optBoolean("is_audio_only") && it.optBoolean("has_audio") }
                                            val hasVideoAndAudio = captured.values.any { !it.optBoolean("is_audio_only") } &&
                                                captured.values.any { it.optBoolean("has_audio") }
                                            if ((hasMuxedOrHls || hasVideoAndAudio) && !delivered) {
                                                delivered = true
                                                val arr = JSONArray()
                                                captured.values.forEach { arr.put(it) }
                                                postDelayed({
                                                    vm.applySniffedStreams(url, arr.toString())
                                                    showBrowserUnlock = false
                                                }, 600)
                                            }
                                        }
                                        return null
                                    }
                                }
                                loadUrl(YouTubeWebSniffer.buildMobileWatchUrl(url))
                            }
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (captured.isNotEmpty() && !delivered) {
                            delivered = true
                            val arr = JSONArray()
                            captured.values.forEach { arr.put(it) }
                            vm.applySniffedStreams(url, arr.toString())
                        }
                        showBrowserUnlock = false
                    },
                ) {
                    Text("Done")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBrowserUnlock = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun AddTorrentDialog(
    initialInput: String,
    defaultSequential: Boolean,
    onStartMagnet: (String, Boolean) -> Unit,
    onPickTorrent: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember(initialInput) { mutableStateOf(initialInput) }
    var sequential by remember { mutableStateOf(defaultSequential) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        title = { Text("Add Magnet or .torrent") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("magnet:?xt=urn:btih:...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(onClick = { onPickTorrent(sequential) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Browse .torrent file...")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = sequential, onCheckedChange = { sequential = it })
                    Text("Sequential Streaming Mode", fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = input.trim().startsWith("magnet:"),
                onClick = { onStartMagnet(input.trim(), sequential) },
            ) {
                Text("Start Torrent")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )

    if (showBrowserUnlock) {
        val captured = remember(url) { ConcurrentHashMap<String, JSONObject>() }
        var delivered by remember(url) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showBrowserUnlock = false },
            containerColor = SurfaceDark,
            title = { Text("Tap Play to Unlock Streams", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Tap Play on the video below. Vortex will capture the unlocked resolutions automatically.",
                        fontSize = 11.sp,
                        color = Color(0xFF94A3B8),
                    )
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mediaPlaybackRequiresUserGesture = false
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                runCatching {
                                    CookieManager.getInstance().setAcceptCookie(true)
                                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                }
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldInterceptRequest(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): WebResourceResponse? {
                                        val raw = request?.url?.toString() ?: return null
                                        val parsed = YouTubeWebSniffer.parseStreamJson(raw)
                                        if (parsed != null) {
                                            captured[parsed.first] = parsed.second
                                            val hasMuxedOrHls = captured.values.any { !it.optBoolean("is_audio_only") && it.optBoolean("has_audio") }
                                            val hasVideoAndAudio = captured.values.any { !it.optBoolean("is_audio_only") } &&
                                                captured.values.any { it.optBoolean("has_audio") }
                                            if ((hasMuxedOrHls || hasVideoAndAudio) && !delivered) {
                                                delivered = true
                                                val arr = JSONArray()
                                                captured.values.forEach { arr.put(it) }
                                                postDelayed({
                                                    vm.applySniffedStreams(url, arr.toString())
                                                    showBrowserUnlock = false
                                                }, 600)
                                            }
                                        }
                                        return null
                                    }
                                }
                                loadUrl(YouTubeWebSniffer.buildMobileWatchUrl(url))
                            }
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (captured.isNotEmpty() && !delivered) {
                            delivered = true
                            val arr = JSONArray()
                            captured.values.forEach { arr.put(it) }
                            vm.applySniffedStreams(url, arr.toString())
                        }
                        showBrowserUnlock = false
                    },
                ) {
                    Text("Done")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBrowserUnlock = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun SettingsDialog(
    config: VortexConfigUi,
    vm: VortexViewModel,
    onDismiss: () -> Unit,
) {
    var threads by remember { mutableStateOf(config.defaultThreads.toFloat()) }
    var limitKbps by remember { mutableStateOf((config.globalDownloadLimitBps / 1024L).toString()) }
    var seqDefault by remember { mutableStateOf(config.sequentialTorrentsDefault) }
    var clipMonitor by remember { mutableStateOf(config.clipboardMonitor) }
    var autoUpdate by remember { mutableStateOf(config.autoUpdate) }
    val updateMsg by vm.updateMessage.collectAsState()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        title = { Text("Vortex Settings (v${BuildConfig.VERSION_NAME})") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Save Folder: ${config.downloadDir}", fontSize = 11.sp, color = Color(0xFF94A3B8))
                Text("Default IDM Threads: ${threads.toInt()}", fontSize = 13.sp)
                Slider(value = threads, onValueChange = { threads = it }, valueRange = 1f..16f, steps = 14)
                OutlinedTextField(
                    value = limitKbps,
                    onValueChange = { limitKbps = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Speed Limit KB/s (0 = Unlimited)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = seqDefault, onCheckedChange = { seqDefault = it })
                    Text("Sequential Torrents by Default", fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = clipMonitor, onCheckedChange = { clipMonitor = it })
                    Text("Clipboard Auto-Capture", fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = autoUpdate, onCheckedChange = { autoUpdate = it })
                    Text("Check GitHub Updates", fontSize = 13.sp)
                }
                OutlinedButton(onClick = { vm.checkForUpdates(BuildConfig.VERSION_NAME) }) {
                    Text("Check for Updates Now")
                }
                if (!updateMsg.isNullOrBlank()) {
                    Text(updateMsg!!, fontSize = 11.sp, color = AccentBlue)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                vm.saveConfig(
                    threads = threads.toInt(),
                    downloadLimitKbps = limitKbps.toLongOrNull() ?: 0L,
                    sequentialDefault = seqDefault,
                    clipboardMonitor = clipMonitor,
                    autoUpdate = autoUpdate,
                )
                onDismiss()
            }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
