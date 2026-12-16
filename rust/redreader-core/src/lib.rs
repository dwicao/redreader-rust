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

        // --- Markdown / HTML ---
        "markdown.to_html" => Ok(json!({"html": markdown::markdown_to_html(&arg_str(args, "text")?)})),
        "markdown.to_text" => Ok(json!({"text": markdown::markdown_to_text(&arg_str(args, "text")?)})),
        "html.to_text" => Ok(json!({"text": markdown::html_to_text(&arg_str(args, "html")?)})),
        "html.unescape" => Ok(json!({"text": util::html_unescape(&arg_str(args, "text")?)})),
        "html.escape" => Ok(json!({"text": util::html_escape(&arg_str(args, "text")?)})),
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

        _ => Err(format!("unknown method: {method}")),
    }
}

// --- JNI entry point ----------------------------------------------------------
//
// Kotlin: org.quantumbadger.redreader.RustCore.nativeCall(method, argsJson)

#[cfg(not(test))]
mod jni_entry {
    use jni::objects::{JObject, JString};
    use jni::sys::jstring;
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
