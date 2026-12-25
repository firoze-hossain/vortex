//! vortex-ffi: Shared C-ABI & Android JNI bridge for Vortex Studio (Android Kotlin & iOS Swift).

use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use vortex_core::engine::{DownloadTask, TaskFilter, VortexEngine};
use vortex_core::media::preview::fetch_url_preview;
use vortex_core::metainfo::TorrentMeta;
use vortex_core::persistence::{set_custom_dirs, VortexConfig};
use vortex_core::piece_picker::{PieceState, PickerStrategy};

static ENGINE: OnceLock<Arc<Mutex<Option<VortexEngine>>>> = OnceLock::new();
static TICKER_STARTED: AtomicBool = AtomicBool::new(false);

fn engine_slot() -> &'static Arc<Mutex<Option<VortexEngine>>> {
    ENGINE.get_or_init(|| Arc::new(Mutex::new(None)))
}

fn cstr_to_string(ptr: *const c_char) -> String {
    if ptr.is_null() {
        return String::new();
    }
    unsafe { CStr::from_ptr(ptr) }
        .to_string_lossy()
        .into_owned()
}

fn into_c_string(s: String) -> *mut c_char {
    CString::new(s)
        .unwrap_or_else(|_| CString::new("{}").unwrap())
        .into_raw()
}

#[derive(Serialize)]
struct ChunkDto {
    id: usize,
    progress_pct: f32,
    speed_bps: u64,
    status: String,
}

#[derive(Serialize)]
struct PeerDto {
    addr: String,
    client: String,
    progress_pct: f32,
    down_bps: u64,
    up_bps: u64,
    state: String,
}

#[derive(Serialize)]
struct TaskDto {
    id: u64,
    kind: &'static str,
    name: String,
    resolution: String,
    total_size: u64,
    downloaded_bytes: u64,
    uploaded_bytes: u64,
    download_rate_bps: u64,
    upload_rate_bps: u64,
    progress_pct: f32,
    eta_seconds: Option<u64>,
    status: &'static str,
    save_path: String,
    seeders: u32,
    leechers: u32,
    sequential: bool,
    message: Option<String>,
    chunks: Vec<ChunkDto>,
    piece_count: usize,
    piece_states: Vec<u8>,
    peers: Vec<PeerDto>,
    files: Vec<String>,
}

#[derive(Serialize)]
struct TasksResponseDto {
    tasks: Vec<TaskDto>,
    total_download_bps: u64,
    total_upload_bps: u64,
}

#[derive(Deserialize)]
struct StreamStartReq {
    url: String,
    #[serde(default)]
    filename: String,
    #[serde(default)]
    resolution: String,
    #[serde(default)]
    known_size: u64,
    #[serde(default = "default_threads")]
    threads: usize,
    #[serde(default)]
    is_hls: bool,
    #[serde(default)]
    referer: Option<String>,
    #[serde(default)]
    audio_url: Option<String>,
}

fn default_threads() -> usize {
    8
}

#[derive(Serialize)]
struct PreviewOutDto {
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
    #[serde(flatten)]
    preview: Option<vortex_core::media::preview::MediaPreview>,
    #[serde(skip_serializing_if = "Option::is_none")]
    thumbnail_base64: Option<String>,
}

pub fn core_init(data_dir: &str, download_dir: &str) -> String {
    if !data_dir.is_empty() && !download_dir.is_empty() {
        set_custom_dirs(PathBuf::from(data_dir), PathBuf::from(download_dir));
    }
    let slot = engine_slot();
    {
        let mut guard = slot.lock().unwrap();
        if guard.is_none() {
            let mut eng = VortexEngine::new();
            eng.load_persisted();
            *guard = Some(eng);
        }
    }

    if !TICKER_STARTED.swap(true, Ordering::SeqCst) {
        let eng_arc = Arc::clone(slot);
        std::thread::Builder::new()
            .name("vortex-mobile-tick".into())
            .spawn(move || {
                let mut last_tick = Instant::now();
                let mut last_save = Instant::now();
                loop {
                    std::thread::sleep(Duration::from_millis(250));
                    let now = Instant::now();
                    let dt = now.duration_since(last_tick).as_millis().max(1) as u64;
                    last_tick = now;
                    if let Ok(mut guard) = eng_arc.lock() {
                        if let Some(eng) = guard.as_mut() {
                            eng.tick(dt);
                            if eng.take_dirty() && last_save.elapsed() >= Duration::from_secs(2) {
                                eng.save_persisted();
                                last_save = Instant::now();
                            }
                        }
                    }
                }
            })
            .ok();
    }

    serde_json::json!({ "ok": true }).to_string()
}

