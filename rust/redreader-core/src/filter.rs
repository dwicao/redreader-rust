//! Post filtering, ported from the original `PostFilter`
//! (`listingcontrollers/PostFilter.java`) and `PrefsUtility` toggles.
//!
//! Input posts are the normalised post objects produced by `models`.
//! Settings shape:
//! `{blockedSubreddits:[], blockedDomains:[], keywords:[], hideNsfw,
//!   hideSpoiler, hideStickied, minScore, hideLinkPosts?, hideSelfPosts?}`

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
}
