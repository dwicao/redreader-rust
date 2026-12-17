//! Reddit API request building for mutations and misc endpoints: each
//! builder returns the request path and the form-encoded body; the Kotlin
//! shell performs the HTTP call. Mirrors the call sites that used to build
//! `postFields(...)` argument lists in `RedditApi.kt`.

use crate::util::url_encode;
use serde_json::{json, Value};

fn form_body(fields: &[(String, String)]) -> String {
    fields
        .iter()
        .map(|(k, v)| format!("{}={}", url_encode(k), url_encode(v)))
        .collect::<Vec<_>>()
        .join("&")
}

fn req(path: &str, fields: Vec<(String, String)>) -> Value {
    json!({"path": path, "body": form_body(&fields)})
}

fn pairs(list: &[(&str, &str)]) -> Vec<(String, String)> {
    list.iter().map(|(k, v)| (k.to_string(), v.to_string())).collect()
}

/// Encodes an ordered field list as a form body (generic `postFields`).
pub fn encode_form(fields: &[Vec<String>]) -> String {
    let owned: Vec<(String, String)> = fields
        .iter()
        .filter(|f| f.len() >= 2)
        .map(|f| (f[0].clone(), f[1].clone()))
        .collect();
    form_body(&owned)
}

pub fn vote(fullname: &str, dir: i64) -> Value {
    req("/api/vote.json", pairs(&[("id", fullname), ("dir", &dir.to_string())]))
}

pub fn save_undo(fullname: &str, undo: bool) -> Value {
    let path = if undo { "/api/unsave.json" } else { "/api/save.json" };
    req(path, pairs(&[("id", fullname)]))
}

pub fn hide(fullname: &str) -> Value {
    req("/api/hide.json", pairs(&[("id", fullname)]))
}

pub fn subscribe(sr_fullname: &str, subscribe: bool) -> Value {
    let action = if subscribe { "sub" } else { "unsub" };
    req("/api/subscribe.json", pairs(&[("action", action), ("sr", sr_fullname)]))
}

pub fn comment(thing_fullname: &str, text: &str) -> Value {
    req(
        "/api/comment.json",
        pairs(&[
            ("api_type", "json"),
            ("thing_id", thing_fullname),
            ("text", text),
            ("raw_json", "1"),
        ]),
    )
}

pub fn edit(thing_fullname: &str, text: &str) -> Value {
    req(
        "/api/edit.json",
        pairs(&[
            ("api_type", "json"),
            ("thing_id", thing_fullname),
            ("text", text),
            ("raw_json", "1"),
        ]),
    )
}

pub fn delete_thing(fullname: &str) -> Value {
    req("/api/del.json", pairs(&[("id", fullname)]))
}

#[allow(clippy::too_many_arguments)]
pub fn submit(
    subreddit: &str,
    kind: &str,
    title: &str,
    text: &str,
    url: &str,
    nsfw: bool,
    spoiler: bool,
) -> Value {
    let mut fields = pairs(&[
        ("api_type", "json"),
        ("sr", subreddit),
        ("kind", kind),
        ("title", title),
        ("resubmit", "false"),
        ("raw_json", "1"),
    ]);
    if kind == "self" {
        fields.push(("text".to_string(), text.to_string()));
    } else {
        fields.push(("url".to_string(), url.to_string()));
    }
    if nsfw {
        fields.push(("nsfw".to_string(), "true".to_string()));
    }
    if spoiler {
        fields.push(("spoiler".to_string(), "true".to_string()));
    }
    req("/api/submit.json", fields)
}

pub fn compose(to: &str, subject: &str, text: &str) -> Value {
    req(
        "/api/compose.json",
        pairs(&[
            ("api_type", "json"),
            ("to", to),
            ("subject", subject),
            ("text", text),
            ("raw_json", "1"),
        ]),
    )
}

pub fn report(fullname: &str, reason: &str) -> Value {
    req(
        "/api/report.json",
        pairs(&[
            ("api_type", "json"),
            ("thing_id", fullname),
            ("reason", reason),
            ("raw_json", "1"),
        ]),
    )
}

pub fn block_user(user_fullname: &str, blocked: bool) -> Value {
    let path = if blocked {
        "/api/block.json"
    } else {
        "/api/unblock.json"
    };
    req(path, pairs(&[("id", user_fullname)]))
}

pub fn subscribed_subreddits_path() -> String {
    "/subreddits/mine/subscriber.json?raw_json=1&limit=100".to_string()
}