pub fn core_tick(delta_ms: u64) {
    if let Ok(mut guard) = engine_slot().lock() {
        if let Some(eng) = guard.as_mut() {
            eng.tick(delta_ms.max(1));
        }
    }
}

pub fn core_preview_url(url: &str) -> String {
    match fetch_url_preview(url) {
        Ok(prev) => {
            let thumb_b64 = prev.thumbnail_bytes.as_deref().map(base64_encode);
            serde_json::to_string(&PreviewOutDto {
                ok: true,
                error: None,
                preview: Some(prev),
                thumbnail_base64: thumb_b64,
            })
            .unwrap_or_else(|e| serde_json::json!({ "ok": false, "error": e.to_string() }).to_string())
        }
        Err(e) => serde_json::json!({ "ok": false, "error": e }).to_string(),
    }
}

pub fn core_report_sniffed_streams(page_url: &str, json_qualities: &str) -> String {
    let qualities: Vec<vortex_core::sniffer::MediaStreamQuality> = match serde_json::from_str(json_qualities) {
        Ok(q) => q,
        Err(e) => return serde_json::json!({ "ok": false, "error": e.to_string() }).to_string(),
    };
    let count = qualities.len();
    vortex_core::sniffer::record_browser_streams(page_url, &qualities);
    vortex_core::media::preview::invalidate_preview_cache(page_url);
    serde_json::json!({ "ok": true, "count": count }).to_string()
}

pub fn core_start_stream(json_req: &str) -> String {
    let req: StreamStartReq = match serde_json::from_str(json_req) {
        Ok(r) => r,
        Err(e) => return serde_json::json!({ "ok": false, "error": format!("Invalid JSON: {}", e) }).to_string(),
    };
    let filename = if req.filename.trim().is_empty() {
        vortex_core::network::http::filename_from_url(&req.url)
    } else {
        vortex_core::network::http::sanitize_filename(&req.filename)
    };
    let resolution = if req.resolution.trim().is_empty() {
        "Auto".to_string()
    } else {
        req.resolution
    };

    let mut guard = engine_slot().lock().unwrap();
    let Some(eng) = guard.as_mut() else {
        return serde_json::json!({ "ok": false, "error": "Engine not initialized" }).to_string();
    };
    let threads = req.threads.clamp(1, 16);
    match eng.start_real_stream_with_audio(
        &filename,
        &req.url,
        &resolution,
        req.known_size,
        threads,
        req.is_hls,
        req.referer,
        None,
        req.audio_url,
    ) {
        Ok(id) => serde_json::json!({ "ok": true, "id": id, "filename": filename }).to_string(),
        Err(e) => serde_json::json!({ "ok": false, "error": e }).to_string(),
    }
}

pub fn core_start_magnet(uri: &str, sequential: bool) -> String {
    let mut guard = engine_slot().lock().unwrap();
    let Some(eng) = guard.as_mut() else {
        return serde_json::json!({ "ok": false, "error": "Engine not initialized" }).to_string();
    };
    match eng.start_real_magnet(uri, None, sequential) {
        Ok(id) => serde_json::json!({ "ok": true, "id": id }).to_string(),
        Err(e) => serde_json::json!({ "ok": false, "error": e }).to_string(),
    }
}

pub fn core_start_torrent_bytes(data: &[u8], sequential: bool) -> String {
    let meta = match TorrentMeta::from_bytes(data) {
        Ok(m) => m,
        Err(e) => return serde_json::json!({ "ok": false, "error": format!("Invalid .torrent: {}", e) }).to_string(),
    };
    let mut guard = engine_slot().lock().unwrap();
    let Some(eng) = guard.as_mut() else {
        return serde_json::json!({ "ok": false, "error": "Engine not initialized" }).to_string();
    };
    match eng.start_real_torrent(meta, None, sequential) {
        Ok(id) => serde_json::json!({ "ok": true, "id": id }).to_string(),
        Err(e) => serde_json::json!({ "ok": false, "error": e }).to_string(),
    }
}

