//! Port of the original `RedditURLParser` and friends
//! (`reddit/url/*.java`): unwrap Reddit redirector hosts, classify Reddit
//! URLs, and build `oauth.reddit.com` API paths for listings/comments.
//!
//! Classification kinds returned to the Kotlin shell as `type`:
//! `subreddit_listing`, `user_post_listing`, `user_comment_listing`,
//! `user_post_listing`... see `parse` below. Non-Reddit URLs return
//! `external`; Reddit URLs we cannot route in-app return `unknown`.

use serde_json::{json, Value};

use crate::util::{looks_like_reddit_id, url_decode, url_encode};

struct ParsedUrl {
    scheme: String,
    host: String,
    path: String,
    query: String,
}

fn split_url(raw: &str) -> Option<ParsedUrl> {
    let (scheme, rest) = match raw.find("://") {
        Some(pos) => (raw[..pos].to_ascii_lowercase(), &raw[pos + 3..]),
        None => return None,
    };
    let (host, after_host) = match rest.find('/') {
        Some(pos) => (&rest[..pos], &rest[pos..]),
        None => (rest, ""),
    };
    let host = host.rsplit('@').next().unwrap_or(host);
    let host = host.split(':').next().unwrap_or(host).to_ascii_lowercase();
    let (path, query) = match after_host.find('?') {
        Some(pos) => (&after_host[..pos], &after_host[pos + 1..]),
        None => (after_host, ""),
    };
    let path = path.split('#').next().unwrap_or(path);
    Some(ParsedUrl {
        scheme,
        host,
        path: path.to_string(),
        query: query.to_string(),
    })
}

fn query_param(query: &str, name: &str) -> Option<String> {
    for pair in query.split('&') {
        let mut it = pair.splitn(2, '=');
        let key = it.next().unwrap_or("");
        if key == name {
            return Some(url_decode(it.next().unwrap_or("")));
        }
    }
    None
}

fn path_segments(path: &str) -> Vec<String> {
    path.split('/')
        .filter(|s| !s.is_empty())
        .map(|s| url_decode(s))
        .collect()
}

/// Port of `RedditURLParser.tryGetRedditUri`: unwrap redirector hosts and
/// accept reddit.com / *.reddit.com / redd.it hosts. Returns a normalised
/// `https://reddit.com/...` URL, or None for non-Reddit URLs.
pub fn unwrap_reddit_url(raw: &str) -> Option<String> {
    let parsed = split_url(raw)?;

    // reddit://reddit/... (Reddit app's own scheme)
    if parsed.scheme == "reddit" && parsed.host == "reddit" {
        return Some(format!("https://reddit.com{}", ensure_slash(&parsed.path)));
    }
    // reddit.app.link?$og_redirect=...
    if parsed.host == "reddit.app.link" {
        if let Some(redirect) = query_param(&parsed.query, "$og_redirect") {
            return Some(redirect);
        }
        return None;
    }
    // click.redditmail.com?url=... etc.
    if parsed.host == "click.redditmail.com" {
        for param in ["url", "u", "redirect", "redirect_url"] {
            if let Some(target) = query_param(&parsed.query, param) {
                if target.starts_with("https://") || target.starts_with("http://") {
                    return Some(target);
                }
            }
        }
        return None;
    }
    // redditmedia.com serves the same pages
    if parsed.host == "redditmedia.com" || parsed.host.ends_with(".redditmedia.com") {
        return Some(format!(
            "https://reddit.com{}{}",
            ensure_slash(&parsed.path),
            suffix_query(&parsed.query)
        ));
    }
    // Google AMP wrapper
    let amp_prefix = "/amp/s/amp.reddit.com";
    if (parsed.host == "google.com" || parsed.host.ends_with(".google.com"))
        && parsed.path.starts_with(amp_prefix)
    {
        return Some(format!(
            "https://reddit.com{}",
            &parsed.path[amp_prefix.len()..]
        ));
    }
    // *.reddit.com / reddit.com / redd.it
    let host_segments: Vec<&str> = parsed.host.split('.').collect();
    if host_segments.len() >= 2 {
        let n = host_segments.len();
        if host_segments[n - 1] == "com" && host_segments[n - 2] == "reddit" {
            return Some(format!(
                "https://reddit.com{}{}",
                ensure_slash(&parsed.path),
                suffix_query(&parsed.query)
            ));
        }
        if host_segments[n - 1] == "it" && host_segments[n - 2] == "redd" {
            return Some(format!(
                "https://reddit.com{}{}",
                ensure_slash(&parsed.path),
                suffix_query(&parsed.query)
            ));
        }
    }
    None
}

