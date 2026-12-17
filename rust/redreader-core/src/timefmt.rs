//! Time/score formatting ports (from `redreader-common` and the various
//! `get...String` helpers in the original Java/Kotlin code).

/// Compact relative time, e.g. `45s`, `12m`, `3h`, `5d`, `2mo`, `1y`.
pub fn time_ago_short(created_secs: f64, now_secs: f64) -> String {
    let diff = (now_secs - created_secs).max(0.0) as i64;
    if diff < 60 {
        format!("{}s", diff)
    } else if diff < 3600 {
        format!("{}m", diff / 60)
    } else if diff < 86400 {
        format!("{}h", diff / 3600)
    } else if diff < 30 * 86400 {
        format!("{}d", diff / 86400)
    } else if diff < 365 * 86400 {
        format!("{}mo", diff / (30 * 86400))
    } else {
        format!("{}y", diff / (365 * 86400))
    }
}

/// Verbose relative time, e.g. `a minute ago`, `5 minutes ago`, `3 hours ago`.
pub fn time_ago_long(created_secs: f64, now_secs: f64) -> String {
    let diff = (now_secs - created_secs).max(0.0) as i64;
    fn ago(value: i64, unit: &str) -> String {
        if value == 1 {
            format!("a {} ago", unit)
        } else {
            format!("{} {}s ago", value, unit)
        }
    }
    if diff < 60 {
        "just now".to_string()
    } else if diff < 3600 {
        ago(diff / 60, "minute")
    } else if diff < 86400 {
        ago(diff / 3600, "hour")
    } else if diff < 30 * 86400 {
        ago(diff / 86400, "day")
    } else if diff < 365 * 86400 {
        ago(diff / (30 * 86400), "month")
    } else {
        ago(diff / (365 * 86400), "year")
    }
}

/// Score/karma formatting: `950`, `1.2k`, `3.4M`.
pub fn score_format(value: i64) -> String {
    let sign = if value < 0 { "-" } else { "" };
    let v = value.unsigned_abs();
    if v < 1000 {
        value.to_string()
    } else if v < 1_000_000 {
        trim_decimal(v as f64 / 1000.0, sign, "k")
    } else if v < 1_000_000_000 {
        trim_decimal(v as f64 / 1_000_000.0, sign, "M")
    } else {
        trim_decimal(v as f64 / 1_000_000_000.0, sign, "B")
    }
}

fn trim_decimal(v: f64, sign: &str, suffix: &str) -> String {
    let s = format!("{:.1}", v);
    let s = s.strip_suffix(".0").unwrap_or(&s);
    format!("{}{}{}", sign, s, suffix)
}

/// UTC date/time string: `12 Dec 2025, 14:30`. Uses the civil-from-days
/// algorithm so no date library is needed.
pub fn date_string(ts_secs: f64) -> String {
    let ts = ts_secs as i64;
    let days = ts.div_euclid(86400);
    let rem = ts.rem_euclid(86400);
    let (hour, minute) = (rem / 3600, (rem % 3600) / 60);
    let (year, month, day) = civil_from_days(days);
    const MONTHS: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    ];
    format!(
        "{} {} {}, {:02}:{:02}",
        day,
        MONTHS[(month - 1).clamp(0, 11) as usize],
        year,
        hour,
        minute
    )
}

/// Post subtitle line: `u/author • r/sub • age • domain • flags...`.
#[allow(clippy::too_many_arguments)]
pub fn post_subtitle(
    author: &str,
    subreddit: &str,
    time_ago: &str,
    domain: &str,
    is_self: bool,
    stickied: bool,
    over18: bool,
    spoiler: bool,
    archived: bool,
    saved: bool,
    hidden: bool,
    distinguished: &str,
    author_flair: &str,
    link_flair: &str,
) -> String {
    // Link flair sits between the subreddit and the age (it used to be a
    // "[flair]" prefix on the title; the subtitle is where the original
    // app shows it).
    let mut out = format!("u/{} • r/{}", author, subreddit);
    if !link_flair.is_empty() {
        out += &format!(" • {}", link_flair);
    }
    out += &format!(" • {}", time_ago);
    if !domain.is_empty() && !is_self {
        out += &format!(" • {}", domain);
    }
    if stickied {
        out += " • stickied";
    }
    if over18 {
        out += " • NSFW";
    }
    if spoiler {
        out += " • spoiler";
    }
    if archived {
        out += " • archived";
    }
    if saved {
        out += " • saved";
    }
    if hidden {
        out += " • hidden";
    }
    if !distinguished.is_empty() {
        out += &format!(" • {}", distinguished);
    }
    if !author_flair.is_empty() {
        out += &format!(" • {}", author_flair);
    }
    out
}

