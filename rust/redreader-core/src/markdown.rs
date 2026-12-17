//! Reddit-flavoured markdown -> HTML / plain text, and HTML -> plain text.
//!
//! The original app renders self-text and comments through its own
//! `BodyElement` view tree (HtmlReader + MarkdownParser). The Rust port
//! renders to (sanitised) HTML for the shell's WebView, and to plain text
//! for list previews / accessibility strings.

use crate::util::{html_escape, html_unescape};

/// Wraps an HTML fragment in a full standalone document for the WebView
/// reader, with light/dark themed colors (port of the shell's former
/// `markdownHtmlDocument` template).
pub fn document_html(body_html: &str, dark: bool) -> String {
    let (fg, bg, link) = if dark {
        ("#eeeeee", "#111111", "#9cdcdc")
    } else {
        ("#111111", "#ffffff", "#1155cc")
    };
    format!(
        "<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>\n<style>\nbody {{ font-family: sans-serif; background:{bg}; color:{fg}; margin:16px; font-size:16px; line-height:1.45; }}\na {{ color:{link}; }}\nblockquote {{ border-left: 3px solid #888; margin-left: 4px; padding-left: 10px; color: {fg}; }}\ncode {{ font-family: monospace; background: rgba(128,128,128,0.25); padding: 1px 4px; }}\npre {{ font-family: monospace; background: rgba(128,128,128,0.18); padding: 8px; overflow-x: auto; }}\nimg {{ max-width: 100%; height: auto; }}\n</style></head><body>{body_html}</body></html>"
    )
}

/// Convert Reddit markdown to a sanitised HTML fragment.
pub fn markdown_to_html(md: &str) -> String {
    let mut html = String::new();
    let mut paragraph: Vec<String> = Vec::new();
    let mut in_code_block = false;
    let mut code_lines: Vec<String> = Vec::new();
    let mut in_list = false;

    let flush_paragraph = |html: &mut String, paragraph: &mut Vec<String>| {
        if !paragraph.is_empty() {
            html.push_str("<p>");
            html.push_str(&inline_to_html(&paragraph.join(" ")));
            html.push_str("</p>\n");
            paragraph.clear();
        }
    };

    for raw_line in md.lines() {
        let line = raw_line.trim_end();
        if in_code_block {
            if line.starts_with("```") {
                html.push_str("<pre>");
                html.push_str(&html_escape(&code_lines.join("\n")));
                html.push_str("</pre>\n");
                code_lines.clear();
                in_code_block = false;
            } else {
                code_lines.push(line.to_string());
            }
            continue;
        }
        if line.starts_with("```") {
            flush_paragraph(&mut html, &mut paragraph);
            in_code_block = true;
            continue;
        }
        if line.trim().is_empty() {
            flush_paragraph(&mut html, &mut paragraph);
            if in_list {
                html.push_str("</ul>\n");
                in_list = false;
            }
            continue;
        }
        // Headings (# .. ######)
        let heading = heading_level(line);
        if let Some(level) = heading {
            flush_paragraph(&mut html, &mut paragraph);
            let text = line.trim_start_matches('#').trim();
            html.push_str(&format!("<h{0}>{1}</h{0}>\n", level, inline_to_html(text)));
            continue;
        }
        // Blockquote
        if let Some(stripped) = line.strip_prefix('>') {
            flush_paragraph(&mut html, &mut paragraph);
            html.push_str("<blockquote>");
            html.push_str(&inline_to_html(stripped.trim()));
            html.push_str("</blockquote>\n");
            continue;
        }
        // Horizontal rule
        if line.trim() == "---" || line.trim() == "***" || line.trim() == "___" {
            flush_paragraph(&mut html, &mut paragraph);
            html.push_str("<hr/>\n");
            continue;
        }
        // List items (-, *, +, 1.)
        if let Some(item) = list_item_text(line) {
            flush_paragraph(&mut html, &mut paragraph);
            if !in_list {
                html.push_str("<ul>\n");
                in_list = true;
            }
            html.push_str("<li>");
            html.push_str(&inline_to_html(&item));
            html.push_str("</li>\n");
            continue;
        }
        if in_list {
            html.push_str("</ul>\n");
            in_list = false;
        }
        // Indented code block (4 spaces)
        if line.starts_with("    ") && paragraph.is_empty() {
            html.push_str("<pre>");
            html.push_str(&html_escape(line.trim()));
            html.push_str("</pre>\n");
            continue;
        }
        paragraph.push(line.trim().to_string());
    }
    flush_paragraph(&mut html, &mut paragraph);
    if in_code_block {
        html.push_str("<pre>");
        html.push_str(&html_escape(&code_lines.join("\n")));
        html.push_str("</pre>\n");
    }
    if in_list {
        html.push_str("</ul>\n");
    }
    html
}

