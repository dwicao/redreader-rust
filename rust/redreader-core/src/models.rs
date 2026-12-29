//! Reddit JSON -> normalised JSON for the Kotlin shell.
//!
//! Ports of `reddit/kthings/*` (RedditPost, RedditComment, RedditListing,
//! RedditMessage, RedditMore) plus the derived-field logic of
//! `reddit/prepared/*` that the UI needs (findUrl, thumbnail choice, gallery
//! resolution, comment flattening with depths).

use serde_json::{json, Value};

use crate::util::{full_image_url, html_unescape, split_fullname};

fn s(v: &Value, key: &str) -> String {
    v.get(key).and_then(|x| x.as_str()).unwrap_or("").to_string()
}

fn s_opt(v: &Value, key: &str) -> Option<String> {
    v.get(key).and_then(|x| x.as_str()).map(|x| x.to_string())
}

fn i64_of(v: &Value, key: &str) -> i64 {
    v.get(key).and_then(|x| x.as_i64()).unwrap_or(0)
}

fn f64_of(v: &Value, key: &str) -> f64 {
    v.get(key).and_then(|x| x.as_f64()).unwrap_or(0.0)
}

fn bool_of(v: &Value, key: &str) -> bool {
    v.get(key).and_then(|x| x.as_bool()).unwrap_or(false)
}

fn likes_str(v: &Value) -> String {
    match v.get("likes") {
        Some(Value::Bool(true)) => "up".to_string(),
        Some(Value::Bool(false)) => "down".to_string(),
        _ => "none".to_string(),
    }
}

/// `edited` is `false` or a unix timestamp.
fn edited_utc(v: &Value) -> f64 {
    match v.get("edited") {
        Some(Value::Number(n)) => n.as_f64().unwrap_or(0.0),
        _ => 0.0,
    }
}

fn is_usable_thumbnail(t: &str) -> bool {
    !t.is_empty()
        && t != "self"
        && t != "default"
        && t != "nsfw"
        && t != "spoiler"
}

/// Reddit serves video and audio as separate DASH files: the
/// `DASH_<height>.mp4` renditions (what `fallback_url` points at) are
/// video-only, and the sound lives in a sibling `DASH_audio.mp4`.
/// Derive that sibling URL from a `v.redd.it` DASH video URL; "" when
/// the URL is not a Reddit DASH rendition (GIF variants, external
/// files, images), meaning "no separate audio track".
pub fn derive_audio_url(video_url: &str) -> String {
    if video_url.is_empty() {
        return String::new();
    }
    let clean = video_url
        .split(|c| c == '?' || c == '#')
        .next()
        .unwrap_or(video_url);
    if !clean.contains("://v.redd.it/") {
        return String::new();
    }
    let Some(slash) = clean.rfind('/') else {
        return String::new();
    };
    let file = &clean[slash + 1..];
    let lower = file.to_ascii_lowercase();
    if lower.contains("audio") {
        return clean.to_string();
    }
    if lower.starts_with("dash_") && lower.ends_with(".mp4") {
        return format!("{}DASH_audio.mp4", &clean[..=slash]);
    }
    String::new()
}

