//! vortex-core/src/network/http.rs
//! Real HTTP/HTTPS client layer built over minreq (rustls + webpki-roots).

use std::io::Read;

pub const DEFAULT_USER_AGENT: &str =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

pub const VISIONOS_USER_AGENT: &str =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";

pub fn user_agent_for_url(url: &str) -> &'static str {
    if url.contains("googlevideo.com") {
        if url.contains("c=VISIONOS") {
            return VISIONOS_USER_AGENT;
        }
        if url.contains("c=ANDROID_VR") {
            return "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
        }
        if url.contains("c=ANDROID") {
            return "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip";
        }
        if url.contains("c=IOS") {
            return "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_1 like Mac OS X;)";
        }
    }
    DEFAULT_USER_AGENT
}

fn is_non_browser_yt_client(url: &str) -> bool {
    url.contains("googlevideo.com")
        && (url.contains("c=ANDROID") || url.contains("c=IOS") || url.contains("c=VISIONOS"))
}

fn should_send_referer(url: &str) -> bool {
    !is_non_browser_yt_client(url)
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ProbeResult {
    pub final_url: String,
    pub status_code: u16,
    pub content_length: Option<u64>,
    pub accept_ranges: bool,
    pub content_type: String,
    pub etag: Option<String>,
    pub filename: String,
}

/// Probes a URL via HEAD (falling back to GET Range: bytes=0-0) to discover real file size,
/// range-resume capability, MIME type, and suggested filename.
pub fn probe_url(url: &str, referer: Option<&str>) -> Result<ProbeResult, String> {
    let ua = user_agent_for_url(url);
    let send_ref = should_send_referer(url);
    let is_browser_yt = url.contains("googlevideo.com") && !is_non_browser_yt_client(url);
    let mut req = minreq::head(url)
        .with_header("User-Agent", ua)
        .with_timeout(8);
    if is_browser_yt {
        req = req
            .with_header("Origin", "https://www.youtube.com")
            .with_header("Referer", "https://www.youtube.com/");
    } else if send_ref {
        if let Some(r) = referer {
            if !r.is_empty() {
                req = req.with_header("Referer", r);
            }
        }
    }

    if let Ok(resp) = req.send() {
        if (200..400).contains(&resp.status_code) {
            let content_length = header_ci(&resp.headers, "content-length").and_then(|v| v.parse::<u64>().ok());
            let accept_ranges = header_ci(&resp.headers, "accept-ranges")
                .map(|v| v.to_ascii_lowercase().contains("bytes"))
                .unwrap_or(false);
            let content_type = header_ci(&resp.headers, "content-type")
                .unwrap_or("application/octet-stream")
                .to_string();
            let etag = header_ci(&resp.headers, "etag").map(|s| s.to_string());
            let disp = header_ci(&resp.headers, "content-disposition");
            let filename = parse_disposition_filename(disp).unwrap_or_else(|| filename_from_url(&resp.url));

            if content_length.is_some() || accept_ranges {
                return Ok(ProbeResult {
                    final_url: resp.url,
                    status_code: resp.status_code,
                    content_length,
                    accept_ranges,
                    content_type,
                    etag,
                    filename,
                });
            }
        }
    }

    // Fallback: GET with Range: bytes=0-0 (with 3 retries for transient mobile DNS/socket errors)
    let mut last_probe_err = String::new();
    let mut resp_opt = None;
    for attempt in 0..3 {
        let mut get_req = minreq::get(url)
            .with_header("User-Agent", ua)
            .with_header("Range", "bytes=0-0")
            .with_timeout(8);
        if is_browser_yt {
            get_req = get_req
                .with_header("Origin", "https://www.youtube.com")
                .with_header("Referer", "https://www.youtube.com/");
        } else if send_ref {
            if let Some(r) = referer {
                if !r.is_empty() {
                    get_req = get_req.with_header("Referer", r);
                }
            }
        }

        match get_req.send_lazy() {
            Ok(r) if (200..400).contains(&r.status_code) => {
                resp_opt = Some(r);
                break;
            }
            Ok(r) => {
                last_probe_err = format!("HTTP error status {}", r.status_code);
                // Plain GET without Range fallback (some CDNs reject Range: 0-0 with 403/416)
                let mut plain = minreq::get(url)
                    .with_header("User-Agent", ua)
                    .with_timeout(8);
                if is_browser_yt {
                    plain = plain
                        .with_header("Origin", "https://www.youtube.com")
                        .with_header("Referer", "https://www.youtube.com/");
                } else if send_ref {
                    if let Some(r) = referer {
                        if !r.is_empty() {
                            plain = plain.with_header("Referer", r);
                        }
                    }
                }
                if let Ok(pr) = plain.send_lazy() {
                    if (200..400).contains(&pr.status_code) {
                        resp_opt = Some(pr);
                        break;
                    }
                }
                break;
            }
            Err(e) => {
                last_probe_err = format!("HTTP probe failed: {}", e);
                if attempt < 2 {
                    std::thread::sleep(std::time::Duration::from_millis(400 * (attempt as u64 + 1)));
                }
            }
        }
    }
    let resp = resp_opt.ok_or(last_probe_err)?;

    let status_code = resp.status_code;
    if status_code < 200 || status_code >= 400 {
        return Err(format!("HTTP error status {}", status_code));
    }

    let content_range = header_ci(&resp.headers, "content-range").map(|s| s.to_string());
    let total_from_range = content_range.as_deref().and_then(parse_content_range_total);
    let content_length = total_from_range
        .or_else(|| header_ci(&resp.headers, "content-length").and_then(|v| v.parse::<u64>().ok()));

    let accept_ranges = status_code == 206
        || header_ci(&resp.headers, "accept-ranges")
            .map(|v| v.to_ascii_lowercase().contains("bytes"))
            .unwrap_or(false);

    let content_type = header_ci(&resp.headers, "content-type")
        .unwrap_or("application/octet-stream")
        .to_string();
    let etag = header_ci(&resp.headers, "etag").map(|s| s.to_string());
    let disp = header_ci(&resp.headers, "content-disposition");
    let filename = parse_disposition_filename(disp).unwrap_or_else(|| filename_from_url(&resp.url));
    let final_url = if resp.url.is_empty() { url.to_string() } else { resp.url };

    Ok(ProbeResult {
        final_url,
        status_code,
        content_length,
        accept_ranges,
        content_type,
        etag,
        filename,
    })
}

pub fn get_text(url: &str, referer: Option<&str>) -> Result<String, String> {
    let mut req = minreq::get(url)
        .with_header("User-Agent", DEFAULT_USER_AGENT)
        .with_header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
        .with_header("Accept-Language", "en-US,en;q=0.9")
        .with_header("Sec-Fetch-Dest", "document")
        .with_header("Sec-Fetch-Mode", "navigate")
        .with_header("Sec-Fetch-Site", "none")
        .with_timeout(12);
    if let Some(r) = referer {
        if !r.is_empty() {
            req = req.with_header("Referer", r);
        }
    }
    let resp = req.send().map_err(|e| format!("HTTP GET failed: {}", e))?;
    if resp.status_code < 200 || resp.status_code >= 400 {
        return Err(format!("HTTP status {}", resp.status_code));
    }
    resp.as_str()
        .map(|s| s.to_string())
        .map_err(|e| format!("UTF-8 decode error: {}", e))
}

pub fn post_json(url: &str, json_body: &str, user_agent: Option<&str>, extra_headers: &[(&str, &str)]) -> Result<String, String> {
    let mut req = minreq::post(url)
        .with_header("Content-Type", "application/json")
        .with_header("User-Agent", user_agent.unwrap_or(DEFAULT_USER_AGENT))
        .with_body(json_body.as_bytes().to_vec())
        .with_timeout(12);
    for &(k, v) in extra_headers {
        req = req.with_header(k, v);
    }
    let resp = req.send().map_err(|e| format!("HTTP POST failed: {}", e))?;
    if resp.status_code < 200 || resp.status_code >= 400 {
        return Err(format!("HTTP POST status {}", resp.status_code));
    }
    resp.as_str()
        .map(|s| s.to_string())
        .map_err(|e| format!("UTF-8 decode error: {}", e))
}

pub fn get_bytes(url: &str, referer: Option<&str>, max_bytes: usize) -> Result<Vec<u8>, String> {
    let mut req = minreq::get(url)
        .with_header("User-Agent", DEFAULT_USER_AGENT)
        .with_timeout(12);
    if let Some(r) = referer {
        if !r.is_empty() {
            req = req.with_header("Referer", r);
        }
    }
    let resp = req.send_lazy().map_err(|e| format!("HTTP GET failed: {}", e))?;
    if resp.status_code < 200 || resp.status_code >= 400 {
        return Err(format!("HTTP status {}", resp.status_code));
    }
    let mut out = Vec::new();
    let mut buf = [0u8; 8192];
    let mut reader = resp;
    while out.len() < max_bytes {
        match reader.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                let take = n.min(max_bytes - out.len());
                out.extend_from_slice(&buf[..take]);
            }
            Err(e) => return Err(format!("Stream read error: {}", e)),
        }
    }
    Ok(out)
}