fn heading_level(line: &str) -> Option<usize> {
    let hashes = line.chars().take_while(|&c| c == '#').count();
    if (1..=6).contains(&hashes) && line[hashes..].starts_with(' ') {
        Some(hashes)
    } else {
        None
    }
}

fn list_item_text(line: &str) -> Option<String> {
    let trimmed = line.trim_start();
    for marker in ["- ", "* ", "+ "] {
        if let Some(rest) = trimmed.strip_prefix(marker) {
            return Some(rest.trim().to_string());
        }
    }
    // Ordered list "1. text"
    let digits: usize = trimmed.chars().take_while(|c| c.is_ascii_digit()).count();
    if digits > 0 && trimmed[digits..].starts_with(". ") {
        return Some(trimmed[digits + 2..].trim().to_string());
    }
    None
}

/// Inline markdown -> HTML. Handles code spans, images, links, bold, italic,
/// strikethrough, autolinks and superscript; everything else is HTML-escaped.
fn inline_to_html(text: &str) -> String {
    inline_to_html_inner(text, true)
}

fn inline_to_html_inner(text: &str, allow_mentions: bool) -> String {
    let mut html = String::new();
    let chars: Vec<char> = text.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        // Code span `...`
        if c == '`' {
            if let Some(end) = find_char(&chars, i + 1, '`') {
                let code: String = chars[i + 1..end].iter().collect();
                html.push_str("<code>");
                html.push_str(&html_escape(&code));
                html.push_str("</code>");
                i = end + 1;
                continue;
            }
        }
        // Image ![alt](url)
        if c == '!' && i + 1 < chars.len() && chars[i + 1] == '[' {
            if let Some((label, url, next)) = parse_link_like(&chars, i + 1) {
                if is_safe_url(&url) {
                    html.push_str(&format!(
                        "<img src=\"{}\" alt=\"{}\"/>",
                        html_escape(&url),
                        html_escape(&label)
                    ));
                }
                i = next;
                continue;
            }
        }
        // Link [text](url)
        if c == '[' {
            if let Some((label, url, next)) = parse_link_like(&chars, i) {
                let href = resolve_url(&url);
                if is_direct_image_url(&href)
                    && (label.is_empty() || label.trim() == url.trim())
                {
                    // Unlabeled/self-labeled direct image link: render inline.
                    html.push_str(&img_link_html(&href));
                } else if is_safe_url(&url) || href.starts_with("https://") {
                    html.push_str(&format!(
                        "<a href=\"{}\">{}</a>",
                        html_escape(&href),
                        inline_to_html_inner(&label, false)
                    ));
                } else {
                    html.push_str(&inline_to_html_inner(&label, false));
                }
                i = next;
                continue;
            }
        }
        // Subreddit mention r/name or /r/name at a word boundary:
        // link to the in-app subreddit listing (not inside link labels,
        // code spans, or the middle of a URL/word).
        if allow_mentions && (c == 'r' || c == '/') {
            let prev_ok = i == 0
                || chars[i - 1].is_whitespace()
                || matches!(chars[i - 1], '(' | '[' | '{' | '"' | '\'');
            if prev_ok {
                let name_start = if c == '/' && chars.get(i + 1) == Some(&'r') && chars.get(i + 2) == Some(&'/') {
                    i + 3
                } else if c == 'r' && chars.get(i + 1) == Some(&'/') {
                    i + 2
                } else {
                    usize::MAX
                };
                if name_start != usize::MAX {
                    let mut j = name_start;
                    while j < chars.len() && (chars[j].is_ascii_alphanumeric() || chars[j] == '_') {
                        j += 1;
                    }
                    let name_len = j - name_start;
                    if (2..=21).contains(&name_len) {
                        let name: String = chars[name_start..j].iter().collect();
                        let label: String = chars[i..j].iter().collect();
                        html.push_str(&format!(
                            "<a href=\"https://www.reddit.com/r/{}\">{}</a>",
                            name,
                            html_escape(&label)
                        ));
                        i = j;
                        continue;
                    }
                }
            }
        }
        // Autolink <https://...>
        if c == '<' {
            let rest: String = chars[i + 1..].iter().collect();
            if let Some(end) = rest.find('>') {
                let url = &rest[..end];
                if is_safe_url(url) && (url.starts_with("http") || url.starts_with("mailto")) {
                    html.push_str(&format!(
                        "<a href=\"{}\">{}</a>",
                        html_escape(url),
                        html_escape(url)
                    ));
                    i += end + 2;
                    continue;
                }
            }
            html.push('&');
            html.push_str("lt;");
            i += 1;
            continue;
        }
        // Bold **text**
        if c == '*' && i + 1 < chars.len() && chars[i + 1] == '*' {
            let rest: String = chars[i + 2..].iter().collect();
            if let Some(end) = rest.find("**") {
                let inner = &rest[..end];
                if !inner.is_empty() {
                    html.push_str("<strong>");
                    html.push_str(&inline_to_html_inner(inner, allow_mentions));
                    html.push_str("</strong>");
                    i += 2 + end + 2;
                    continue;
                }
            }
        }
        // Italic *text* or _text_
        if c == '*' || c == '_' {
            if let Some(end) = find_char(&chars, i + 1, c) {
                if end > i + 1 {
                    let inner: String = chars[i + 1..end].iter().collect();
                    html.push_str("<em>");
                    html.push_str(&inline_to_html_inner(&inner, allow_mentions));
                    html.push_str("</em>");
                    i = end + 1;
                    continue;
                }
            }
        }
        // Strikethrough ~~text~~
        if c == '~' && i + 1 < chars.len() && chars[i + 1] == '~' {
            let rest: String = chars[i + 2..].iter().collect();
            if let Some(end) = rest.find("~~") {
                let inner = &rest[..end];
                html.push_str("<s>");
                html.push_str(&inline_to_html_inner(inner, allow_mentions));
                html.push_str("</s>");
                i += 2 + end + 2;
                continue;
            }
        }
        // Superscript ^text or ^(multi word)
        if c == '^' && i + 1 < chars.len() {
            if chars[i + 1] == '(' {
                if let Some(end) = find_char(&chars, i + 2, ')') {
                    let inner: String = chars[i + 2..end].iter().collect();
                    html.push_str("<sup>");
                    html.push_str(&inline_to_html_inner(&inner, allow_mentions));
                    html.push_str("</sup>");
                    i = end + 1;
                    continue;
                }
            } else {
                let mut j = i + 1;
                while j < chars.len() && !chars[j].is_whitespace() {
                    j += 1;
                }
                let inner: String = chars[i + 1..j].iter().collect();
                if !inner.is_empty() {
                    html.push_str("<sup>");
                    html.push_str(&inline_to_html_inner(&inner, allow_mentions));
                    html.push_str("</sup>");
                    i = j;
                    continue;
                }
            }
        }
        // Bare URL autolink
        let rest_str: String = chars[i..].iter().take(8).collect();
        if (rest_str.starts_with("http://") || rest_str.starts_with("https://"))
            && (i == 0 || chars[i - 1].is_whitespace())
        {
            let mut j = i;
            while j < chars.len() && !chars[j].is_whitespace() && chars[j] != '<' {
                j += 1;
            }
            let url: String = chars[i..j].iter().collect();
            let url = url.trim_end_matches(|c| matches!(c, '.' | ',' | ';' | ':' | '!' | '?'));
            if is_direct_image_url(url) {
                html.push_str(&img_link_html(url));
            } else {
                html.push_str(&format!(
                    "<a href=\"{}\">{}</a>",
                    html_escape(url),
                    html_escape(url)
                ));
            }
            i += url.chars().count();
            continue;
        }
        // Plain character (escaped).
        match c {
            '&' => html.push_str("&amp;"),
            '>' => html.push_str("&gt;"),
            '"' => html.push_str("&quot;"),
            _ => html.push(c),
        }
        i += 1;
    }
    html
}

