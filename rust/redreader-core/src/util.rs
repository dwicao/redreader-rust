//! Small string/encoding helpers shared by the other modules.

use serde_json::{json, Value};
use sha2::{Digest, Sha256};

/// Percent-encode a string for use as a URL query/form component
/// (application/x-www-form-urlencoded style, but spaces become `%20` so the
/// result is also safe inside a query string).
pub fn url_encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for &b in s.as_bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(b as char)
            }
            _ => {
                out.push('%');
                out.push(hex_digit(b >> 4));
                out.push(hex_digit(b & 0xF));
            }
        }
    }
    out
}

fn hex_digit(n: u8) -> char {
    match n {
        0..=9 => (b'0' + n) as char,
        10..=15 => (b'A' + n - 10) as char,
        _ => '?',
    }
}

fn hex_val(c: u8) -> Option<u8> {
    match c {
        b'0'..=b'9' => Some(c - b'0'),
        b'a'..=b'f' => Some(c - b'a' + 10),
        b'A'..=b'F' => Some(c - b'A' + 10),
        _ => None,
    }
}

/// Percent-decode a string (`+` is treated as a space, matching form data).
pub fn url_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'%' if i + 2 < bytes.len() => {
                if let (Some(hi), Some(lo)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                    out.push((hi << 4) | lo);
                    i += 3;
                } else {
                    out.push(bytes[i]);
                    i += 1;
                }
            }
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b => {
                out.push(b);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Unescape the HTML entities Reddit commonly emits (`&amp;`, `&lt;`,
/// `&gt;`, `&quot;`, `&#39;`, numeric `&#123;` / `&#x7b;`).
pub fn html_unescape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(pos) = rest.find('&') {
        out.push_str(&rest[..pos]);
        let after = &rest[pos + 1..];
        match after.find(';') {
            Some(semi) if semi <= 12 => {
                let entity = &after[..semi];
                let replacement: Option<String> = match entity {
                    "amp" => Some("&".to_string()),
                    "lt" => Some("<".to_string()),
                    "gt" => Some(">".to_string()),
                    "quot" => Some("\"".to_string()),
                    "apos" => Some("'".to_string()),
                    "nbsp" => Some("\u{00A0}".to_string()),
                    _ => {
                        if let Some(num) = entity.strip_prefix('#') {
                            let code = if let Some(hex) = num.strip_prefix('x').or_else(|| num.strip_prefix('X')) {
                                u32::from_str_radix(hex, 16).ok()
                            } else {
                                num.parse::<u32>().ok()
                            };
                            code.and_then(char::from_u32).map(|c| c.to_string())
                        } else {
                            None
                        }
                    }
                };
                match replacement {
                    Some(r) => {
                        out.push_str(&r);
                        rest = &after[semi + 1..];
                    }
                    None => {
                        out.push('&');
                        rest = after;
                    }
                }
            }
            _ => {
                out.push('&');
                rest = after;
            }
        }
    }
    out.push_str(rest);
    out
}

/// Escape a string for inclusion as HTML text content.
pub fn html_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            _ => out.push(c),
        }
    }
    out
}

// --- base64 (standard alphabet, with padding) -------------------------------

const B64: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

pub fn b64_encode(data: &[u8]) -> String {
    let mut out = String::with_capacity((data.len() + 2) / 3 * 4);
    for chunk in data.chunks(3) {
        let b = [chunk[0], *chunk.get(1).unwrap_or(&0), *chunk.get(2).unwrap_or(&0)];
        out.push(B64[(b[0] >> 2) as usize] as char);
        out.push(B64[(((b[0] & 0x3) << 4) | (b[1] >> 4)) as usize] as char);
        if chunk.len() > 1 {
            out.push(B64[(((b[1] & 0xF) << 2) | (b[2] >> 6)) as usize] as char);
        } else {
            out.push('=');
        }
        if chunk.len() > 2 {
            out.push(B64[(b[2] & 0x3F) as usize] as char);
        } else {
            out.push('=');
        }
    }
    out
}

/// Split a Reddit fullname (`t3_abc123`) into (kind, id-alone).
/// Returns ("t3", "abc123"); for a bare id returns ("", id).
pub fn split_fullname(name: &str) -> (String, String) {
    if let Some(pos) = name.find('_') {
        let (kind, rest) = name.split_at(pos);
        // Reddit kind prefixes are 1-3 chars of [a-z0-9].
        if (1..=3).contains(&kind.len())
            && kind.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit())
        {
            return (kind.to_string(), rest[1..].to_string());
        }
    }
    (String::new(), name.to_string())
}

/// Parse a base36 Reddit id into a u64 (best effort, 0 on failure).
pub fn decode_base36_id(id: &str) -> u64 {
    let mut value: u64 = 0;
    for c in id.chars() {
        let digit = match c.to_digit(36) {
            Some(d) => d as u64,
            None => return 0,
        };
        value = value.saturating_mul(36).saturating_add(digit);
    }
    value
}

/// True when `s` looks like a Reddit base36 id (non-empty, alphanumeric).
pub fn looks_like_reddit_id(s: &str) -> bool {
    !s.is_empty() && s.chars().all(|c| c.is_ascii_alphanumeric())
}

/// URL with query/fragment stripped — for reliable suffix checks.
pub fn strip_query(url: &str) -> &str {
    let end = url.find(|c| c == '?' || c == '#').unwrap_or(url.len());
    &url[..end]
}

fn lower_stripped(url: &str) -> String {
    strip_query(url).to_ascii_lowercase()
}

/// Value of query parameter `name`, lowercased; key match is
/// case-insensitive. None when absent.
fn query_param_value(url: &str, name: &str) -> Option<String> {
    let query = url.split('?').nth(1)?.split('#').next()?;
    query.split('&').find_map(|pair| {
        let (k, v) = pair.split_once('=')?;
        if k.eq_ignore_ascii_case(name) {
            Some(v.to_ascii_lowercase())
        } else {
            None
        }
    })
}

pub fn is_video_file_url(url: &str) -> bool {
    // Reddit GIF posts link preview.redd.it/*.gif?format=mp4 — the bytes
    // are MP4 despite the .gif name, so the query decides. (is_gif_url
    // intentionally still matches these: image downloads of such URLs
    // must keep asking the CDN for GIF bytes.)
    if query_param_value(url, "format").as_deref() == Some("mp4") {
        return true;
    }
    let u = lower_stripped(url);
    u.ends_with(".mp4") || u.ends_with(".webm")
}

pub fn is_gif_url(url: &str) -> bool {
    let u = lower_stripped(url);
    u.ends_with(".gif") || u.ends_with(".gifv")
}

/// URL to fetch when still/animated image bytes are needed: Reddit GIF
/// previews carrying `?format=mp4` serve MP4 video bytes behind a `.gif`
/// name, which no bitmap decoder can show inline. Dropping the format
/// parameter makes the same CDN URL answer animated GIF/WebP bytes
/// instead (other parameters, e.g. `width`/`s`, and any fragment are
/// preserved). Any URL that is not an mp4-format `.gif` is unchanged.
pub fn gif_image_url(url: &str) -> String {
    if !is_gif_url(url) || query_param_value(url, "format").as_deref() != Some("mp4") {
        return url.to_string();
    }
    let Some((base, rest)) = url.split_once('?') else {
        return url.to_string();
    };
    let (query, frag) = match rest.split_once('#') {
        Some((q, f)) => (q, format!("#{f}")),
        None => (rest, String::new()),
    };
    let kept: Vec<&str> = query
        .split('&')
        .filter(|pair| {
            let (key, value) = pair.split_once('=').unwrap_or((*pair, ""));
            !(key.eq_ignore_ascii_case("format") && value.eq_ignore_ascii_case("mp4"))
        })
        .collect();
    if kept.is_empty() {
        format!("{base}{frag}")
    } else {
        format!("{base}?{}{frag}", kept.join("&"))
    }
}