pub fn core_get_tasks_json(filter_str: &str) -> String {
    let filter = match filter_str.to_ascii_lowercase().as_str() {
        "torrents" => TaskFilter::Torrents,
        "streams" => TaskFilter::Streams,
        "completed" => TaskFilter::Completed,
        "active" => TaskFilter::Active,
        _ => TaskFilter::All,
    };
    let guard = engine_slot().lock().unwrap();
    let Some(eng) = guard.as_ref() else {
        return serde_json::json!({ "tasks": [], "total_download_bps": 0, "total_upload_bps": 0 }).to_string();
    };

    let tasks: Vec<TaskDto> = eng
        .filtered_tasks(filter)
        .into_iter()
        .map(|t| match t {
            DownloadTask::Stream(s) => TaskDto {
                id: s.id,
                kind: "stream",
                name: s.name.clone(),
                resolution: s.resolution.clone(),
                total_size: s.total_size,
                downloaded_bytes: s.downloaded_bytes,
                uploaded_bytes: 0,
                download_rate_bps: s.download_rate_bps,
                upload_rate_bps: 0,
                progress_pct: s.progress_pct(),
                eta_seconds: s.eta_seconds(),
                status: s.status.label(),
                save_path: s.save_path.to_string_lossy().into_owned(),
                seeders: 0,
                leechers: 0,
                sequential: false,
                message: s.error_msg.clone(),
                chunks: s
                    .segmented
                    .chunks
                    .iter()
                    .map(|c| ChunkDto {
                        id: c.id,
                        progress_pct: c.progress_pct(),
                        speed_bps: c.speed_bps,
                        status: format!("{:?}", c.status),
                    })
                    .collect(),
                piece_count: 0,
                piece_states: Vec::new(),
                peers: Vec::new(),
                files: vec![s.name.clone()],
            },
            DownloadTask::Torrent(tt) => {
                // Downsample piece states to <= 120 buckets for fast mobile UI rendering
                let total_p = tt.piece_picker.num_pieces;
                let max_buckets = 120usize;
                let piece_states = if total_p == 0 {
                    Vec::new()
                } else if total_p <= max_buckets {
                    (0..total_p)
                        .map(|i| match tt.piece_picker.states.get(i) {
                            Some(PieceState::Verified) => 2,
                            Some(PieceState::Downloading { .. }) => 1,
                            _ => {
                                if tt.piece_picker.bitfield.has_piece(i) {
                                    2
                                } else {
                                    0
                                }
                            }
                        })
                        .collect()
                } else {
                    (0..max_buckets)
                        .map(|b| {
                            let idx = (b * total_p) / max_buckets;
                            if tt.piece_picker.bitfield.has_piece(idx) {
                                2
                            } else if matches!(
                                tt.piece_picker.states.get(idx),
                                Some(PieceState::Downloading { .. })
                            ) {
                                1
                            } else {
                                0
                            }
                        })
                        .collect()
                };

                TaskDto {
                    id: tt.id,
                    kind: "torrent",
                    name: tt.name.clone(),
                    resolution: if tt.piece_picker.strategy == PickerStrategy::SequentialStreaming {
                        "Sequential".into()
                    } else {
                        "Rarest-First".into()
                    },
                    total_size: tt.total_size,
                    downloaded_bytes: tt.downloaded_bytes,
                    uploaded_bytes: tt.uploaded_bytes,
                    download_rate_bps: tt.download_rate_bps,
                    upload_rate_bps: tt.upload_rate_bps,
                    progress_pct: tt.progress_pct(),
                    eta_seconds: tt.eta_seconds(),
                    status: tt.status.label(),
                    save_path: tt.save_path.to_string_lossy().into_owned(),
                    seeders: tt.seeders,
                    leechers: tt.leechers,
                    sequential: tt.piece_picker.strategy == PickerStrategy::SequentialStreaming,
                    message: tt.last_message.clone(),
                    chunks: Vec::new(),
                    piece_count: total_p,
                    piece_states,
                    peers: tt
                        .peers
                        .iter()
                        .take(30)
                        .map(|p| PeerDto {
                            addr: p.addr.clone(),
                            client: p.client.clone(),
                            progress_pct: p.progress_pct,
                            down_bps: p.down_bps,
                            up_bps: p.up_bps,
                            state: p.state.clone(),
                        })
                        .collect(),
                    files: tt.meta.files.iter().map(|f| f.path.clone()).collect(),
                }
            }
        })
        .collect();

    serde_json::to_string(&TasksResponseDto {
        tasks,
        total_download_bps: eng.total_download_rate_bps(),
        total_upload_bps: eng.total_upload_rate_bps(),
    })
    .unwrap_or_else(|_| r#"{"tasks":[],"total_download_bps":0,"total_upload_bps":0}"#.to_string())
}

pub fn core_pause_task(id: u64) -> bool {
    if let Ok(mut guard) = engine_slot().lock() {
        if let Some(eng) = guard.as_mut() {
            eng.pause_task(id);
            return true;
        }
    }
    false
}

pub fn core_resume_task(id: u64) -> bool {
    if let Ok(mut guard) = engine_slot().lock() {
        if let Some(eng) = guard.as_mut() {
            eng.resume_task(id);
            return true;
        }
    }
    false
}

pub fn core_remove_task(id: u64, delete_files: bool) -> bool {
    if let Ok(mut guard) = engine_slot().lock() {
        if let Some(eng) = guard.as_mut() {
            eng.remove_task_with_files(id, delete_files);
            return true;
        }
    }
    false
}

pub fn core_toggle_sequential(id: u64) -> bool {
    if let Ok(mut guard) = engine_slot().lock() {
        if let Some(eng) = guard.as_mut() {
            eng.toggle_torrent_strategy(id);
            return true;
        }
    }
    false
}

pub fn core_get_config_json() -> String {
    let guard = engine_slot().lock().unwrap();
    let cfg = guard
        .as_ref()
        .map(|e| e.config.clone())
        .unwrap_or_else(VortexConfig::default);
    serde_json::to_string(&cfg).unwrap_or_else(|_| "{}".into())
}

pub fn core_update_config(json_cfg: &str) -> String {
    let new_cfg: VortexConfig = match serde_json::from_str(json_cfg) {
        Ok(c) => c,
        Err(e) => return serde_json::json!({ "ok": false, "error": e.to_string() }).to_string(),
    };
    let mut guard = engine_slot().lock().unwrap();
    if let Some(eng) = guard.as_mut() {
        eng.set_global_download_limit(new_cfg.global_download_limit_bps);
        eng.config = new_cfg;
        eng.save_persisted();
        serde_json::json!({ "ok": true }).to_string()
    } else {
        serde_json::json!({ "ok": false, "error": "Engine not initialized" }).to_string()
    }
}

pub fn core_check_update(current_version: &str) -> String {
    let repo = vortex_core::updater::configured_repo();
    match vortex_core::updater::check_for_update(&repo, current_version) {
        Ok(Some(info)) => serde_json::json!({
            "ok": true,
            "update_available": true,
            "latest_version": info.latest_version,
            "release_url": info.release_url
        })
        .to_string(),
        Ok(None) => serde_json::json!({ "ok": true, "update_available": false }).to_string(),
        Err(e) => serde_json::json!({ "ok": false, "error": e }).to_string(),
    }
}

// ---------- C-ABI Exports (iOS Swift & C callers) ----------

#[no_mangle]
pub extern "C" fn vortex_init(data_dir: *const c_char, download_dir: *const c_char) -> *mut c_char {
    into_c_string(core_init(&cstr_to_string(data_dir), &cstr_to_string(download_dir)))
}

#[no_mangle]
pub extern "C" fn vortex_tick(delta_ms: u64) {
    core_tick(delta_ms);
}

#[no_mangle]
pub extern "C" fn vortex_preview_url(url: *const c_char) -> *mut c_char {
    into_c_string(core_preview_url(&cstr_to_string(url)))
}

#[no_mangle]
pub extern "C" fn vortex_report_sniffed_streams(
    page_url: *const c_char,
    json_qualities: *const c_char,
) -> *mut c_char {
    into_c_string(core_report_sniffed_streams(
        &cstr_to_string(page_url),
        &cstr_to_string(json_qualities),
    ))
}

#[no_mangle]
pub extern "C" fn vortex_start_stream(json_req: *const c_char) -> *mut c_char {
    into_c_string(core_start_stream(&cstr_to_string(json_req)))
}

#[no_mangle]
pub extern "C" fn vortex_start_magnet(uri: *const c_char, sequential: bool) -> *mut c_char {
    into_c_string(core_start_magnet(&cstr_to_string(uri), sequential))
}

#[no_mangle]
pub extern "C" fn vortex_start_torrent_bytes(
    data: *const u8,
    len: usize,
    sequential: bool,
) -> *mut c_char {
    if data.is_null() || len == 0 {
        return into_c_string(serde_json::json!({ "ok": false, "error": "Empty torrent data" }).to_string());
    }
    let slice = unsafe { std::slice::from_raw_parts(data, len) };
    into_c_string(core_start_torrent_bytes(slice, sequential))
}

#[no_mangle]
pub extern "C" fn vortex_get_tasks_json(filter: *const c_char) -> *mut c_char {
    into_c_string(core_get_tasks_json(&cstr_to_string(filter)))
}

#[no_mangle]
pub extern "C" fn vortex_pause_task(id: u64) -> bool {
    core_pause_task(id)
}

#[no_mangle]
pub extern "C" fn vortex_resume_task(id: u64) -> bool {
    core_resume_task(id)
}

#[no_mangle]
pub extern "C" fn vortex_remove_task(id: u64, delete_files: bool) -> bool {
    core_remove_task(id, delete_files)
}

#[no_mangle]
pub extern "C" fn vortex_toggle_sequential(id: u64) -> bool {
    core_toggle_sequential(id)
}

#[no_mangle]
pub extern "C" fn vortex_get_config_json() -> *mut c_char {
    into_c_string(core_get_config_json())
}

#[no_mangle]
pub extern "C" fn vortex_update_config(json_cfg: *const c_char) -> *mut c_char {
    into_c_string(core_update_config(&cstr_to_string(json_cfg)))
}

#[no_mangle]
pub extern "C" fn vortex_check_update(current_version: *const c_char) -> *mut c_char {
    into_c_string(core_check_update(&cstr_to_string(current_version)))
}

#[no_mangle]
pub extern "C" fn vortex_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        unsafe {
            let _ = CString::from_raw(ptr);
        }
    }
}