fn ensure_slash(path: &str) -> String {
    if path.is_empty() {
        String::new()
    } else if path.starts_with('/') {
        path.to_string()
    } else {
        format!("/{}", path)
    }
}

fn suffix_query(query: &str) -> String {
    if query.is_empty() {
        String::new()
    } else {
        format!("?{}", query)
    }
}

const POST_SORTS: [&str; 6] = [
    "hot", "new", "top", "rising", "controversial", "best",
];
const COMMENT_SORTS: [&str; 8] = [
    "confidence", "top", "new", "controversial", "old", "random", "qa", "live",
];

/// Classify a (possibly wrapped) URL. Always returns a JSON object with a
/// `type` field the Kotlin shell dispatches on.
pub fn parse_url(raw: &str) -> Value {
    // redd.it/<id> shortlinks lose their host during unwrapping, so handle
    // them before normalising.
    if let Some(orig) = split_url(raw) {
        let segs = path_segments(&orig.path);
        if segs.len() == 1 && looks_like_reddit_id(&segs[0]) {
            // v.redd.it/<slug> is a media ID, not a post ID: it must play
            // as video, not resolve as a (nonexistent) post.
            if orig.host == "v.redd.it" || orig.host == "www.v.redd.it" {
                return json!({
                    "type": "video_player", "postId": "", "videoId": segs[0]
                });
            }
            if orig.host == "redd.it" || orig.host.ends_with(".redd.it") {
                return json!({"type": "post_id", "postId": segs[0]});
            }
        }
    }
    let unwrapped = match unwrap_reddit_url(raw) {
        Some(u) => u,
        None => return json!({"type": "external", "url": raw}),
    };
    let parsed = match split_url(&unwrapped) {
        Some(p) => p,
        None => return json!({"type": "unknown", "url": unwrapped}),
    };
    let segments = path_segments(&parsed.path);
    let seg: Vec<String> = segments.iter().map(|s| s.to_ascii_lowercase()).collect();

    let result = classify(&seg, &parsed, &unwrapped);
    result.unwrap_or_else(|| json!({"type": "unknown", "url": unwrapped}))
}

fn classify(seg: &[String], parsed: &ParsedUrl, unwrapped: &str) -> Option<Value> {
    // Bare redd.it/<id> and /video/<id> shortlinks
    if seg.len() == 1 && looks_like_reddit_id(&seg[0]) {
        if parsed.host == "v.redd.it" || parsed.host == "www.v.redd.it" {
            return Some(json!({
                "type": "video_player", "postId": "", "videoId": seg[0]
            }));
        }
        if parsed.host == "redd.it" || parsed.host.ends_with(".redd.it") {
            return Some(json!({"type": "post_id", "postId": seg[0]}));
        }
    }
    if seg.is_empty() {
        return Some(json!({"type": "subreddit_listing", "subreddit": null, "feed": "frontpage"}));
    }
    // reddit.com/link/<postId>/video/<videoId>/player (comment-embedded video)
    if seg.len() == 5 && seg[0] == "link" && seg[2] == "video" && seg[4] == "player" {
        if looks_like_reddit_id(&seg[1]) && looks_like_reddit_id(&seg[3]) {
            return Some(json!({
                "type": "video_player",
                "postId": seg[1], "videoId": seg[3]
            }));
        }
        return None;
    }
    // /gallery/<id>
    if seg.len() == 2 && seg[0] == "gallery" && looks_like_reddit_id(&seg[1]) {
        return Some(json!({"type": "gallery", "galleryId": seg[1]}));
    }
    // /video/<id>
    if seg.len() == 2 && seg[0] == "video" && looks_like_reddit_id(&seg[1]) {
        return Some(json!({"type": "post_id", "postId": seg[1]}));
    }
    // /comments/<postId>[/<slug>[/<commentId>]]
    if seg.len() >= 2 && seg[0] == "comments" && looks_like_reddit_id(&seg[1]) {
        return Some(post_comments_json(None, &seg[1], seg.get(3), parsed));
    }
    // /search
    if seg.len() == 1 && seg[0] == "search" {
        let q = query_param(&parsed.query, "q").unwrap_or_default();
        let sort = query_param(&parsed.query, "sort")
            .filter(|s| POST_SORTS.contains(&s.as_str()) || s == "relevance");
        return Some(json!({
            "type": "search", "subreddit": null, "query": q,
            "sort": sort.unwrap_or_else(|| "relevance".to_string())
        }));
    }
    // /message/compose
    if seg.len() >= 2 && seg[0] == "message" && seg[1] == "compose" {
        return Some(json!({
            "type": "compose_message",
            "to": query_param(&parsed.query, "to"),
            "subject": query_param(&parsed.query, "subject"),
            "message": query_param(&parsed.query, "message")
        }));
    }
    // /r/...
    if seg[0] == "r" && seg.len() >= 2 {
        return classify_subreddit(seg, parsed, unwrapped);
    }
    // /user/<name>/... and /u/<name>/...
    if (seg[0] == "user" || seg[0] == "u") && seg.len() >= 2 {
        return classify_user(seg, parsed);
    }
    let _ = unwrapped;
    None
}