/// Port of `RedditPost.findUrl()` plus the fields the prepared-post layer
/// derives for display.
pub fn normalize_post(d: &Value) -> Value {
    let id = s(d, "id");
    let name = {
        let n = s(d, "name");
        if n.is_empty() {
            format!("t3_{}", id)
        } else {
            n
        }
    };
    let url = s(d, "url");
    let url_overridden = html_unescape(&s(d, "url_overridden_by_dest"));
    // Reddit-CDN URLs below are unescaped: some payloads (anything not
    // fetched with raw_json=1) carry "&amp;" in query strings, which
    // breaks the signed preview parameters (HTTP 403 on every
    // thumbnail/display image). Unescaping is a no-op on clean URLs.
    // Some payloads carry the video only under secure_media (media is
    // null there); fall back to it so such posts still play as video
    // instead of rendering as a still image.
    // Crossposts often carry no video object at the top level; the
    // original post embedded in crosspost_parent_list has it.
    let crosspost_parent = d
        .get("crosspost_parent_list")
        .and_then(|v| v.as_array())
        .and_then(|a| a.first());
    let reddit_video = d
        .get("media")
        .and_then(|m| m.get("reddit_video"))
        .or_else(|| d.get("secure_media").and_then(|m| m.get("reddit_video")))
        .or_else(|| {
            crosspost_parent
                .and_then(|p| p.get("media"))
                .and_then(|m| m.get("reddit_video"))
        })
        .or_else(|| {
            crosspost_parent
                .and_then(|p| p.get("secure_media"))
                .and_then(|m| m.get("reddit_video"))
        });
    let media_video = reddit_video
        .and_then(|v| v.get("fallback_url"))
        .and_then(|x| x.as_str())
        .map(html_unescape)
        .unwrap_or_default();
    // DASH manifest describing the separate video/audio adaptation sets;
    // the native player muxes them itself (no filename guessing).
    let mut media_dash = reddit_video
        .and_then(|v| v.get("dash_url"))
        .and_then(|x| x.as_str())
        .map(html_unescape)
        .unwrap_or_default();
    // Bare v.redd.it slug post without any reddit_video object: derive
    // the manifest from the slug (same pattern as the /video/ route).
    if media_dash.is_empty() && media_video.is_empty() {
        for cand in [&url_overridden, &url] {
            let rest = cand
                .strip_prefix("https://v.redd.it/")
                .or_else(|| cand.strip_prefix("http://v.redd.it/"));
            if let Some(rest) = rest {
                let slug = rest.split(['/', '?', '#']).next().unwrap_or("");
                if !slug.is_empty() && slug.chars().all(|c| c.is_ascii_alphanumeric()) {
                    media_dash = format!("https://v.redd.it/{}/DASHPlaylist.mpd", slug);
                    break;
                }
            }
        }
    }

    // GIF posts: prefer the mp4 variant from preview when the plain url is a gif.
    let gif_variant = d
        .get("preview")
        .and_then(|p| p.get("images"))
        .and_then(|imgs| imgs.as_array())
        .and_then(|arr| arr.first())
        .and_then(|img| img.get("variants"))
        .and_then(|v| v.get("mp4"))
        .and_then(|m| m.get("source"))
        .and_then(|src| src.get("url"))
        .and_then(|x| x.as_str())
        .map(html_unescape)
        .unwrap_or_default();

    let find_url = if !media_video.is_empty() {
        media_video.clone()
    } else if url.contains(".gif") && !gif_variant.is_empty() {
        gif_variant.clone()
    } else if !url_overridden.is_empty() {
        url_overridden.clone()
    } else {
        url.clone()
    };

    let preview_source = d
        .get("preview")
        .and_then(|p| p.get("images"))
        .and_then(|imgs| imgs.as_array())
        .and_then(|arr| arr.first())
        .and_then(|img| img.get("source"))
        .and_then(|src| src.get("url"))
        .and_then(|x| x.as_str())
        .map(html_unescape)
        .unwrap_or_default();

    let preview_resolution_details: Vec<Value> = d
        .get("preview")
        .and_then(|p| p.get("images"))
        .and_then(|imgs| imgs.as_array())
        .and_then(|arr| arr.first())
        .and_then(|img| img.get("resolutions"))
        .and_then(|r| r.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|r| {
                    r.get("url")
                        .and_then(|x| x.as_str())
                        .map(|u| json!({"url": html_unescape(u), "width": i64_of(r, "width"), "height": i64_of(r, "height")}))
                })
                .collect()
        })
        .unwrap_or_default();
    let preview_resolutions: Vec<Value> = preview_resolution_details
        .iter()
        .filter_map(|r| {
            r.get("url")
                .and_then(|x| x.as_str())
                .map(|u| json!(u))
        })
        .collect();

    let thumbnail_raw = html_unescape(&s(d, "thumbnail"));
    let thumbnail = if is_usable_thumbnail(&thumbnail_raw) {
        thumbnail_raw.clone()
    } else {
        String::new()
    };

    let gallery_items = normalize_gallery_items(d);

    // Resolve rich-text media embeds in the selftext the same way as
    // comment bodies (upload placeholders, GIF picker tokens).
    let selftext = rewrite_comment_media(&s(d, "selftext"), &comment_media_entries(d));

    // Plain-text selftext precomputed here so list binds never need a
    // markdown JNI call (or the old hashCode-keyed cache) while scrolling.
    let selftext_plain = crate::markdown::markdown_to_text(&selftext);

    // HD source for the fullscreen viewer: gallery original, else preview
    // source, else the direct post URL, else thumbnail (last resort).
    let gallery_url = gallery_items
        .as_array()
        .and_then(|arr| arr.first())
        .and_then(|first| first.get("url"))
        .and_then(|u| u.as_str())
        .unwrap_or("");
    let full_image_url = full_image_url(gallery_url, &preview_source, &find_url, &thumbnail);

    json!({
        "kind": "post",
        "id": id,
        "name": name,
        "title": s(d, "title"),
        "author": s(d, "author"),
        "subreddit": s(d, "subreddit"),
        "domain": s(d, "domain"),
        "url": url,
        "urlOverridden": url_overridden,
        "findUrl": find_url,
        "permalink": s(d, "permalink"),
        "selftext": selftext,
        "selftextPlain": selftext_plain,
        "selftextHtml": html_unescape(&s(d, "selftext_html")),
        "numComments": i64_of(d, "num_comments"),
        "score": i64_of(d, "score"),
        "upvoteRatio": f64_of(d, "upvote_ratio"),
        "createdUtc": f64_of(d, "created_utc"),
        "over18": bool_of(d, "over_18"),
        "spoiler": bool_of(d, "spoiler"),
        "stickied": bool_of(d, "stickied"),
        "archived": bool_of(d, "archived"),
        "hidden": bool_of(d, "hidden"),
        "saved": bool_of(d, "saved"),
        "clicked": bool_of(d, "clicked"),
        "isSelf": bool_of(d, "is_self"),
        "isVideo": bool_of(d, "is_video") || !media_video.is_empty() || !media_dash.is_empty(),
        "postHint": s(d, "post_hint"),
        "likes": likes_str(d),
        "editedUtc": edited_utc(d),
        "gilded": i64_of(d, "gilded"),
        "linkFlairText": s(d, "link_flair_text"),
        "authorFlairText": s(d, "author_flair_text"),
        "thumbnail": thumbnail,
        "thumbnailRaw": thumbnail_raw,
        "previewSource": preview_source,
        "fullImageUrl": full_image_url,
        "previewResolutions": preview_resolutions,
        "previewResolutionDetails": preview_resolution_details,
        "mediaVideoUrl": media_video,
        "mediaDashUrl": media_dash,
        "mediaAudioUrl": derive_audio_url(&media_video),
        "galleryItems": gallery_items,
        "distinguished": s(d, "distinguished"),
        "suggestedSort": s(d, "suggested_sort"),
        "removedByCategory": s(d, "removed_by_category"),
        "crosspostParent": s(d, "crosspost_parent"),
    })
}

/// Resolve one media_metadata entry to (url, width, height); None when
/// the entry failed server-side or carries nothing displayable.
/// Animated entries prefer their mp4/gif rendition over the still
/// poster in `s.u`, so gallery GIFs animate/play instead of showing a
/// static frame (mirrors the comment media resolver).
fn gallery_entry_url(meta: &Value) -> Option<(String, i64, i64)> {
    if let Some(status) = meta.get("status").and_then(|x| x.as_str()) {
        if !status.eq_ignore_ascii_case("valid") {
            return None;
        }
    }
    let str_of = |v: &Value, k: &str| {
        v.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string()
    };
    if let Some(s_img) = meta.get("s") {
        let width = i64_of(s_img, "w");
        let height = i64_of(s_img, "h");
        let mp4 = str_of(s_img, "mp4");
        let gif = str_of(s_img, "gif");
        let animated = match meta.get("e").and_then(|x| x.as_str()) {
            Some(e) => !e.eq_ignore_ascii_case("Image"),
            None => !mp4.is_empty() || !gif.is_empty(),
        };
        if animated {
            if !mp4.is_empty() {
                return Some((mp4, width, height));
            }
            if !gif.is_empty() {
                return Some((gif, width, height));
            }
        }
        let u = str_of(s_img, "u");
        if !u.is_empty() {
            return Some((u, width, height));
        }
    }
    let u = str_of(meta, "u");
    if !u.is_empty() {
        return Some((u, 0, 0));
    }
    if let Some(p) = meta.get("p").and_then(|x| x.as_array()) {
        if let Some(last) = p.last() {
            let u = str_of(last, "u");
            if !u.is_empty() {
                return Some((u, i64_of(last, "w"), i64_of(last, "h")));
            }
        }
    }
    None
}

