//! Post filtering, ported from the original `PostFilter`
//! (`listingcontrollers/PostFilter.java`) and `PrefsUtility` toggles.
//!
//! Input posts are the normalised post objects produced by `models`.
//! Settings shape:
//! `{blockedSubreddits:[], blockedDomains:[], keywords:[], hideNsfw,
//!   hideSpoiler, hideStickied, minScore, hideLinkPosts?, hideSelfPosts?,
//!   postType?: "all"|"text"|"image"|"multi"|"video"|"gif"|"link"}`

use serde_json::{json, Value};

fn str_set(v: &Value, key: &str) -> Vec<String> {
    v.get(key)
        .and_then(|x| x.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|x| x.as_str())
                .map(|s| s.to_ascii_lowercase())
                .filter(|s| !s.is_empty())
                .collect()
        })
        .unwrap_or_default()
}

fn get_str<'a>(p: &'a Value, k: &str) -> &'a str {
    p.get(k).and_then(|x| x.as_str()).unwrap_or("")
}

fn flag(v: &Value, key: &str) -> bool {
    v.get(key).and_then(|x| x.as_bool()).unwrap_or(false)
}

fn strip_query(url: &str) -> &str {
    url.split(|c| c == '?' || c == '#').next().unwrap_or(url)
}

fn ends_with_any(url: &str, suffixes: &[&str]) -> bool {
    let lower = strip_query(url).to_ascii_lowercase();
    suffixes.iter().any(|s| lower.ends_with(s))
}

/// Classify a normalised post into exactly one kind for the type filter.
/// Precedence: gallery ("multi") -> gif-origin video file is NOT video
/// (see below), video -> gif -> text -> image -> link.
pub fn classify_post(post: &Value) -> &'static str {
    let gallery_len = post
        .get("galleryItems")
        .and_then(|v| v.as_array())
        .map(|a| a.len())
        .unwrap_or(0);
    if gallery_len > 0 {
        return "multi";
    }
    let url = get_str(post, "url");
    let find_url = get_str(post, "findUrl");
    let is_gif = ends_with_any(url, &[".gif", ".gifv"])
        || ends_with_any(get_str(post, "urlOverridden"), &[".gif", ".gifv"])
        || ends_with_any(find_url, &[".gif", ".gifv"]);
    let is_video = flag(post, "isVideo")
        || !get_str(post, "mediaVideoUrl").is_empty()
        || (ends_with_any(find_url, &[".mp4", ".webm"]) && !is_gif);
    if is_video {
        return "video";
    }
    if is_gif {
        return "gif";
    }
    if flag(post, "isSelf") {
        return "text";
    }
    let post_hint = get_str(post, "postHint");
    if post_hint == "image"
        || ends_with_any(url, &[".jpg", ".jpeg", ".png", ".webp"])
        || ends_with_any(find_url, &[".jpg", ".jpeg", ".png", ".webp"])
    {
        return "image";
    }
    "link"
}

