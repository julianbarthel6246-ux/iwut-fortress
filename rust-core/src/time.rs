pub const MAX_WEEK: u8 = 25;
pub const MAX_SECTION: u8 = 16;

pub const SECTION_TIMES: [(u8, &str, &str, u16, u16); 16] = [
    (1, "8:00", "8:45", 480, 525),
    (2, "8:50", "9:35", 530, 575),
    (3, "9:55", "10:40", 595, 640),
    (4, "10:45", "11:30", 645, 690),
    (5, "11:35", "12:20", 695, 740),
    (6, "12:25", "13:10", 745, 790),
    (7, "13:15", "13:50", 795, 830),
    (8, "14:00", "14:45", 840, 885),
    (9, "14:50", "15:35", 890, 935),
    (10, "15:40", "16:25", 940, 985),
    (11, "16:45", "17:30", 1005, 1050),
    (12, "17:35", "18:20", 1055, 1100),
    (13, "18:20", "19:00", 1100, 1140),
    (14, "19:00", "19:45", 1140, 1185),
    (15, "19:50", "20:35", 1190, 1235),
    (16, "20:40", "21:25", 1240, 1285),
];

const CST_OFFSET_MS: i64 = 8 * 3_600 * 1_000;
const MS_PER_DAY: i64 = 86_400 * 1_000;

pub fn is_valid_ymd(year: i32, month: u32, day: u32) -> bool {
    let is_leap =
        year.rem_euclid(4) == 0 && (year.rem_euclid(100) != 0 || year.rem_euclid(400) == 0);
    let max_day = match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if is_leap => 29,
        2 => 28,
        _ => return false,
    };
    (1..=max_day).contains(&day)
}

/// Parses `YYYY-MM-DD` (with optional trailing time separated by whitespace or `T`)
/// into days since `1970-01-01` using Howard Hinnant's civil calendar algorithm.
pub fn parse_ymd_days(date: &str) -> Option<i64> {
    let date_only = date.trim().split([' ', 'T']).next()?;
    let mut parts = date_only.split('-');
    let y_s = parts.next()?;
    let m_s = parts.next()?;
    let d_s = parts.next()?;
    if parts.next().is_some()
        || y_s.len() != 4
        || !(1..=2).contains(&m_s.len())
        || !(1..=2).contains(&d_s.len())
        || !y_s.bytes().all(|b| b.is_ascii_digit())
        || !m_s.bytes().all(|b| b.is_ascii_digit())
        || !d_s.bytes().all(|b| b.is_ascii_digit())
    {
        return None;
    }
    let y: i32 = y_s.parse().ok()?;
    let m: u32 = m_s.parse().ok()?;
    let d: u32 = d_s.parse().ok()?;
    if !is_valid_ymd(y, m, d) {
        return None;
    }
    let y_adj = if m <= 2 {
        i64::from(y) - 1
    } else {
        i64::from(y)
    };
    let era = y_adj.div_euclid(400);
    let yoe = y_adj.rem_euclid(400);
    let mp = if m > 2 {
        i64::from(m) - 3
    } else {
        i64::from(m) + 9
    };
    let doy = (153 * mp + 2) / 5 + i64::from(d) - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    Some(era * 146_097 + doe - 719_468)
}

/// Converts days since `1970-01-01` into `(year, month, day)` via Howard Hinnant's algorithm.
pub fn days_to_ymd(days: i64) -> (i32, u32, u32) {
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if m <= 2 { y + 1 } else { y };
    (y as i32, m as u32, d as u32)
}

pub fn epoch_ms_to_cst_ymd(epoch_ms: i64) -> String {
    let cst_days = epoch_ms.saturating_add(CST_OFFSET_MS).div_euclid(MS_PER_DAY);
    let (y, m, d) = days_to_ymd(cst_days);
    format!("{y:04}-{m:02}-{d:02}")
}

pub fn term_class_time_ms(
    term_start: &str,
    week: u8,
    day_of_week: u8,
    hhmm: &str,
) -> Option<i64> {
    if !(1..=MAX_WEEK).contains(&week) || !(1..=7).contains(&day_of_week) {
        return None;
    }
    let term_days = parse_ymd_days(term_start)?;
    let mins = parse_hhmm_minutes(hhmm)?;
    let target_days = term_days + i64::from(week - 1) * 7 + i64::from(day_of_week - 1);
    Some(target_days * MS_PER_DAY + i64::from(mins) * 60_000 - CST_OFFSET_MS)
}

pub fn parse_hhmm_minutes(s: &str) -> Option<u16> {
    let trimmed = s.trim();
    let (h_str, m_str) = trimmed.split_once(':')?;
    if h_str.is_empty()
        || h_str.len() > 2
        || m_str.len() != 2
        || !h_str.bytes().all(|b| b.is_ascii_digit())
        || !m_str.bytes().all(|b| b.is_ascii_digit())
    {
        return None;
    }
    let h: u16 = h_str.parse().ok()?;
    let m: u16 = m_str.parse().ok()?;
    if h > 23 || m > 59 {
        return None;
    }
    Some(h * 60 + m)
}

pub fn section_range_from_time_range(start_min: u16, end_min: u16) -> Option<(u8, u8)> {
    if end_min <= start_min {
        return None;
    }
    let mut first: Option<u8> = None;
    let mut last: u8 = 0;
    for &(sec, _, _, s_start, s_end) in &SECTION_TIMES {
        if s_end > start_min && s_start < end_min {
            if first.is_none() {
                first = Some(sec);
            }
            last = sec;
        }
    }
    first.map(|f| (f, last))
}