fn classify_subreddit(seg: &[String], parsed: &ParsedUrl, _unwrapped: &str) -> Option<Value> {
    let subreddit = seg[1].clone();
    // /r/<sub>
    if seg.len() == 2 {
        return Some(json!({
            "type": "subreddit_listing", "subreddit": subreddit, "feed": "subreddit",
            "sort": "top", "timeFilter": "day"
        }));
    }
    // /r/<sub>/<sort>
    if seg.len() == 3 {
        match seg[2].as_str() {
            "about" | "wiki" | "rules" | "mod" => {
                return Some(json!({"type": "subreddit_about", "subreddit": subreddit}));
            }
            sort if POST_SORTS.contains(&sort) => {
                let time_filter = query_param(&parsed.query, "t");
                return Some(json!({
                    "type": "subreddit_listing", "subreddit": subreddit, "feed": "subreddit",
                    "sort": sort, "timeFilter": time_filter
                }));
            }
            "search" => {
                let q = query_param(&parsed.query, "q").unwrap_or_default();
                let sort = query_param(&parsed.query, "sort")
                    .filter(|s| POST_SORTS.contains(&s.as_str()) || s == "relevance")
                    .unwrap_or_else(|| "relevance".to_string());
                return Some(json!({
                    "type": "search", "subreddit": subreddit, "query": q, "sort": sort
                }));
            }
            _ => {
                return Some(json!({
                    "type": "subreddit_listing", "subreddit": subreddit, "feed": "subreddit",
                    "sort": "top", "timeFilter": "day"
                }));
            }
        }
    }
    // /r/<sub>/comments/<postId>[/<slug>[/<commentId>]]
    if seg.len() >= 4 && seg[2] == "comments" && looks_like_reddit_id(&seg[3]) {
        return Some(post_comments_json(Some(&subreddit), &seg[3], seg.get(5), parsed));
    }
    // /r/<sub>/search/...
    if seg.len() >= 3 && seg[2] == "search" {
        let q = query_param(&parsed.query, "q").unwrap_or_default();
        let sort = query_param(&parsed.query, "sort")
            .filter(|s| POST_SORTS.contains(&s.as_str()) || s == "relevance")
            .unwrap_or_else(|| "relevance".to_string());
        return Some(json!({
            "type": "search", "subreddit": subreddit, "query": q, "sort": sort
        }));
    }
    // /r/<sub>/about/... and anything deeper -> about page / external fallback
    if seg.len() >= 3 && seg[2] == "about" {
        return Some(json!({"type": "subreddit_about", "subreddit": subreddit}));
    }
    None
}