pub fn is_webm_url(url: &str) -> bool {
    lower_stripped(url).ends_with(".webm")
}

/// True when the URL itself points straight at an image file (extension
/// or a Reddit image host), as opposed to an article/web page.
pub fn is_direct_image_url(url: &str) -> bool {
    if url.is_empty() {
        return false;
    }
    let u = lower_stripped(url);
    u.ends_with(".jpg")
        || u.ends_with(".jpeg")
        || u.ends_with(".png")
        || u.ends_with(".webp")
        || u.ends_with(".avif")
        || u.ends_with(".bmp")
        || u.contains("i.redd.it/")
        || u.contains("preview.redd.it/")
        || u.contains("external-preview.redd.it/")
}

/// Full-resolution image URL for the in-app viewer, in priority order:
/// gallery original, preview source (largest preview rendition), the
/// post's own direct image link, and only last the small Reddit
/// `thumbnail` — showing that thumbnail fullscreen is what made tapped
/// grid images look blurred. Returns "" when nothing usable exists.
pub fn full_image_url(
    gallery_url: &str,
    preview_source: &str,
    find_url: &str,
    thumbnail: &str,
) -> String {
    if !gallery_url.is_empty() {
        return gallery_url.to_string();
    }
    if !preview_source.is_empty() {
        return preview_source.to_string();
    }
    if is_direct_image_url(find_url) {
        return find_url.to_string();
    }
    thumbnail.to_string()
}

/// Media kind for one viewer page: "video" | "gif" | "image".
pub fn media_kind_for_url(url: &str) -> &'static str {
    if is_video_file_url(url) {
        "video"
    } else if is_gif_url(url) {
        "gif"
    } else {
        "image"
    }
}

/// Sniffs the actual image format from leading bytes given as hex (the
/// Kotlin shell sends the first 16 bytes; CDNs may transcode, so the URL
/// extension is not trustworthy): "gif" | "jpeg" | "png" | "webp" |
/// "avif" | "mp4" (any other ISO-BMFF container: the shell extracts a
/// video frame instead of bitmap-decoding it).
pub fn sniff_image_mime_hex(hex: &str) -> Option<&'static str> {
    let bytes = decode_hex(hex)?;
    let b = |i: usize| bytes.get(i).copied();
    if bytes.len() >= 3 && b(0) == Some(0x47) && b(1) == Some(0x49) && b(2) == Some(0x46) {
        Some("gif")
    } else if bytes.len() >= 3 && b(0) == Some(0xFF) && b(1) == Some(0xD8) && b(2) == Some(0xFF) {
        Some("jpeg")
    } else if bytes.len() >= 4
        && b(0) == Some(0x89)
        && b(1) == Some(0x50)
        && b(2) == Some(0x4E)
        && b(3) == Some(0x47)
    {
        Some("png")
    } else if bytes.len() >= 12
        && b(0) == Some(0x52)
        && b(1) == Some(0x49)
        && b(2) == Some(0x46)
        && b(8) == Some(0x57)
        && b(9) == Some(0x45)
        && b(10) == Some(0x42)
        && b(11) == Some(0x50)
    {
        Some("webp")
    } else if bytes.len() >= 12
        && b(4) == Some(0x66) // f
        && b(5) == Some(0x74) // t
        && b(6) == Some(0x79) // y
        && b(7) == Some(0x70) // p
        && b(8) == Some(0x61) // a
        && b(9) == Some(0x76) // v
        && b(10) == Some(0x69) // i
        && (b(11) == Some(0x66) || b(11) == Some(0x73)) // f, or s (sequence)
    {
        Some("avif")
    } else if bytes.len() >= 8
        && b(4) == Some(0x66) // f
        && b(5) == Some(0x74) // t
        && b(6) == Some(0x79) // y
        && b(7) == Some(0x70) // p
    {
        Some("mp4")
    } else {
        None
    }
}

fn decode_hex(hex: &str) -> Option<Vec<u8>> {
    let bytes = hex.as_bytes();
    if bytes.len() % 2 != 0 {
        return None;
    }
    let mut out = Vec::with_capacity(bytes.len() / 2);
    let mut i = 0;
    while i < bytes.len() {
        out.push((hex_val(bytes[i])? << 4) | hex_val(bytes[i + 1])?);
        i += 2;
    }
    Some(out)
}

/// Normalizes a subreddit combination like "pics + funny" or
/// "r/pics+r/funny" to "pics+funny"; None when empty or any part is not
/// a valid subreddit name (`[\w.]+` parts).
pub fn normalize_subreddit_combo(input: &str) -> Option<String> {
    let mut parts: Vec<&str> = Vec::new();
    for part in input.split(|c| c == '+' || c == ',') {
        let mut p = part.trim();
        if let Some(rest) = p.strip_prefix("r/") {
            p = rest;
        }
        if let Some(rest) = p.strip_prefix('/') {
            p = rest;
        }
        if !p.is_empty() {
            parts.push(p);
        }
    }
    if parts.is_empty() {
        return None;
    }
    let valid = |p: &str| {
        p.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'.')
    };
    if !parts.iter().all(|p| valid(p)) {
        return None;
    }
    Some(parts.join("+"))
}

/// Clamp a gallery page index into [0, total-1]; 0 when there are no pages.
pub fn clamp_gallery_index(index: i64, total: i64) -> i64 {
    if total <= 0 {
        0
    } else {
        index.clamp(0, total - 1)
    }
}

/// Gallery position badge, e.g. "[1/4]"; empty when there are no pages.
pub fn gallery_indicator(index: i64, total: i64) -> String {
    if total <= 0 {
        String::new()
    } else {
        format!("[{}/{}]", clamp_gallery_index(index, total) + 1, total)
    }
}

/// Aspect-preserved size fitting (max_w x max_h) for an (iw x ih) image.
/// (0, 0) when any dimension is non-positive.
pub fn inline_image_size(iw: i64, ih: i64, max_w: i64, max_h: i64) -> (i64, i64) {
    if iw <= 0 || ih <= 0 || max_w <= 0 || max_h <= 0 {
        return (0, 0);
    }
    let scale = (max_w as f64 / iw as f64).min(max_h as f64 / ih as f64);
    let w = ((iw as f64 * scale) as i64).clamp(1, max_w);
    let h = ((ih as f64 * scale) as i64).clamp(1, max_h);
    (w, h)
}

/// Index of the next/previous depth-0 ("main") row relative to `from` in
/// `depths` (depth per visible row, -1 for non-comment rows); -1 if none.
pub fn adjacent_main_comment(depths: &[i64], from: i64, forward: bool) -> i64 {
    if forward {
        let mut i = (from + 1).max(0) as usize;
        while i < depths.len() {
            if depths[i] == 0 {
                return i as i64;
            }
            i += 1;
        }
    } else if from > 0 {
        let mut i = ((from - 1) as usize).min(depths.len().saturating_sub(1));
        loop {
            if depths.get(i) == Some(&0) {
                return i as i64;
            }
            if i == 0 {
                break;
            }
            i -= 1;
        }
    }
    -1
}

/// Minimum items remaining after the last visible one that trigger a
/// prefetch of the next page (see `should_load_next_page`).
pub const PREFETCH_MIN_ITEMS: i64 = 60;

/// Prefetch trigger for infinite scroll: load the next page when the
/// items remaining after the last visible one drop to a threshold of at
/// least PREFETCH_MIN_ITEMS / three screenfuls, whichever is larger.
/// Deliberately aggressive so a fast fling never outruns the request
/// and the next screenful is already rendering.
pub fn should_load_next_page(total: i64, last_visible: i64, visible_count: i64) -> bool {
    if total <= 0 || last_visible < 0 {
        return false;
    }
    let threshold = PREFETCH_MIN_ITEMS.max(visible_count * 3);
    last_visible >= total - threshold
}