pub fn multireddits_path(username: &str) -> String {
    format!("/user/{}/multis.json?raw_json=1", url_encode(username))
}

pub fn mark_read(fullname: &str) -> Value {
    req("/api/read_message.json", pairs(&[("id", fullname)]))
}

pub fn mark_all_read() -> Value {
    req("/api/read_all_messages.json", Vec::new())
}

pub fn morechildren(link_fullname: &str, children: &[String], sort: &str) -> Value {
    let sort = if sort.is_empty() { "confidence" } else { sort };
    req(
        "/api/morechildren.json",
        pairs(&[
            ("api_type", "json"),
            ("children", &children.join(",")),
            ("link_id", link_fullname),
            ("sort", sort),
            ("raw_json", "1"),
        ]),
    )
}

pub fn subreddit_about_path(subreddit: &str) -> String {
    format!("/r/{}/about.json?raw_json=1", url_encode(subreddit))
}

pub fn subreddit_rules_path(subreddit: &str) -> String {
    format!("/r/{}/about/rules.json?raw_json=1", url_encode(subreddit))
}

pub fn user_about_path(username: &str) -> String {
    format!("/user/{}/about.json?raw_json=1", url_encode(username))
}

/// Retry decision after an HTTP response code: "refresh" (retry with a
/// forced token refresh), "sleep" (wait, then retry), or "none".
/// At most two retries (attempt counts retries already made).
pub fn retry_decision(code: i64, attempt: i64) -> &'static str {
    if attempt >= 2 {
        return "none";
    }
    match code {
        401 => "refresh",
        429 => "sleep",
        _ => "none",
    }
}

/// First Reddit API error message from a parsed response object
/// (`{"json": {"errors": [[code, msg, field], ...]}}`), "" when none.
pub fn check_json_errors(root: &Value) -> String {
    let Some(errors) = root
        .get("json")
        .and_then(|j| j.get("errors"))
        .and_then(|e| e.as_array())
    else {
        return String::new();
    };
    let Some(first) = errors.first().and_then(|e| e.as_array()) else {
        return String::new();
    };
    let get = |i: usize| first.get(i).and_then(|v| v.as_str()).unwrap_or("");
    let msg = get(1);
    if !msg.is_empty() {
        msg.to_string()
    } else if !get(0).is_empty() {
        get(0).to_string()
    } else {
        "Reddit API error".to_string()
    }
}

/// Fullname (`data.name`) from a submit response, "" when absent.
pub fn submit_result_name(root: &Value) -> String {
    root.get("json")
        .and_then(|j| j.get("data"))
        .and_then(|d| d.get("name"))
        .and_then(|n| n.as_str())
        .unwrap_or("")
        .to_string()
}