fn classify_user(seg: &[String], parsed: &ParsedUrl) -> Option<Value> {
    let username = seg[1].clone();
    if seg.len() == 2 {
        return Some(json!({"type": "user_profile", "username": username}));
    }
    // /user/<name>/m/<multireddit>[/<sort>]
    if seg.len() >= 4 && seg[2] == "m" {
        let sort = seg
            .get(4)
            .filter(|s| POST_SORTS.contains(&s.as_str()))
            .cloned()
            .unwrap_or_else(|| "hot".to_string());
        return Some(json!({
            "type": "multireddit_listing", "username": username,
            "multiName": seg[3], "sort": sort
        }));
    }
    match seg[2].as_str() {
        "submitted" => Some(json!({
            "type": "user_post_listing", "username": username,
            "sort": user_sort(seg, parsed)
        })),
        "comments" => Some(json!({
            "type": "user_comment_listing", "username": username,
            "sort": user_sort(seg, parsed)
        })),
        "overview" => Some(json!({
            "type": "user_overview_listing", "username": username,
            "sort": user_sort(seg, parsed)
        })),
        "saved" | "hidden" | "upvoted" | "downvoted" | "gilded" => Some(json!({
            "type": "user_special_listing", "username": username,
            "tab": seg[2], "sort": user_sort(seg, parsed)
        })),
        _ => Some(json!({"type": "user_profile", "username": username})),
    }
}

fn user_sort(seg: &[String], parsed: &ParsedUrl) -> String {
    if seg.len() >= 4 && POST_SORTS.contains(&seg[3].as_str()) {
        return seg[3].clone();
    }
    if let Some(sort) = query_param(&parsed.query, "sort") {
        if POST_SORTS.contains(&sort.as_str()) {
            return sort;
        }
    }
    "new".to_string()
}

fn post_comments_json(
    subreddit: Option<&str>,
    post_id: &str,
    comment_id: Option<&String>,
    parsed: &ParsedUrl,
) -> Value {
    let sort = query_param(&parsed.query, "sort").filter(|s| COMMENT_SORTS.contains(&s.as_str()));
    let comment_id = comment_id.filter(|c| looks_like_reddit_id(c)).cloned();
    json!({
        "type": "post_comments",
        "subreddit": subreddit,
        "postId": post_id,
        "commentId": comment_id,
        "sort": sort
    })
}

// --- API path builders (oauth.reddit.com has the same paths as reddit.com) --

fn q_param(params: &mut Vec<String>, key: &str, value: &str) {
    if !value.is_empty() {
        params.push(format!("{}={}", key, url_encode(value)));
    }
}