/// Direct-image URL (Reddit preview hosts, or an image path/extension).
fn is_direct_image_url(url: &str) -> bool {
    let clean = url
        .split(|c| c == '?' || c == '#')
        .next()
        .unwrap_or(url)
        .to_ascii_lowercase();
    if clean.contains("://preview.redd.it/")
        || clean.contains("://i.redd.it/")
        || clean.contains("://external-preview.redd.it/")
    {
        return true;
    }
    [".jpg", ".jpeg", ".png", ".webp", ".gif"]
        .iter()
        .any(|ext| clean.ends_with(ext))
}

fn img_link_html(url: &str) -> String {
    format!(
        "<a href=\"{}\"><img src=\"{}\" alt=\"\"/></a>",
        html_escape(url),
        html_escape(url)
    )
}

fn find_char(chars: &[char], from: usize, needle: char) -> Option<usize> {
    (from..chars.len()).find(|&idx| chars[idx] == needle)
}

/// Parse `[label](url)` starting at the `[` (`start`). Returns
/// (label, url, index just past the closing `)`).
/// The label end is found by bracket-depth matching, so nested images
/// inside links (`[![alt](img)](href)`, Reddit's embed form) parse as
/// one link whose label recursively renders the image.
fn parse_link_like(chars: &[char], start: usize) -> Option<(String, String, usize)> {
    let mut depth = 1i32;
    let mut label_end = start + 1;
    while label_end < chars.len() {
        match chars[label_end] {
            '[' => depth += 1,
            ']' => {
                depth -= 1;
                if depth == 0 {
                    break;
                }
            }
            _ => {}
        }
        label_end += 1;
    }
    if depth != 0 {
        return None;
    }
    if label_end + 1 >= chars.len() || chars[label_end + 1] != '(' {
        return None;
    }
    let url_end = find_char(chars, label_end + 2, ')')?;
    let label: String = chars[start + 1..label_end].iter().collect();
    let url: String = chars[label_end + 2..url_end].iter().collect();
    Some((label, url.trim().to_string(), url_end + 1))
}