/// Filter settings object for `filter.posts` (blocked lists are empty —
/// the shell only supplies the preference-driven values).
pub fn filter_settings(hide_nsfw: bool, post_type: &str, hidden_ids: &[String]) -> Value {
    json!({
        "blockedSubreddits": [],
        "blockedDomains": [],
        "keywords": [],
        "hideNsfw": hide_nsfw,
        "hideSpoiler": false,
        "hideStickied": false,
        "minScore": 0,
        "postType": post_type,
        "hiddenIds": hidden_ids,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn body(v: &Value) -> &str {
        v["body"].as_str().unwrap()
    }

    #[test]
    fn mutation_bodies() {
        let v = vote("t3_abc", -1);
        assert_eq!(v["path"], "/api/vote.json");
        assert_eq!(body(&v), "id=t3_abc&dir=-1");

        assert_eq!(save_undo("t3_x", false)["path"], "/api/save.json");
        assert_eq!(save_undo("t3_x", true)["path"], "/api/unsave.json");
        assert_eq!(body(&save_undo("t3_x", true)), "id=t3_x");

        assert_eq!(body(&hide("t1_y")), "id=t1_y");
        assert_eq!(
            body(&subscribe("t5_z", true)),
            "action=sub&sr=t5_z"
        );
        assert_eq!(
            body(&subscribe("t5_z", false)),
            "action=unsub&sr=t5_z"
        );
        assert_eq!(
            body(&comment("t3_a", "hi there")),
            "api_type=json&thing_id=t3_a&text=hi%20there&raw_json=1"
        );
        assert_eq!(
            body(&edit("t1_b", "x&y")),
            "api_type=json&thing_id=t1_b&text=x%26y&raw_json=1"
        );
        assert_eq!(body(&delete_thing("t1_c")), "id=t1_c");
        assert_eq!(body(&mark_read("t4_d")), "id=t4_d");
        assert_eq!(body(&mark_all_read()), "");
        assert_eq!(
            body(&compose("bob", "s", "b")),
            "api_type=json&to=bob&subject=s&text=b&raw_json=1"
        );
        assert_eq!(report("t3_a", "spam")[\"path"], "/api/report.json");
        assert_eq!(
            body(&report("t3_a", "spam")),
            "api_type=json&thing_id=t3_a&reason=spam&raw_json=1"
        );
        assert_eq!(block_user("t2_b", true)["path"], "/api/block.json");
        assert_eq!(block_user("t2_b", false)["path"], "/api/unblock.json");
        assert_eq!(body(&block_user("t2_b", true)), "id=t2_b");
        assert!(subscribed_subreddits_path().starts_with("/subreddits/mine/subscriber"));
        assert_eq!(multireddits_path("bob"), "/user/bob/multis.json?raw_json=1");
    }

    #[test]
    fn submit_bodies() {
        let self_post = submit("android", "self", "T", "body text", "", false, false);
        assert_eq!(self_post["path"], "/api/submit.json");
        let b = body(&self_post);
        assert!(b.contains("kind=self"), "{}", b);
        assert!(b.contains("text=body%20text"), "{}", b);
        assert!(!b.contains("url="), "{}", b);
        assert!(!b.contains("nsfw="), "{}", b);

        let link = submit("android", "link", "T", "", "https://x.co/a?b=1", true, true);
        let b = body(&link);
        assert!(b.contains("url=https%3A%2F%2Fx.co%2Fa%3Fb%3D1"), "{}", b);
        assert!(b.contains("nsfw=true"), "{}", b);
        assert!(b.contains("spoiler=true"), "{}", b);
        assert!(!b.contains("text="), "{}", b);
    }

    #[test]
    fn morechildren_and_paths() {
        let v = morechildren(
            "t3_link",
            &["c1".to_string(), "c2".to_string()],
            "",
        );
        assert_eq!(v["path"], "/api/morechildren.json");
        assert_eq!(
            body(&v),
            "api_type=json&children=c1%2Cc2&link_id=t3_link&sort=confidence&raw_json=1"
        );
        assert_eq!(
            subreddit_about_path("ask reddit"),
            "/r/ask%20reddit/about.json?raw_json=1"
        );
        assert_eq!(
            subreddit_rules_path("android"),
            "/r/android/about/rules.json?raw_json=1"
        );
        assert_eq!(
            user_about_path("spez"),
            "/user/spez/about.json?raw_json=1"
        );
    }

    #[test]
    fn retry_decisions() {
        assert_eq!(retry_decision(401, 0), "refresh");
        assert_eq!(retry_decision(429, 0), "sleep");
        assert_eq!(retry_decision(401, 1), "refresh");
        assert_eq!(retry_decision(429, 1), "sleep");
        assert_eq!(retry_decision(401, 2), "none");
        assert_eq!(retry_decision(200, 0), "none");
        assert_eq!(retry_decision(500, 0), "none");
    }

    #[test]
    fn error_and_submit_extraction() {
        let ok = json!({"json": {"errors": [], "data": {"name": "t3_new"}}});
        assert_eq!(check_json_errors(&ok), "");
        assert_eq!(submit_result_name(&ok), "t3_new");

        let err = json!({"json": {"errors": [["BAD", "something broke", "title"]]}});
        assert_eq!(check_json_errors(&err), "something broke");

        let code_only = json!({"json": {"errors": [["BAD", "", "title"]]}});
        assert_eq!(check_json_errors(&code_only), "BAD");

        assert_eq!(check_json_errors(&json!({})), "");
        assert_eq!(submit_result_name(&json!({})), "");
    }

    #[test]
    fn filter_settings_shape() {
        let s = filter_settings(true, "image", &["t3_a".to_string()]);
        assert_eq!(s["hideNsfw"], true);
        assert_eq!(s["postType"], "image");
        assert_eq!(s["hiddenIds"][0], "t3_a");
        assert_eq!(s["blockedSubreddits"].as_array().unwrap().len(), 0);
    }

    #[test]
    fn generic_form_encoding() {
        let fields = vec![
            vec!["a".to_string(), "1 2".to_string()],
            vec!["b".to_string(), "x&y".to_string()],
        ];
        assert_eq!(encode_form(&fields), "a=1%202&b=x%26y");
        assert_eq!(encode_form(&[]), "");
    }
}