/// Build the `.json` API path for a post listing.
/// args: kind ("frontpage"|"popular"|"all"|"subreddit"|"combination"|"multireddit"|
///        "user_posts"|"user_comments"|"user_overview"|"user_saved"|"user_hidden"|
///        "search_posts"|"search_subreddits"|"inbox"|"messages"|"saved"),
/// subreddit, username, multiName, query, sort, timeFilter, after, count, limit.
pub fn listing_path(args: &Value) -> String {
    let get = |k: &str| args.get(k).and_then(|v| v.as_str()).unwrap_or("");
    let kind = get("kind");
    let after = get("after");
    let count = args.get("count").and_then(|v| v.as_i64()).unwrap_or(0);
    let limit = args.get("limit").and_then(|v| v.as_i64()).unwrap_or(25);
    let sort = get("sort");
    let time_filter = get("timeFilter");

    let mut base = String::new();
    let mut params: Vec<String> = vec![format!("limit={}", limit), "raw_json=1".to_string()];
    if !after.is_empty() {
        params.push(format!("after={}", url_encode(after)));
        if count > 0 {
            params.push(format!("count={}", count));
        }
    }
    if !time_filter.is_empty() {
        params.push(format!("t={}", url_encode(time_filter)));
    }

    match kind {
        "frontpage" => base = format!("/{}.json", ok_sort(sort, "best")),
        "popular" => base = format!("/r/popular/{}.json", ok_sort(sort, "hot")),
        "all" => base = format!("/r/all/{}.json", ok_sort(sort, "hot")),
        "subreddit" => {
            base = format!(
                "/r/{}/{}.json",
                url_encode(get("subreddit")),
                ok_sort(sort, "hot")
            )
        }
        "combination" => {
            // Literal '+' in a path segment is Reddit's multi-subreddit
            // separator (percent-encoding it as %2B does not reliably
            // combine feeds).
            let subs = get("subreddit");
            base = format!("/r/{}/{}.json", subs, ok_sort(sort, "hot"));
        }
        "multireddit" => {
            base = format!(
                "/user/{}/m/{}/{}.json",
                url_encode(get("username")),
                url_encode(get("multiName")),
                ok_sort(sort, "hot")
            )
        }
        "user_posts" => {
            base = format!("/user/{}/submitted.json", url_encode(get("username")));
            q_param(&mut params, "sort", ok_sort(sort, "new"));
        }
        "user_comments" => {
            base = format!("/user/{}/comments.json", url_encode(get("username")));
            q_param(&mut params, "sort", ok_sort(sort, "new"));
        }
        "user_overview" => {
            base = format!("/user/{}/overview.json", url_encode(get("username")));
            q_param(&mut params, "sort", ok_sort(sort, "new"));
        }
        "user_saved" => base = format!("/user/{}/saved.json", url_encode(get("username"))),
        "user_hidden" => base = format!("/user/{}/hidden.json", url_encode(get("username"))),
        "user_upvoted" => base = format!("/user/{}/upvoted.json", url_encode(get("username"))),
        "user_downvoted" => {
            base = format!("/user/{}/downvoted.json", url_encode(get("username")))
        }
        "saved" => base = "/user/me/saved.json".to_string(),
        "inbox" => {
            base = "/message/inbox.json".to_string();
            params.push("mark=false".to_string());
        }
        "messages" => base = "/message/messages.json".to_string(),
        "unread" => base = "/message/unread.json".to_string(),
        "search_posts" => {
            let q = get("query");
            base = if get("subreddit").is_empty() {
                "/search.json".to_string()
            } else {
                format!("/r/{}/search.json", url_encode(get("subreddit")))
            };
            params.push(format!("q={}", url_encode(q)));
            let s = if sort.is_empty() { "relevance" } else { sort };
            params.push(format!("sort={}", url_encode(s)));
            if get("subreddit").is_empty() {
                params.push("restrict_sr=0".to_string());
            } else {
                params.push("restrict_sr=1".to_string());
            }
            if time_filter.is_empty() {
                params.push("t=all".to_string());
            }
        }
        "search_subreddits" => {
            base = "/subreddits/search.json".to_string();
            params.push(format!("q={}", url_encode(get("query"))));
            params.push("limit=25".to_string());
            return format!("{}?{}", base, params.join("&"));
        }
        _ => base = "/hot.json".to_string(),
    }
    format!("{}?{}", base, params.join("&"))
}

fn ok_sort<'a>(sort: &'a str, default: &'a str) -> &'a str {
    if POST_SORTS.contains(&sort) {
        sort
    } else {
        default
    }
}

/// Build the comments API path for a post.
/// args: subreddit (optional), postId, commentId (optional), sort, context, limit.
pub fn comments_path(args: &Value) -> String {
    let get = |k: &str| args.get(k).and_then(|v| v.as_str()).unwrap_or("");
    let subreddit = get("subreddit");
    let post_id = get("postId").trim_start_matches("t3_");
    let comment_id = get("commentId").trim_start_matches("t1_");
    let sort = get("sort");
    let context = args.get("context").and_then(|v| v.as_i64()).unwrap_or(0);
    let limit = args.get("limit").and_then(|v| v.as_i64()).unwrap_or(500);

    let mut base = if subreddit.is_empty() {
        format!("/comments/{}.json", url_encode(post_id))
    } else {
        format!(
            "/r/{}/comments/{}.json",
            url_encode(subreddit),
            url_encode(post_id)
        )
    };
    if !comment_id.is_empty() {
        // /comments/<post>/<slug>/<comment> — slug is ignored by the API.
        base = if subreddit.is_empty() {
            format!("/comments/{}/x/{}.json", url_encode(post_id), url_encode(comment_id))
        } else {
            format!(
                "/r/{}/comments/{}/x/{}.json",
                url_encode(subreddit),
                url_encode(post_id),
                url_encode(comment_id)
            )
        };
    }
    let mut params = vec![
        "raw_json=1".to_string(),
        format!("limit={}", limit.max(1)),
    ];
    if COMMENT_SORTS.contains(&sort) {
        params.push(format!("sort={}", url_encode(sort)));
    }
    if context > 0 {
        params.push(format!("context={}", context));
    }
    format!("{}?{}", base, params.join("&"))
}