fn is_safe_url(url: &str) -> bool {
    let lower = url.to_ascii_lowercase();
    lower.starts_with("http://")
        || lower.starts_with("https://")
        || lower.starts_with("mailto:")
        || url.starts_with('/')
        || url.starts_with('#')
}

/// Resolve Reddit-relative links (`/r/...`) against reddit.com.
fn resolve_url(url: &str) -> String {
    if url.starts_with('/') {
        format!("https://www.reddit.com{}", url)
    } else {
        url.to_string()
    }
}

/// Convert Reddit markdown to plain text (markup stripped; links keep
/// only their label, images emit nothing — matching the previous
/// markdown->HTML->text pipeline exactly, without building the HTML).
/// Called at parse time for every post's selftext preview, so avoiding
/// the intermediate HTML string matters on large listings.
pub fn markdown_to_text(md: &str) -> String {
    let mut segments: Vec<String> = Vec::new();
    let mut paragraph: Vec<String> = Vec::new();
    let mut in_code_block = false;
    let mut code_lines: Vec<String> = Vec::new();
    let mut in_list = false;

    macro_rules! flush_paragraph {
        () => {
            if !paragraph.is_empty() {
                segments.push(inline_to_text(&paragraph.join(" ")));
                paragraph.clear();
            }
        };
    }

    for raw_line in md.lines() {
        let line = raw_line.trim_end();
        if in_code_block {
            if line.starts_with("```") {
                segments.push(code_lines.join("\n"));
                code_lines.clear();
                in_code_block = false;
            } else {
                code_lines.push(line.to_string());
            }
            continue;
        }
        if line.starts_with("```") {
            flush_paragraph!();
            in_code_block = true;
            continue;
        }
        if line.trim().is_empty() {
            flush_paragraph!();
            in_list = false;
            continue;
        }
        if let Some(_level) = heading_level(line) {
            flush_paragraph!();
            let text = line.trim_start_matches('#').trim();
            segments.push(inline_to_text(text));
            continue;
        }
        if let Some(stripped) = line.strip_prefix('>') {
            flush_paragraph!();
            segments.push(inline_to_text(stripped.trim()));
            continue;
        }
        if line.trim() == "---" || line.trim() == "***" || line.trim() == "___" {
            flush_paragraph!();
            in_list = false;
            continue;
        }
        if let Some(item) = list_item_text(line) {
            flush_paragraph!();
            in_list = true;
            segments.push(format!("• {}", inline_to_text(&item)));
            continue;
        }
        if in_list {
            in_list = false;
        }
        if line.starts_with("    ") && paragraph.is_empty() {
            segments.push(line.trim().to_string());
            continue;
        }
        paragraph.push(line.trim().to_string());
    }
    flush_paragraph!();
    if in_code_block {
        segments.push(code_lines.join("\n"));
    }
    collapse_plain_text(&segments.join("\n"))
}