/// Returns `{posts: [...kept...], hiddenCount: n}`.
pub fn filter_posts(posts: &Value, settings: &Value) -> Value {
    let arr = match posts.as_array() {
        Some(a) => a.clone(),
        None => return json!({"posts": [], "hiddenCount": 0}),
    };
    let blocked_subs = str_set(settings, "blockedSubreddits");
    let blocked_domains = str_set(settings, "blockedDomains");
    let keywords = str_set(settings, "keywords");
    let hide_nsfw = flag(settings, "hideNsfw");
    let hide_spoiler = flag(settings, "hideSpoiler");
    let hide_stickied = flag(settings, "hideStickied");
    let hide_self = flag(settings, "hideSelfPosts");
    let hide_link = flag(settings, "hideLinkPosts");
    let post_type = settings
        .get("postType")
        .and_then(|x| x.as_str())
        .unwrap_or("all")
        .to_ascii_lowercase();
    let min_score = settings.get("minScore").and_then(|x| x.as_i64()).unwrap_or(0);
    // User-submitted hidden ids (hidden posts are filtered locally too).
    let hidden_ids = str_set(settings, "hiddenIds");

    let mut kept = Vec::new();
    let mut hidden = 0i64;
    for post in &arr {
        let subreddit = get_str(post, "subreddit").to_ascii_lowercase();
        let domain = get_str(post, "domain").to_ascii_lowercase();
        let title = get_str(post, "title").to_ascii_lowercase();
        let id = get_str(post, "id").to_ascii_lowercase();
        let name = get_str(post, "name").to_ascii_lowercase();

        let mut reject = false;
        if post_type != "all" && !post_type.is_empty() && classify_post(post) != post_type {
            reject = true;
        }
        if !hidden_ids.is_empty() && (hidden_ids.contains(&id) || hidden_ids.contains(&name)) {
            reject = true;
        }
        if blocked_subs.iter().any(|b| wildcard_match(b, &subreddit)) {
            reject = true;
        }
        if blocked_domains
            .iter()
            .any(|d| domain == *d || domain.ends_with(&format!(".{}", d)))
        {
            reject = true;
        }
        if keywords.iter().any(|k| title.contains(k.as_str())) {
            reject = true;
        }
        if hide_nsfw && post.get("over18").and_then(|x| x.as_bool()).unwrap_or(false) {
            reject = true;
        }
        if hide_spoiler && post.get("spoiler").and_then(|x| x.as_bool()).unwrap_or(false) {
            reject = true;
        }
        if hide_stickied && post.get("stickied").and_then(|x| x.as_bool()).unwrap_or(false) {
            reject = true;
        }
        if hide_self && post.get("isSelf").and_then(|x| x.as_bool()).unwrap_or(false) {
            reject = true;
        }
        if hide_link && !post.get("isSelf").and_then(|x| x.as_bool()).unwrap_or(false) {
            reject = true;
        }
        let score = post.get("score").and_then(|x| x.as_i64()).unwrap_or(0);
        if min_score > 0 && score < min_score {
            reject = true;
        }

        if reject {
            hidden += 1;
        } else {
            kept.push(post.clone());
        }
    }
    json!({"posts": kept, "hiddenCount": hidden})
}