/// Synthesize gallery items from media_metadata for embed/rich-media
/// posts that carry no gallery_data. Single-media posts return no
/// items so their existing direct viewer paths stay in charge.
fn synthesize_embed_items(d: &Value) -> Value {
    let mut out = Vec::new();
    if let Some(map) = d.get("media_metadata").and_then(|m| m.as_object()) {
        for (media_id, meta) in map {
            if let Some((url, width, height)) = gallery_entry_url(meta) {
                out.push(json!({
                    "mediaId": media_id,
                    "caption": "",
                    "outboundUrl": "",
                    "url": html_unescape(&url),
                    "width": width,
                    "height": height,
                }));
            }
        }
    }
    if out.len() >= 2 {
        Value::Array(out)
    } else {
        json!([])
    }
}

/// Resolve gallery items (media_id -> media_metadata url), porting
/// `RedditGalleryAPI`'s resolution. Entries that fail to resolve are
/// skipped, never fabricated.
pub fn normalize_gallery_items(d: &Value) -> Value {
    let items = match d
        .get("gallery_data")
        .and_then(|g| g.get("items"))
        .and_then(|i| i.as_array())
    {
        Some(arr) => arr.clone(),
        None => return synthesize_embed_items(d),
    };
    let metadata = d.get("media_metadata");
    let mut out = Vec::new();
    for item in &items {
        let media_id = s(item, "media_id");
        // Dimensions of the entry the URL came from (0 = unknown). The
        // shell pre-sizes thumbnails from these so card heights — and
        // therefore staggered-grid column assignment — stay stable
        // while images load asynchronously.
        let Some(meta) = metadata.and_then(|m| m.get(&media_id)) else {
            continue;
        };
        let Some((url, width, height)) = gallery_entry_url(meta) else {
            continue;
        };
        let url = html_unescape(&url);
        out.push(json!({
            "mediaId": media_id,
            "caption": s(item, "caption"),
            "outboundUrl": s(item, "outbound_url"),
            "url": url,
            "width": width,
            "height": height,
        }));
    }
    Value::Array(out)
}

/// One resolved `media_metadata` entry of a comment: `display` is an
/// inline-decodable URL (real GIF bytes, or a still poster); `video`
/// links to the MP4 rendition when the display URL is only a poster
/// (empty when the display URL itself animates).
#[derive(Clone)]
struct CommentMedia {
    display: String,
    video: String,
}

/// Resolve a comment's `media_metadata` map (rich-text uploads and GIF
/// picker embeds) into display/video URL pairs keyed by metadata id.
/// Entries that only carry a failure status are skipped.
fn comment_media_entries(d: &Value) -> std::collections::HashMap<String, CommentMedia> {
    let mut out: std::collections::HashMap<String, CommentMedia> = Default::default();
    let Some(map) = d.get("media_metadata").and_then(|m| m.as_object()) else {
        return out;
    };
    let str_of = |v: &Value, k: &str| v.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string();
    for (key, meta) in map {
        let Some(s) = meta.get("s") else { continue };
        let s_u = str_of(s, "u");
        let s_gif = str_of(s, "gif");
        let s_mp4 = str_of(s, "mp4");
        let is_image = str_of(meta, "e").eq_ignore_ascii_case("Image");
        let (display, video) = if is_image {
            (s_u.clone(), String::new())
        } else if !s_gif.is_empty() && !crate::util::is_video_file_url(&s_gif) {
            // Real GIF bytes (e.g. i.redd.it): animates inline as-is.
            (s_gif.clone(), String::new())
        } else {
            // Animated entry whose gif rendition is really MP4 bytes
            // (external-preview/preview `?format=mp4`): show a still
            // poster (smallest `p` rendition at least 320px wide, else
            // the largest) and link the video for tap-to-play.
            let mut still = String::new();
            let mut fallback = String::new();
            if let Some(p) = meta.get("p").and_then(|x| x.as_array()) {
                for r in p {
                    let u = str_of(r, "u");
                    if u.is_empty() {
                        continue;
                    }
                    fallback = u.clone();
                    if i64_of(r, "x") >= 320 {
                        still = u;
                        break;
                    }
                }
            }
            if still.is_empty() {
                still = fallback;
            }
            if still.is_empty() {
                still = s_u.clone();
            }
            if still.is_empty() {
                still = s_gif.clone();
            }
            let video = if !s_mp4.is_empty() { s_mp4.clone() } else { s_gif.clone() };
            let video = if video == still { String::new() } else { video };
            (still, video)
        };
        let display = html_unescape(&display);
        let video = html_unescape(&video);
        if display.is_empty() {
            continue;
        }
        let entry = CommentMedia { display, video };
        out.insert(key.clone(), entry.clone());
        let id = str_of(meta, "id");
        if !id.is_empty() && id != *key {
            out.insert(id, entry);
        }
    }
    out
}

fn comment_media_markdown(m: &CommentMedia) -> String {
    if m.video.is_empty() {
        format!("![]({})", m.display)
    } else {
        format!("[![]({})]({})", m.display, m.video)
    }
}

/// Replace `*Processing img <id>...*` placeholders (new-editor uploads)
/// with image markdown resolved from `media`.
fn rewrite_processing_placeholders(
    body: &str,
    media: &std::collections::HashMap<String, CommentMedia>,
) -> String {
    let mut out = String::with_capacity(body.len());
    let mut rest = body;
    while let Some(pos) = rest.find("Processing img ") {
        let after = &rest[pos + "Processing img ".len()..];
        let id_len: usize = after
            .chars()
            .take_while(|c| c.is_ascii_alphanumeric() || *c == '_')
            .map(|c| c.len_utf8())
            .sum();
        let id = &after[..id_len];
        let tail = &after[id_len..];
        match media.get(id) {
            Some(m) if !id.is_empty() && tail.starts_with("...") => {
                out.push_str(&rest[..pos]);
                if out.ends_with('*') {
                    out.pop();
                }
                out.push_str(&comment_media_markdown(m));
                let mut rest2 = &tail[3..];
                if let Some(stripped) = rest2.strip_prefix('*') {
                    rest2 = stripped;
                }
                rest = rest2;
            }
            _ => {
                out.push_str(&rest[..pos + "Processing img ".len()]);
                rest = after;
            }
        }
    }
    out.push_str(rest);
    out
}