/// Post subtitle with an explicit item selection (Appearance settings):
/// only the named parts render, in canonical order, followed by the same
/// trailing flags as [post_subtitle].
#[allow(clippy::too_many_arguments)]
pub fn post_subtitle_items(
    author: &str,
    subreddit: &str,
    time_ago: &str,
    domain: &str,
    is_self: bool,
    stickied: bool,
    over18: bool,
    spoiler: bool,
    archived: bool,
    saved: bool,
    hidden: bool,
    distinguished: &str,
    author_flair: &str,
    link_flair: &str,
    score_text: &str,
    comments_text: &str,
    upvote_ratio: f64,
    gilded: i64,
    crosspost_parent: &str,
    items: &[String],
) -> String {
    let has = |name: &str| items.iter().any(|i| i == name);
    let mut parts: Vec<String> = Vec::new();
    if has("author") && !author.is_empty() {
        parts.push(format!("u/{}", author));
    }
    if has("flair") && !author_flair.is_empty() {
        parts.push(author_flair.to_string());
    }
    if has("score") {
        parts.push(score_text.to_string());
    }
    if has("upvote_ratio") && upvote_ratio > 0.0 {
        parts.push(format!("{}% upvoted", (upvote_ratio * 100.0).round() as i64));
    }
    if has("comments") {
        parts.push(format!("{} comments", comments_text));
    }
    if has("age") && !time_ago.is_empty() {
        parts.push(time_ago.to_string());
    }
    if has("gold") && gilded > 0 {
        parts.push(format!("gold x{}", gilded));
    }
    if has("subreddit") && !subreddit.is_empty() {
        parts.push(format!("r/{}", subreddit));
    }
    // Link flair always follows the subreddit slot (not gated by the
    // item selection), mirroring post_subtitle.
    if !link_flair.is_empty() {
        parts.push(link_flair.to_string());
    }
    if has("domain") && !domain.is_empty() && !is_self {
        parts.push(domain.to_string());
    }
    if has("sticky") && stickied {
        parts.push("stickied".to_string());
    }
    if has("spoiler") && spoiler {
        parts.push("spoiler".to_string());
    }
    if has("nsfw") && over18 {
        parts.push("NSFW".to_string());
    }
    if has("crosspost") && !crosspost_parent.is_empty() {
        parts.push("crosspost".to_string());
    }
    if has("locked") && archived {
        parts.push("locked".to_string());
    }
    // Trailing flags (always, as in the default subtitle).
    if stickied && !has("sticky") {
        parts.push("stickied".to_string());
    }
    if over18 && !has("nsfw") {
        parts.push("NSFW".to_string());
    }
    if spoiler && !has("spoiler") {
        parts.push("spoiler".to_string());
    }
    if archived && !has("locked") {
        parts.push("archived".to_string());
    }
    if saved {
        parts.push("saved".to_string());
    }
    if hidden {
        parts.push("hidden".to_string());
    }
    if !distinguished.is_empty() {
        parts.push(distinguished.to_string());
    }
    if parts.is_empty() {
        return post_subtitle(
            author, subreddit, time_ago, domain, is_self, stickied, over18, spoiler,
            archived, saved, hidden, distinguished, author_flair, link_flair,
        );
    }
    parts.join(" • ")
}

/// Comment header line: `author (OP) • flair • score • age • flags...`.
#[allow(clippy::too_many_arguments)]
pub fn comment_header(
    author: &str,
    post_author: &str,
    author_flair: &str,
    score_text: &str,
    time_ago: &str,
    edited: bool,
    stickied: bool,
    distinguished: &str,
    new_msg: bool,
    collapsed: bool,
) -> String {
    let mut out = author.to_string();
    if author == post_author && !post_author.is_empty() {
        out += " (OP)";
    }
    if !author_flair.is_empty() {
        out += &format!(" • {}", author_flair);
    }
    out += &format!(" • {} • {}", score_text, time_ago);
    if edited {
        out += " • edited";
    }
    if stickied {
        out += " • sticky";
    }
    if !distinguished.is_empty() {
        out += &format!(" • {}", distinguished);
    }
    if new_msg {
        out += " • new";
    }
    if collapsed {
        out += " • collapsed";
    }
    out
}