/// Whitespace collapsing shared with the plain-text rendering: runs of
/// spaces/tabs become one space, blank-line runs cap at two newlines,
/// result trimmed. (No entity unescaping: direct text keeps source
/// characters literal, mirroring the old escape/unescape round-trip.)
fn collapse_plain_text(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut pending_space = false;
    for c in raw.chars() {
        if c == '\n' {
            if !out.is_empty() && !out.ends_with('\n') {
                out.push('\n');
            }
            pending_space = true;
        } else if c.is_whitespace() {
            if pending_space {
                continue;
            }
            if !out.is_empty() && !out.ends_with('\n') && !out.ends_with(' ') {
                out.push(' ');
            }
        } else {
            pending_space = false;
            out.push(c);
        }
    }
    let mut result = String::with_capacity(out.len());
    let mut newline_run = 0;
    for c in out.chars() {
        if c == '\n' {
            newline_run += 1;
            if newline_run <= 2 {
                result.push(c);
            }
        } else {
            newline_run = 0;
            result.push(c);
        }
    }
    result.trim().to_string()
}

/// Inline markdown -> plain text. Mirrors `inline_to_html` branch for
/// branch: code spans keep their content, images (and direct-image
/// links) emit nothing, links keep their label text, emphasis markers
/// vanish keeping the inner text.
fn inline_to_text(text: &str) -> String {
    let mut out = String::new();
    let chars: Vec<char> = text.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if c == '`' {
            if let Some(end) = find_char(&chars, i + 1, '`') {
                out.extend(&chars[i + 1..end]);
                i = end + 1;
                continue;
            }
        }
        // Image ![alt](url): no text.
        if c == '!' && i + 1 < chars.len() && chars[i + 1] == '[' {
            if let Some((_label, _url, next)) = parse_link_like(&chars, i + 1) {
                i = next;
                continue;
            }
        }
        // Link [text](url): label only (nothing for direct-image links).
        if c == '[' {
            if let Some((label, url, next)) = parse_link_like(&chars, i) {
                let href = resolve_url(&url);
                let image_link = is_direct_image_url(&href)
                    && (label.is_empty() || label.trim() == url.trim());
                if !image_link {
                    out.push_str(&inline_to_text(&label));
                }
                i = next;
                continue;
            }
        }
        // Autolink <https://...>: the URL itself.
        if c == '<' {
            let rest: String = chars[i + 1..].iter().collect();
            if let Some(end) = rest.find('>') {
                let url = &rest[..end];
                if is_safe_url(url) && (url.starts_with("http") || url.starts_with("mailto")) {
                    out.push_str(url);
                    i += end + 2;
                    continue;
                }
            }
            out.push('<');
            i += 1;
            continue;
        }
        // Bold **text**
        if c == '*' && i + 1 < chars.len() && chars[i + 1] == '*' {
            let rest: String = chars[i + 2..].iter().collect();
            if let Some(end) = rest.find("**") {
                let inner = &rest[..end];
                if !inner.is_empty() {
                    out.push_str(&inline_to_text(inner));
                    i += 2 + end + 2;
                    continue;
                }
            }
        }
        // Italic *text* or _text_
        if c == '*' || c == '_' {
            if let Some(end) = find_char(&chars, i + 1, c) {
                if end > i + 1 {
                    let inner: String = chars[i + 1..end].iter().collect();
                    out.push_str(&inline_to_text(&inner));
                    i = end + 1;
                    continue;
                }
            }
        }
        // Strikethrough ~~text~~
        if c == '~' && i + 1 < chars.len() && chars[i + 1] == '~' {
            let rest: String = chars[i + 2..].iter().collect();
            if let Some(end) = rest.find("~~") {
                let inner = &rest[..end];
                out.push_str(&inline_to_text(inner));
                i += 2 + end + 2;
                continue;
            }
        }
        // Superscript ^text / ^(multi word)
        if c == '^' && i + 1 < chars.len() {
            if chars[i + 1] == '(' {
                if let Some(end) = find_char(&chars, i + 2, ')') {
                    let inner: String = chars[i + 2..end].iter().collect();
                    out.push_str(&inline_to_text(&inner));
                    i = end + 1;
                    continue;
                }
            } else {
                let mut j = i + 1;
                while j < chars.len() && !chars[j].is_whitespace() {
                    j += 1;
                }
                let inner: String = chars[i + 1..j].iter().collect();
                if !inner.is_empty() {
                    out.push_str(&inline_to_text(&inner));
                    i = j;
                    continue;
                }
            }
        }
        // Bare URL: itself, unless it is a direct image (emits nothing).
        let rest_str: String = chars[i..].iter().take(8).collect();
        if (rest_str.starts_with("http://") || rest_str.starts_with("https://"))
            && (i == 0 || chars[i - 1].is_whitespace())
        {
            let mut j = i;
            while j < chars.len() && !chars[j].is_whitespace() && chars[j] != '<' {
                j += 1;
            }
            let url: String = chars[i..j].iter().collect();
            let url = url.trim_end_matches(|c| matches!(c, '.' | ',' | ';' | ':' | '!' | '?'));
            if !is_direct_image_url(url) {
                out.push_str(url);
            }
            i += url.chars().count();
            continue;
        }
        out.push(c);
        i += 1;
    }
    out
}