/// Path for a single post by fullname id (for shortlink resolution).
pub fn info_path(fullname: &str) -> String {
    format!("/api/info.json?raw_json=1&id={}", url_encode(fullname))
}

/// Path for a gallery/album by id.
pub fn gallery_path(gallery_id: &str) -> String {
    format!("/gallery/{}.json?raw_json=1", url_encode(gallery_id))
}

/// Builds the listing-args object consumed by `listing_path` from typed
/// shell parameters (mode + sort/after/count/limit + mode-specific fields).
pub fn listing_args(args: &Value) -> Value {
    let get = |k: &str| args.get(k).and_then(|v| v.as_str()).unwrap_or("");
    let geti = |k: &str| args.get(k).and_then(|v| v.as_i64()).unwrap_or(0);
    let mut out = json!({
        "sort": get("sort"),
        "timeFilter": get("timeFilter"),
        "after": get("after"),
        "count": geti("count"),
        "limit": geti("limit"),
    });
    match get("mode") {
        "frontpage" | "popular" | "all" | "saved" => {
            out["kind"] = json!(get("mode"));
        }
        "subreddit" | "combination" => {
            out["kind"] = json!(get("mode"));
            out["subreddit"] = json!(get("subreddit"));
        }
        "multireddit" => {
            out["kind"] = json!("multireddit");
            out["username"] = json!(get("username"));
            out["multiName"] = json!(get("multiName"));
        }
        "search" => {
            out["kind"] = json!("search_posts");
            out["query"] = json!(get("query"));
            out["subreddit"] = json!(get("subreddit"));
        }
        "user_posts" | "user_comments" | "user_overview" | "user_saved"
        | "user_hidden" | "user_upvoted" | "user_downvoted" => {
            out["kind"] = json!(get("mode"));
            out["username"] = json!(get("username"));
        }
        _ => {
            out["kind"] = json!("subreddit");
            out["subreddit"] = json!(get("subreddit"));
        }
    }
    out
}

