//! Lenient readers for platform JSON (as Gson's `getAsString` on primitives): a missing or differently typed field is
//! None / 0 / empty instead of an error, so one odd field never breaks a whole result list.

use serde_json::Value;

/// A string, number or boolean field as text.
pub fn str_of(o: &Value, key: &str) -> Option<String> {
    match o.get(key)? {
        Value::String(s) => Some(s.clone()),
        Value::Number(n) => Some(n.to_string()),
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

pub fn num_of(o: &Value, key: &str) -> i64 {
    match o.get(key) {
        Some(Value::Number(n)) => n.as_i64().or_else(|| n.as_f64().map(|f| f as i64)).unwrap_or(0),
        Some(Value::String(s)) => s.trim().parse().unwrap_or(0),
        _ => 0,
    }
}

pub fn bool_of(o: &Value, key: &str) -> bool {
    matches!(o.get(key), Some(Value::Bool(true)))
}

pub fn array_of<'a>(o: &'a Value, key: &str) -> &'a [Value] {
    o.get(key).and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[])
}

/// The string entries of an array field.
pub fn strings_of(o: &Value, key: &str) -> Vec<String> {
    array_of(o, key).iter().filter_map(|v| v.as_str().map(str::to_string)).collect()
}

pub fn time_of(o: &Value, key: &str) -> Option<i64> {
    o.get(key).and_then(Value::as_str).and_then(parse_time)
}

/// RFC 3339 / ISO 8601 date-time (`2024-05-01T12:30:00.123Z`, `+02:00` offsets, a bare date) to epoch milliseconds.
pub fn parse_time(s: &str) -> Option<i64> {
    let s = s.trim();
    let b = s.as_bytes();
    if b.len() < 10 || b[4] != b'-' || b[7] != b'-' {
        return None;
    }
    let num = |r: std::ops::Range<usize>| -> Option<i64> { s.get(r)?.parse::<i64>().ok() };
    let (y, mo, d) = (num(0..4)?, num(5..7)?, num(8..10)?);
    if !(1..=12).contains(&mo) || !(1..=31).contains(&d) {
        return None;
    }
    let mut ms = days_from_civil(y, mo, d) * 86_400_000;
    if b.len() == 10 {
        return Some(ms);
    }
    if !matches!(b[10], b'T' | b't' | b' ') || b.len() < 19 {
        return None;
    }
    let (h, mi, sec) = (num(11..13)?, num(14..16)?, num(17..19)?);
    ms += (h * 3600 + mi * 60 + sec) * 1000;
    let mut i = 19;
    if b.get(i) == Some(&b'.') {
        i += 1;
        let start = i;
        while i < b.len() && b[i].is_ascii_digit() {
            i += 1;
        }
        let frac = &s[start..i];
        let digits: String = frac.chars().chain("000".chars()).take(3).collect();
        ms += digits.parse::<i64>().ok()?;
    }
    match b.get(i) {
        None | Some(b'Z') | Some(b'z') => Some(ms),
        Some(sign @ (b'+' | b'-')) => {
            let oh = num(i + 1..i + 3)?;
            let om = s.get(i + 4..i + 6).and_then(|m| m.parse::<i64>().ok()).unwrap_or(0);
            let offset = (oh * 60 + om) * 60_000;
            Some(if *sign == b'+' { ms - offset } else { ms + offset })
        }
        _ => None,
    }
}

/// Days since 1970-01-01 of a proleptic Gregorian date (Howard Hinnant's algorithm).
fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let mp = (m + 9) % 12;
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

/// Now in epoch milliseconds.
pub fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

/// Epoch milliseconds as `2024-05-01T12:30:00Z` (manifest timestamps).
pub fn format_time(ms: i64) -> String {
    let secs = ms.div_euclid(1000);
    let days = secs.div_euclid(86_400);
    let rem = secs.rem_euclid(86_400);
    // civil_from_days
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}Z", rem / 3600, rem % 3600 / 60, rem % 60)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_platform_times() {
        assert_eq!(parse_time("1970-01-01T00:00:00Z"), Some(0));
        assert_eq!(parse_time("2024-02-29T12:00:00.5Z"), Some(1_709_208_000_500));
        assert_eq!(parse_time("2024-02-29T12:00:00.123456Z"), Some(1_709_208_000_123));
        assert_eq!(parse_time("2024-02-29T14:00:00+02:00"), Some(1_709_208_000_000));
        assert_eq!(parse_time("2024-02-29"), Some(1_709_164_800_000));
        assert_eq!(parse_time("garbage"), None);
        // fractional and plain seconds order correctly (string comparison would not)
        assert!(parse_time("2024-01-01T12:00:00.5Z") > parse_time("2024-01-01T12:00:00Z"));
    }

    #[test]
    fn formats_round_trip() {
        for t in ["2024-02-29T12:00:00Z", "1999-12-31T23:59:59Z", "2026-12-18T00:00:00Z"] {
            assert_eq!(format_time(parse_time(t).unwrap()), t);
        }
    }

    #[test]
    fn lenient_fields() {
        let v: Value = serde_json::json!({"a": 5, "b": "x", "c": [1, "y"], "d": true, "n": null});
        assert_eq!(str_of(&v, "a").as_deref(), Some("5"));
        assert_eq!(num_of(&v, "b"), 0);
        assert_eq!(strings_of(&v, "c"), vec!["y".to_string()]);
        assert!(bool_of(&v, "d") && !bool_of(&v, "n"));
        assert_eq!(str_of(&v, "n"), None);
    }
}