/// Convert an HTML fragment to plain text. Block elements become newlines;
/// links become `text (url)` when the href differs from the text.
pub fn html_to_text(html: &str) -> String {
    let mut out = String::new();
    let mut chars = html.chars().peekable();
    let mut pending_space = false;
    while let Some(c) = chars.next() {
        if c == '<' {
            // Consume the tag.
            let mut tag = String::new();
            let mut closed = false;
            for tc in chars.by_ref() {
                if tc == '>' {
                    closed = true;
                    break;
                }
                tag.push(tc);
            }
            if !closed {
                break;
            }
            let tag_lower = tag.trim().to_ascii_lowercase();
            let tag_name = tag_lower
                .split(|ch: char| ch.is_whitespace() || ch == '/')
                .next()
                .unwrap_or("");
            let is_close = tag_lower.starts_with('/');
            match tag_name {
                "br" => {
                    out.push('\n');
                    pending_space = false;
                }
                "p" | "div" | "li" | "blockquote" | "pre" | "tr"
                    if is_close || tag_name != "li" =>
                {
                    if !out.is_empty() && !out.ends_with('\n') {
                        out.push('\n');
                    }
                    pending_space = false;
                }
                "li" if !is_close => {
                    if !out.is_empty() && !out.ends_with('\n') {
                        out.push('\n');
                    }
                    out.push_str("• ");
                    pending_space = false;
                }
                "a" if is_close && !out.is_empty() => {
                    // Append the href captured earlier is not kept; the link
                    // text already emitted suffices for plain-text contexts.
                }
                _ => {}
            }
            continue;
        }
        if c.is_whitespace() {
            if pending_space {
                continue;
            }
            // Collapse runs of whitespace (except newlines from <br>/<p>).
            if c == '\n' {
                if !out.ends_with('\n') {
                    out.push('\n');
                }
                pending_space = true;
            } else if !out.is_empty() && !out.ends_with('\n') && !out.ends_with(' ') {
                out.push(' ');
            }
            continue;
        }
        pending_space = false;
        out.push(c);
    }
    let text = html_unescape(out.trim());
    // Collapse 3+ newlines to a blank line.
    let mut result = String::with_capacity(text.len());
    let mut newline_run = 0;
    for c in text.chars() {
        if c == '\n' {
            newline_run += 1;
            if newline_run <= 2 {
                result.push(c);
            }
        } else {
            newline_run = 0;
            result.push(c);
        }
    }
    result.trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn md_basic_html() {
        let html = markdown_to_html("Hello **world** and *all*.");
        assert!(html.contains("<strong>world</strong>"), "got: {}", html);
        assert!(html.contains("<em>all</em>"), "got: {}", html);
    }

    #[test]
    fn md_link() {
        let html = markdown_to_html("See [docs](https://example.com/a) now.");
        assert!(html.contains("href=\"https://example.com/a\""), "got: {}", html);
        assert!(html.contains(">docs</a>"), "got: {}", html);
    }

    #[test]
    fn md_script_escaped() {
        let html = markdown_to_html("<script>alert(1)</script>");
        assert!(!html.contains("<script>"), "got: {}", html);
    }

    #[test]
    fn md_heading_and_list() {
        let html = markdown_to_html("# Title\n\n- one\n- two");
        assert!(html.contains("<h1>Title</h1>"), "got: {}", html);
        assert!(html.contains("<li>one</li>"), "got: {}", html);
    }

    #[test]
    fn html_to_text_basic() {
        assert_eq!(
            html_to_text("<p>Hello<br/>world</p><p>Again</p>"),
            "Hello\nworld\nAgain"
        );
    }

    #[test]
    fn md_to_text_strips() {
        assert_eq!(markdown_to_text("**bold** plain"), "bold plain");
    }

    #[test]
    fn md_to_text_direct_blocks_and_inline() {
        // Expectations locked to the previous markdown->HTML->text
        // pipeline semantics (perf phase 3: direct conversion).
        assert_eq!(markdown_to_text("# Title\n\nBody **x**"), "Title\nBody x");
        assert_eq!(markdown_to_text("- one\n- two"), "• one\n• two");
        assert_eq!(markdown_to_text("1. first\n2. second"), "• first\n• second");
        assert_eq!(
            markdown_to_text("see [docs](https://example.com/a) now"),
            "see docs now"
        );
        assert_eq!(
            markdown_to_text("pic ![alt](https://i.redd.it/x.jpg) end"),
            "pic end"
        );
        assert_eq!(markdown_to_text("use `code` here"), "use code here");
        assert_eq!(markdown_to_text("a\n\nb"), "a\nb");
        assert_eq!(markdown_to_text("> quoted text"), "quoted text");
        assert_eq!(markdown_to_text("```\nlet x = 1;\n```"), "let x = 1;");
        assert_eq!(
            markdown_to_text("look https://preview.redd.it/x.jpg?w=1 done"),
            "look done"
        );
        assert_eq!(
            markdown_to_text("visit https://example.com/page."),
            "visit https://example.com/page."
        );
        assert_eq!(markdown_to_text("a ^sup b"), "a sup b");
        assert_eq!(markdown_to_text("~~gone~~ kept"), "gone kept");
        assert_eq!(markdown_to_text(""), "");
        // Nested image-in-link (Reddit embed form) emits no text.
        assert_eq!(
            markdown_to_text("[![alt](https://preview.redd.it/x.jpg)](https://i.redd.it/y.jpg)"),
            ""
        );
        // Source entities stay literal (old escape/unescape round-trip).
        assert_eq!(markdown_to_text("fish &amp; chips"), "fish &amp; chips");
    }

    #[test]
    fn md_nested_image_link() {
        // Reddit's embedded-image form: preview inside a link to the full image.
        let html = markdown_to_html(
            "[![alt](https://preview.redd.it/x.jpg?width=1080)](https://i.redd.it/y.jpg)",
        );
        assert!(
            html.contains("<a href=\"https://i.redd.it/y.jpg\">"),
            "got: {}",
            html
        );
        assert!(
            html.contains("<img src=\"https://preview.redd.it/x.jpg?width=1080\""),
            "got: {}",
            html
        );
    }

    #[test]
    fn md_bare_external_preview_gif_inline() {
        // Regression: external-preview.redd.it GIFs in comments did not
        // render inline (host not recognised as a direct image host).
        let html = markdown_to_html(
            "wow https://external-preview.redd.it/D9gIbD36xyz.gif?auto=webp&s=428594a1 done",
        );
        assert!(
            html.contains("<img src=\"https://external-preview.redd.it/D9gIbD36xyz.gif"),
            "got: {}",
            html
        );
    }

    #[test]
    fn md_bare_preview_image_url_inline() {
        let html = markdown_to_html(
            "look https://preview.redd.it/ei661dh0oz7i1.jpeg?width=736&format=pjpg&auto=webp&s=abc123 done",
        );
        assert!(
            html.contains("<img src=\"https://preview.redd.it/ei661dh0oz7i1.jpeg?width=736"),
            "got: {}",
            html
        );
        assert!(
            html.contains("<a href=\"https://preview.redd.it/ei661dh0oz7i1.jpeg?width=736"),
            "got: {}",
            html
        );
    }

    #[test]
    fn md_labeled_image_link_stays_text() {
        let html = markdown_to_html("[photo](https://i.redd.it/x.jpg)");
        assert!(html.contains(">photo</a>"), "got: {}", html);
        assert!(!html.contains("<img"), "got: {}", html);
    }

    #[test]
    fn md_subreddit_mentions_link() {
        // r/name and /r/name at word boundaries become in-app links.
        let html = markdown_to_html("check r/finansial out");
        assert!(
            html.contains("<a href=\"https://www.reddit.com/r/finansial\">r/finansial</a>"),
            "got: {}",
            html
        );
        let html = markdown_to_html("join /r/test_123 now");
        assert!(
            html.contains("<a href=\"https://www.reddit.com/r/test_123\">/r/test_123</a>"),
            "got: {}",
            html
        );
        // Not inside a word, not in code spans, not inside a full URL.
        let html = markdown_to_html("ar/fake and `r/code` stay plain");
        assert!(!html.contains("reddit.com/r/fake"), "got: {}", html);
        assert!(!html.contains("reddit.com/r/code"), "got: {}", html);
        let html = markdown_to_html("see https://www.reddit.com/r/android/comments/x1");
        assert!(
            html.contains("href=\"https://www.reddit.com/r/android/comments/x1\""),
            "got: {}",
            html
        );
        assert!(!html.contains(">r/android</a>"), "got: {}", html);
        // Not nested inside another link's label.
        let html = markdown_to_html("[r/finansial](https://example.com)");
        assert!(!html.contains("reddit.com/r/finansial"), "got: {}", html);
        // Too-long name is not a subreddit.
        let html = markdown_to_html("r/thisnameiswaytoolongtobevalid");
        assert!(!html.contains("<a href"), "got: {}", html);
        // Plain-text conversion keeps the mention literal.
        assert_eq!(markdown_to_text("see r/finansial"), "see r/finansial");
    }

    #[test]
    fn md_unmatched_bracket_falls_back() {
        // Unmatched '[' stays literal text; a following plain link still parses.
        let html = markdown_to_html("a [bracket and [docs](https://example.com/a)");
        assert!(html.contains("href=\"https://example.com/a\""), "got: {}", html);
        assert!(html.contains(">docs</a>"), "got: {}", html);
    }
}