/// Decode per-subreddit cursors for a combined (multi-subreddit) feed
/// from the opaque `after` string: `a|-|b` style, `-` = exhausted,
/// missing entries pad to fresh (""). Truncates to `count`.
pub fn combination_cursors(after: &str, count: usize) -> Vec<String> {
    let mut v: Vec<String> = if after.is_empty() {
        Vec::new()
    } else {
        after.split('|').map(|s| s.to_string()).collect()
    };
    v.resize(count, String::new());
    v.truncate(count);
    v
}

/// Inverse of `combination_cursors`: exhaustive cursors become `-`.
pub fn encode_combination_cursors(cursors: &[String]) -> String {
    cursors
        .iter()
        .map(|c| if c.is_empty() { "-" } else { c.as_str() })
        .collect::<Vec<_>>()
        .join("|")
}

/// Merge per-subreddit normalized post items into one combined feed:
/// dedupe by fullname (first wins), then sort — top/controversial by
/// score desc, everything else (hot/new/best/rising) by createdUtc
/// desc, name asc as deterministic tie-break.
pub fn merge_combined_posts(items: &[Value], sort: &str) -> Vec<Value> {
    let by_score = matches!(sort, "top" | "controversial");
    let num = |v: &Value, key: &str| -> f64 {
        v.get(key)
            .and_then(|x| x.as_f64().or_else(|| x.as_i64().map(|i| i as f64)))
            .unwrap_or(0.0)
    };
    let mut seen = std::collections::HashSet::new();
    let mut out: Vec<Value> = Vec::new();
    for item in items {
        let name = item.get("name").and_then(|x| x.as_str()).unwrap_or("").to_string();
        let id = item.get("id").and_then(|x| x.as_str()).unwrap_or("").to_string();
        let key = if !name.is_empty() {
            name
        } else if !id.is_empty() {
            format!("id:{id}")
        } else {
            continue;
        };
        if seen.insert(key) {
            out.push(item.clone());
        }
    }
    out.sort_by(|a, b| {
        let ka = if by_score { num(a, "score") } else { num(a, "createdUtc") };
        let kb = if by_score { num(b, "score") } else { num(b, "createdUtc") };
        kb.partial_cmp(&ka)
            .unwrap_or(std::cmp::Ordering::Equal)
            .then_with(|| {
                let na = a.get("name").and_then(|x| x.as_str()).unwrap_or("");
                let nb = b.get("name").and_then(|x| x.as_str()).unwrap_or("");
                na.cmp(nb)
            })
    });
    out
}

/// Resolve a font-scale preference value: the per-category raw value
/// (stored as a float string, "-1" = use global), falling back to the
/// global raw value, then to 1.0. Empty string means absent.
pub fn resolve_font_scale(raw: &str, global_raw: &str) -> f32 {
    fn parse(value: &str) -> Option<f32> {
        let parsed: f32 = value.trim().parse().ok()?;
        if parsed > 0.0 && parsed != -1.0 {
            Some(parsed)
        } else {
            None
        }
    }
    parse(raw).or_else(|| parse(global_raw)).unwrap_or(1.0)
}

/// Parses a `version.json` document for the self-update check: reports
/// whether its versionCode beats `current_code`, plus the fields the
/// update dialog shows.
pub fn parse_version_json(text: &str, current_code: i64) -> Result<Value, String> {
    let root: Value =
        serde_json::from_str(text).map_err(|e| format!("invalid version JSON: {e}"))?;
    let latest_code = root
        .get("versionCode")
        .and_then(|v| v.as_i64())
        .unwrap_or(current_code);
    let get_str = |key: &str| {
        root.get(key)
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string()
    };
    Ok(json!({
        "updateAvailable": latest_code > current_code,
        "versionCode": latest_code,
        "version": get_str("version"),
        "apkUrl": get_str("apkUrl"),
        "releaseNotes": get_str("releaseNotes"),
    }))
}

/// `controversial_week` -> ("controversial", "week"); `top_day` likewise.
pub fn split_sort(value: &str) -> (String, String) {
    match value.splitn(2, '_').collect::<Vec<_>>().as_slice() {
        [a, b] => (a.to_string(), b.to_string()),
        _ => (value.to_string(), String::new()),
    }
}

/// Post layout columns from Appearance settings: grid_2/3/4 -> 2/3/4,
/// everything else (including "list") -> 1.
pub fn post_layout_columns(value: &str) -> i64 {
    match value {
        "grid_2" => 2,
        "grid_3" => 3,
        "grid_4" => 4,
        _ => 1,
    }
}

/// Posts per page request: R25 -> 25, R50 -> 50, everything else
/// (including "ALL") -> 100, the API maximum.
pub fn post_count(value: &str) -> i64 {
    match value {
        "R25" => 25,
        "R50" => 50,
        _ => 100,
    }
}

/// Theme kind decision for a settings value: "dark" |
/// "dark_lowcontrast" | "light_green" | "light_blue" | "light_ltblue" |
/// "light_orange" | "light_red". The shell maps kinds to style resources.
pub fn theme_kind(value: &str, is_night: bool) -> &'static str {
    match value {
        "night" => "dark",
        "night_lowcontrast" => "dark_lowcontrast",
        "green" => "light_green",
        "blue" => "light_blue",
        "ltblue" => "light_ltblue",
        "orange" => "light_orange",
        "auto" => {
            if is_night {
                "dark"
            } else {
                "light_red"
            }
        }
        _ => "light_red",
    }
}

/// Whether a settings theme value counts as dark.
pub fn theme_is_dark(value: &str, is_night: bool) -> bool {
    match value {
        "night" | "night_lowcontrast" => true,
        "auto" => is_night,
        _ => false,
    }
}

/// Splits a newline-joined id list; optionally drops empty entries.
pub fn parse_id_list(text: &str, filter_empty: bool) -> Vec<String> {
    text.split('\n')
        .filter(|s| !filter_empty || !s.is_empty())
        .map(|s| s.to_string())
        .collect()
}

/// Serializes an id list as newline-joined text.
pub fn serialize_id_list(ids: &[String]) -> String {
    ids.join("\n")
}

/// Appends `id` to a newline-joined id list (no duplicate if already
/// present), keeping only the last `cap` entries; returns the new text.
pub fn append_id_capped(text: &str, id: &str, cap: usize) -> String {
    let mut ids: Vec<String> = Vec::new();
    for existing in parse_id_list(text, true) {
        if !ids.contains(&existing) {
            ids.push(existing);
        }
    }
    if !ids.iter().any(|x| x == id) {
        ids.push(id.to_string());
    }
    let start = ids.len().saturating_sub(cap);
    serialize_id_list(&ids[start..])
}

/// Parses the stored custom-subreddits JSON array, dropping entries with
/// an empty name or combination. Invalid JSON yields an empty list.
pub fn parse_custom_subs(text: &str) -> Vec<Value> {
    let Ok(arr) = serde_json::from_str::<Value>(text) else {
        return Vec::new();
    };
    let Some(items) = arr.as_array() else {
        return Vec::new();
    };
    items
        .iter()
        .filter_map(|o| {
            let name = o.get("name").and_then(|v| v.as_str()).unwrap_or("");
            let subs = o.get("subreddits").and_then(|v| v.as_str()).unwrap_or("");
            if name.is_empty() || subs.is_empty() {
                None
            } else {
                Some(json!({"name": name, "subreddits": subs}))
            }
        })
        .collect()
}

/// Lowercase hex SHA-256 of the input text (cache file naming).
pub fn sha256_hex(text: &str) -> String {
    let digest = Sha256::digest(text.as_bytes());
    let mut out = String::with_capacity(64);
    for b in digest {
        out.push_str(&format!("{:02x}", b));
    }
    out
}

/// Whether a cache entry modified at `last_modified_ms` is still fresh at
/// `now_ms` for `max_age_ms` (age <= max_age).
pub fn cache_fresh(now_ms: i64, last_modified_ms: i64, max_age_ms: i64) -> bool {
    now_ms - last_modified_ms <= max_age_ms
}