/// Comment header with an explicit item selection (Appearance settings).
/// Author (and flags) always render; flair/score/age/subreddit only when
/// selected. Controversiality/gold have no parsed fields and are ignored.
#[allow(clippy::too_many_arguments)]
pub fn comment_header_items(
    author: &str,
    post_author: &str,
    author_flair: &str,
    score_text: &str,
    time_ago: &str,
    edited: bool,
    stickied: bool,
    distinguished: &str,
    new_msg: bool,
    collapsed: bool,
    subreddit: &str,
    items: &[String],
) -> String {
    let has = |name: &str| items.iter().any(|i| i == name);
    let mut out = author.to_string();
    if author == post_author && !post_author.is_empty() {
        out += " (OP)";
    }
    if has("flair") && !author_flair.is_empty() {
        out += &format!(" • {}", author_flair);
    }
    if has("score") {
        out += &format!(" • {}", score_text);
    }
    if has("age") && !time_ago.is_empty() {
        out += &format!(" • {}", time_ago);
    }
    if has("subreddit") && !subreddit.is_empty() {
        out += &format!(" • r/{}", subreddit);
    }
    if edited {
        out += " • edited";
    }
    if stickied {
        out += " • sticky";
    }
    if !distinguished.is_empty() {
        out += &format!(" • {}", distinguished);
    }
    if new_msg {
        out += " • new";
    }
    if collapsed {
        out += " • collapsed";
    }
    out
}

/// Days since 1970-01-01 -> (year, month 1-12, day 1-31). Howard Hinnant's
/// `civil_from_days` algorithm.
pub(crate) fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = (z - era * 146097) as u64; // [0, 146096]
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365; // [0, 399]
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100); // [0, 365]
    let mp = (5 * doy + 2) / 153; // [0, 11]
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32; // [1, 31]
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32; // [1, 12]
    (if m <= 2 { y + 1 } else { y }, m, d)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ago_short() {
        let now = 1_700_000_000.0;
        assert_eq!(time_ago_short(now - 30.0, now), "30s");
        assert_eq!(time_ago_short(now - 5.0 * 60.0, now), "5m");
        assert_eq!(time_ago_short(now - 3.0 * 3600.0, now), "3h");
        assert_eq!(time_ago_short(now - 2.0 * 86400.0, now), "2d");
        assert_eq!(time_ago_short(now - 60.0 * 86400.0, now), "2mo");
    }

    #[test]
    fn scores() {
        assert_eq!(score_format(0), "0");
        assert_eq!(score_format(999), "999");
        assert_eq!(score_format(1000), "1k");
        assert_eq!(score_format(1234), "1.2k");
        assert_eq!(score_format(-2500), "-2.5k");
        assert_eq!(score_format(2_540_000), "2.5M");
    }

    #[test]
    fn dates() {
        // 1700000000 = 2023-11-14 22:13:20 UTC
        assert_eq!(date_string(1_700_000_000.0), "14 Nov 2023, 22:13");
        assert_eq!(date_string(0.0), "1 Jan 1970, 00:00");
    }

    #[test]
    fn subtitle_and_comment_header_shapes() {
        let s = post_subtitle(
            "bob", "android", "3h", "example.com", false,
            true, true, false, false, true, false, "", "flair", "",
        );
        assert_eq!(
            s,
            "u/bob • r/android • 3h • example.com • stickied • NSFW • saved • flair"
        );
        // Link flair sits right after the subreddit, before the age.
        let s = post_subtitle(
            "bob", "android", "3h", "example.com", false,
            true, true, false, false, true, false, "", "flair", "Discussion",
        );
        assert_eq!(
            s,
            "u/bob • r/android • Discussion • 3h • example.com • stickied • NSFW • saved • flair"
        );
        // Self posts omit the domain.
        let s = post_subtitle(
            "bob", "self", "1d", "self.android", true,
            false, false, false, false, false, false, "", "", "",
        );
        assert_eq!(s, "u/bob • r/self • 1d");

        let h = comment_header("alice", "alice", "mod", "1.2k", "5m", true, false, "admin", true, false);
        assert_eq!(h, "alice (OP) • mod • 1.2k • 5m • edited • admin • new");
        let h = comment_header("bob", "alice", "", "42", "1h", false, true, "", false, true);
        assert_eq!(h, "bob • 42 • 1h • sticky • collapsed");
    }

    #[test]
    fn subtitle_and_header_item_selection() {
        let items: Vec<String> = ["author", "score", "age", "subreddit"]
            .iter()
            .map(|s| s.to_string())
            .collect();
        let s = post_subtitle_items(
            "bob", "android", "3h", "example.com", false,
            false, false, false, false, false, false, "", "flair", "Discussion",
            "1.2k", "340", 0.93, 0, "", &items,
        );
        assert_eq!(s, "u/bob • 1.2k • 3h • r/android • Discussion");

        let h = comment_header_items(
            "alice", "bob", "mod", "42", "5m", false, true, "", false, false,
            "android", &items,
        );
        // score/age/subreddit selected; flair not selected here.
        assert_eq!(h, "alice • 42 • 5m • r/android • sticky");
    }
}