/// Replace `![gif](giphy|<id>[|downsized])` picker tokens with direct
/// Giphy image markdown (or the resolved metadata entry when present).
fn rewrite_giphy_tokens(
    body: &str,
    media: &std::collections::HashMap<String, CommentMedia>,
) -> String {
    const NEEDLE: &str = "![gif](giphy|";
    let mut out = String::with_capacity(body.len());
    let mut rest = body;
    while let Some(pos) = rest.find(NEEDLE) {
        let after = &rest[pos + NEEDLE.len()..];
        let Some(end) = after.find(')') else { break };
        let token = &after[..end];
        let id = token.split('|').next().unwrap_or("");
        if id.is_empty() {
            out.push_str(&rest[..pos + NEEDLE.len()]);
            rest = after;
            continue;
        }
        let replacement = media
            .get(&format!("giphy|{token}"))
            .or_else(|| media.get(&format!("giphy|{id}")))
            .map(comment_media_markdown)
            .unwrap_or_else(|| format!("![](https://media.giphy.com/media/{id}/giphy.gif)"));
        out.push_str(&rest[..pos]);
        out.push_str(&replacement);
        rest = &after[end + 1..];
    }
    out.push_str(rest);
    out
}

/// Rewrite direct `![alt](<mp4-gif url>)` images whose URL matches a
/// metadata entry's video rendition to `[![alt](<poster>)](<video>)`
/// so the inline image is a decodable still and tap still plays video.
fn rewrite_direct_video_images(
    body: &str,
    media: &std::collections::HashMap<String, CommentMedia>,
) -> String {
    let mut videos: Vec<&CommentMedia> = Vec::new();
    let mut seen = std::collections::HashSet::new();
    for m in media.values() {
        if !m.video.is_empty() && m.video != m.display && seen.insert(m.video.clone()) {
            videos.push(m);
        }
    }
    let mut text = body.to_string();
    for m in videos {
        let needle = format!("]({})", m.video);
        let mut out = String::with_capacity(text.len());
        let mut rest = text.as_str();
        while let Some(pos) = rest.find(&needle) {
            match rest[..pos].rfind("![") {
                Some(img_start) if !rest[img_start + 2..pos].contains("![")
                    && !rest[img_start + 2..pos].contains("](")
                    && !rest[img_start + 2..pos].contains('[') =>
                {
                    let alt = &rest[img_start + 2..pos];
                    out.push_str(&rest[..img_start]);
                    out.push_str(&format!("[![{}]({})]({})", alt, m.display, m.video));
                    rest = &rest[pos + needle.len()..];
                }
                _ => {
                    out.push_str(&rest[..pos + needle.len()]);
                    rest = &rest[pos + needle.len()..];
                }
            }
        }
        out.push_str(rest);
        text = out;
    }
    text
}

/// Resolve comment media embeds (upload placeholders, GIF picker
/// tokens, direct MP4-format GIF images) against `media_metadata` so
/// the shell's markdown renderer only sees inline-decodable images.
fn rewrite_comment_media(
    body: &str,
    media: &std::collections::HashMap<String, CommentMedia>,
) -> String {
    if media.is_empty() && !body.contains("giphy|") {
        return body.to_string();
    }
    let text = rewrite_processing_placeholders(body, media);
    let text = rewrite_giphy_tokens(&text, media);
    rewrite_direct_video_images(&text, media)
}

pub fn normalize_comment(d: &Value, depth: i64) -> Value {
    let id = s(d, "id");
    let name = {
        let n = s(d, "name");
        if n.is_empty() {
            format!("t1_{}", id)
        } else {
            n
        }
    };
    let ups = i64_of(d, "ups");
    let downs = i64_of(d, "downs");
    let media = comment_media_entries(d);
    let body = rewrite_comment_media(&s(d, "body"), &media);
    json!({
        "kind": "comment",
        "id": id,
        "name": name,
        "author": s(d, "author"),
        "subreddit": s(d, "subreddit"),
        "body": body,
        "bodyHtml": html_unescape(&s(d, "body_html")),
        "score": ups - downs,
        "ups": ups,
        "downs": downs,
        "createdUtc": f64_of(d, "created_utc"),
        "likes": likes_str(d),
        "editedUtc": edited_utc(d),
        "depth": depth,
        "saved": bool_of(d, "saved"),
        "stickied": bool_of(d, "stickied"),
        "distinguished": s(d, "distinguished"),
        "collapsedReason": s(d, "collapsed_reason_code"),
        "linkId": s(d, "link_id"),
        "parentId": s(d, "parent_id"),
        "subredditId": s(d, "subreddit_id"),
        "context": s(d, "context"),
        "controversiality": i64_of(d, "controversiality"),
        "over18": bool_of(d, "over_18"),
        "archived": bool_of(d, "archived"),
        "locked": bool_of(d, "locked"),
        "authorFlairText": s(d, "author_flair_text"),
        "gilded": i64_of(d, "gilded"),
        "newMsg": bool_of(d, "new"),
        "hasNewField": d.get("new").is_some(),
    })
}

fn normalize_more(d: &Value, depth: i64) -> Value {
    let children: Vec<Value> = d
        .get("children")
        .and_then(|c| c.as_array())
        .map(|arr| arr.iter().map(|x| Value::String(x.as_str().unwrap_or("").to_string())).collect())
        .unwrap_or_default();
    json!({
        "kind": "more",
        "id": s(d, "id"),
        "name": s(d, "name"),
        "parentId": s(d, "parent_id"),
        "depth": depth,
        "count": i64_of(d, "count"),
        "children": children,
    })
}

/// Flatten a comment tree (the `replies` field) depth-first into rows.
fn flatten_replies(replies: &Value, depth: i64, out: &mut Vec<Value>) {
    // replies is "" (no replies) or a Listing thing.
    let children = match replies
        .get("data")
        .and_then(|d| d.get("children"))
        .and_then(|c| c.as_array())
    {
        Some(c) => c.clone(),
        None => return,
    };
    for child in &children {
        flatten_thing(child, depth, out);
    }
}

fn flatten_thing(thing: &Value, depth: i64, out: &mut Vec<Value>) {
    let kind = thing.get("kind").and_then(|k| k.as_str()).unwrap_or("");
    let data = match thing.get("data") {
        Some(d) => d,
        None => return,
    };
    match kind {
        "t1" => {
            out.push(normalize_comment(data, depth));
            if let Some(replies) = data.get("replies") {
                flatten_replies(replies, depth + 1, out);
            }
        }
        "more" => out.push(normalize_more(data, depth)),
        _ => {}
    }
}

