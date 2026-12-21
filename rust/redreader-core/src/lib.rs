//! RedReader Rust core: the Reddit client's pure logic (JSON parsing, URL
//! routing, markdown/HTML, filtering, time formatting, OAuth request
//! building), exposed to the Android (Kotlin) shell over JNI as a single
//! JSON-in/JSON-out dispatcher:
//! `RustCore.nativeCall(method, argsJson) -> resultJson`.
//!
//! On error the result JSON is `{"error": "..."}`.

// The normalised-object literals in models.rs use ~40-key json!({...})
// blocks, whose tt-muncher expansion exceeds the default recursion limit.
#![recursion_limit = "512"]

pub mod api;
pub mod crashlog;
pub mod filter;
pub mod markdown;
pub mod models;
pub mod oauth;
pub mod timefmt;
pub mod url_parser;
pub mod util;

pub const CORE_VERSION: &str = "1.63.1";

use serde_json::{json, Value};

fn arg_str(args: &Value, key: &str) -> Result<String, String> {
    args.get(key)
        .and_then(|v| v.as_str())
        .map(|s| s.to_string())
        .ok_or_else(|| format!("missing string arg: {key}"))
}

fn arg_value<'a>(args: &'a Value, key: &str) -> Result<&'a Value, String> {
    args.get(key)
        .ok_or_else(|| format!("missing arg: {key}"))
}

fn arg_f64_default(args: &Value, key: &str, default: f64) -> f64 {
    args.get(key).and_then(|v| v.as_f64()).unwrap_or(default)
}

fn arg_i64_default(args: &Value, key: &str, default: i64) -> i64 {
    args.get(key).and_then(|v| v.as_i64()).unwrap_or(default)
}