/// Maps a 13-section timetable index (used by graduate & lab portals) onto the
/// 16-section undergraduate/display grid.
pub fn map_13_to_16_section(n: u8) -> Option<u8> {
    match n {
        1..=5 => Some(n),
        6..=10 => Some(n + 2),
        11..=13 => Some(n + 3),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_strict_calendar_leap_years_and_utc8_epoch_ms() {
        assert!(!is_valid_ymd(2026, 2, 29));
        assert!(!is_valid_ymd(2026, 2, 31));
        assert!(!is_valid_ymd(2026, 4, 31));
        assert!(!is_valid_ymd(2026, 0, 10));
        assert!(!is_valid_ymd(2026, 13, 1));
        assert!(!is_valid_ymd(2026, 1, 0));
        assert!(is_valid_ymd(2024, 2, 29));
        assert!(is_valid_ymd(2000, 2, 29));
        assert!(!is_valid_ymd(1900, 2, 29));

        assert_eq!(parse_ymd_days("2026-02-29"), None);
        assert_eq!(parse_ymd_days("2026-02-31"), None);
        assert_eq!(parse_ymd_days("2026-03-02-01"), None);
        let leap_days = parse_ymd_days("2024-02-29").expect("2024-02-29 is valid");
        assert_eq!(days_to_ymd(leap_days), (2024, 2, 29));
        assert_eq!(parse_ymd_days("1970-01-01"), Some(0));
        assert_eq!(days_to_ymd(0), (1970, 1, 1));
        assert_eq!(parse_ymd_days("2026-03-02 00:00:00"), Some(20_514));

        // 2026-03-01 16:00:00 UTC == 2026-03-02 00:00:00 UTC+8
        assert_eq!(epoch_ms_to_cst_ymd(1_772_380_800_000), "2026-03-02");
        assert_eq!(epoch_ms_to_cst_ymd(1_772_380_799_999), "2026-03-01");

        // Week 1 Monday 08:00 UTC+8 on term starting 2026-03-02 == 2026-03-02 00:00:00 UTC
        assert_eq!(
            term_class_time_ms("2026-03-02", 1, 1, "8:00"),
            Some(1_772_409_600_000)
        );
        // Week 2 Tuesday 14:00 UTC+8 == +8 days + 6 hours from 2026-03-02 00:00:00 UTC
        assert_eq!(
            term_class_time_ms("2026-03-02", 2, 2, "14:00"),
            Some(1_772_409_600_000 + (8 * 86_400 + 6 * 3_600) * 1_000)
        );
        assert_eq!(term_class_time_ms("2026-02-29", 1, 1, "8:00"), None);
        assert_eq!(term_class_time_ms("2026-03-02", 0, 1, "8:00"), None);
        assert_eq!(term_class_time_ms("2026-03-02", 26, 1, "8:00"), None);
        assert_eq!(term_class_time_ms("2026-03-02", 1, 8, "8:00"), None);

        assert_eq!(parse_hhmm_minutes("8:00"), Some(480));
        assert_eq!(parse_hhmm_minutes("21:25"), Some(1285));
        assert_eq!(parse_hhmm_minutes("24:00"), None);
        assert_eq!(parse_hhmm_minutes("12:60"), None);
        assert_eq!(parse_hhmm_minutes("8:5"), None);

        // Every SECTION_TIMES entry's minute bounds must match its HH:MM strings
        for &(sec, start_str, end_str, start_min, end_min) in &SECTION_TIMES {
            assert_eq!(
                parse_hhmm_minutes(start_str),
                Some(start_min),
                "section {sec} start mismatch"
            );
            assert_eq!(
                parse_hhmm_minutes(end_str),
                Some(end_min),
                "section {sec} end mismatch"
            );
            assert!(end_min > start_min, "section {sec} must have end > start");
        }

        // Midday & evening boundary / overlap behavior
        assert_eq!(section_range_from_time_range(745, 790), Some((6, 6)));
        assert_eq!(section_range_from_time_range(790, 795), None);
        assert_eq!(section_range_from_time_range(795, 830), Some((7, 7)));
        assert_eq!(section_range_from_time_range(780, 855), Some((6, 8)));
        assert_eq!(section_range_from_time_range(1055, 1100), Some((12, 12)));
        assert_eq!(section_range_from_time_range(1100, 1140), Some((13, 13)));
        assert_eq!(section_range_from_time_range(1100, 1185), Some((13, 14)));
        assert_eq!(section_range_from_time_range(1090, 1150), Some((12, 14)));
        assert_eq!(section_range_from_time_range(830, 840), None);
        assert_eq!(section_range_from_time_range(600, 600), None);
        assert_eq!(section_range_from_time_range(1300, 1360), None);

        assert_eq!(map_13_to_16_section(0), None);
        assert_eq!(map_13_to_16_section(5), Some(5));
        assert_eq!(map_13_to_16_section(6), Some(8));
        assert_eq!(map_13_to_16_section(10), Some(12));
        assert_eq!(map_13_to_16_section(11), Some(14));
        assert_eq!(map_13_to_16_section(13), Some(16));
        assert_eq!(map_13_to_16_section(14), None);
    }
}