pub fn open_range_stream(
    url: &str,
    range: Option<(u64, u64)>,
    referer: Option<&str>,
) -> Result<minreq::ResponseLazy, String> {
    let ua = user_agent_for_url(url);
    let is_browser_yt = url.contains("googlevideo.com") && !is_non_browser_yt_client(url);
    let mut req = minreq::get(url)
        .with_header("User-Agent", ua)
        .with_timeout(120);
    if let Some((start, end)) = range {
        req = req.with_header("Range", format!("bytes={}-{}", start, end));
    }
    if is_browser_yt {
        req = req
            .with_header("Origin", "https://www.youtube.com")
            .with_header("Referer", "https://www.youtube.com/");
    } else if should_send_referer(url) {
        if let Some(r) = referer {
            if !r.is_empty() {
                req = req.with_header("Referer", r);
            }
        }
    }
    let resp = req.send_lazy().map_err(|e| format!("HTTP stream connect error: {}", e))?;
    if resp.status_code < 200 || resp.status_code >= 400 {
        if resp.status_code == 403 && url.contains("googlevideo.com") {
            if cfg!(any(target_os = "android", target_os = "ios")) {
                return Err("YouTube 403 (PO-Token gated). Please select an unlocked MP4/HLS quality.".into());
            }
            return Err("YouTube 403 (HD stream requires PO-Token). Use '360p MP4 (Direct)' or install yt-dlp / Browser Extension.".into());
        }
        return Err(format!("HTTP stream returned status {}", resp.status_code));
    }
    Ok(resp)
}

