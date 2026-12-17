//! Crash/diagnostic log formatting: timestamps, rolling/crash file
//! names, and the crash report text. The Kotlin shell supplies the epoch
//! milliseconds plus the local timezone offset (seconds east of UTC) and
//! owns all file/MediaStore IO.

use crate::timefmt::civil_from_days;

fn local_parts(epoch_ms: i64, offset_sec: i64) -> (i64, u32, u32, u32, u32, u32, u32) {
    let local_ms = epoch_ms + offset_sec * 1000;
    let days = local_ms.div_euclid(86_400_000);
    let rem = local_ms.rem_euclid(86_400_000);
    let (year, month, day) = civil_from_days(days);
    let hour = (rem / 3_600_000) as u32;
    let minute = ((rem % 3_600_000) / 60_000) as u32;
    let second = ((rem % 60_000) / 1000) as u32;
    let millis = (rem % 1000) as u32;
    (year, month, day, hour, minute, second, millis)
}

/// `yyyy-MM-dd HH:mm:ss.SSS` in local time (epoch + offset).
pub fn timestamp(epoch_ms: i64, offset_sec: i64) -> String {
    let (y, mo, d, h, mi, s, ms) = local_parts(epoch_ms, offset_sec);
    format!(
        "{:04}-{:02}-{:02} {:02}:{:02}:{:02}.{:03}",
        y, mo, d, h, mi, s, ms
    )
}

/// Rolling daily log file name: `redreader-rust-<yyyy-MM-dd>.log`.
pub fn rolling_name(epoch_ms: i64, offset_sec: i64) -> String {
    let (y, mo, d, _, _, _, _) = local_parts(epoch_ms, offset_sec);
    format!("redreader-rust-{:04}-{:02}-{:02}.log", y, mo, d)
}

/// Crash file name: `crash-<yyyyMMdd-HHmmss>.log`.
pub fn crash_name(epoch_ms: i64, offset_sec: i64) -> String {
    let (y, mo, d, h, mi, s, _) = local_parts(epoch_ms, offset_sec);
    format!("crash-{:04}{:02}{:02}-{:02}{:02}{:02}.log", y, mo, d, h, mi, s)
}

/// Full crash report text (header fields + stacktrace).
#[allow(clippy::too_many_arguments)]
pub fn report(
    timestamp: &str,
    version_name: &str,
    version_code: i64,
    device: &str,
    android_version: &str,
    sdk_int: i64,
    thread_name: &str,
    stacktrace: &str,
) -> String {
    format!(
        "RedReader Rust crash report\nTime: {}\nVersion: {} ({})\nDevice: {}\nAndroid: {} (SDK {})\nThread: {}\n\n{}",
        timestamp, version_name, version_code, device, android_version, sdk_int, thread_name,
        stacktrace
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn timestamp_and_names_utc() {
        // 2023-11-14T22:13:20Z = 1_700_000_000_000 ms.
        let ms = 1_700_000_000_000;
        assert_eq!(timestamp(ms, 0), "2023-11-14 22:13:20.000");
        assert_eq!(rolling_name(ms, 0), "redreader-rust-2023-11-14.log");
        assert_eq!(crash_name(ms, 0), "crash-20231114-221320.log");
        // Milliseconds are preserved.
        assert_eq!(timestamp(ms + 123, 0), "2023-11-14 22:13:20.123");
    }

    #[test]
    fn offset_shifts_local_time() {
        // UTC+1 pushes the same instant to 23:13 same day; UTC+2 crosses midnight.
        assert_eq!(timestamp(1_700_000_000_000, 3600), "2023-11-14 23:13:20.000");
        assert_eq!(rolling_name(1_700_000_000_000, 7200), "redreader-rust-2023-11-15.log");
        assert_eq!(timestamp(0, 0), "1970-01-01 00:00:00.000");
        assert_eq!(timestamp(0, -18000), "1969-12-31 19:00:00.000");
    }

    #[test]
    fn report_shape() {
        let out = report(
            "2026-12-17 09:00:00.000",
            "1.63-rust9",
            177,
            "Google Pixel 8",
            "16",
            36,
            "main",
            "java.lang.RuntimeException: boom\n\tat X.y(X.kt:1)",
        );
        assert!(out.starts_with("RedReader Rust crash report\n"));
        assert!(out.contains("Time: 2026-12-17 09:00:00.000\n"));
        assert!(out.contains("Version: 1.63-rust9 (177)\n"));
        assert!(out.contains("Device: Google Pixel 8\n"));
        assert!(out.contains("Android: 16 (SDK 36)\n"));
        assert!(out.contains("Thread: main\n\n"));
        assert!(out.contains("java.lang.RuntimeException: boom"));
    }
}