/// Full routing decision for a URL (the shell executes the returned
/// route; defaults for sort/tab/etc. are already applied here).
/// Routes: external | none | frontpage | subreddit | post_comments |
/// post | video | gallery | search | user | multireddit |
/// subreddit_about | compose.
pub fn route_url(raw: &str) -> Value {
    let p = parse_url(raw);
    let field = |key: &str| p.get(key).and_then(|v| v.as_str()).unwrap_or("");
    let s = |key: &str| field(key).to_string();
    let with_default = |key: &str, default: &str| {
        let v = field(key);
        if v.is_empty() {
            default.to_string()
        } else {
            v.to_string()
        }
    };
    let none = json!({"route": "none"});
    match field("type") {
        "subreddit_listing" => {
            let sub = s("subreddit");
            if sub.is_empty() {
                json!({"route": "frontpage"})
            } else {
                json!({
                    "route": "subreddit",
                    "subreddit": sub,
                    "sort": with_default("sort", "top"),
                    "timeFilter": s("timeFilter"),
                })
            }
        }
        "post_comments" => {
            let post = s("postId");
            if post.is_empty() {
                none
            } else {
                json!({
                    "route": "post_comments",
                    "subreddit": s("subreddit"),
                    "postId": post,
                    "commentId": s("commentId"),
                    "sort": s("sort"),
                })
            }
        }
        "post_id" => {
            let post = s("postId");
            if post.is_empty() {
                none
            } else {
                json!({"route": "post", "postId": post})
            }
        }
        "video_player" => {
            let post = s("postId");
            if post.is_empty() && s("videoId").is_empty() {
                none
            } else {
                let video_id = s("videoId");
                let dash_url = if video_id.is_empty() {
                    String::new()
                } else {
                    format!("https://v.redd.it/{}/DASHPlaylist.mpd", video_id)
                };
                json!({
                    "route": "video",
                    "postId": post,
                    "videoId": video_id,
                    "dashUrl": dash_url,
                })
            }
        }
        "gallery" => {
            let gallery = s("galleryId");
            if gallery.is_empty() {
                none
            } else {
                json!({"route": "gallery", "galleryId": gallery})
            }
        }
        "search" => json!({
            "route": "search",
            "query": s("query"),
            "subreddit": s("subreddit"),
            "sort": with_default("sort", "relevance"),
        }),
        "user_post_listing" | "user_comment_listing" | "user_overview_listing"
        | "user_profile" => {
            let username = s("username");
            if username.is_empty() {
                none
            } else {
                let kind = match field("type") {
                    "user_post_listing" => "user_posts",
                    "user_comment_listing" => "user_comments",
                    _ => "user_overview",
                };
                json!({
                    "route": "user",
                    "kind": kind,
                    "username": username,
                    "sort": with_default("sort", "new"),
                })
            }
        }
        "user_special_listing" => {
            let username = s("username");
            if username.is_empty() {
                none
            } else {
                let kind = match field("tab") {
                    "hidden" => "user_hidden",
                    "upvoted" => "user_upvoted",
                    "downvoted" => "user_downvoted",
                    _ => "user_saved",
                };
                json!({
                    "route": "user",
                    "kind": kind,
                    "username": username,
                    "sort": with_default("sort", "new"),
                })
            }
        }
        "multireddit_listing" => {
            let username = s("username");
            let multi = s("multiName");
            if username.is_empty() || multi.is_empty() {
                none
            } else {
                json!({
                    "route": "multireddit",
                    "username": username,
                    "multiName": multi,
                    "sort": with_default("sort", "hot"),
                })
            }
        }
        "subreddit_about" => {
            let sub = s("subreddit");
            if sub.is_empty() {
                none
            } else {
                json!({"route": "subreddit_about", "subreddit": sub})
            }
        }
        "compose_message" => json!({
            "route": "compose",
            "to": s("to"),
            "subject": s("subject"),
            "message": s("message"),
        }),
        _ => json!({"route": "external", "url": raw}),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unwrap_hosts() {
        assert!(unwrap_reddit_url("https://old.reddit.com/r/android/comments/abc123/x/")
            .unwrap()
            .starts_with("https://reddit.com/r/android"));
        assert_eq!(
            unwrap_reddit_url("https://v.redd.it/xyz").unwrap(),
            "https://reddit.com/xyz"
        );
        assert_eq!(unwrap_reddit_url("https://example.com/r/android"), None);
    }

    #[test]
    fn classify_basics() {
        let v = parse_url("https://www.reddit.com/r/android/new/");
        assert_eq!(v["type"], "subreddit_listing");
        assert_eq!(v["subreddit"], "android");
        assert_eq!(v["sort"], "new");

        let v = parse_url("https://www.reddit.com/r/android/comments/abc123/some_title/def456/");
        assert_eq!(v["type"], "post_comments");
        assert_eq!(v["postId"], "abc123");
        assert_eq!(v["commentId"], "def456");

        let v = parse_url("https://redd.it/abc123");
        assert_eq!(v["type"], "post_id");

        let v = parse_url("https://www.reddit.com/link/abc123/video/xyz789/player");
        assert_eq!(v["type"], "video_player");
        assert_eq!(v["postId"], "abc123");
        assert_eq!(v["videoId"], "xyz789");

        let v = parse_url("https://www.reddit.com/search/?q=hello+world");
        assert_eq!(v["type"], "search");
        assert_eq!(v["query"], "hello world");

        let v = parse_url("https://example.com/foo");
        assert_eq!(v["type"], "external");
    }

    #[test]
    fn listing_paths() {
        let p = listing_path(&json!({"kind":"subreddit","subreddit":"android","sort":"new","after":"t3_x","count":25}));
        assert!(p.starts_with("/r/android/new.json?"), "got {}", p);
        assert!(p.contains("after=t3_x"), "got {}", p);
        let p = listing_path(&json!({"kind":"frontpage"}));
        assert!(p.starts_with("/best.json"), "got {}", p);
        // The gilded sort was retired by Reddit (its endpoint answers
        // HTTP 400): a stale "gilded" value falls back to the kind's
        // default sort instead of being sent upstream.
        let p = listing_path(&json!({"kind":"subreddit","subreddit":"android","sort":"gilded"}));
        assert!(p.starts_with("/r/android/hot.json?"), "got {}", p);
    }

    #[test]
    fn listing_args_modes() {
        let base = json!({"sort":"new","timeFilter":"","after":"t3_x","count":25,"limit":50});
        let mut a = base.clone();
        a["mode"] = json!("frontpage");
        let out = listing_args(&a);
        assert_eq!(out["kind"], "frontpage");
        assert_eq!(out["sort"], "new");
        assert_eq!(out["after"], "t3_x");
        assert_eq!(out["limit"], 50);

        let mut a = base.clone();
        a["mode"] = json!("combination");
        a["subreddit"] = json!("pics+funny");
        let out = listing_args(&a);
        assert_eq!(out["kind"], "combination");
        assert_eq!(out["subreddit"], "pics+funny");

        let mut a = base.clone();
        a["mode"] = json!("search");
        a["query"] = json!("hello");
        a["subreddit"] = json!("android");
        let out = listing_args(&a);
        assert_eq!(out["kind"], "search_posts");
        assert_eq!(out["query"], "hello");
        assert_eq!(out["subreddit"], "android");

        let mut a = base.clone();
        a["mode"] = json!("user_saved");
        a["username"] = json!("spez");
        let out = listing_args(&a);
        assert_eq!(out["kind"], "user_saved");
        assert_eq!(out["username"], "spez");

        let mut a = base.clone();
        a["mode"] = json!("something_else");
        a["subreddit"] = json!("android");
        let out = listing_args(&a);
        assert_eq!(out["kind"], "subreddit");
        assert_eq!(out["subreddit"], "android");
    }

    #[test]
    fn route_decisions() {
        let r = route_url("https://www.reddit.com/r/android/");
        assert_eq!(r["route"], "subreddit");
        assert_eq!(r["subreddit"], "android");
        assert_eq!(r["sort"], "top");
        assert_eq!(r["timeFilter"], "day");

        let r = route_url("https://www.reddit.com/");
        assert_eq!(r["route"], "frontpage");

        let r = route_url("https://www.reddit.com/r/android/comments/abc123/title/def456/");
        assert_eq!(r["route"], "post_comments");
        assert_eq!(r["postId"], "abc123");
        assert_eq!(r["commentId"], "def456");

        let r = route_url("https://www.reddit.com/link/abc123/video/xyz789/player");
        assert_eq!(r["route"], "video");
        assert_eq!(r["postId"], "abc123");
        assert_eq!(r["dashUrl"], "https://v.redd.it/xyz789/DASHPlaylist.mpd");

        // Long (13-char) IDs as seen in current comment-embedded videos.
        let r = route_url(
            "https://reddit.com/link/19ugk9iblnldx/video/qrkt2yc33x8i1/player",
        );
        assert_eq!(r["route"], "video");
        assert_eq!(r["postId"], "19ugk9iblnldx");
        assert_eq!(r["videoId"], "qrkt2yc33x8i1");
        assert_eq!(
            r["dashUrl"],
            "https://v.redd.it/qrkt2yc33x8i1/DASHPlaylist.mpd"
        );

        // Bare v.redd.it slug is a media ID: video route, no post lookup.
        let r = route_url("https://v.redd.it/qrkt2yc33x8i1");
        assert_eq!(r["route"], "video");
        assert_eq!(r["postId"], "");
        assert_eq!(
            r["dashUrl"],
            "https://v.redd.it/qrkt2yc33x8i1/DASHPlaylist.mpd"
        );

        // Genuine redd.it shortlink still resolves to the post.
        let r = route_url("https://redd.it/abc123");
        assert_eq!(r["route"], "post");
        assert_eq!(r["postId"], "abc123");

        let r = route_url("https://www.reddit.com/search/?q=hello");
        assert_eq!(r["route"], "search");
        assert_eq!(r["sort"], "relevance");

        let r = route_url("https://www.reddit.com/user/spez/saved/");
        assert_eq!(r["route"], "user");
        assert_eq!(r["kind"], "user_saved");
        assert_eq!(r["sort"], "new");

        let r = route_url("https://www.reddit.com/user/spez/submitted/");
        assert_eq!(r["route"], "user");
        assert_eq!(r["kind"], "user_posts");

        let r = route_url("https://example.com/foo");
        assert_eq!(r["route"], "external");
        assert_eq!(r["url"], "https://example.com/foo");
    }
}