/// Batch prune decision for a cache directory: names of entries that are no
/// longer fresh (same freshness rule as [cache_fresh]). The caller lists
/// the directory and deletes the returned names — one JNI call per prune
/// instead of one freshness call per file.
pub fn prune_plan(entries: &[(String, i64)], now_ms: i64, max_age_ms: i64) -> Vec<String> {
    entries
        .iter()
        .filter(|(_, modified)| !cache_fresh(now_ms, *modified, max_age_ms))
        .map(|(name, _)| name.clone())
        .collect()
}

/// Unread-inbox diff: fetched ids that are not in the known set, in fetch
/// order, duplicates removed.
pub fn inbox_new_ids(known: &[String], fetched: &[String]) -> Vec<String> {
    use std::collections::HashSet;
    let known_set: HashSet<&str> = known.iter().map(|s| s.as_str()).collect();
    let mut seen: HashSet<&str> = HashSet::new();
    let mut out = Vec::new();
    for id in fetched {
        if !known_set.contains(id.as_str()) && seen.insert(id.as_str()) {
            out.push(id.clone());
        }
    }
    out
}

/// One flattened comment row as the visible-rows computation needs it.
/// `reaction_hit` is precomputed by the caller (it owns the body text;
/// transferring full bodies across JNI on every rebuild would be wasteful).
pub struct CommentRowIn {
    pub name: String,
    pub depth: i64,
    pub author: String,
    pub collapsed: bool,
    pub stickied: bool,
    pub score: i64,
    pub reaction_hit: bool,
    pub is_more: bool,
}

fn is_bot_author(author: &str) -> bool {
    author.to_lowercase().contains("bot")
}

fn should_auto_collapse(
    row: &CommentRowIn,
    manual: &std::collections::HashSet<String>,
    collapse_bots: bool,
    sticky_mode: &str,
    collapse_reaction: bool,
    hide_few: bool,
    min_score: i64,
) -> bool {
    if manual.contains(&row.name) {
        return false;
    }
    if collapse_bots && is_bot_author(&row.author) {
        return true;
    }
    if row.stickied {
        match sticky_mode {
            "always" => return true,
            "only_bots" => {
                if is_bot_author(&row.author) {
                    return true;
                }
            }
            _ => {}
        }
    }
    if collapse_reaction && row.reaction_hit {
        return true;
    }
    if hide_few && row.score < min_score {
        return true;
    }
    false
}

/// Computes which flattened comment rows are visible, mirroring the
/// semantics the Kotlin adapter had: descendants of collapsed comments are
/// hidden, blocked authors' whole subtrees are hidden (when enabled), and
/// preference-driven auto-collapse applies unless the user toggled the
/// comment manually. Returns `(visible row indices, names the caller
/// should mark collapsed due to auto-collapse)`.
#[allow(clippy::too_many_arguments)]
pub fn visible_comment_rows(
    rows: &[CommentRowIn],
    manual: &std::collections::HashSet<String>,
    hide_blocked: bool,
    blocked: &std::collections::HashSet<String>,
    collapse_bots: bool,
    sticky_mode: &str,
    collapse_reaction: bool,
    hide_few: bool,
    min_score: i64,
) -> (Vec<usize>, Vec<String>) {
    let mut visible = Vec::new();
    let mut auto_collapsed = Vec::new();
    let mut skip_depth: i64 = -1;
    for (i, row) in rows.iter().enumerate() {
        if skip_depth >= 0 && row.depth > skip_depth {
            continue;
        }
        skip_depth = -1;
        if row.is_more {
            visible.push(i);
            continue;
        }
        if hide_blocked && blocked.contains(&row.author) {
            skip_depth = row.depth;
            continue;
        }
        let mut collapsed = row.collapsed;
        if should_auto_collapse(
            row,
            manual,
            collapse_bots,
            sticky_mode,
            collapse_reaction,
            hide_few,
            min_score,
        ) {
            collapsed = true;
            auto_collapsed.push(row.name.clone());
        }
        visible.push(i);
        if collapsed {
            skip_depth = row.depth;
        }
    }
    (visible, auto_collapsed)
}

/// Preference snapshot parsers (batched: one JNI call returns every parsed
/// numeric/list/font value the Kotlin shell needs, instead of one call per
/// getter per refresh).
pub fn snapshot_int(raw: &str, fallback: i64) -> i64 {
    raw.trim().parse::<i64>().unwrap_or(fallback)
}

pub fn snapshot_hours_ms(raw: &str, fallback_hours: i64) -> i64 {
    raw.trim().parse::<i64>().unwrap_or(fallback_hours) * 3_600_000
}

pub fn snapshot_float(raw: &str, fallback: f64) -> f64 {
    raw.trim().parse::<f64>().unwrap_or(fallback)
}

/// Thumbnail size ratio from the stored dp value (64dp = 1x, clamped).
pub fn snapshot_ratio64(raw: &str) -> f64 {
    let dp = raw.trim().parse::<f64>().unwrap_or(64.0);
    (dp / 64.0).clamp(0.25, 4.0)
}

/// Comma/whitespace separated, lowercased, non-empty terms (filter lists).
pub fn snapshot_split(raw: &str) -> Vec<String> {
    raw.split(|c: char| c == ',' || c.is_whitespace())
        .map(|s| s.trim().to_lowercase())
        .filter(|s| !s.is_empty())
        .collect()
}

/// Inline comment-media max height: "none" -> 10000, "custom" -> parsed
/// custom value, otherwise the parsed raw value (default 240).
pub fn snapshot_max_height(raw: &str, custom_raw: &str) -> i64 {
    let r = raw.trim().to_lowercase();
    if r == "none" {
        10000
    } else if r == "custom" {
        custom_raw.trim().parse::<i64>().unwrap_or(240)
    } else {
        r.parse::<i64>().unwrap_or(240)
    }
}

/// Bitmap sample size: halve while either dimension stays >= max_dim.
pub fn sample_size(width: i64, height: i64, max_dimension: i64) -> i64 {
    let max_dimension = max_dimension.max(1);
    let mut sample: i64 = 1;
    let mut w = width;
    let mut h = height;
    while w / 2 >= max_dimension || h / 2 >= max_dimension {
        w /= 2;
        h /= 2;
        sample *= 2;
    }
    sample
}

/// Cache file extension for a URL: the suffix after the last dot of the
/// query-stripped URL when 2..=5 chars, else "img".
pub fn cache_extension(url: &str) -> String {
    let clean = url.split('?').next().unwrap_or(url);
    // Kotlin `substringAfterLast('.', "img")`: no dot -> "img".
    let candidate = if clean.contains('.') {
        clean.rsplit('.').next().unwrap_or("img")
    } else {
        "img"
    };
    if (2..=5).contains(&candidate.chars().count()) {
        candidate.to_string()
    } else {
        "img".to_string()
    }
}

/// Disk-cache file name for a URL: `<sha256hex>.<ext>` in one step, so
/// the image loader needs a single typed JNI call instead of two JSON
/// round-trips per lookup.
pub fn cache_file_name(url: &str) -> String {
    format!("{}.{}", sha256_hex(url), cache_extension(url))
}

/// Sharpest sensible thumbnail choice: gallery item, else the smallest
/// preview resolution at least as wide as the target (else the largest),
/// else the full preview, else the small thumbnail. Returns
/// (url, width, height); dimensions 0 when unknown.
#[allow(clippy::too_many_arguments)]
pub fn best_thumb(
    is_gallery: bool,
    gallery_url: &str,
    gallery_width: i64,
    gallery_height: i64,
    details: &[(String, i64, i64)],
    preview_source: &str,
    thumbnail: &str,
    target_width: i64,
) -> (String, i64, i64) {
    if is_gallery {
        return (gallery_url.to_string(), gallery_width, gallery_height);
    }
    if !details.is_empty() {
        if let Some(chosen) = details.iter().find(|d| d.1 >= target_width) {
            return chosen.clone();
        }
        if let Some(last) = details.last() {
            return last.clone();
        }
    }
    if !preview_source.is_empty() {
        return (preview_source.to_string(), 0, 0);
    }
    (thumbnail.to_string(), 0, 0)
}