// ---------- Android JNI Exports (com.vortex.studio.core.VortexNative) ----------

#[cfg(target_os = "android")]
mod android_jni {
    use super::*;
    use jni::objects::{JByteArray, JClass, JString};
    use jni::sys::{jboolean, jlong, jstring, JNI_TRUE};
    use jni::JNIEnv;

    fn jstr(env: &mut JNIEnv, s: JString) -> String {
        env.get_string(&s)
            .map(|x| x.to_string_lossy().into_owned())
            .unwrap_or_default()
    }

    fn ret_jstr(env: &JNIEnv, s: String) -> jstring {
        env.new_string(s)
            .map(|x| x.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_init(
        mut env: JNIEnv,
        _cls: JClass,
        data_dir: JString,
        download_dir: JString,
    ) -> jstring {
        let d = jstr(&mut env, data_dir);
        let dl = jstr(&mut env, download_dir);
        ret_jstr(&env, core_init(&d, &dl))
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_previewUrl(
        mut env: JNIEnv,
        _cls: JClass,
        url: JString,
    ) -> jstring {
        let u = jstr(&mut env, url);
        ret_jstr(&env, core_preview_url(&u))
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_reportSniffedStreams(
        mut env: JNIEnv,
        _cls: JClass,
        page_url: JString,
        json_qualities: JString,
    ) -> jstring {
        let pu = jstr(&mut env, page_url);
        let jq = jstr(&mut env, json_qualities);
        ret_jstr(&env, core_report_sniffed_streams(&pu, &jq))
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_startStream(
        mut env: JNIEnv,
        _cls: JClass,
        json_req: JString,
    ) -> jstring {
        let req = jstr(&mut env, json_req);
        ret_jstr(&env, core_start_stream(&req))
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_startMagnet(
        mut env: JNIEnv,
        _cls: JClass,
        uri: JString,
        sequential: jboolean,
    ) -> jstring {
        let u = jstr(&mut env, uri);
        ret_jstr(&env, core_start_magnet(&u, sequential == JNI_TRUE))
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_startTorrentBytes(
        env: JNIEnv,
        _cls: JClass,
        data: JByteArray,
        sequential: jboolean,
    ) -> jstring {
        let bytes = env.convert_byte_array(data).unwrap_or_default();
        ret_jstr(&env, core_start_torrent_bytes(&bytes, sequential == JNI_TRUE))
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_getTasksJson(
        mut env: JNIEnv,
        _cls: JClass,
        filter: JString,
    ) -> jstring {
        let f = jstr(&mut env, filter);
        ret_jstr(&env, core_get_tasks_json(&f))
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_pauseTask(
        _env: JNIEnv,
        _cls: JClass,
        id: jlong,
    ) -> jboolean {
        if core_pause_task(id as u64) { 1 } else { 0 }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_resumeTask(
        _env: JNIEnv,
        _cls: JClass,
        id: jlong,
    ) -> jboolean {
        if core_resume_task(id as u64) { 1 } else { 0 }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_removeTask(
        _env: JNIEnv,
        _cls: JClass,
        id: jlong,
        delete_files: jboolean,
    ) -> jboolean {
        if core_remove_task(id as u64, delete_files == JNI_TRUE) { 1 } else { 0 }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_toggleSequential(
        _env: JNIEnv,
        _cls: JClass,
        id: jlong,
    ) -> jboolean {
        if core_toggle_sequential(id as u64) { 1 } else { 0 }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_getConfigJson(
        env: JNIEnv,
        _cls: JClass,
    ) -> jstring {
        ret_jstr(&env, core_get_config_json())
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_updateConfig(
        mut env: JNIEnv,
        _cls: JClass,
        json_cfg: JString,
    ) -> jstring {
        let cfg = jstr(&mut env, json_cfg);
        ret_jstr(&env, core_update_config(&cfg))
    }

    #[no_mangle]
    pub extern "system" fn Java_com_vortex_studio_core_VortexNative_checkUpdate(
        mut env: JNIEnv,
        _cls: JClass,
        current_version: JString,
    ) -> jstring {
        let v = jstr(&mut env, current_version);
        ret_jstr(&env, core_check_update(&v))
    }
}

fn base64_encode(bytes: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity((bytes.len() + 2) / 3 * 4);
    for chunk in bytes.chunks(3) {
        let b0 = chunk[0] as usize;
        let b1 = chunk.get(1).copied().unwrap_or(0) as usize;
        let b2 = chunk.get(2).copied().unwrap_or(0) as usize;
        let n = (b0 << 16) | (b1 << 8) | b2;
        out.push(TABLE[(n >> 18) & 63] as char);
        out.push(TABLE[(n >> 12) & 63] as char);
        out.push(if chunk.len() > 1 { TABLE[(n >> 6) & 63] as char } else { '=' });
        out.push(if chunk.len() > 2 { TABLE[n & 63] as char } else { '=' });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_ffi_init_and_magnet_lifecycle() {
        let tmp = std::env::temp_dir().join("vortex_ffi_test");
        let _ = std::fs::remove_dir_all(&tmp);
        let init_res = core_init(
            &tmp.join("data").to_string_lossy(),
            &tmp.join("dl").to_string_lossy(),
        );
        let v: serde_json::Value = serde_json::from_str(&init_res).unwrap();
        assert_eq!(v["ok"], true);

        let mag_res = core_start_magnet(
            "magnet:?xt=urn:btih:2fd4e1c67a2d28fced849ee1bb76e7391b93eb12&dn=TestFfi",
            true,
        );
        let mv: serde_json::Value = serde_json::from_str(&mag_res).unwrap();
        assert_eq!(mv["ok"], true);
        let id = mv["id"].as_u64().unwrap();

        let tasks_json = core_get_tasks_json("all");
        let tv: serde_json::Value = serde_json::from_str(&tasks_json).unwrap();
        assert!(tv["tasks"].as_array().unwrap().iter().any(|t| t["id"] == id));

        assert!(core_pause_task(id));
        assert!(core_resume_task(id));
        assert!(core_toggle_sequential(id));
        assert!(core_remove_task(id, true));

        let _ = std::fs::remove_dir_all(&tmp);
    }
}