pub fn normalize_message(d: &Value) -> Value {
    let id = s(d, "id");
    let name = {
        let n = s(d, "name");
        if n.is_empty() {
            format!("t4_{}", id)
        } else {
            n
        }
    };
    json!({
        "kind": "message",
        "id": id,
        "name": name,
        "author": s(d, "author"),
        "dest": s(d, "dest"),
        "body": s(d, "body"),
        "bodyHtml": html_unescape(&s(d, "body_html")),
        "subject": s(d, "subject"),
        "createdUtc": f64_of(d, "created_utc"),
        "firstMessageName": s(d, "first_message_name"),
        "parentId": s(d, "parent_id"),
        "wasComment": bool_of(d, "was_comment"),
        "newMsg": bool_of(d, "new"),
        "context": s(d, "context"),
        "subreddit": s_opt(d, "subreddit").unwrap_or_default(),
        "subredditNamePrefixed": s_opt(d, "subreddit_name_prefixed").unwrap_or_default(),
    })
}

pub fn normalize_subreddit(d: &Value) -> Value {
    json!({
        "kind": "subreddit",
        "id": s(d, "id"),
        "name": s(d, "name"),
        "displayName": s(d, "display_name"),
        "displayNamePrefixed": s(d, "display_name_prefixed"),
        "title": s(d, "title"),
        "subscribers": i64_of(d, "subscribers"),
        "accountsActive": i64_of(d, "accounts_active"),
        "publicDescription": s(d, "public_description"),
        "descriptionHtml": html_unescape(&s(d, "description_html")),
        "iconImg": s(d, "icon_img"),
        "headerImg": s(d, "header_img"),
        "bannerImg": s(d, "banner_background_image"),
        "over18": bool_of(d, "over_18"),
        "subscriber": bool_of(d, "user_is_subscriber"),
        "moderator": bool_of(d, "user_is_moderator"),
        "createdUtc": f64_of(d, "created_utc"),
        "url": s(d, "url"),
        "communityIcon": s(d, "community_icon"),
        "keyColor": s(d, "key_color"),
        "submitText": s(d, "submit_text"),
    })
}

/// Parse a Listing response (`{kind:"Listing", data:{after, children}}`)
/// into `{after, items}`. Comment replies are flattened recursively.
pub fn parse_listing(root: &Value) -> Value {
    let listing = root
        .get("data")
        .filter(|d| root.get("kind").and_then(|k| k.as_str()) == Some("Listing"))
        .unwrap_or(root);

    let after = listing
        .get("after")
        .and_then(|a| a.as_str())
        .unwrap_or("")
        .to_string();
    let before = listing
        .get("before")
        .and_then(|a| a.as_str())
        .unwrap_or("")
        .to_string();

    let children = listing
        .get("children")
        .and_then(|c| c.as_array())
        .cloned()
        .unwrap_or_default();

    let mut items = Vec::new();
    for child in &children {
        let kind = child.get("kind").and_then(|k| k.as_str()).unwrap_or("");
        let data = match child.get("data") {
            Some(d) => d.clone(),
            None => continue,
        };
        match kind {
            "t3" => items.push(normalize_post(&data)),
            "t1" => {
                items.push(normalize_comment(&data, 0));
                if let Some(replies) = data.get("replies") {
                    flatten_replies(replies, 1, &mut items);
                }
            }
            "t4" => items.push(normalize_message(&data)),
            "t5" => items.push(normalize_subreddit(&data)),
            "more" => items.push(normalize_more(&data, 0)),
            _ => {}
        }
    }
    json!({"after": after, "before": before, "items": items})
}

/// Parse a post-comments response: a JSON array
/// `[postListing, commentListing]`. Returns `{post, items, after}` where
/// items are flattened comment rows (with `more` rows).
pub fn parse_comments(root: &Value) -> Value {
    let arr = match root.as_array() {
        Some(a) if a.len() == 2 => a.clone(),
        _ => {
            // Some endpoints / errors return a single listing; be permissive.
            let parsed = parse_listing(root);
            return json!({"post": null, "items": parsed["items"], "after": parsed["after"]});
        }
    };
    let post_listing = parse_listing(&arr[0]);
    let post = post_listing["items"]
        .as_array()
        .and_then(|items| items.first())
        .cloned()
        .unwrap_or(Value::Null);
    let comments_listing = parse_listing(&arr[1]);
    json!({
        "post": post,
        "items": comments_listing["items"],
        "after": comments_listing["after"],
    })
}

/// Parse a `/api/morechildren` response (`json.data.things`) by wrapping
/// the things in a synthetic listing and normalizing like a listing.
pub fn parse_morechildren(root: &Value) -> Value {
    let things = root
        .get("json")
        .and_then(|j| j.get("data"))
        .and_then(|d| d.get("things"))
        .and_then(|t| t.as_array())
        .cloned()
        .unwrap_or_default();
    let synthetic = json!({
        "kind": "Listing",
        "data": {"after": null, "children": things},
    });
    parse_listing(&synthetic)
}

/// Parse `/r/<sub>/about.json` (a t5 thing).
pub fn parse_subreddit_about(root: &Value) -> Value {
    let data = root.get("data").unwrap_or(root);
    normalize_subreddit(data)
}

/// Parse a subreddit Listing (`/subreddits/mine/subscriber.json`).
pub fn parse_subreddit_list(root: &Value) -> Value {
    let subs: Vec<Value> = root
        .get("data")
        .and_then(|d| d.get("children"))
        .and_then(|c| c.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|child| child.get("data"))
                .map(normalize_subreddit)
                .collect()
        })
        .unwrap_or_default();
    json!({ "subreddits": subs })
}

/// Parse `/user/<name>/multis.json` (a bare array of multi things).
pub fn parse_multireddits(root: &Value) -> Value {
    let arr = root.as_array().cloned().unwrap_or_default();
    let multis: Vec<Value> = arr
        .iter()
        .filter_map(|m| {
            let data = m.get("data")?;
            Some(json!({
                "name": s(data, "name"),
                "path": s(data, "path"),
            }))
        })
        .collect();
    json!({ "multis": multis })
}

/// Parse `/user/<name>/about.json` (a t2 thing).
pub fn parse_user_about(root: &Value) -> Value {
    let data = root.get("data").unwrap_or(root);
    json!({
        "id": s(data, "id"),
        "name": s(data, "name"),
        "createdUtc": f64_of(data, "created_utc"),
        "linkKarma": i64_of(data, "link_karma"),
        "commentKarma": i64_of(data, "comment_karma"),
        "isGold": bool_of(data, "is_gold"),
        "isMod": bool_of(data, "is_mod"),
        "hasVerifiedEmail": bool_of(data, "has_verified_email"),
        "over18": data.get("over_18").and_then(|v| v.as_bool()).unwrap_or(false),
        "verified": bool_of(data, "verified"),
        "iconImg": s(data, "icon_img"),
        "subreddit": data.get("subreddit").cloned().unwrap_or(Value::Null),
    })
}

