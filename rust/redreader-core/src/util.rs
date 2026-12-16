//! Small string/encoding helpers shared by the other modules.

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
}