fn header_ci<'a>(headers: &'a [(String, String)], name: &str) -> Option<&'a str> {
    let target = name.to_ascii_lowercase();
    headers
        .iter()
        .find(|(k, _)| k.to_ascii_lowercase() == target)
        .map(|(_, v)| v.as_str())
}

fn parse_content_range_total(val: &str) -> Option<u64> {
    let slash = val.rfind('/')?;
    let total_str = val[slash + 1..].trim();
    if total_str == "*" {
        None
    } else {
        total_str.parse::<u64>().ok()
    }
}

fn parse_disposition_filename(disp: Option<&str>) -> Option<String> {
    let d = disp?;
    let lower = d.to_ascii_lowercase();
    let idx = lower.find("filename=")?;
    let raw = d[idx + 9..].split(';').next()?.trim().trim_matches('"').trim_matches('\'');
    if raw.is_empty() {
        None
    } else {
        Some(sanitize_filename(raw))
    }
}

pub fn filename_from_url(url: &str) -> String {
    let no_frag = url.split('#').next().unwrap_or(url);
    let no_query = no_frag.split('?').next().unwrap_or(no_frag);
    let seg = no_query.rsplit('/').next().unwrap_or("");
    let cleaned = sanitize_filename(seg);
    if cleaned.is_empty() {
        "download.bin".to_string()
    } else {
        cleaned
    }
}

fn decode_html_entities_basic(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(amp) = rest.find('&') {
        out.push_str(&rest[..amp]);
        let after = &rest[amp..];
        if let Some(semi) = after[1..].find(';').filter(|&i| i <= 10) {
            let entity = &after[1..1 + semi];
            let decoded = match entity {
                "amp" => Some('&'),
                "lt" => Some('<'),
                "gt" => Some('>'),
                "quot" => Some('"'),
                "apos" => Some('\''),
                _ if entity.starts_with("#x") || entity.starts_with("#X") => {
                    u32::from_str_radix(&entity[2..], 16).ok().and_then(char::from_u32)
                }
                _ if entity.starts_with('#') => {
                    entity[1..].parse::<u32>().ok().and_then(char::from_u32)
                }
                _ => None,
            };
            if let Some(ch) = decoded {
                out.push(ch);
                rest = &after[2 + semi..];
                continue;
            }
        }
        out.push('&');
        rest = &rest[amp + 1..];
    }
    out.push_str(rest);
    out
}

pub fn sanitize_filename(name: &str) -> String {
    let decoded = decode_html_entities_basic(name);
    let cleaned: String = decoded
        .chars()
        .map(|c| match c {
            '/' | '\\' | '\0' | ':' | '*' | '?' | '"' | '<' | '>' | '|' => '_',
            '\r' | '\n' | '\t' => ' ',
            _ if c.is_control() => ' ',
            _ => c,
        })
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ");

    let max_bytes = 120usize;
    if cleaned.len() <= max_bytes {
        return cleaned;
    }

    // Preserve extension if present (e.g., ".mp4")
    if let Some(dot_idx) = cleaned.rfind('.') {
        let ext = &cleaned[dot_idx..];
        if ext.len() <= 10 && ext.len() > 1 && !ext.contains(' ') {
            let stem_budget = max_bytes.saturating_sub(ext.len());
            let mut end = 0;
            for (idx, ch) in cleaned[..dot_idx].char_indices() {
                if idx + ch.len_utf8() > stem_budget {
                    break;
                }
                end = idx + ch.len_utf8();
            }
            let stem = cleaned[..end].trim_end();
            return format!("{}{}", stem, ext);
        }
    }

    let mut end = 0;
    for (idx, ch) in cleaned.char_indices() {
        if idx + ch.len_utf8() > max_bytes {
            break;
        }
        end = idx + ch.len_utf8();
    }
    cleaned[..end].trim_end().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_filename_and_range_parsing() {
        assert_eq!(parse_content_range_total("bytes 0-0/1048576"), Some(1048576));
        assert_eq!(parse_content_range_total("bytes 0-0/*"), None);
        assert_eq!(
            parse_disposition_filename(Some("attachment; filename=\"video_1080p.mp4\"")),
            Some("video_1080p.mp4".into())
        );
        assert_eq!(
            filename_from_url("https://cdn.example.com/media/clip.mp4?token=abc"),
            "clip.mp4"
        );
        let long_fb = format!("542K views &#xb7; {} #comedy.mp4", "a".repeat(250));
        let sanitized = sanitize_filename(&long_fb);
        assert!(sanitized.len() <= 120);
        assert!(sanitized.ends_with(".mp4"));
        assert!(sanitized.contains('·'));
    }
}