/// Parse `/r/<sub>/about/rules.json`.
pub fn parse_subreddit_rules(root: &Value) -> Value {
    let rules: Vec<Value> = root
        .get("rules")
        .and_then(|r| r.as_array())
        .map(|arr| {
            arr.iter()
                .map(|rule| {
                    json!({
                        "kind": rule.get("kind").and_then(|v| v.as_str()).unwrap_or(""),
                        "shortName": rule.get("short_name").and_then(|v| v.as_str()).unwrap_or(""),
                        "title": rule.get("title").and_then(|v| v.as_str()).unwrap_or(""),
                        "description": rule.get("description").and_then(|v| v.as_str()).unwrap_or(""),
                        "violationReason": rule.get("violation_reason").and_then(|v| v.as_str()).unwrap_or(""),
                        "priority": rule.get("priority").and_then(|v| v.as_i64()).unwrap_or(0),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    json!({"rules": rules})
}

/// `{id3}` helper data: split a fullname into kind + alone id.
pub fn split_fullname_json(fullname: &str) -> Value {
    let (kind, alone) = split_fullname(fullname);
    json!({"kind": kind, "id": alone})
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn post_find_url_video_first() {
        let post = json!({
            "id": "abc", "name": "t3_abc", "title": "T", "author": "u", "subreddit": "s",
            "num_comments": 1, "score": 5, "selftext": "", "permalink": "/r/s/comments/abc",
            "created_utc": 1700000000.0, "url": "https://v.redd.it/x",
            "media": {"reddit_video": {"fallback_url": "https://v.redd.it/x/DASH_720.mp4", "dash_url": "https://v.redd.it/x/DASHPlaylist.mpd"}}
        });
        let n = normalize_post(&post);
        assert_eq!(n["findUrl"], "https://v.redd.it/x/DASH_720.mp4");
        assert_eq!(n["kind"], "post");
        assert_eq!(n["mediaAudioUrl"], "https://v.redd.it/x/DASH_audio.mp4");
        assert_eq!(n["mediaDashUrl"], "https://v.redd.it/x/DASHPlaylist.mpd");
    }

    #[test]
    fn post_secure_media_video_fallback() {
        // media is null; reddit_video only under secure_media.
        let post = json!({
            "id": "sec1", "name": "t3_sec1", "title": "S", "author": "u", "subreddit": "s",
            "num_comments": 1, "score": 5, "selftext": "", "permalink": "/r/s/comments/sec1",
            "created_utc": 1700000000.0, "url": "https://v.redd.it/y", "is_video": true,
            "media": null,
            "secure_media": {"reddit_video": {"fallback_url": "https://v.redd.it/y/DASH_720.mp4", "dash_url": "https://v.redd.it/y/DASHPlaylist.mpd"}}
        });
        let n = normalize_post(&post);
        assert_eq!(n["findUrl"], "https://v.redd.it/y/DASH_720.mp4");
        assert_eq!(n["mediaDashUrl"], "https://v.redd.it/y/DASHPlaylist.mpd");
    }

    #[test]
    fn post_bare_vredd_slug_derives_dash() {
        // No media objects at all: bare slug URL only.
        let post = json!({
            "id": "z9abc", "name": "t3_z9abc", "title": "Z", "author": "u", "subreddit": "s",
            "num_comments": 1, "score": 5, "selftext": "", "permalink": "/r/s/comments/z9abc",
            "created_utc": 1700000000.0, "url": "https://v.redd.it/z9abc", "is_video": true
        });
        let n = normalize_post(&post);
        assert_eq!(n["mediaVideoUrl"], "");
        assert_eq!(n["mediaDashUrl"], "https://v.redd.it/z9abc/DASHPlaylist.mpd");
    }

    #[test]
    fn post_crosspost_parent_video_fallback() {
        // Crosspost: no top-level media; the original post in
        // crosspost_parent_list carries reddit_video.
        let post = json!({
            "id": "xpost1", "name": "t3_xpost1", "title": "X", "author": "u", "subreddit": "s",
            "num_comments": 1, "score": 5, "selftext": "", "permalink": "/r/s/comments/xpost1",
            "created_utc": 1700000000.0, "url": "https://v.redd.it/parent1",
            "media": null, "secure_media": null,
            "crosspost_parent_list": [{
                "id": "parent1", "name": "t3_parent1", "url": "https://v.redd.it/parent1",
                "media": {"reddit_video": {"fallback_url": "https://v.redd.it/parent1/DASH_720.mp4", "dash_url": "https://v.redd.it/parent1/DASHPlaylist.mpd"}}
            }]
        });
        let n = normalize_post(&post);
        assert_eq!(n["findUrl"], "https://v.redd.it/parent1/DASH_720.mp4");
        assert_eq!(n["mediaDashUrl"], "https://v.redd.it/parent1/DASHPlaylist.mpd");
        assert_eq!(n["isVideo"], true);
    }

    #[test]
    fn full_image_url_skips_thumbnail() {
        // Regression: a tapped grid thumbnail opened the small Reddit
        // thumbnail fullscreen (blurry). fullImageUrl must be the HD
        // preview source / direct post URL instead.
        let post = json!({
            "id": "hd1", "name": "t3_hd1", "title": "HD", "author": "u", "subreddit": "s",
            "num_comments": 0, "score": 1, "permalink": "/r/s/comments/hd1",
            "created_utc": 1700000000.0, "url": "https://i.redd.it/original-photo.jpg",
            "thumbnail": "https://i.redd.it/tiny-thumb.jpg",
            "preview": {"images": [{"source": {"url": "https://i.redd.it/full-preview.jpg", "width": 4032, "height": 3024}}]}
        });
        let n = normalize_post(&post);
        assert_eq!(n["fullImageUrl"], "https://i.redd.it/full-preview.jpg");

        // No preview: the direct post URL is the HD original.
        let post2 = json!({
            "id": "hd2", "name": "t3_hd2", "title": "HD2", "author": "u", "subreddit": "s",
            "num_comments": 0, "score": 1, "permalink": "/r/s/comments/hd2",
            "created_utc": 1700000000.0, "url": "https://i.redd.it/direct-original.png",
            "thumbnail": "https://i.redd.it/tiny-thumb.jpg"
        });
        let n2 = normalize_post(&post2);
        assert_eq!(n2["fullImageUrl"], "https://i.redd.it/direct-original.png");
    }

    #[test]
    fn gallery_items_carry_dimensions() {
        let post = json!({
            "id": "g1", "name": "t3_g1", "title": "G", "author": "u", "subreddit": "s",
            "num_comments": 0, "score": 1, "permalink": "/r/s/comments/g1",
            "created_utc": 1700000000.0, "url": "https://www.reddit.com/gallery/g1",
            "gallery_data": {"items": [
                {"media_id": "m1", "caption": "one"},
                {"media_id": "m2", "caption": "two"}
            ]},
            "media_metadata": {
                "m1": {"s": {"u": "https://i.redd.it/1.jpg", "w": 1080, "h": 1350}},
                "m2": {"p": [
                    {"u": "https://i.redd.it/2-small.jpg", "w": 320, "h": 240},
                    {"u": "https://i.redd.it/2.jpg", "w": 1600, "h": 1200}
                ]}
            }
        });
        let n = normalize_post(&post);
        let items = n["galleryItems"].as_array().unwrap();
        assert_eq!(items.len(), 2);
        assert_eq!(items[0]["url"], "https://i.redd.it/1.jpg");
        assert_eq!(items[0]["width"], 1080);
        assert_eq!(items[0]["height"], 1350);
        // p-branch takes the last (largest) rendition and its dimensions.
        assert_eq!(items[1]["url"], "https://i.redd.it/2.jpg");
        assert_eq!(items[1]["width"], 1600);
        assert_eq!(items[1]["height"], 1200);
    }

    #[test]
    fn gallery_animated_items_prefer_mp4_and_skip_invalid() {
        let post = json!({
            "id": "ga1", "name": "t3_ga1", "title": "G", "author": "u", "subreddit": "s",
            "num_comments": 0, "score": 1, "permalink": "/r/s/comments/ga1",
            "created_utc": 1700000000.0, "url": "https://www.reddit.com/gallery/ga1",
            "gallery_data": {"items": [
                {"media_id": "anim1"},
                {"media_id": "bad1"},
                {"media_id": "gif1"}
            ]},
            "media_metadata": {
                "anim1": {"e": "AnimatedImage", "status": "valid", "s": {
                    "u": "https://i.redd.it/anim1-poster.jpg", "w": 480, "h": 270,
                    "gif": "https://i.redd.it/anim1.gif",
                    "mp4": "https://preview.redd.it/anim1.mp4?format=mp4"
                }},
                "bad1": {"e": "Image", "status": "failed", "s": {
                    "u": "https://i.redd.it/bad1.jpg", "w": 100, "h": 100
                }},
                "gif1": {"e": "AnimatedImage", "status": "valid", "s": {
                    "u": "https://i.redd.it/gif1-poster.jpg", "w": 320, "h": 240,
                    "gif": "https://i.redd.it/gif1.gif"
                }}
            }
        });
        let n = normalize_post(&post);
        let items = n["galleryItems"].as_array().unwrap();
        assert_eq!(items.len(), 2);
        assert_eq!(items[0]["url"], "https://preview.redd.it/anim1.mp4?format=mp4");
        assert_eq!(items[0]["width"], 480);
        assert_eq!(items[1]["url"], "https://i.redd.it/gif1.gif");
    }

    #[test]
    fn embed_post_synthesizes_gallery_items() {
        // No gallery_data: media_metadata only (embed/rich-media post).
        let post = json!({
            "id": "emb1", "name": "t3_emb1", "title": "E", "author": "u", "subreddit": "s",
            "num_comments": 0, "score": 1, "permalink": "/r/s/comments/emb1",
            "created_utc": 1700000000.0, "url": "https://www.reddit.com/r/s/comments/emb1",
            "media_metadata": {
                "pic1": {"e": "Image", "status": "valid", "s": {
                    "u": "https://i.redd.it/pic1.jpg", "w": 800, "h": 600
                }},
                "anim2": {"e": "AnimatedImage", "status": "valid", "s": {
                    "u": "https://i.redd.it/anim2-poster.jpg", "w": 640, "h": 360,
                    "gif": "https://i.redd.it/anim2.gif"
                }}
            }
        });
        let n = normalize_post(&post);
        let items = n["galleryItems"].as_array().unwrap();
        assert_eq!(items.len(), 2);
        assert!(items.iter().any(|i| i["url"] == "https://i.redd.it/pic1.jpg"));
        assert!(items.iter().any(|i| i["url"] == "https://i.redd.it/anim2.gif"));

        // Single-media embed: no synthesis, direct paths handle it.
        let single = json!({
            "id": "emb2", "name": "t3_emb2", "title": "E2", "author": "u", "subreddit": "s",
            "num_comments": 0, "score": 1, "permalink": "/r/s/comments/emb2",
            "created_utc": 1700000000.0, "url": "https://i.redd.it/solo.gif",
            "media_metadata": {
                "solo": {"e": "AnimatedImage", "status": "valid", "s": {
                    "u": "https://i.redd.it/solo-poster.jpg", "w": 640, "h": 360,
                    "gif": "https://i.redd.it/solo.gif"
                }}
            }
        });
        let n = normalize_post(&single);
        assert_eq!(n["galleryItems"].as_array().unwrap().len(), 0);
    }

    #[test]
    fn post_cdn_urls_are_html_unescaped() {
        // Payloads without raw_json=1 carry "&amp;" in signed preview
        // URLs; every CDN URL field must come out with plain "&" or
        // the signature check 403s the thumbnail/display image.
        let post = json!({
            "id": "esc1", "title": "t", "author": "u", "subreddit": "pics",
            "url": "https://i.redd.it/esc1.gif",
            "thumbnail": "https://preview.redd.it/esc1.png?width=140&amp;height=92&amp;s=aa",
            "preview": {"images": [{
                "source": {"url": "https://preview.redd.it/esc1.png?auto=webp&amp;s=bb", "width": 800, "height": 600},
                "resolutions": [
                    {"url": "https://preview.redd.it/esc1.png?width=108&amp;s=cc", "width": 108, "height": 81}
                ],
                "variants": {"mp4": {"source": {"url": "https://external-preview.redd.it/esc1.gif?width=320&amp;format=mp4&amp;s=dd", "width": 320, "height": 240}}}
            }]}
        });
        let n = normalize_post(&post);
        assert_eq!(
            n["thumbnail"],
            "https://preview.redd.it/esc1.png?width=140&height=92&s=aa"
        );
        assert_eq!(
            n["previewSource"],
            "https://preview.redd.it/esc1.png?auto=webp&s=bb"
        );
        assert_eq!(
            n["previewResolutions"][0],
            "https://preview.redd.it/esc1.png?width=108&s=cc"
        );
        // GIF post: findUrl prefers the (unescaped) mp4 variant.
        assert_eq!(
            n["findUrl"],
            "https://external-preview.redd.it/esc1.gif?width=320&format=mp4&s=dd"
        );
    }

    #[test]
    fn derive_audio_url_handles_dash_siblings() {
        assert_eq!(
            derive_audio_url("https://v.redd.it/abc/DASH_720.mp4?source=fallback"),
            "https://v.redd.it/abc/DASH_audio.mp4"
        );
        assert_eq!(
            derive_audio_url("https://v.redd.it/abc/DASH_1080.mp4"),
            "https://v.redd.it/abc/DASH_audio.mp4"
        );
        // Already an audio file: returned unchanged.
        assert_eq!(
            derive_audio_url("https://v.redd.it/abc/DASH_audio.mp4"),
            "https://v.redd.it/abc/DASH_audio.mp4"
        );
        // Not Reddit DASH renditions: no separate audio track.
        assert_eq!(derive_audio_url("https://i.redd.it/abc.mp4?x=1"), "");
        assert_eq!(derive_audio_url("https://example.com/DASH_720.mp4"), "");
        assert_eq!(derive_audio_url("https://v.redd.it/abc/poster.jpg"), "");
        assert_eq!(derive_audio_url(""), "");
    }

    #[test]
    fn comment_media_rewrites() {
        let comment = |body: &str, meta: Value| {
            normalize_comment(
                &json!({
                    "id": "c1", "name": "t1_c1", "author": "a", "body": body,
                    "created_utc": 1700000000.0, "ups": 1, "downs": 0,
                    "link_id": "t3_p1", "media_metadata": meta,
                }),
                0,
            )
        };
        // Animated upload whose gif rendition is really MP4 bytes
        // (external-preview): the placeholder resolves to the still
        // poster linked to the video rendition.
        let meta = json!({"abc123": {
            "id": "abc123", "e": "AnimatedImage",
            "s": {"x": 356, "y": 200,
                  "gif": "https://external-preview.redd.it/X.gif?width=356&format=mp4&s=t",
                  "mp4": "https://external-preview.redd.it/X.gif?width=356&format=mp4&s=t"},
            "p": [{"u": "https://preview.redd.it/small.jpeg?width=160&s=p", "x": 160, "y": 90},
                  {"u": "https://preview.redd.it/poster.jpeg?width=356&s=p", "x": 356, "y": 200}]
        }});
        let n = comment("*Processing img abc123...*", meta.clone());
        assert_eq!(
            n["body"],
            "[![](https://preview.redd.it/poster.jpeg?width=356&s=p)](https://external-preview.redd.it/X.gif?width=356&format=mp4&s=t)"
        );
        // Direct mp4-format image markdown matching the entry keeps
        // its alt text and gains the poster + video link form.
        let n = comment(
            "look ![cat](https://external-preview.redd.it/X.gif?width=356&format=mp4&s=t) done",
            meta.clone(),
        );
        assert_eq!(
            n["body"],
            "look [![cat](https://preview.redd.it/poster.jpeg?width=356&s=p)](https://external-preview.redd.it/X.gif?width=356&format=mp4&s=t) done"
        );
        // Real GIF bytes (i.redd.it) animate inline, no video link.
        let meta_gif = json!({"gif1": {"id": "gif1", "e": "AnimatedImage",
            "s": {"x": 100, "y": 80, "gif": "https://i.redd.it/real.gif"}}});
        let n = comment("*Processing img gif1...*", meta_gif);
        assert_eq!(n["body"], "![](https://i.redd.it/real.gif)");
        // Still image upload resolves to its original URL.
        let meta_img = json!({"img1": {"id": "img1", "e": "Image",
            "s": {"x": 800, "y": 600, "u": "https://i.redd.it/photo.jpg"}}});
        let n = comment("*Processing img img1...*", meta_img);
        assert_eq!(n["body"], "![](https://i.redd.it/photo.jpg)");
        // Giphy picker token without usable metadata: direct Giphy URL.
        let n = comment("hi ![gif](giphy|abcXYZ|downsized) bye", json!({}));
        assert_eq!(
            n["body"],
            "hi ![](https://media.giphy.com/media/abcXYZ/giphy.gif) bye"
        );
        // Failed-status entries are skipped; their placeholders stay.
        let n = comment(
            "*Processing img missing1...*",
            json!({"missing1": {"status": "failed"}}),
        );
        assert_eq!(n["body"], "*Processing img missing1...*");
        // No metadata at all: ordinary bodies are untouched.
        let n = comment("plain text", json!({}));
        assert_eq!(n["body"], "plain text");
    }

    #[test]
    fn comment_flattening_depths() {
        let listing = json!({
            "kind": "Listing",
            "data": {"after": null, "children": [
                {"kind": "t1", "data": {
                    "id": "c1", "name": "t1_c1", "author": "a", "body": "top",
                    "created_utc": 1700000000.0, "ups": 3, "downs": 1, "link_id": "t3_p1",
                    "replies": {"kind": "Listing", "data": {"after": null, "children": [
                        {"kind": "t1", "data": {
                            "id": "c2", "name": "t1_c2", "author": "b", "body": "child",
                            "created_utc": 1700000001.0, "ups": 1, "downs": 0, "link_id": "t3_p1",
                            "replies": ""
                        }}
                    ]}}
                }}
            ]}
        });
        let parsed = parse_listing(&listing);
        let items = parsed["items"].as_array().unwrap();
        assert_eq!(items.len(), 2);
        assert_eq!(items[0]["depth"], 0);
        assert_eq!(items[1]["depth"], 1);
        assert_eq!(items[0]["score"], 2);
    }

    #[test]
    fn morechildren_things_parse_as_items() {
        let root = json!({
            "json": {"data": {"things": [
                {"kind": "t1", "data": {
                    "id": "c9", "name": "t1_c9", "author": "a", "body": "loaded",
                    "created_utc": 1700000002.0, "ups": 5, "downs": 0,
                    "link_id": "t3_p1", "replies": ""
                }}
            ]}}
        });
        let parsed = parse_morechildren(&root);
        let items = parsed["items"].as_array().unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0]["kind"], "comment");
        assert_eq!(items[0]["body"], "loaded");
        // Missing things array parses to an empty listing, not an error.
        let empty = parse_morechildren(&json!({}));
        assert_eq!(empty["items"].as_array().unwrap().len(), 0);
    }
}