/// The single dispatch entry point. `method` is a dotted name such as
/// `reddit.parse_listing`; `args` is the JSON argument object.
pub fn dispatch(method: &str, args: &Value) -> Result<Value, String> {
    match method {
        "core.version" => Ok(json!({"version": CORE_VERSION})),
        "core.ping" => Ok(json!({"result": "pong"})),

        // --- Reddit JSON parsing ---
        "reddit.parse_listing" => {
            let text = arg_str(args, "json")?;
            let root: Value = serde_json::from_str(&text)
                .map_err(|e| format!("invalid listing JSON: {e}"))?;
            Ok(models::parse_listing(&root))
        }
        "reddit.merge_combined" => {
            let items = args
                .get("items")
                .and_then(|v| v.as_array())
                .cloned()
                .unwrap_or_default();
            let sort = args.get("sort").and_then(|v| v.as_str()).unwrap_or("");
            Ok(json!({"items": util::merge_combined_posts(&items, sort)}))
        }
        "util.combination_cursors" => {
            let after = args.get("after").and_then(|v| v.as_str()).unwrap_or("");
            let count = arg_i64_default(args, "count", 0).max(0) as usize;
            Ok(json!({"cursors": util::combination_cursors(after, count)}))
        }
        "util.encode_combination_cursors" => {
            let cursors: Vec<String> = args
                .get("cursors")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|x| x.as_str().map(|s| s.to_string()))
                        .collect()
                })
                .unwrap_or_default();
            Ok(json!({"text": util::encode_combination_cursors(&cursors)}))
        }
        "reddit.parse_comments" => {
            let text = arg_str(args, "json")?;
            let root: Value = serde_json::from_str(&text)
                .map_err(|e| format!("invalid comments JSON: {e}"))?;
            Ok(models::parse_comments(&root))
        }
        "reddit.parse_subreddit_about" => {
            let text = arg_str(args, "json")?;
            let root: Value = serde_json::from_str(&text)
                .map_err(|e| format!("invalid subreddit JSON: {e}"))?;
            Ok(models::parse_subreddit_about(&root))
        }
        "reddit.parse_subreddit_list" => {
            let text = arg_str(args, "json")?;
            let root: Value = serde_json::from_str(&text)
                .map_err(|e| format!("invalid subreddit list JSON: {e}"))?;
            Ok(models::parse_subreddit_list(&root))
        }
        "reddit.parse_multireddits" => {
            let text = arg_str(args, "json")?;
            let root: Value = serde_json::from_str(&text)
                .map_err(|e| format!("invalid multireddits JSON: {e}"))?;
            Ok(models::parse_multireddits(&root))
        }
        "reddit.parse_user_about" => {
            let text = arg_str(args, "json")?;
            let root: Value = serde_json::from_str(&text)
                .map_err(|e| format!("invalid user JSON: {e}"))?;
            Ok(models::parse_user_about(&root))
        }
        "reddit.parse_subreddit_rules" => {
            let text = arg_str(args, "json")?;
            let root: Value = serde_json::from_str(&text)
                .map_err(|e| format!("invalid rules JSON: {e}"))?;
            Ok(models::parse_subreddit_rules(&root))
        }
        "reddit.parse_morechildren" => {
            let text = arg_str(args, "json")?;
            let root: Value = serde_json::from_str(&text)
                .map_err(|e| format!("invalid morechildren JSON: {e}"))?;
            Ok(models::parse_morechildren(&root))
        }
        "reddit.gallery_items" => {
            // args.json is a single post's data object.
            let text = arg_str(args, "json")?;
            let post: Value = serde_json::from_str(&text)
                .map_err(|e| format!("invalid post JSON: {e}"))?;
            Ok(json!({"items": models::normalize_gallery_items(&post)}))
        }

        // --- URL routing / API paths ---
        "url.parse" => Ok(url_parser::parse_url(&arg_str(args, "url")?)),
        "url.listing_path" => Ok(json!({"path": url_parser::listing_path(args)})),
        "url.comments_path" => Ok(json!({"path": url_parser::comments_path(args)})),
        "url.info_path" => Ok(json!({"path": url_parser::info_path(&arg_str(args, "fullname")?)})),
        "url.gallery_path" => {
            Ok(json!({"path": url_parser::gallery_path(&arg_str(args, "galleryId")?)}))
        }
        "url.route" => Ok(url_parser::route_url(&arg_str(args, "url")?)),
        "url.listing_args" => Ok(json!({"args": url_parser::listing_args(args)})),

        // --- Markdown / HTML ---
        "markdown.to_html" => Ok(json!({"html": markdown::markdown_to_html(&arg_str(args, "text")?)})),
        "markdown.to_text" => Ok(json!({"text": markdown::markdown_to_text(&arg_str(args, "text")?)})),
        "html.to_text" => Ok(json!({"text": markdown::html_to_text(&arg_str(args, "html")?)})),
        "html.unescape" => Ok(json!({"text": util::html_unescape(&arg_str(args, "text")?)})),
        "html.escape" => Ok(json!({"text": util::html_escape(&arg_str(args, "text")?)})),
        "markdown.document_html" => Ok(json!({
            "html": markdown::document_html(
                &arg_str(args, "bodyHtml")?,
                args.get("dark").and_then(|v| v.as_bool()).unwrap_or(false)
            )
        })),
        "markdown.body_html" => {
            // Comment/self bodies travel as `body`: render markdown to HTML,
            // falling back to the pre-rendered *_html field (unescaped) when
            // the caller supplied one.
            let md = arg_str(args, "text")?;
            let server_html = args
                .get("html")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            if !server_html.is_empty() && args.get("preferServer").and_then(|v| v.as_bool()).unwrap_or(false) {
                Ok(json!({"html": util::html_unescape(&server_html)}))
            } else {
                Ok(json!({"html": markdown::markdown_to_html(&md)}))
            }
        }

        // --- Formatting ---
        "format.time_ago" => {
            let created = arg_f64_default(args, "createdUtc", 0.0);
            let now = arg_f64_default(args, "nowUtc", 0.0);
            Ok(json!({
                "short": timefmt::time_ago_short(created, now),
                "long": timefmt::time_ago_long(created, now),
            }))
        }
        "format.score" => {
            let value = args.get("value").and_then(|v| v.as_i64()).unwrap_or(0);
            Ok(json!({"text": timefmt::score_format(value)}))
        }
        "format.date" => Ok(json!({"text": timefmt::date_string(arg_f64_default(args, "ts", 0.0))})),
        "format.post_subtitle" => Ok(json!({
            "text": timefmt::post_subtitle(
                &arg_str(args, "author")?,
                &arg_str(args, "subreddit")?,
                &arg_str(args, "timeAgo")?,
                &args.get("domain").and_then(|v| v.as_str()).unwrap_or(""),
                args.get("isSelf").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("stickied").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("over18").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("spoiler").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("archived").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("saved").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("hidden").and_then(|v| v.as_bool()).unwrap_or(false),
                &args.get("distinguished").and_then(|v| v.as_str()).unwrap_or(""),
                &args.get("authorFlairText").and_then(|v| v.as_str()).unwrap_or(""),
                &args.get("linkFlairText").and_then(|v| v.as_str()).unwrap_or("")
            )
        })),
        "format.comment_header" => {
            let author = arg_str(args, "author")?;
            let post_author = args.get("postAuthor").and_then(|v| v.as_str()).unwrap_or("");
            let flair = args.get("authorFlairText").and_then(|v| v.as_str()).unwrap_or("");
            let score_text = arg_str(args, "scoreText")?;
            let time_ago = arg_str(args, "timeAgo")?;
            let edited = args.get("edited").and_then(|v| v.as_bool()).unwrap_or(false);
            let stickied = args.get("stickied").and_then(|v| v.as_bool()).unwrap_or(false);
            let distinguished = args.get("distinguished").and_then(|v| v.as_str()).unwrap_or("");
            let new_msg = args.get("newMsg").and_then(|v| v.as_bool()).unwrap_or(false);
            let collapsed = args.get("collapsed").and_then(|v| v.as_bool()).unwrap_or(false);
            let text = match args.get("headerItems").and_then(|v| v.as_array()) {
                Some(arr) => {
                    let items: Vec<String> = arr
                        .iter()
                        .filter_map(|x| x.as_str().map(|s| s.to_string()))
                        .collect();
                    timefmt::comment_header_items(
                        &author,
                        post_author,
                        flair,
                        &score_text,
                        &time_ago,
                        edited,
                        stickied,
                        distinguished,
                        new_msg,
                        collapsed,
                        args.get("subreddit").and_then(|v| v.as_str()).unwrap_or(""),
                        &items,
                    )
                }
                None => timefmt::comment_header(
                    &author,
                    post_author,
                    flair,
                    &score_text,
                    &time_ago,
                    edited,
                    stickied,
                    distinguished,
                    new_msg,
                    collapsed,
                ),
            };
            Ok(json!({ "text": text }))
        }

        // --- Filtering ---
        "filter.posts" => {
            let posts = arg_value(args, "posts")?;
            let settings = args.get("settings").cloned().unwrap_or(json!({}));
            Ok(filter::filter_posts(posts, &settings))
        }

        // --- OAuth (request building; HTTP happens in Kotlin) ---
        "oauth.authorize_url" => Ok(json!({"url": oauth::authorize_url(&arg_str(args, "clientId")?)})),
        "oauth.token_body_code" => Ok(json!({"body": oauth::token_body_code(&arg_str(args, "code")?)})),
        "oauth.token_body_refresh" => {
            Ok(json!({"body": oauth::token_body_refresh(&arg_str(args, "refreshToken")?)}))
        }
        "oauth.token_body_device" => {
            Ok(json!({"body": oauth::token_body_device(&arg_str(args, "deviceId")?)}))
        }
        "oauth.basic_auth" => Ok(json!({"header": oauth::basic_auth_header(&arg_str(args, "clientId")?)})),
        "oauth.redirect_uri" => Ok(json!({"uri": oauth::REDIRECT_URI})),
        "oauth.parse_token_response" => Ok(oauth::parse_token_response(
            &arg_str(args, "text")?,
            arg_i64_default(args, "nowSec", 0),
        )?),
        "oauth.token_usable" => Ok(json!({
            "usable": oauth::token_usable(
                args.get("hasToken").and_then(|v| v.as_bool()).unwrap_or(false),
                arg_i64_default(args, "nowSec", 0),
                arg_i64_default(args, "expiry", 0)
            )
        })),
        "oauth.me_username" => Ok(json!({"name": oauth::me_username(&arg_str(args, "text")?)})),
        "oauth.user_agent" => Ok(json!({
            "text": oauth::user_agent(&args.get("username").and_then(|v| v.as_str()).unwrap_or(""))
        })),

        // --- API request building (HTTP happens in Kotlin) ---
        "api.form_body" => {
            let fields: Vec<Vec<String>> = arg_value(args, "fields")?
                .as_array()
                .map(|arr| {
                    arr.iter()
                        .filter_map(|f| f.as_array())
                        .map(|pair| {
                            pair.iter()
                                .filter_map(|v| v.as_str().map(|s| s.to_string()))
                                .collect()
                        })
                        .collect()
                })
                .unwrap_or_default();
            Ok(json!({"body": api::encode_form(&fields)}))
        }
        "api.vote" => Ok(api::vote(
            &arg_str(args, "fullname")?,
            arg_i64_default(args, "dir", 0),
        )),
        "api.save" => Ok(api::save_undo(
            &arg_str(args, "fullname")?,
            args.get("undo").and_then(|v| v.as_bool()).unwrap_or(false),
        )),
        "api.hide" => Ok(api::hide(&arg_str(args, "fullname")?)),
        "api.report" => Ok(api::report(
            &arg_str(args, "fullname")?,
            args.get("reason").and_then(|v| v.as_str()).unwrap_or(""),
        )),
        "api.block_user" => Ok(api::block_user(
            &arg_str(args, "fullname")?,
            args.get("blocked").and_then(|v| v.as_bool()).unwrap_or(true),
        )),
        "api.subscribe" => Ok(api::subscribe(
            &arg_str(args, "sr")?,
            args.get("subscribe").and_then(|v| v.as_bool()).unwrap_or(false),
        )),
        "api.comment" => Ok(api::comment(&arg_str(args, "thingId")?, &arg_str(args, "text")?)),
        "api.edit" => Ok(api::edit(&arg_str(args, "thingId")?, &arg_str(args, "text")?)),
        "api.delete" => Ok(api::delete_thing(&arg_str(args, "fullname")?)),
        "api.submit" => Ok(api::submit(
            &arg_str(args, "subreddit")?,
            &arg_str(args, "kind")?,
            &arg_str(args, "title")?,
            &args.get("text").and_then(|v| v.as_str()).unwrap_or(""),
            &args.get("url").and_then(|v| v.as_str()).unwrap_or(""),
            args.get("nsfw").and_then(|v| v.as_bool()).unwrap_or(false),
            args.get("spoiler").and_then(|v| v.as_bool()).unwrap_or(false),
        )),
        "api.compose" => Ok(api::compose(
            &arg_str(args, "to")?,
            &arg_str(args, "subject")?,
            &arg_str(args, "text")?,
        )),
        "api.mark_read" => Ok(api::mark_read(&arg_str(args, "fullname")?)),
        "api.mark_all_read" => Ok(api::mark_all_read()),
        "api.morechildren" => {
            let children: Vec<String> = arg_value(args, "children")?
                .as_array()
                .map(|arr| {
                    arr.iter()
                        .filter_map(|v| v.as_str().map(|s| s.to_string()))
                        .collect()
                })
                .unwrap_or_default();
            Ok(api::morechildren(
                &arg_str(args, "linkFullname")?,
                &children,
                &args.get("sort").and_then(|v| v.as_str()).unwrap_or(""),
            ))
        }
        "api.subreddit_about_path" => Ok(json!({
            "path": api::subreddit_about_path(&arg_str(args, "subreddit")?)
        })),
        "api.subreddit_rules_path" => Ok(json!({
            "path": api::subreddit_rules_path(&arg_str(args, "subreddit")?)
        })),
        "api.user_about_path" => Ok(json!({
            "path": api::user_about_path(&arg_str(args, "username")?)
        })),
        "api.subscribed_path" => Ok(json!({
            "path": api::subscribed_subreddits_path()
        })),
        "api.multis_path" => Ok(json!({
            "path": api::multireddits_path(&arg_str(args, "username")?)
        })),
        "api.retry_decision" => Ok(json!({
            "action": api::retry_decision(
                arg_i64_default(args, "code", 0),
                arg_i64_default(args, "attempt", 0)
            )
        })),
        "api.check_json_errors" => Ok(json!({
            "error": api::check_json_errors(arg_value(args, "json")?)
        })),
        "api.submit_result_name" => Ok(json!({
            "name": api::submit_result_name(arg_value(args, "json")?)
        })),
        "api.filter_settings" => {
            let hidden: Vec<String> = args
                .get("hiddenIds")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|v| v.as_str().map(|s| s.to_string()))
                        .collect()
                })
                .unwrap_or_default();
            Ok(json!({
                "settings": api::filter_settings(
                    args.get("hideNsfw").and_then(|v| v.as_bool()).unwrap_or(false),
                    &args.get("postType").and_then(|v| v.as_str()).unwrap_or("all"),
                    &hidden
                )
            }))
        }

        // --- Utilities ---
        "util.urlencode" => Ok(json!({"text": util::url_encode(&arg_str(args, "text")?)})),
        "util.urldecode" => Ok(json!({"text": util::url_decode(&arg_str(args, "text")?)})),
        "util.split_fullname" => Ok(models::split_fullname_json(&arg_str(args, "fullname")?)),
        "util.base36" => Ok(json!({"value": util::decode_base36_id(&arg_str(args, "id")?)})),
        "util.is_reddit_id" => Ok(json!({"result": util::looks_like_reddit_id(&arg_str(args, "id")?)})),
        "util.b64_encode" => {
            // Args may carry raw text; encode its UTF-8 bytes.
            Ok(json!({"text": util::b64_encode(arg_str(args, "text")?.as_bytes())}))
        }
        "util.strip_query" => Ok(json!({"text": util::strip_query(&arg_str(args, "url")?)})),
        "util.normalize_subreddit_combo" => Ok(json!({
            "combo": util::normalize_subreddit_combo(&arg_str(args, "text")?).unwrap_or_default()
        })),
        "util.clamp_gallery_index" => Ok(json!({
            "value": util::clamp_gallery_index(
                arg_i64_default(args, "index", 0),
                arg_i64_default(args, "total", 0)
            )
        })),
        "util.gallery_indicator" => Ok(json!({
            "text": util::gallery_indicator(
                arg_i64_default(args, "index", 0),
                arg_i64_default(args, "total", 0)
            )
        })),
        "util.adjacent_main_comment" => {
            let depths: Vec<i64> = arg_value(args, "depths")?
                .as_array()
                .map(|arr| arr.iter().filter_map(|v| v.as_i64()).collect())
                .unwrap_or_default();
            Ok(json!({
                "index": util::adjacent_main_comment(
                    &depths,
                    arg_i64_default(args, "from", -1),
                    args.get("forward").and_then(|v| v.as_bool()).unwrap_or(true)
                )
            }))
        }
        "util.should_load_next_page" => Ok(json!({
            "result": util::should_load_next_page(
                arg_i64_default(args, "total", 0),
                arg_i64_default(args, "lastVisible", -1),
                arg_i64_default(args, "visibleCount", 0)
            )
        })),
        "util.resolve_font_scale" => Ok(json!({
            "value": util::resolve_font_scale(
                &args.get("raw").and_then(|v| v.as_str()).unwrap_or(""),
                &args.get("globalRaw").and_then(|v| v.as_str()).unwrap_or("")
            )
        })),
        "util.audio_url_for_video" => Ok(json!({
            "text": models::derive_audio_url(&arg_str(args, "url")?)
        })),

        // --- Media helpers ---
        "media.is_video_url" => Ok(json!({"result": util::is_video_file_url(&arg_str(args, "url")?)})),
        "media.is_gif_url" => Ok(json!({"result": util::is_gif_url(&arg_str(args, "url")?)})),
        "media.gif_image_url" => Ok(json!({"url": util::gif_image_url(&arg_str(args, "url")?)})),
        "media.is_webm_url" => Ok(json!({"result": util::is_webm_url(&arg_str(args, "url")?)})),
        "media.kind_for_url" => Ok(json!({"kind": util::media_kind_for_url(&arg_str(args, "url")?)})),
        "media.sniff_mime" => Ok(json!({
            "mime": util::sniff_image_mime_hex(&arg_str(args, "hex")?).unwrap_or("")
        })),
        "media.inline_image_size" => {
            let (w, h) = util::inline_image_size(
                arg_i64_default(args, "iw", 0),
                arg_i64_default(args, "ih", 0),
                arg_i64_default(args, "maxW", 0),
                arg_i64_default(args, "maxH", 0),
            );
            Ok(json!({"width": w, "height": h}))
        }

        // --- Self-update ---
        "update.parse_version" => Ok(util::parse_version_json(
            &arg_str(args, "text")?,
            arg_i64_default(args, "currentCode", 0),
        )?),

        // --- Preference value parsing (shell reads/writes the store) ---
        "prefs.split_sort" => {
            let (sort, time_filter) = util::split_sort(&arg_str(args, "value")?);
            Ok(json!({"sort": sort, "timeFilter": time_filter}))
        }
        "prefs.post_layout_columns" => Ok(json!({
            "columns": util::post_layout_columns(&arg_str(args, "value")?)
        })),
        "prefs.post_count" => Ok(json!({
            "count": util::post_count(&arg_str(args, "value")?)
        })),
        "prefs.theme_kind" => Ok(json!({
            "kind": util::theme_kind(
                &arg_str(args, "value")?,
                args.get("isNight").and_then(|v| v.as_bool()).unwrap_or(false)
            )
        })),
        "prefs.theme_is_dark" => Ok(json!({
            "dark": util::theme_is_dark(
                &arg_str(args, "value")?,
                args.get("isNight").and_then(|v| v.as_bool()).unwrap_or(false)
            )
        })),
        "prefs.parse_id_list" => Ok(json!({
            "ids": util::parse_id_list(
                &arg_str(args, "text")?,
                args.get("filterEmpty").and_then(|v| v.as_bool()).unwrap_or(true)
            )
        })),
        "prefs.serialize_id_list" => {
            let ids: Vec<String> = arg_value(args, "ids")?
                .as_array()
                .map(|arr| {
                    arr.iter()
                        .filter_map(|v| v.as_str().map(|s| s.to_string()))
                        .collect()
                })
                .unwrap_or_default();
            Ok(json!({"text": util::serialize_id_list(&ids)}))
        }
        "prefs.append_id_capped" => Ok(json!({
            "text": util::append_id_capped(
                &arg_str(args, "text")?,
                &arg_str(args, "id")?,
                arg_i64_default(args, "cap", 0).max(0) as usize
            )
        })),
        "prefs.parse_custom_subs" => Ok(json!({
            "entries": util::parse_custom_subs(&arg_str(args, "text")?)
        })),
        "prefs.serialize_custom_subs" => Ok(json!({
            "text": util::serialize_custom_subs(
                arg_value(args, "entries")?.as_array().cloned().unwrap_or_default().as_slice()
            )
        })),

        // --- Phase 3: caches, thumbnails, crash log, toolbar ---
        "util.sha256_hex" => Ok(json!({"text": util::sha256_hex(&arg_str(args, "text")?)})),
        "util.cache_fresh" => Ok(json!({
            "fresh": util::cache_fresh(
                arg_i64_default(args, "nowMs", 0),
                arg_i64_default(args, "lastModifiedMs", 0),
                arg_i64_default(args, "maxAgeMs", 0)
            )
        })),
        "media.sample_size" => Ok(json!({
            "value": util::sample_size(
                arg_i64_default(args, "width", 0),
                arg_i64_default(args, "height", 0),
                arg_i64_default(args, "maxDimension", 0)
            )
        })),
        "media.cache_extension" => Ok(json!({
            "text": util::cache_extension(&arg_str(args, "url")?)
        })),
        "media.best_thumb" => {
            let details: Vec<(String, i64, i64)> = args
                .get("details")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|d| {
                            Some((
                                d.get("url")?.as_str()?.to_string(),
                                d.get("width").and_then(|v| v.as_i64()).unwrap_or(0),
                                d.get("height").and_then(|v| v.as_i64()).unwrap_or(0),
                            ))
                        })
                        .collect()
                })
                .unwrap_or_default();
            let (url, w, h) = util::best_thumb(
                args.get("isGallery").and_then(|v| v.as_bool()).unwrap_or(false),
                &args.get("galleryUrl").and_then(|v| v.as_str()).unwrap_or(""),
                arg_i64_default(args, "galleryWidth", 0),
                arg_i64_default(args, "galleryHeight", 0),
                &details,
                &args.get("previewSource").and_then(|v| v.as_str()).unwrap_or(""),
                &args.get("thumbnail").and_then(|v| v.as_str()).unwrap_or(""),
                arg_i64_default(args, "targetWidth", 0),
            );
            Ok(json!({"url": url, "width": w, "height": h}))
        }
        "media.thumb_height" => Ok(json!({
            "height": util::thumb_height(
                arg_i64_default(args, "thumbWidth", 0),
                arg_i64_default(args, "srcWidth", 0),
                arg_i64_default(args, "srcHeight", 0)
            )
        })),
        // One-call post-row bundle for RecyclerView binds: thumbnail
        // choice + deterministic height + subtitle + score/comment
        // texts, replacing 4-6 separate JNI round-trips per row.
        "media.post_row" => {
            let details: Vec<(String, i64, i64)> = args
                .get("details")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|d| {
                            Some((
                                d.get("url")?.as_str()?.to_string(),
                                d.get("width").and_then(|v| v.as_i64()).unwrap_or(0),
                                d.get("height").and_then(|v| v.as_i64()).unwrap_or(0),
                            ))
                        })
                        .collect()
                })
                .unwrap_or_default();
            let (thumb_url, thumb_w, thumb_h) = util::best_thumb(
                args.get("isGallery").and_then(|v| v.as_bool()).unwrap_or(false),
                &args.get("galleryUrl").and_then(|v| v.as_str()).unwrap_or(""),
                arg_i64_default(args, "galleryWidth", 0),
                arg_i64_default(args, "galleryHeight", 0),
                &details,
                &args.get("previewSource").and_then(|v| v.as_str()).unwrap_or(""),
                &args.get("thumbnail").and_then(|v| v.as_str()).unwrap_or(""),
                arg_i64_default(args, "targetWidth", 0),
            );
            let created = arg_f64_default(args, "createdUtc", 0.0);
            let now = arg_f64_default(args, "nowUtc", created);
            let score = arg_i64_default(args, "score", 0);
            let num_comments = arg_i64_default(args, "numComments", 0);
            let score_text = timefmt::score_format(score);
            let comments_text = timefmt::score_format(num_comments);
            let subtitle_items: Option<Vec<String>> = args.get("subtitleItems").and_then(|v| {
                v.as_array().map(|arr| {
                    arr.iter()
                        .filter_map(|x| x.as_str().map(|s| s.to_string()))
                        .collect()
                })
            });
            let subtitle = match &subtitle_items {
                Some(items) => timefmt::post_subtitle_items(
                    args.get("author").and_then(|v| v.as_str()).unwrap_or(""),
                    args.get("subreddit").and_then(|v| v.as_str()).unwrap_or(""),
                    &timefmt::time_ago_short(created, now),
                    args.get("domain").and_then(|v| v.as_str()).unwrap_or(""),
                    args.get("isSelf").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("stickied").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("over18").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("spoiler").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("archived").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("saved").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("hidden").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("distinguished").and_then(|v| v.as_str()).unwrap_or(""),
                    args.get("authorFlairText").and_then(|v| v.as_str()).unwrap_or(""),
                    args.get("linkFlairText").and_then(|v| v.as_str()).unwrap_or(""),
                    &score_text,
                    &comments_text,
                    arg_f64_default(args, "upvoteRatio", 0.0),
                    arg_i64_default(args, "gilded", 0),
                    args.get("crosspostParent").and_then(|v| v.as_str()).unwrap_or(""),
                    items,
                ),
                None => timefmt::post_subtitle(
                    &args.get("author").and_then(|v| v.as_str()).unwrap_or(""),
                    &args.get("subreddit").and_then(|v| v.as_str()).unwrap_or(""),
                    &timefmt::time_ago_short(created, now),
                    &args.get("domain").and_then(|v| v.as_str()).unwrap_or(""),
                    args.get("isSelf").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("stickied").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("over18").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("spoiler").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("archived").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("saved").and_then(|v| v.as_bool()).unwrap_or(false),
                    args.get("hidden").and_then(|v| v.as_bool()).unwrap_or(false),
                    &args.get("distinguished").and_then(|v| v.as_str()).unwrap_or(""),
                    &args.get("authorFlairText").and_then(|v| v.as_str()).unwrap_or(""),
                    &args.get("linkFlairText").and_then(|v| v.as_str()).unwrap_or("")
                ),
            };
            Ok(json!({
                "thumbUrl": thumb_url,
                "thumbWidth": thumb_w,
                "thumbHeight": thumb_h,
                "height": util::thumb_height(arg_i64_default(args, "thumbWidthPx", 0), thumb_w, thumb_h),
                "subtitle": subtitle,
                "scoreText": score_text,
                "commentsText": comments_text,
            }))
        }
        "ui.toolbar_action" => {
            let (action, acc, hidden) = util::toolbar_action(
                arg_i64_default(args, "dy", 0),
                args.get("canScrollUp").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("hidden").and_then(|v| v.as_bool()).unwrap_or(false),
                arg_i64_default(args, "accumulator", 0),
                arg_i64_default(args, "threshold", 0),
            );
            Ok(json!({"action": action, "accumulator": acc, "hidden": hidden}))
        }
        "crashlog.timestamp" => Ok(json!({
            "text": crashlog::timestamp(
                arg_i64_default(args, "epochMs", 0),
                arg_i64_default(args, "offsetSec", 0)
            )
        })),
        "crashlog.rolling_name" => Ok(json!({
            "text": crashlog::rolling_name(
                arg_i64_default(args, "epochMs", 0),
                arg_i64_default(args, "offsetSec", 0)
            )
        })),
        "crashlog.crash_name" => Ok(json!({
            "text": crashlog::crash_name(
                arg_i64_default(args, "epochMs", 0),
                arg_i64_default(args, "offsetSec", 0)
            )
        })),
        "util.contrast_color" => Ok(json!({
            "color": util::contrast_color(arg_i64_default(args, "background", 0))
        })),
        "listing.chain_gate" => {
            let (load, chain_count) = util::chain_gate(
                args.get("loading").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("hasAfter").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("fromChain").and_then(|v| v.as_bool()).unwrap_or(false),
                arg_i64_default(args, "chainCount", 0),
                arg_i64_default(args, "total", 0),
                arg_i64_default(args, "lastVisible", -1),
                arg_i64_default(args, "visibleCount", 0),
            );
            Ok(json!({"load": load, "chainCount": chain_count}))
        }
        "cache.prune_plan" => {
            let entries: Vec<(String, i64)> = args
                .get("entries")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|e| {
                            Some((
                                e.get("name")?.as_str()?.to_string(),
                                e.get("modified").and_then(|v| v.as_i64()).unwrap_or(0),
                            ))
                        })
                        .collect()
                })
                .unwrap_or_default();
            let delete = util::prune_plan(
                &entries,
                arg_i64_default(args, "nowMs", 0),
                arg_i64_default(args, "maxAgeMs", 0),
            );
            Ok(json!({"delete": delete}))
        }
        "inbox.new_ids" => {
            let to_strings = |key: &str| -> Vec<String> {
                args.get(key)
                    .and_then(|v| v.as_array())
                    .map(|arr| {
                        arr.iter()
                            .filter_map(|x| x.as_str().map(|s| s.to_string()))
                            .collect()
                    })
                    .unwrap_or_default()
            };
            Ok(json!({
                "ids": util::inbox_new_ids(&to_strings("known"), &to_strings("fetched"))
            }))
        }
        "comments.visible_rows" => {
            use std::collections::HashSet;
            let rows: Vec<util::CommentRowIn> = args
                .get("rows")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .map(|r| util::CommentRowIn {
                            name: r.get("name").and_then(|v| v.as_str()).unwrap_or("").to_string(),
                            depth: r.get("depth").and_then(|v| v.as_i64()).unwrap_or(0),
                            author: r.get("author").and_then(|v| v.as_str()).unwrap_or("").to_string(),
                            collapsed: r.get("collapsed").and_then(|v| v.as_bool()).unwrap_or(false),
                            stickied: r.get("stickied").and_then(|v| v.as_bool()).unwrap_or(false),
                            score: r.get("score").and_then(|v| v.as_i64()).unwrap_or(0),
                            reaction_hit: r.get("reactionHit").and_then(|v| v.as_bool()).unwrap_or(false),
                            is_more: r.get("isMore").and_then(|v| v.as_bool()).unwrap_or(false),
                        })
                        .collect()
                })
                .unwrap_or_default();
            let to_set = |key: &str| -> HashSet<String> {
                args.get(key)
                    .and_then(|v| v.as_array())
                    .map(|arr| {
                        arr.iter()
                            .filter_map(|x| x.as_str().map(|s| s.to_string()))
                            .collect()
                    })
                    .unwrap_or_default()
            };
            let (visible, auto) = util::visible_comment_rows(
                &rows,
                &to_set("manual"),
                args.get("hideBlocked").and_then(|v| v.as_bool()).unwrap_or(false),
                &to_set("blocked"),
                args.get("collapseBots").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("stickyMode").and_then(|v| v.as_str()).unwrap_or("only_bots"),
                args.get("collapseReaction").and_then(|v| v.as_bool()).unwrap_or(false),
                args.get("hideFew").and_then(|v| v.as_bool()).unwrap_or(false),
                arg_i64_default(args, "minScore", -4),
            );
            Ok(json!({"visible": visible, "autoCollapsed": auto}))
        }
        "prefs.snapshot" => {
            // Fonts: global + the 7 category raws in fixed order.
            let fonts_in = args.get("fonts").cloned().unwrap_or(json!(null));
            let global_raw = fonts_in
                .get("global")
                .and_then(|v| v.as_str())
                .unwrap_or("");
            let mut fonts: Vec<f64> = vec![util::resolve_font_scale(global_raw, global_raw) as f64];
            if let Some(arr) = fonts_in.get("values").and_then(|v| v.as_array()) {
                for v in arr {
                    let raw = v.as_str().unwrap_or("");
                    fonts.push(util::resolve_font_scale(raw, global_raw) as f64);
                }
            }
            let mut values = serde_json::Map::new();
            if let Some(arr) = args.get("nums").and_then(|v| v.as_array()) {
                for e in arr {
                    let id = e.get("id").and_then(|v| v.as_str()).unwrap_or("");
                    if id.is_empty() {
                        continue;
                    }
                    let kind = e.get("kind").and_then(|v| v.as_str()).unwrap_or("");
                    let raw = e.get("raw").and_then(|v| v.as_str()).unwrap_or("");
                    let raw2 = e.get("raw2").and_then(|v| v.as_str()).unwrap_or("");
                    let fb_i = e.get("fallback").and_then(|v| v.as_i64()).unwrap_or(0);
                    let fb_f = e.get("fallback").and_then(|v| v.as_f64()).unwrap_or(0.0);
                    let value = match kind {
                        "int" => json!(util::snapshot_int(raw, fb_i)),
                        "hours_ms" => json!(util::snapshot_hours_ms(raw, fb_i)),
                        "float" => json!(util::snapshot_float(raw, fb_f)),
                        "ratio64" => json!(util::snapshot_ratio64(raw)),
                        "split" => json!(util::snapshot_split(raw)),
                        "max_height" => json!(util::snapshot_max_height(raw, raw2)),
                        _ => continue,
                    };
                    values.insert(id.to_string(), value);
                }
            }
            Ok(json!({"fonts": fonts, "values": values}))
        }
        "viewer.swipe_page" => Ok(json!({
            "page": util::swipe_page(
                arg_f64_default(args, "dx", 0.0),
                arg_f64_default(args, "dy", 0.0),
                arg_f64_default(args, "velocityX", 0.0)
            )
        })),
        "crashlog.report" => Ok(json!({
            "text": crashlog::report(
                &arg_str(args, "timestamp")?,
                &args.get("versionName").and_then(|v| v.as_str()).unwrap_or(""),
                arg_i64_default(args, "versionCode", 0),
                &args.get("device").and_then(|v| v.as_str()).unwrap_or(""),
                &args.get("androidVersion").and_then(|v| v.as_str()).unwrap_or(""),
                arg_i64_default(args, "sdkInt", 0),
                &args.get("threadName").and_then(|v| v.as_str()).unwrap_or(""),
                &args.get("stacktrace").and_then(|v| v.as_str()).unwrap_or(""),
            )
        })),


        _ => Err(format!("unknown method: {method}")),
    }
}