/// Deterministic thumbnail height (px) from source aspect, ratio clamped
/// to [0.25, 4]; 0 means "wrap content" (unknown aspect).
pub fn thumb_height(thumb_width: i64, src_width: i64, src_height: i64) -> i64 {
    if src_width <= 0 || src_height <= 0 {
        return 0;
    }
    let ratio = (src_height as f64 / src_width as f64).clamp(0.25, 4.0);
    ((thumb_width as f64 * ratio) as i64).max(1)
}

/// Toolbar hide/show decision for one scroll event. Returns
/// (action, accumulator, hidden) with action "show" | "hide" | "none".
/// At the top of the list the toolbar always shows.
pub fn toolbar_action(
    dy: i64,
    can_scroll_up: bool,
    hidden: bool,
    accumulator: i64,
    threshold: i64,
) -> (&'static str, i64, bool) {
    if dy == 0 {
        return ("none", accumulator, hidden);
    }
    let acc = accumulator + dy;
    if !can_scroll_up {
        return ("show", 0, false);
    }
    if acc > threshold {
        ("hide", 0, true)
    } else if acc < -threshold {
        ("show", 0, false)
    } else {
        ("none", acc, hidden)
    }
}

/// Black or white foreground with adequate contrast on `background`
/// (0xAARRGGBB input, same encoding output): luminance threshold 0.55.
pub fn contrast_color(background: i64) -> i64 {
    let r = ((background >> 16) & 0xFF) as f64;
    let g = ((background >> 8) & 0xFF) as f64;
    let b = (background & 0xFF) as f64;
    let luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
    if luminance > 0.55 {
        0xFF00_0000
    } else {
        0xFFFF_FFFF
    }
}

/// Infinite-scroll chain-fill gate: whether to fetch the next page now,
/// and the updated chain-fetch counter. Mirrors the ListingActivity
/// guards (loading / no cursor / chain cap of 5 / prefetch threshold).
pub fn chain_gate(
    loading: bool,
    has_after: bool,
    from_chain: bool,
    chain_count: i64,
    total: i64,
    last_visible: i64,
    visible_count: i64,
) -> (bool, i64) {
    if loading || !has_after {
        return (false, chain_count);
    }
    if from_chain && chain_count >= 12 {
        return (false, chain_count);
    }
    if total <= 0 {
        return (false, chain_count);
    }
    if should_load_next_page(total, last_visible, visible_count) {
        let next = if from_chain { chain_count + 1 } else { chain_count };
        (true, next)
    } else {
        (false, chain_count)
    }
}

/// Gallery swipe decision: +1 = next page (finger moved left),
/// -1 = previous page, 0 = not a page-changing fling.
pub fn swipe_page(dx: f64, dy: f64, velocity_x: f64) -> i64 {
    if dx.abs() < 200.0 || dx.abs() < dy.abs() * 1.5 || velocity_x.abs() < 200.0 {
        0
    } else if dx < 0.0 {
        1
    } else {
        -1
    }
}

