//! Reddit OAuth helpers, ported from `reddit/api/RedditOAuth.kt`.
//! The Kotlin shell performs the HTTP requests; the Rust core builds the
//! authorize URL and the form-encoded token request bodies.

use crate::util::{b64_encode, url_encode};

/// Must match the `redreader` scheme intent-filter in the manifest.
pub const REDIRECT_URI: &str = "redreader://rr_oauth_redir";

/// Same scope list as the original app.
pub const ALL_SCOPES: &str = "identity edit flair history modconfig modflair modlog \
modposts modwiki mysubreddits privatemessages read report save submit subscribe \
vote wikiedit wikiread account";

/// `https://www.reddit.com/api/v1/authorize.compact?...`
pub fn authorize_url(client_id: &str) -> String {
    format!(
        "https://www.reddit.com/api/v1/authorize.compact?response_type=code&duration=permanent&state=Texas&redirect_uri={}&client_id={}&scope={}",
        url_encode(REDIRECT_URI),
        url_encode(client_id),
        url_encode(ALL_SCOPES)
    )
}

/// Form body for the authorization-code exchange:
/// POST https://www.reddit.com/api/v1/access_token
/// with `Authorization: Basic base64(client_id:)`.
pub fn token_body_code(code: &str) -> String {
    format!(
        "grant_type=authorization_code&code={}&redirect_uri={}",
        url_encode(code),
        url_encode(REDIRECT_URI)
    )
}

/// Form body for refreshing an access token.
pub fn token_body_refresh(refresh_token: &str) -> String {
    format!(
        "grant_type=refresh_token&refresh_token={}",
        url_encode(refresh_token)
    )
}

/// Form body for the installed-client (anonymous browsing) device grant.
/// `device_id` should be a random UUID persisted by the caller.
pub fn token_body_device(device_id: &str) -> String {
    format!(
        "grant_type=https://oauth.reddit.com/grants/installed_client&device_id={}",
        url_encode(device_id)
    )
}

/// `Basic <base64(client_id:)>` header value (empty password, as Reddit
/// requires for installed apps).
pub fn basic_auth_header(client_id: &str) -> String {
    format!("Basic {}", b64_encode(format!("{}:", client_id).as_bytes()))
}

/// Parses a token endpoint response body: access token, optional refresh
/// token, and the absolute expiry epoch second (now + expires_in,
/// defaulting to 3600s when the field is absent).
pub fn parse_token_response(text: &str, now_sec: i64) -> Result<serde_json::Value, String> {
    let root: serde_json::Value =
        serde_json::from_str(text).map_err(|e| format!("invalid token JSON: {e}"))?;
    let get_str = |key: &str| {
        root.get(key)
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string()
    };
    let expires_in = root.get("expires_in").and_then(|v| v.as_i64()).unwrap_or(3600);
    Ok(serde_json::json!({
        "accessToken": get_str("access_token"),
        "refreshToken": get_str("refresh_token"),
        "expiry": now_sec + expires_in,
    }))
}

/// Whether a cached access token can be reused (present and not within
/// 60 seconds of expiry).
pub fn token_usable(has_token: bool, now_sec: i64, expiry: i64) -> bool {
    has_token && now_sec < expiry - 60
}

/// Username (`name`) from an `/api/v1/me` response body, "" when absent.
pub fn me_username(text: &str) -> String {
    serde_json::from_str::<serde_json::Value>(text)
        .ok()
        .and_then(|v| {
            v.get("name")
                .and_then(|n| n.as_str())
                .map(|s| s.to_string())
        })
        .unwrap_or_default()
}

/// User-Agent header value; empty username means anonymous browsing.
pub fn user_agent(username: &str) -> String {
    let user = if username.is_empty() { "anonymous" } else { username };
    format!("android:org.quantumbadger.redreader:1.63-rust1 (by /u/{})", user)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn authorize_url_shape() {
        let url = authorize_url("my-client-id");
        assert!(url.starts_with("https://www.reddit.com/api/v1/authorize.compact?"));
        assert!(url.contains("client_id=my-client-id"));
        assert!(url.contains("redirect_uri=redreader%3A%2F%2Frr_oauth_redir"));
        assert!(url.contains("response_type=code"));
        assert!(url.contains("duration=permanent"));
    }

    #[test]
    fn token_bodies() {
        assert!(token_body_code("abc/def").contains("code=abc%2Fdef"));
        assert!(token_body_refresh("r-token").contains("refresh_token=r-token"));
        assert!(token_body_device("dev-1").contains("device_id=dev-1"));
        assert_eq!(basic_auth_header("id"), "Basic aWQ6");
    }

    #[test]
    fn token_response_parsing() {
        let out = parse_token_response(
            r#"{"access_token":"tok","refresh_token":"ref","expires_in":7200}"#,
            1000,
        )
        .unwrap();
        assert_eq!(out["accessToken"], "tok");
        assert_eq!(out["refreshToken"], "ref");
        assert_eq!(out["expiry"], 8200);

        // Missing expires_in defaults to 3600; missing refresh stays empty.
        let out = parse_token_response(r#"{"access_token":"tok"}"#, 1000).unwrap();
        assert_eq!(out["expiry"], 4600);
        assert_eq!(out["refreshToken"], "");

        assert!(parse_token_response("not json", 0).is_err());
    }

    #[test]
    fn token_usable_window() {
        assert!(token_usable(true, 1000, 2000));
        assert!(token_usable(true, 1939, 2000));
        assert!(!token_usable(true, 1940, 2000));
        assert!(!token_usable(false, 1000, 2000));
        assert!(!token_usable(true, 1000, 0));
    }

    #[test]
    fn me_and_user_agent() {
        assert_eq!(me_username(r#"{"name":"spez"}"#), "spez");
        assert_eq!(me_username("{}"), "");
        assert_eq!(me_username("junk"), "");
        assert_eq!(
            user_agent("bob"),
            "android:org.quantumbadger.redreader:1.63-rust1 (by /u/bob)"
        );
        assert!(user_agent("").contains("/u/anonymous"));
    }
}