// --- JNI entry point ----------------------------------------------------------
//
// Kotlin: org.quantumbadger.redreader.RustCore.nativeCall(method, argsJson)

#[cfg(not(test))]
mod jni_entry {
    use jni::objects::{JObject, JString};
    use jni::sys::{jint, jlong, jstring};
    use jni::JNIEnv;
    use serde_json::Value;

    #[no_mangle]
    pub extern "system" fn Java_org_quantumbadger_redreader_RustCore_nativeCall(
        mut env: JNIEnv,
        _this: JObject,
        method: JString,
        args_json: JString,
    ) -> jstring {
        // with_env catch-unwinds panics; dispatch errors are reported to
        // Kotlin as {"error": "..."} JSON, JNI-level failures throw.
        env.with_env(|env| -> Result<jstring, jni::errors::Error> {
            let method_text: String = env.get_string(&method)?.into();
            let args_text: String = env.get_string(&args_json)?.into();
            let text = match serde_json::from_str::<Value>(&args_text) {
                Ok(args) if !args_text.trim().is_empty() => match crate::dispatch(&method_text, &args) {
                    Ok(value) => value.to_string(),
                    Err(message) => serde_json::json!({"error": message}).to_string(),
                },
                _ => {
                    let empty = serde_json::json!({});
                    match crate::dispatch(&method_text, &empty) {
                        Ok(value) => value.to_string(),
                        Err(message) => serde_json::json!({"error": message}).to_string(),
                    }
                }
            };
            Ok(env.new_string(text)?.into_raw())
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
    }

    // --- Typed JNI for hot scalar helpers (no JSON round-trip) -------------
    // Kotlin: RustCore.nativeSampleSize/nativeCacheFileName/nativeContrastColor

    #[no_mangle]
    pub extern "system" fn Java_org_quantumbadger_redreader_RustCore_nativeSampleSize(
        _env: JNIEnv,
        _this: JObject,
        width: jint,
        height: jint,
        max_dimension: jint,
    ) -> jint {
        crate::util::sample_size(width as i64, height as i64, max_dimension as i64) as jint
    }

    #[no_mangle]
    pub extern "system" fn Java_org_quantumbadger_redreader_RustCore_nativeCacheFileName(
        mut env: JNIEnv,
        _this: JObject,
        url: JString,
    ) -> jstring {
        env.with_env(|env| -> Result<jstring, jni::errors::Error> {
            let url_text: String = env.get_string(&url)?.into();
            let name = crate::util::cache_file_name(&url_text);
            Ok(env.new_string(name)?.into_raw())
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
    }

    #[no_mangle]
    pub extern "system" fn Java_org_quantumbadger_redreader_RustCore_nativeContrastColor(
        _env: JNIEnv,
        _this: JObject,
        background: jlong,
    ) -> jint {
        crate::util::contrast_color(background) as u32 as i32
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dispatch_core() {
        assert_eq!(dispatch("core.ping", &json!({})).unwrap()["result"], "pong");
        assert!(dispatch("nope.method", &json!({})).is_err());
    }

    #[test]
    fn dispatch_listing_roundtrip() {
        let listing = r#"{"kind":"Listing","data":{"after":"t3_last","children":[
            {"kind":"t3","data":{"id":"x1","name":"t3_x1","title":"Hello","author":"u",
            "subreddit":"android","num_comments":3,"score":42,"permalink":"/r/android/comments/x1",
            "created_utc":1700000000.0,"url":"https://example.com/page"}}
        ]}}"#;
        let out = dispatch(
            "reddit.parse_listing",
            &json!({"json": listing}),
        )
        .unwrap();
        assert_eq!(out["after"], "t3_last");
        assert_eq!(out["items"][0]["title"], "Hello");
        assert_eq!(out["items"][0]["findUrl"], "https://example.com/page");
    }

    #[test]
    fn dispatch_post_row_bundles_bind_fields() {
        let out = dispatch(
            "media.post_row",
            &json!({
                "isGallery": false,
                "details": [
                    {"url": "https://i.redd.it/108.jpg", "width": 108, "height": 81},
                    {"url": "https://i.redd.it/540.jpg", "width": 540, "height": 405},
                    {"url": "https://i.redd.it/1080.jpg", "width": 1080, "height": 810}
                ],
                "previewSource": "https://i.redd.it/full.jpg",
                "thumbnail": "https://i.redd.it/t.jpg",
                "targetWidth": 500,
                "thumbWidthPx": 500,
                "author": "alice", "subreddit": "android",
                "createdUtc": 1700000000.0, "nowUtc": 1700003600.0,
                "domain": "i.redd.it", "isSelf": false,
                "score": 16500, "numComments": 16500
            }),
        )
        .unwrap();
        // Smallest resolution >= target width; height = 500 * 405/540.
        assert_eq!(out["thumbUrl"], "https://i.redd.it/540.jpg");
        assert_eq!(out["thumbWidth"], 540);
        assert_eq!(out["height"], 375);
        assert_eq!(out["subtitle"], "u/alice • r/android • 1h • i.redd.it");
        assert_eq!(out["scoreText"], "16.5k");
        assert_eq!(out["commentsText"], "16.5k");
    }

    #[test]
    fn dispatch_url_parse() {
        let out = dispatch(
            "url.parse",
            &json!({"url": "https://www.reddit.com/r/android/comments/abc123/title/"}),
        )
        .unwrap();
        assert_eq!(out["type"], "post_comments");
        assert_eq!(out["postId"], "abc123");
    }
}