/// Serializes custom-subreddit entries as a JSON array string.
pub fn serialize_custom_subs(entries: &[Value]) -> String {
    let cleaned: Vec<Value> = entries
        .iter()
        .filter_map(|o| {
            if !o.is_object() {
                return None;
            }
            Some(json!({
                "name": o.get("name").and_then(|v| v.as_str()).unwrap_or(""),
                "subreddits": o.get("subreddits").and_then(|v| v.as_str()).unwrap_or(""),
            }))
        })
        .collect();
    Value::Array(cleaned).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn url_roundtrip() {
        assert_eq!(url_encode("a b&c"), "a%20b%26c");
        assert_eq!(url_decode("a%20b+c"), "a b c");
        assert_eq!(url_decode("%zz"), "%zz");
    }

    #[test]
    fn html_entities() {
        assert_eq!(html_unescape("&amp;&lt;x&gt; &#39; &#x41;"), "&<x> ' A");
        assert_eq!(html_unescape("no entities"), "no entities");
        assert_eq!(html_unescape("&unknown; kept"), "&unknown; kept");
    }

    #[test]
    fn fullname_split() {
        assert_eq!(split_fullname("t3_abc"), ("t3".to_string(), "abc".to_string()));
        assert_eq!(split_fullname("abc"), ("".to_string(), "abc".to_string()));
        assert_eq!(split_fullname("t1_x_y"), ("t1".to_string(), "x_y".to_string()));
    }

    #[test]
    fn base64_known() {
        assert_eq!(b64_encode(b"hello"), "aGVsbG8=");
        assert_eq!(b64_encode(b""), "");
        assert_eq!(b64_encode(b"f"), "Zg==");
        assert_eq!(b64_encode(b"fo"), "Zm8=");
        assert_eq!(b64_encode(b"foo"), "Zm9v");
    }

    fn hex_of(bytes: &[u8]) -> String {
        bytes.iter().map(|b| format!("{:02x}", b)).collect()
    }

    #[test]
    fn full_image_url_prefers_hd_over_thumbnail() {
        // The reported blur bug: thumbnail present + preview source present
        // must yield the preview source, never the small thumbnail.
        assert_eq!(
            full_image_url("", "https://i.redd.it/full.jpg", "https://i.redd.it/x.jpg", "https://i.redd.it/t.jpg"),
            "https://i.redd.it/full.jpg"
        );
        // Gallery original beats everything.
        assert_eq!(
            full_image_url("https://i.redd.it/g.jpg", "https://i.redd.it/full.jpg", "", "https://i.redd.it/t.jpg"),
            "https://i.redd.it/g.jpg"
        );
        // No preview source: a direct image post URL is the HD original.
        assert_eq!(
            full_image_url("", "", "https://i.redd.it/orig.png?width=4032", "https://i.redd.it/t.jpg"),
            "https://i.redd.it/orig.png?width=4032"
        );
        // Article page is not an image: fall back to thumbnail.
        assert_eq!(
            full_image_url("", "", "https://example.com/article", "https://i.redd.it/t.jpg"),
            "https://i.redd.it/t.jpg"
        );
        assert_eq!(full_image_url("", "", "", ""), "");
        assert!(is_direct_image_url("https://preview.redd.it/abc.jpeg?width=736"));
        assert!(!is_direct_image_url("https://www.reddit.com/r/x/comments/abc"));
        assert!(!is_direct_image_url(""));
    }

    #[test]
    fn media_kind_and_suffix_checks() {
        assert_eq!(strip_query("https://x/a.jpg?w=1#f"), "https://x/a.jpg");
        assert!(is_video_file_url("https://x/a.MP4?x=1"));
        assert!(is_video_file_url("https://x/a.webm"));
        assert!(!is_video_file_url("https://x/a.gif"));
        assert!(is_gif_url("https://x/a.gif?width=736"));
        assert!(is_gif_url("https://x/a.GIFV"));
        assert!(!is_gif_url("https://x/a.jpg"));
        assert!(is_webm_url("https://x/a.webm#t=1"));
        assert_eq!(media_kind_for_url("https://x/a.mp4"), "video");
        assert_eq!(media_kind_for_url("https://x/a.gif"), "gif");
        assert_eq!(media_kind_for_url("https://x/a.png"), "image");
        // preview.redd.it GIF posts serve MP4 bytes behind a .gif name:
        // the format query parameter makes them videos, never GIFs.
        let mp4_gif = "https://preview.redd.it/geepu510f28i1.gif?width=720&format=mp4&s=1f086e2600ecfcebb1201791bdff64ac1dc87f3a";
        assert!(is_video_file_url(mp4_gif));
        assert_eq!(media_kind_for_url(mp4_gif), "video");
        assert_eq!(media_kind_for_url("https://x/a.gif?FORMAT=MP4"), "video");
        assert_eq!(media_kind_for_url("https://x/a.gif?format=webp"), "gif");
        // is_gif_url is unchanged on purpose (see is_video_file_url).
        assert!(is_gif_url(mp4_gif));
        // gif_image_url drops format=mp4 so inline decoding gets image
        // bytes; everything else is untouched.
        assert_eq!(
            gif_image_url(mp4_gif),
            "https://preview.redd.it/geepu510f28i1.gif?width=720&s=1f086e2600ecfcebb1201791bdff64ac1dc87f3a"
        );
        assert_eq!(
            gif_image_url(
                "https://external-preview.redd.it/v45huX8e19YZS1ZelaJB4h0QNLRgI9vGHpPIEIE65j4.gif?width=268&format=mp4&s=10c9d5808f6b100a54d540f99252db76a0556325"
            ),
            "https://external-preview.redd.it/v45huX8e19YZS1ZelaJB4h0QNLRgI9vGHpPIEIE65j4.gif?width=268&s=10c9d5808f6b100a54d540f99252db76a0556325"
        );
        assert_eq!(gif_image_url("https://x/a.gif?FORMAT=MP4"), "https://x/a.gif");
        assert_eq!(
            gif_image_url("https://x/a.gif?format=mp4#frag"),
            "https://x/a.gif#frag"
        );
        assert_eq!(gif_image_url("https://x/a.gif?width=320"), "https://x/a.gif?width=320");
        assert_eq!(gif_image_url("https://x/a.gif?format=webp"), "https://x/a.gif?format=webp");
        assert_eq!(gif_image_url("https://x/a.mp4?format=mp4"), "https://x/a.mp4?format=mp4");
        assert_eq!(gif_image_url("https://x/a.jpg?format=mp4"), "https://x/a.jpg?format=mp4");
        assert_eq!(gif_image_url("https://x/a.gif"), "https://x/a.gif");
        assert_eq!(gif_image_url(""), "");
    }

    #[test]
    fn sniff_mime_by_magic_bytes() {
        assert_eq!(sniff_image_mime_hex(&hex_of(b"GIF89a")), Some("gif"));
        assert_eq!(sniff_image_mime_hex(&hex_of(&[0xFF, 0xD8, 0xFF, 0xE0])), Some("jpeg"));
        assert_eq!(sniff_image_mime_hex(&hex_of(&[0x89, 0x50, 0x4E, 0x47, 0x0D])), Some("png"));
        assert_eq!(
            sniff_image_mime_hex(&hex_of(b"RIFF\x00\x00\x00\x00WEBP")),
            Some("webp")
        );
        // AVIF: ISO-BMFF `ftypavif` at offset 4 (CDNs may serve AVIF for
        // .gif URLs when the Accept header allows image/*).
        assert_eq!(sniff_image_mime_hex(&hex_of(b"\x00\x00\x00\x18ftypavif")), Some("avif"));
        assert_eq!(sniff_image_mime_hex(&hex_of(b"\x00\x00\x00\x18ftypavis")), Some("avif"));
        // Non-AVIF ISO-BMFF containers report as mp4 so the shell can
        // extract a video frame instead of failing to bitmap-decode.
        assert_eq!(sniff_image_mime_hex(&hex_of(b"\x00\x00\x00\x18ftypmp42")), Some("mp4"));
        assert_eq!(sniff_image_mime_hex(&hex_of(b"\x00\x00\x00\x18ftypisom")), Some("mp4"));
        assert_eq!(sniff_image_mime_hex(""), None);
        assert_eq!(sniff_image_mime_hex(&hex_of(b"GI")), None);
        assert_eq!(sniff_image_mime_hex(&hex_of(b"hello world!")), None);
        assert_eq!(sniff_image_mime_hex(&hex_of(b"RIFF\x00\x00\x00\x00WAVE")), None);
        assert_eq!(sniff_image_mime_hex("zz"), None);
        assert_eq!(sniff_image_mime_hex("abc"), None);
    }

    #[test]
    fn normalize_combo_cases() {
        assert_eq!(normalize_subreddit_combo("pics+funny").as_deref(), Some("pics+funny"));
        assert_eq!(normalize_subreddit_combo(" pics + funny ").as_deref(), Some("pics+funny"));
        assert_eq!(normalize_subreddit_combo("r/pics+r/funny").as_deref(), Some("pics+funny"));
        assert_eq!(normalize_subreddit_combo("pics").as_deref(), Some("pics"));
        assert_eq!(normalize_subreddit_combo("a++b").as_deref(), Some("a+b"));
        assert_eq!(normalize_subreddit_combo("AskReddit_2").as_deref(), Some("AskReddit_2"));
        assert_eq!(normalize_subreddit_combo(""), None);
        assert_eq!(normalize_subreddit_combo("   "), None);
        assert_eq!(normalize_subreddit_combo("+"), None);
        assert_eq!(normalize_subreddit_combo("bad name!"), None);
        assert_eq!(normalize_subreddit_combo("pics+bad-name"), None);
        assert_eq!(normalize_subreddit_combo("pics/funny"), None);
        // Commas and spaces also separate names.
        assert_eq!(
            normalize_subreddit_combo("indonesia, wkwkwkland, finansial").as_deref(),
            Some("indonesia+wkwkwkland+finansial")
        );
        assert_eq!(
            normalize_subreddit_combo("indonesia+wkwkwkland+finansial+karir").as_deref(),
            Some("indonesia+wkwkwkland+finansial+karir")
        );
    }

    #[test]
    fn gallery_clamp_and_indicator() {
        assert_eq!(clamp_gallery_index(-5, 4), 0);
        assert_eq!(clamp_gallery_index(2, 4), 2);
        assert_eq!(clamp_gallery_index(99, 4), 3);
        assert_eq!(clamp_gallery_index(3, 0), 0);
        assert_eq!(gallery_indicator(0, 4), "[1/4]");
        assert_eq!(gallery_indicator(9, 4), "[4/4]");
        assert_eq!(gallery_indicator(0, 0), "");
    }

    #[test]
    fn inline_image_fit_cases() {
        assert_eq!(inline_image_size(1000, 4000, 1000, 1000), (250, 1000));
        assert_eq!(inline_image_size(2000, 1000, 1000, 2000), (1000, 500));
        assert_eq!(inline_image_size(1200, 1200, 1000, 600), (600, 600));
        assert_eq!(inline_image_size(100, 50, 1000, 1000), (1000, 500));
        assert_eq!(inline_image_size(0, 100, 1000, 1000), (0, 0));
        assert_eq!(inline_image_size(100, 100, 0, 1000), (0, 0));
    }

    #[test]
    fn adjacent_main_cases() {
        let depths = [0, 1, 2, 1, 0, 1, -1, 0];
        assert_eq!(adjacent_main_comment(&depths, 0, true), 4);
        assert_eq!(adjacent_main_comment(&depths, 4, true), 7);
        assert_eq!(adjacent_main_comment(&depths, 2, true), 4);
        assert_eq!(adjacent_main_comment(&depths, -1, true), 0);
        assert_eq!(adjacent_main_comment(&depths, 7, true), -1);
        assert_eq!(adjacent_main_comment(&depths, 7, false), 4);
        assert_eq!(adjacent_main_comment(&depths, 4, false), 0);
        assert_eq!(adjacent_main_comment(&depths, 2, false), 0);
        assert_eq!(adjacent_main_comment(&depths, 0, false), -1);
        assert_eq!(adjacent_main_comment(&[], -1, true), -1);
        assert_eq!(adjacent_main_comment(&[1, 2, -1], 0, true), -1);
    }

    #[test]
    fn prefetch_and_font_scale_cases() {
        assert!(!should_load_next_page(0, 0, 10));
        assert!(!should_load_next_page(100, -1, 10));
        // Aggressive prefetch: threshold = max(60, visible*3).
        assert!(should_load_next_page(100, 60, 10));
        assert!(should_load_next_page(100, 70, 10));
        assert!(should_load_next_page(100, 69, 20));
        assert!(should_load_next_page(100, 59, 20));
        assert!(!should_load_next_page(100, 39, 20));
        assert!(!should_load_next_page(100, 35, 10));
        assert_eq!(resolve_font_scale("1.25", "1.0"), 1.25);
        assert_eq!(resolve_font_scale("-1", "1.1"), 1.1);
        assert_eq!(resolve_font_scale("", ""), 1.0);
        assert_eq!(resolve_font_scale("junk", "0"), 1.0);
    }

    #[test]
    fn prune_plan_and_inbox_diff_cases() {
        // Boundary: age == max_age is still fresh; older is pruned.
        let entries = vec![
            ("fresh".to_string(), 900),
            ("edge".to_string(), 0),
            ("stale".to_string(), -1),
        ];
        assert_eq!(prune_plan(&entries, 1000, 1000), vec!["stale"]);
        assert!(prune_plan(&[], 1000, 1000).is_empty());

        assert_eq!(
            inbox_new_ids(
                &["t4_a".to_string(), "t4_b".to_string()],
                &[
                    "t4_b".to_string(),
                    "t4_c".to_string(),
                    "t4_c".to_string(),
                    "t4_a".to_string(),
                    "t4_d".to_string()
                ]
            ),
            vec!["t4_c", "t4_d"]
        );
        assert!(inbox_new_ids(&[], &[]).is_empty());
    }

    #[test]
    fn snapshot_parser_cases() {
        assert_eq!(snapshot_int(" -7 ", -4), -7);
        assert_eq!(snapshot_int("junk", -4), -4);
        assert_eq!(snapshot_hours_ms("2", 1), 7_200_000);
        assert_eq!(snapshot_hours_ms("", 720), 720 * 3_600_000);
        assert_eq!(snapshot_float("1.5", 1.0), 1.5);
        assert_eq!(snapshot_float("x", 1.0), 1.0);
        assert_eq!(snapshot_ratio64("64"), 1.0);
        assert_eq!(snapshot_ratio64("128"), 2.0);
        assert_eq!(snapshot_ratio64("9999"), 4.0);
        assert_eq!(snapshot_ratio64("junk"), 1.0);
        assert_eq!(
            snapshot_split("Giphy.com, tenor.com  , ,GIF"),
            vec!["giphy.com", "tenor.com", "gif"]
        );
        assert!(snapshot_split(" , ").is_empty());
        assert_eq!(snapshot_max_height("none", "240"), 10000);
        assert_eq!(snapshot_max_height("custom", "300"), 300);
        assert_eq!(snapshot_max_height("custom", "junk"), 240);
        assert_eq!(snapshot_max_height("180", "300"), 180);
        assert_eq!(snapshot_max_height("", "300"), 240);
    }

    #[test]
    fn visible_rows_cases() {
        use std::collections::HashSet;
        fn row(
            name: &str,
            depth: i64,
            author: &str,
            collapsed: bool,
            stickied: bool,
            score: i64,
            reaction_hit: bool,
            is_more: bool,
        ) -> CommentRowIn {
            CommentRowIn {
                name: name.to_string(),
                depth,
                author: author.to_string(),
                collapsed,
                stickied,
                score,
                reaction_hit,
                is_more,
            }
        }
        let rows = vec![
            row("t1_a", 0, "alice", false, false, 10, false, false),
            row("t1_b", 1, "SomeBot", false, false, 5, false, false),
            row("t1_c", 2, "carol", false, false, 3, false, false),
            row("t1_d", 1, "dave", true, false, 1, false, false),
            row("t1_e", 2, "erin", false, false, 1, false, false),
            row("t1_f", 1, "nobody", false, false, -9, false, false),
            row("t1_g", 1, "blockedguy", false, false, 7, false, false),
            row("t1_h", 2, "heidi", false, false, 7, false, false),
            row("t1_i", 2, "ivan", false, false, 7, true, false),
            row("m1", 1, "", false, false, 0, false, true),
            row("t1_j", 1, "stickymod", false, true, 4, false, false),
        ];
        let manual: HashSet<String> = ["t1_b".to_string()].into_iter().collect();
        let blocked: HashSet<String> = ["blockedguy".to_string()].into_iter().collect();
        let (visible, auto) = visible_comment_rows(
            &rows,
            &manual,
            true,
            &blocked,
            true,
            "always",
            true,
            true,
            -4,
        );
        // b: bot but manual -> stays expanded, child c visible.
        // d: manually collapsed -> e hidden. f: score -9 < -4 -> auto-collapsed.
        // g: blocked -> whole subtree (h, i) hidden. m1 more-row visible.
        // j: stickied + always -> auto-collapsed.
        assert_eq!(visible, vec![0, 1, 2, 3, 5, 9, 10]);
        assert_eq!(auto, vec!["t1_f", "t1_j"]);

        // hide_blocked off: g/h/i visible (i not auto: reaction needs flag;
        // here collapse_reaction=true but i is depth2 under g, visible).
        let (visible2, auto2) = visible_comment_rows(
            &rows,
            &manual,
            false,
            &blocked,
            true,
            "always",
            true,
            true,
            -4,
        );
        assert_eq!(visible2, vec![0, 1, 2, 3, 5, 6, 7, 8, 9, 10]);
        assert_eq!(auto2, vec!["t1_f", "t1_i", "t1_j"]);
    }

    #[test]
    fn combined_merge_and_cursors() {
        // Cursor round-trip: pad fresh, truncate extras, '-' = exhausted.
        assert_eq!(combination_cursors("", 3), vec!["", "", ""]);
        assert_eq!(combination_cursors("t3_a|-|t3_c", 3), vec!["t3_a", "-", "t3_c"]);
        assert_eq!(combination_cursors("t3_a|t3_b|t3_c|t3_d", 2), vec!["t3_a", "t3_b"]);
        assert_eq!(
            encode_combination_cursors(&["t3_a".into(), "".into(), "t3_c".into()]),
            "t3_a|-|t3_c"
        );

        let items = vec![
            json!({"name": "t3_1", "id": "1", "createdUtc": 100.0, "score": 5}),
            json!({"name": "t3_2", "id": "2", "createdUtc": 300.0, "score": 50}),
            // Cross-posted duplicate fullname: first wins.
            json!({"name": "t3_1", "id": "1", "createdUtc": 100.0, "score": 5}),
            json!({"name": "t3_3", "id": "3", "createdUtc": 200.0, "score": 500}),
            // No name/id: dropped.
            json!({"createdUtc": 999.0, "score": 999}),
        ];
        let names = |v: &[Value]| {
            v.iter()
                .map(|x| x["name"].as_str().unwrap_or("").to_string())
                .collect::<Vec<_>>()
        };
        assert_eq!(names(&merge_combined_posts(&items, "new")), ["t3_2", "t3_3", "t3_1"]);
        assert_eq!(names(&merge_combined_posts(&items, "hot")), ["t3_2", "t3_3", "t3_1"]);
        assert_eq!(names(&merge_combined_posts(&items, "top")), ["t3_3", "t3_2", "t3_1"]);
        assert_eq!(resolve_font_scale("0", "-1"), 1.0);
    }

    #[test]
    fn prefs_decision_cases() {
        assert_eq!(split_sort("controversial_week"), ("controversial".into(), "week".into()));
        assert_eq!(split_sort("hot"), ("hot".into(), "".into()));
        assert_eq!(split_sort("top_day"), ("top".into(), "day".into()));
        assert_eq!(split_sort("a_b_c"), ("a".into(), "b_c".into()));
        assert_eq!(post_layout_columns("grid_2"), 2);
        assert_eq!(post_layout_columns("grid_3"), 3);
        assert_eq!(post_layout_columns("grid_4"), 4);
        assert_eq!(post_layout_columns("list"), 1);
        assert_eq!(post_layout_columns("junk"), 1);
        assert_eq!(post_count("R25"), 25);
        assert_eq!(post_count("R50"), 50);
        assert_eq!(post_count("ALL"), 100);
        assert_eq!(post_count("junk"), 100);
        assert_eq!(theme_kind("night", false), "dark");
        assert_eq!(theme_kind("night_lowcontrast", false), "dark_lowcontrast");
        assert_eq!(theme_kind("auto", true), "dark");
        assert_eq!(theme_kind("auto", false), "light_red");
        assert_eq!(theme_kind("blue", true), "light_blue");
        assert_eq!(theme_kind("red", false), "light_red");
        assert!(theme_is_dark("night", false));
        assert!(theme_is_dark("auto", true));
        assert!(!theme_is_dark("auto", false));
        assert!(!theme_is_dark("orange", true));
    }

    #[test]
    fn id_list_cases() {
        assert_eq!(parse_id_list("", true), Vec::<String>::new());
        assert_eq!(parse_id_list("a\nb\n", true), vec!["a", "b"]);
        assert_eq!(parse_id_list("a\n\nb", false), vec!["a", "", "b"]);
        assert_eq!(serialize_id_list(&["a".into(), "b".into()]), "a\nb");
        // Append new, dedupe existing, cap keeps the last entries.
        assert_eq!(append_id_capped("", "x", 2000), "x");
        assert_eq!(append_id_capped("a\nb", "c", 2000), "a\nb\nc");
        assert_eq!(append_id_capped("a\nb", "a", 2000), "a\nb");
        assert_eq!(append_id_capped("a\nb\nc", "d", 2), "c\nd");
        assert_eq!(append_id_capped("a\na\nb", "c", 2000), "a\nb\nc");
    }

    #[test]
    fn custom_subs_roundtrip() {
        let text = r#"[{"name":"Mix","subreddits":"pics+funny"},{"name":"","subreddits":"x"},{"name":"Y","subreddits":""}]"#;
        let parsed = parse_custom_subs(text);
        assert_eq!(parsed.len(), 1);
        assert_eq!(parsed[0]["name"], "Mix");
        let serialized = serialize_custom_subs(&parsed);
        let reparsed = parse_custom_subs(&serialized);
        assert_eq!(reparsed, parsed);
        assert_eq!(parse_custom_subs("not json").len(), 0);
        assert_eq!(parse_custom_subs("{}").len(), 0);
        assert_eq!(serialize_custom_subs(&[]), "[]");
    }

    #[test]
    fn phase3_helper_cases() {
        // SHA-256 of "abc" (known vector) and of the empty string.
        assert_eq!(
            sha256_hex("abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert_eq!(
            sha256_hex(""),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        );

        assert!(cache_fresh(1000, 900, 200));
        assert!(cache_fresh(1000, 800, 200));
        assert!(!cache_fresh(1000, 799, 200));

        assert_eq!(sample_size(4000, 3000, 1000), 4);
        assert_eq!(sample_size(8000, 100, 1000), 8);
        assert_eq!(sample_size(500, 500, 1000), 1);
        assert_eq!(sample_size(500, 500, 0), 256);

        assert_eq!(cache_extension("https://i.redd.it/abc.jpg?w=1"), "jpg");
        assert_eq!(cache_extension("https://i.redd.it/abc"), "img");
        assert_eq!(cache_extension("https://x/ab"), "img");
        assert_eq!(cache_extension("https://x/a.toolong"), "img");
        assert_eq!(cache_extension("https://x/a.webp"), "webp");

        // cache_file_name = sha256hex + "." + extension (one typed JNI call).
        assert_eq!(
            cache_file_name("abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad.img"
        );
        assert!(cache_file_name("https://i.redd.it/abc.jpg?w=1").ends_with(".jpg"));
        assert_eq!(cache_file_name("https://i.redd.it/abc.jpg?w=1").len(), 68);

        let details = vec![
            ("small".to_string(), 108, 81),
            ("mid".to_string(), 540, 405),
            ("large".to_string(), 1080, 810),
        ];
        assert_eq!(
            best_thumb(false, "", 0, 0, &details, "src", "thumb", 500),
            ("mid".into(), 540, 405)
        );
        assert_eq!(
            best_thumb(false, "", 0, 0, &details, "src", "thumb", 2000).0,
            "large"
        );
        assert_eq!(
            best_thumb(true, "g.jpg", 100, 200, &details, "src", "thumb", 500),
            ("g.jpg".into(), 100, 200)
        );
        assert_eq!(
            best_thumb(false, "", 0, 0, &[], "src", "thumb", 500),
            ("src".into(), 0, 0)
        );
        assert_eq!(
            best_thumb(false, "", 0, 0, &[], "", "thumb", 500),
            ("thumb".into(), 0, 0)
        );

        assert_eq!(thumb_height(1000, 1000, 500), 500);
        assert_eq!(thumb_height(1000, 100, 1000), 4000); // ratio clamped to 4
        assert_eq!(thumb_height(1000, 1000, 100), 250); // clamped to 0.25
        assert_eq!(thumb_height(1000, 0, 100), 0);

        assert_eq!(toolbar_action(0, true, false, 10, 48), ("none", 10, false));
        assert_eq!(toolbar_action(30, true, false, 30, 48), ("hide", 0, true));
        assert_eq!(toolbar_action(-30, true, true, -30, 48), ("show", 0, false));
        assert_eq!(toolbar_action(10, true, false, 10, 48), ("none", 20, false));
        assert_eq!(toolbar_action(5, false, true, 0, 48), ("show", 0, false));
    }

    #[test]
    fn contrast_chain_swipe_cases() {
        // White background -> black text; black background -> white text.
        assert_eq!(contrast_color(0xFFFF_FFFF), 0xFF00_0000);
        assert_eq!(contrast_color(0xFF00_0000), 0xFFFF_FFFF);
        // Mid grey #777: luminance 119/255 ≈ 0.467 -> white.
        assert_eq!(contrast_color(0xFF77_7777), 0xFFFF_FFFF);
        // Light grey #CCC: 204/255 = 0.8 -> black.
        assert_eq!(contrast_color(0xFFCC_CCCC), 0xFF00_0000);

        // Chain gate: guards first, then the prefetch threshold.
        assert_eq!(chain_gate(true, true, false, 0, 100, 90, 10), (false, 0));
        assert_eq!(chain_gate(false, false, false, 0, 100, 90, 10), (false, 0));
        assert_eq!(chain_gate(false, true, true, 12, 100, 90, 10), (false, 12));
        assert_eq!(chain_gate(false, true, false, 0, 0, 0, 0), (false, 0));
        assert_eq!(chain_gate(false, true, false, 0, 100, 10, 10), (false, 0));
        assert_eq!(chain_gate(false, true, false, 0, 100, 90, 10), (true, 0));
        assert_eq!(chain_gate(false, true, true, 2, 100, 90, 10), (true, 3));

        assert_eq!(swipe_page(-300.0, 10.0, -500.0), 1);
        assert_eq!(swipe_page(300.0, 10.0, 500.0), -1);
        assert_eq!(swipe_page(-100.0, 0.0, -500.0), 0);
        assert_eq!(swipe_page(-300.0, 250.0, -500.0), 0);
        assert_eq!(swipe_page(-300.0, 0.0, -100.0), 0);
    }

    #[test]
    fn version_json_parsing() {
        let text = r#"{"version":"1.63-rust99","versionCode":999,"apkUrl":"https://x/y.apk","releaseNotes":"n"}"#;
        let out = parse_version_json(text, 100).unwrap();
        assert_eq!(out["updateAvailable"], true);
        assert_eq!(out["versionCode"], 999);
        assert_eq!(out["version"], "1.63-rust99");
        assert_eq!(out["apkUrl"], "https://x/y.apk");
        let same = parse_version_json(text, 999).unwrap();
        assert_eq!(same["updateAvailable"], false);
        let bare = parse_version_json("{}", 5).unwrap();
        assert_eq!(bare["updateAvailable"], false);
        assert_eq!(bare["version"], "");
        assert!(parse_version_json("not json", 1).is_err());
    }
}