/// Simple `*`-wildcard match (anchored), case-insensitive (inputs are
/// already lowercased).
fn wildcard_match(pattern: &str, text: &str) -> bool {
    if !pattern.contains('*') {
        return pattern == text;
    }
    // Iterative glob match with backtracking on '*'.
    let p: Vec<char> = pattern.chars().collect();
    let t: Vec<char> = text.chars().collect();
    let (mut pi, mut ti) = (0usize, 0usize);
    let (mut star_pi, mut star_ti) = (usize::MAX, 0usize);
    while ti < t.len() {
        if pi < p.len() && p[pi] == t[ti] {
            pi += 1;
            ti += 1;
        } else if pi < p.len() && p[pi] == '*' {
            star_pi = pi;
            star_ti = ti;
            pi += 1;
        } else if star_pi != usize::MAX {
            pi = star_pi + 1;
            star_ti += 1;
            ti = star_ti;
        } else {
            return false;
        }
    }
    while pi < p.len() && p[pi] == '*' {
        pi += 1;
    }
    pi == p.len()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn filters_apply() {
        let posts = json!([
            {"id":"a","name":"t3_a","subreddit":"Android","domain":"x.com","title":"hello","score":10,"over18":false,"spoiler":false,"stickied":false,"isSelf":false},
            {"id":"b","name":"t3_b","subreddit":"nsfwsub","domain":"y.com","title":"bye","score":10,"over18":true,"spoiler":false,"stickied":false,"isSelf":true},
            {"id":"c","name":"t3_c","subreddit":"spam","domain":"z.com","title":"WINNER keyword here","score":1,"over18":false,"spoiler":false,"stickied":false,"isSelf":false},
        ]);
        let settings = json!({
            "blockedSubreddits": ["spam"], "blockedDomains": [], "keywords": ["keyword"],
            "hideNsfw": true, "hideSpoiler": false, "hideStickied": false, "minScore": 0
        });
        let out = filter_posts(&posts, &settings);
        assert_eq!(out["posts"].as_array().unwrap().len(), 1);
        assert_eq!(out["hiddenCount"], 2);
    }

    #[test]
    fn wildcard_sub() {
        assert!(wildcard_match("*nsfw*", "rnsfwx"));
        assert!(wildcard_match("ask*", "askreddit"));
        assert!(!wildcard_match("ask*", "xaskreddit"));
        assert!(wildcard_match("*", "anything"));
    }

    fn typed_posts() -> Value {
        json!([
            {"id":"text","name":"t3_text","subreddit":"a","domain":"self.a","title":"t","score":5,"isSelf":true,"url":"https://www.reddit.com/r/a/comments/text","findUrl":"https://www.reddit.com/r/a/comments/text"},
            {"id":"img","name":"t3_img","subreddit":"a","domain":"i.redd.it","title":"t","score":5,"postHint":"image","url":"https://i.redd.it/x.jpg","findUrl":"https://i.redd.it/x.jpg"},
            {"id":"vid","name":"t3_vid","subreddit":"a","domain":"v.redd.it","title":"t","score":5,"isVideo":true,"mediaVideoUrl":"https://v.redd.it/y/DASH_720.mp4?source=fallback","url":"https://v.redd.it/y","findUrl":"https://v.redd.it/y/DASH_720.mp4?source=fallback"},
            {"id":"gif","name":"t3_gif","subreddit":"a","domain":"i.imgur.com","title":"t","score":5,"url":"https://i.imgur.com/z.gif","findUrl":"https://i.imgur.com/z.mp4"},
            {"id":"link","name":"t3_link","subreddit":"a","domain":"example.com","title":"t","score":5,"url":"https://example.com/article","findUrl":"https://example.com/article"},
            {"id":"gal","name":"t3_gal","subreddit":"a","domain":"reddit.com","title":"t","score":5,"galleryItems":[{"url":"https://i.redd.it/g1.jpg"}]},
        ])
    }

    #[test]
    fn classify_each_type() {
        let posts = typed_posts();
        let by_id = |id: &str| {
            posts.as_array().unwrap().iter()
                .find(|p| p["id"] == id).unwrap().clone()
        };
        assert_eq!(classify_post(&by_id("text")), "text");
        assert_eq!(classify_post(&by_id("img")), "image");
        // Video with query string must still classify as video.
        assert_eq!(classify_post(&by_id("vid")), "video");
        // GIF whose findUrl is an mp4 variant must classify as gif, not video.
        assert_eq!(classify_post(&by_id("gif")), "gif");
        assert_eq!(classify_post(&by_id("link")), "link");
        assert_eq!(classify_post(&by_id("gal")), "multi");
    }

    #[test]
    fn post_type_filter_keeps_only_matching() {
        let posts = typed_posts();
        for (kind, expected_id) in [
            ("text", "text"), ("video", "vid"), ("gif", "gif"), ("link", "link"),
        ] {
            let out = filter_posts(&posts, &json!({"postType": kind}));
            let kept = out["posts"].as_array().unwrap();
            assert_eq!(kept.len(), 1, "filter {kind}");
            assert_eq!(kept[0]["id"], expected_id, "filter {kind}");
            assert_eq!(out["hiddenCount"], 5, "filter {kind}");
        }
        // image matches only the direct image; galleries are "multi".
        let out = filter_posts(&posts, &json!({"postType": "image"}));
        assert_eq!(out["posts"].as_array().unwrap().len(), 1);
        assert_eq!(out["posts"][0]["id"], "img");
        let out = filter_posts(&posts, &json!({"postType": "multi"}));
        let kept = out["posts"].as_array().unwrap();
        assert_eq!(kept.len(), 1);
        assert_eq!(kept[0]["id"], "gal");
        assert_eq!(out["hiddenCount"], 5);
        // all keeps everything.
        let out = filter_posts(&posts, &json!({"postType": "all"}));
        assert_eq!(out["posts"].as_array().unwrap().len(), 6);
    }
}
