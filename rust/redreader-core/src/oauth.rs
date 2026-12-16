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
}
