use std::collections::BTreeMap;

use percent_encoding::{utf8_percent_encode, AsciiSet, NON_ALPHANUMERIC};
use serde::Serialize;
use serde_json::Value;
use url::Url;

use crate::models::{
    CourseItem, IwutError, PaletteColorOverride, SharePayload, SharedCoursePayload,
    SharedCourseSlot, SharedPalettePayload,
};
use crate::time::{parse_hhmm_minutes, MAX_SECTION, MAX_WEEK};

pub const IWUT_SCAN_APP: &str = "iwut";
pub const IWUT_SCAN_VERSION: u32 = 1;
pub const QR_SAFE_BYTE_LIMIT: usize = 1800;
pub const MAX_SCAN_TEXT_LENGTH: usize = 12000;
pub const MAX_JSON_DEPTH: usize = 6;

const IWUT_SHARE_URL: &str = "iwut://share";
const COURSE_SINGLE_TYPE: &str = "course.single";
const SCHEDULE_PALETTE_TYPE: &str = "schedule.palette";

const MAX_NAME_CHARS: usize = 64;
const MAX_ROOM_CHARS: usize = 64;
const MAX_TEACHER_CHARS: usize = 64;
const MAX_NOTE_CHARS: usize = 128;
const MAX_SLOTS: usize = 32;
const MAX_COLORS: usize = 32;
const MAX_OVERRIDES: usize = 128;

// Matches ECMA-262 encodeURIComponent unescaped set: A-Za-z0-9-_.!~*'()
pub(crate) const URI_COMPONENT_ENCODE_SET: &AsciiSet = &NON_ALPHANUMERIC
    .remove(b'-')
    .remove(b'_')
    .remove(b'.')
    .remove(b'!')
    .remove(b'~')
    .remove(b'*')
    .remove(b'\'')
    .remove(b'(')
    .remove(b')');

#[derive(Serialize)]
struct WireEnvelope<'a, T> {
    app: &'static str,
    version: u32,
    action: &'static str,
    #[serde(rename = "type")]
    kind: &'static str,
    payload: &'a T,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct WireCourseSlot {
    room: String,
    day: u8,
    section_start: u8,
    section_end: u8,
    week_start: u8,
    week_end: u8,
    #[serde(skip_serializing_if = "Option::is_none")]
    start_time: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    end_time: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    time_mode: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    note: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    seat: Option<i32>,
}

#[derive(Serialize)]
struct WireCoursePayload {
    name: String,
    teacher: String,
    slots: Vec<WireCourseSlot>,
}

#[derive(Serialize)]
struct WirePalettePayload {
    name: String,
    version: u32,
    colors: Vec<String>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    overrides: BTreeMap<String, String>,
}

fn validate_text(
    raw: &str,
    field: &str,
    max_chars: usize,
    allow_empty: bool,
) -> Result<String, IwutError> {
    if raw.chars().any(char::is_control) {
        return Err(IwutError::Parse {
            detail: format!("control character not allowed in {field}"),
        });
    }
    let trimmed = raw.trim();
    if !allow_empty && trimmed.is_empty() {
        return Err(IwutError::Parse {
            detail: format!("{field} must not be empty"),
        });
    }
    if trimmed.chars().count() > max_chars {
        return Err(IwutError::Parse {
            detail: format!("{field} exceeds max length of {max_chars}"),
        });
    }
    Ok(trimmed.to_string())
}

fn parse_valid_time_pair(start_raw: &str, end_raw: &str) -> Result<(String, String), IwutError> {
    if start_raw.chars().any(char::is_control) || end_raw.chars().any(char::is_control) {
        return Err(IwutError::Parse {
            detail: "control character not allowed in slot time".into(),
        });
    }
    let start_min = parse_hhmm_minutes(start_raw).ok_or_else(|| IwutError::Parse {
        detail: "invalid slot startTime".into(),
    })?;
    let end_min = parse_hhmm_minutes(end_raw).ok_or_else(|| IwutError::Parse {
        detail: "invalid slot endTime".into(),
    })?;
    if start_min >= end_min {
        return Err(IwutError::Parse {
            detail: "slot startTime must precede endTime".into(),
        });
    }
    Ok((
        format!("{:02}:{:02}", start_min / 60, start_min % 60),
        format!("{:02}:{:02}", end_min / 60, end_min % 60),
    ))
}

fn is_valid_color(raw: &str) -> bool {
    let s = raw.trim();
    if s.is_empty() || s.chars().any(char::is_control) {
        return false;
    }
    if let Some(hex) = s.strip_prefix('#') {
        return (hex.len() == 6 || hex.len() == 8) && hex.bytes().all(|b| b.is_ascii_hexdigit());
    }
    let lower = s.to_ascii_lowercase();
    if let Some(inner) = lower.strip_prefix("rgb(").and_then(|v| v.strip_suffix(')')) {
        let parts: Vec<&str> = inner.split(',').map(str::trim).collect();
        return parts.len() == 3 && parts.iter().all(|p| is_u8_decimal(p));
    }
    if let Some(inner) = lower
        .strip_prefix("rgba(")
        .and_then(|v| v.strip_suffix(')'))
    {
        let parts: Vec<&str> = inner.split(',').map(str::trim).collect();
        return parts.len() == 4
            && parts[..3].iter().all(|p| is_u8_decimal(p))
            && is_alpha_0_to_1(parts[3]);
    }
    false
}

fn is_u8_decimal(s: &str) -> bool {
    !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit()) && s.parse::<u8>().is_ok()
}

fn is_alpha_0_to_1(s: &str) -> bool {
    if s.is_empty() {
        return false;
    }
    let mut seen_dot = false;
    let mut seen_digit = false;
    for b in s.bytes() {
        if b.is_ascii_digit() {
            seen_digit = true;
        } else if b == b'.' && !seen_dot {
            seen_dot = true;
        } else {
            return false;
        }
    }
    seen_digit
        && s.parse::<f64>()
            .is_ok_and(|a| a.is_finite() && (0.0..=1.0).contains(&a))
}

fn format_share_url<T: Serialize>(kind: &'static str, payload: &T) -> Result<String, IwutError> {
    let envelope = WireEnvelope {
        app: IWUT_SCAN_APP,
        version: IWUT_SCAN_VERSION,
        action: "import",
        kind,
        payload,
    };
    let json = serde_json::to_string(&envelope).map_err(|e| IwutError::Parse {
        detail: format!("share JSON serialization failed: {e}"),
    })?;
    let encoded = utf8_percent_encode(&json, URI_COMPONENT_ENCODE_SET).to_string();
    let url = format!("{IWUT_SHARE_URL}?data={encoded}");
    if url.len() > QR_SAFE_BYTE_LIMIT {
        return Err(IwutError::Parse {
            detail: format!(
                "share payload size {} bytes exceeds QR limit of {QR_SAFE_BYTE_LIMIT}",
                url.len()
            ),
        });
    }
    Ok(url)
}

pub fn encode_course_share(
    name: &str,
    teacher: &str,
    slots: &[CourseItem],
) -> Result<String, IwutError> {
    let clean_name = validate_text(name, "course name", MAX_NAME_CHARS, false)?;
    let clean_teacher = validate_text(teacher, "teacher", MAX_TEACHER_CHARS, true)?;
    if slots.is_empty() || slots.len() > MAX_SLOTS {
        return Err(IwutError::Parse {
            detail: format!("slots count must be between 1 and {MAX_SLOTS}"),
        });
    }

    let mut wire_slots = Vec::with_capacity(slots.len());
    for slot in slots {
        let room = validate_text(&slot.room, "room", MAX_ROOM_CHARS, true)?;
        if !(1..=7).contains(&slot.day_of_week)
            || !(1..=MAX_SECTION).contains(&slot.section_start)
            || !(slot.section_start..=MAX_SECTION).contains(&slot.section_end)
            || !(1..=MAX_WEEK).contains(&slot.week_start)
            || !(slot.week_start..=MAX_WEEK).contains(&slot.week_end)
        {
            return Err(IwutError::Parse {
                detail: "slot day/section/week out of bounds".into(),
            });
        }
        let time_mode = match slot.time_mode.trim() {
            "" | "sections" => None,
            "time" => Some("time".to_string()),
            other => {
                return Err(IwutError::Parse {
                    detail: format!("unsupported timeMode '{other}'"),
                });
            }
        };
        let (start_time, end_time) = match (&slot.start_time, &slot.end_time, &time_mode) {
            (Some(s), Some(e), _) => {
                let (ns, ne) = parse_valid_time_pair(s, e)?;
                (Some(ns), Some(ne))
            }
            (None, None, None) => (None, None),
            _ => {
                return Err(IwutError::Parse {
                    detail: "startTime and endTime must both be provided and valid".into(),
                });
            }
        };
        let note = match slot.note.as_deref() {
            Some(n) => {
                let cleaned = validate_text(n, "note", MAX_NOTE_CHARS, true)?;
                if cleaned.is_empty() {
                    None
                } else {
                    Some(cleaned)
                }
            }
            None => None,
        };
        wire_slots.push(WireCourseSlot {
            room,
            day: slot.day_of_week,
            section_start: slot.section_start,
            section_end: slot.section_end,
            week_start: slot.week_start,
            week_end: slot.week_end,
            start_time,
            end_time,
            time_mode,
            note,
            seat: slot.seat,
        });
    }

    let payload = WireCoursePayload {
        name: clean_name,
        teacher: clean_teacher,
        slots: wire_slots,
    };
    format_share_url(COURSE_SINGLE_TYPE, &payload)
}

pub fn encode_palette_share(palette: &SharedPalettePayload) -> Result<String, IwutError> {
    if palette.version != IWUT_SCAN_VERSION {
        return Err(IwutError::Parse {
            detail: format!("palette version must be {IWUT_SCAN_VERSION}"),
        });
    }
    let clean_name = validate_text(&palette.name, "palette name", MAX_NAME_CHARS, false)?;
    if palette.colors.is_empty() || palette.colors.len() > MAX_COLORS {
        return Err(IwutError::Parse {
            detail: format!("palette colors count must be between 1 and {MAX_COLORS}"),
        });
    }
    let mut colors = Vec::with_capacity(palette.colors.len());
    for color in &palette.colors {
        let trimmed = color.trim();
        if !is_valid_color(trimmed) {
            return Err(IwutError::Parse {
                detail: "invalid color format in palette".into(),
            });
        }
        colors.push(trimmed.to_string());
    }
    if palette.overrides.len() > MAX_OVERRIDES {
        return Err(IwutError::Parse {
            detail: format!("palette overrides count exceeds {MAX_OVERRIDES}"),
        });
    }
    let mut overrides = BTreeMap::new();
    for entry in &palette.overrides {
        let key = validate_text(&entry.course_name, "override course_name", MAX_NAME_CHARS, false)?;
        let color = entry.color.trim();
        if !is_valid_color(color) {
            return Err(IwutError::Parse {
                detail: "invalid color format in palette override".into(),
            });
        }
        overrides.insert(key, color.to_string());
    }

    let payload = WirePalettePayload {
        name: clean_name,
        version: IWUT_SCAN_VERSION,
        colors,
        overrides,
    };
    format_share_url(SCHEDULE_PALETTE_TYPE, &payload)
}

fn check_json_depth(json: &str, max_depth: usize) -> Result<(), IwutError> {
    let mut depth: usize = 0;
    let mut in_string = false;
    let mut escaped = false;
    for b in json.bytes() {
        if in_string {
            if escaped {
                escaped = false;
            } else if b == b'\\' {
                escaped = true;
            } else if b == b'"' {
                in_string = false;
            }
            continue;
        }
        match b {
            b'"' => in_string = true,
            b'{' | b'[' => {
                depth += 1;
                if depth > max_depth {
                    return Err(IwutError::Parse {
                        detail: format!("JSON nesting depth exceeds {max_depth}"),
                    });
                }
            }
            b'}' | b']' => {
                depth = depth.saturating_sub(1);
            }
            _ => {}
        }
    }
    Ok(())
}

fn query_param(url: &Url, name: &str) -> Option<String> {
    url.query_pairs()
        .find(|(k, _)| k == name)
        .map(|(_, v)| v.into_owned())
}

fn extract_envelope_text(raw: &str) -> Result<String, IwutError> {
    if raw.starts_with('{') {
        return Ok(raw.to_string());
    }
    if raw.starts_with('[') {
        // Run depth check immediately so array nesting bombs get a clean Parse error too.
        check_json_depth(raw, MAX_JSON_DEPTH)?;
        return Err(IwutError::Parse {
            detail: "unsupported share envelope root".into(),
        });
    }

    let url = Url::parse(raw).map_err(|e| IwutError::Parse {
        detail: format!("invalid share URL: {e}"),
    })?;
    let is_iwut_share =
        url.scheme() == "iwut" && matches!(url.host_str(), Some("share" | "scan" | "import"));
    if is_iwut_share {
        return query_param(&url, "data")
            .filter(|s| !s.is_empty())
            .ok_or_else(|| IwutError::Parse {
                detail: "missing data query parameter in iwut share URL".into(),
            });
    }

    let is_web_share = matches!(url.scheme(), "https" | "http")
        && matches!(url.path().trim_end_matches('/'), "/share" | "/scan");
    if !is_web_share {
        return Err(IwutError::Parse {
            detail: "unsupported share scheme or path".into(),
        });
    }

    if let Some(data) = query_param(&url, "data").filter(|s| !s.is_empty()) {
        return Ok(data);
    }

    let target = query_param(&url, "iwut")
        .filter(|s| !s.is_empty() && !s.contains("://"))
        .ok_or_else(|| IwutError::Parse {
            detail: "missing data or iwut parameter in web share URL".into(),
        })?;
    let app_url = Url::parse(&format!("iwut://{target}")).map_err(|e| IwutError::Parse {
        detail: format!("invalid nested iwut target: {e}"),
    })?;
    if app_url.scheme() != "iwut" || !matches!(app_url.host_str(), Some("share" | "scan" | "import"))
    {
        return Err(IwutError::Parse {
            detail: "unsupported nested iwut target".into(),
        });
    }
    query_param(&app_url, "data")
        .filter(|s| !s.is_empty())
        .ok_or_else(|| IwutError::Parse {
            detail: "missing data parameter in nested iwut target".into(),
        })
}

fn require_u8_range(obj: &serde_json::Map<String, Value>, key: &str, min: u8, max: u8) -> Result<u8, IwutError> {
    let val = obj
        .get(key)
        .and_then(Value::as_u64)
        .and_then(|n| u8::try_from(n).ok())
        .ok_or_else(|| IwutError::Parse {
            detail: format!("missing or invalid integer field '{key}'"),
        })?;
    if !(min..=max).contains(&val) {
        return Err(IwutError::Parse {
            detail: format!("field '{key}' value {val} out of bounds [{min}, {max}]"),
        });
    }
    Ok(val)
}

fn parse_course_payload(payload: &serde_json::Map<String, Value>) -> Result<SharedCoursePayload, IwutError> {
    let name_raw = payload
        .get("name")
        .and_then(Value::as_str)
        .ok_or_else(|| IwutError::Parse {
            detail: "missing course name".into(),
        })?;
    let name = validate_text(name_raw, "course name", MAX_NAME_CHARS, false)?;

    let teacher_raw = payload
        .get("teacher")
        .and_then(Value::as_str)
        .ok_or_else(|| IwutError::Parse {
            detail: "missing teacher".into(),
        })?;
    let teacher = validate_text(teacher_raw, "teacher", MAX_TEACHER_CHARS, true)?;

    let raw_slots = payload
        .get("slots")
        .and_then(Value::as_array)
        .ok_or_else(|| IwutError::Parse {
            detail: "missing slots array".into(),
        })?;
    if raw_slots.is_empty() || raw_slots.len() > MAX_SLOTS {
        return Err(IwutError::Parse {
            detail: format!("slots count must be between 1 and {MAX_SLOTS}"),
        });
    }

    let mut slots = Vec::with_capacity(raw_slots.len());
    for raw_slot in raw_slots {
        let obj = raw_slot.as_object().ok_or_else(|| IwutError::Parse {
            detail: "slot must be an object".into(),
        })?;
        let room_raw = obj
            .get("room")
            .and_then(Value::as_str)
            .ok_or_else(|| IwutError::Parse {
                detail: "missing slot room".into(),
            })?;
        let room = validate_text(room_raw, "room", MAX_ROOM_CHARS, true)?;

        let day_of_week = require_u8_range(obj, "day", 1, 7)?;
        let section_start = require_u8_range(obj, "sectionStart", 1, MAX_SECTION)?;
        let section_end = require_u8_range(obj, "sectionEnd", section_start, MAX_SECTION)?;
        let week_start = require_u8_range(obj, "weekStart", 1, MAX_WEEK)?;
        let week_end = require_u8_range(obj, "weekEnd", week_start, MAX_WEEK)?;

        let time_mode = match obj.get("timeMode") {
            None | Some(Value::Null) => None,
            Some(Value::String(s)) if s == "sections" || s == "time" => Some(s.clone()),
            _ => {
                return Err(IwutError::Parse {
                    detail: "invalid slot timeMode".into(),
                });
            }
        };

        let start_val = obj.get("startTime").filter(|v| !v.is_null());
        let end_val = obj.get("endTime").filter(|v| !v.is_null());
        let (start_time, end_time) = match (start_val, end_val, time_mode.as_deref()) {
            (None, None, Some("time")) => {
                return Err(IwutError::Parse {
                    detail: "time mode slot requires startTime and endTime".into(),
                });
            }
            (None, None, _) => (None, None),
            (Some(Value::String(s)), Some(Value::String(e)), _) => {
                let (ns, ne) = parse_valid_time_pair(s, e)?;
                (Some(ns), Some(ne))
            }
            _ => {
                return Err(IwutError::Parse {
                    detail: "invalid slot startTime/endTime".into(),
                });
            }
        };

        let note = match obj.get("note") {
            None | Some(Value::Null) => None,
            Some(Value::String(s)) => {
                let cleaned = validate_text(s, "note", MAX_NOTE_CHARS, true)?;
                if cleaned.is_empty() {
                    None
                } else {
                    Some(cleaned)
                }
            }
            _ => {
                return Err(IwutError::Parse {
                    detail: "invalid slot note".into(),
                });
            }
        };

        let seat = match obj.get("seat") {
            None | Some(Value::Null) => None,
            Some(Value::Number(n)) => {
                let i = n
                    .as_i64()
                    .and_then(|v| i32::try_from(v).ok())
                    .ok_or_else(|| IwutError::Parse {
                        detail: "invalid slot seat integer".into(),
                    })?;
                Some(i)
            }
            _ => {
                return Err(IwutError::Parse {
                    detail: "invalid slot seat".into(),
                });
            }
        };

        slots.push(SharedCourseSlot {
            room,
            day_of_week,
            section_start,
            section_end,
            week_start,
            week_end,
            start_time,
            end_time,
            time_mode,
            note,
            seat,
        });
    }

    Ok(SharedCoursePayload {
        name,
        teacher,
        slots,
    })
}

fn parse_palette_payload(
    payload: &serde_json::Map<String, Value>,
) -> Result<SharedPalettePayload, IwutError> {
    let name_raw = payload
        .get("name")
        .and_then(Value::as_str)
        .ok_or_else(|| IwutError::Parse {
            detail: "missing palette name".into(),
        })?;
    let name = validate_text(name_raw, "palette name", MAX_NAME_CHARS, false)?;

    let version = payload
        .get("version")
        .and_then(Value::as_u64)
        .filter(|&v| v == u64::from(IWUT_SCAN_VERSION))
        .ok_or_else(|| IwutError::Parse {
            detail: "unsupported palette version".into(),
        })? as u32;

    let raw_colors = payload
        .get("colors")
        .and_then(Value::as_array)
        .ok_or_else(|| IwutError::Parse {
            detail: "missing palette colors".into(),
        })?;
    if raw_colors.is_empty() || raw_colors.len() > MAX_COLORS {
        return Err(IwutError::Parse {
            detail: format!("palette colors count must be between 1 and {MAX_COLORS}"),
        });
    }
    let mut colors = Vec::with_capacity(raw_colors.len());
    for item in raw_colors {
        let color = item.as_str().map(str::trim).ok_or_else(|| IwutError::Parse {
            detail: "palette color must be a string".into(),
        })?;
        if !is_valid_color(color) {
            return Err(IwutError::Parse {
                detail: "invalid palette color value".into(),
            });
        }
        colors.push(color.to_string());
    }

    let mut overrides = Vec::new();
    match payload.get("overrides") {
        None | Some(Value::Null) => {}
        Some(Value::Object(map)) => {
            if map.len() > MAX_OVERRIDES {
                return Err(IwutError::Parse {
                    detail: format!("palette overrides count exceeds {MAX_OVERRIDES}"),
                });
            }
            let mut sorted: BTreeMap<String, String> = BTreeMap::new();
            for (k, v) in map {
                let course_name = validate_text(k, "override course_name", MAX_NAME_CHARS, false)?;
                let color = v.as_str().map(str::trim).ok_or_else(|| IwutError::Parse {
                    detail: "palette override color must be a string".into(),
                })?;
                if !is_valid_color(color) {
                    return Err(IwutError::Parse {
                        detail: "invalid palette override color value".into(),
                    });
                }
                sorted.insert(course_name, color.to_string());
            }
            overrides = sorted
                .into_iter()
                .map(|(course_name, color)| PaletteColorOverride { course_name, color })
                .collect();
        }
        _ => {
            return Err(IwutError::Parse {
                detail: "palette overrides must be an object".into(),
            });
        }
    }

    Ok(SharedPalettePayload {
        name,
        version,
        colors,
        overrides,
    })
}

pub fn parse_share_envelope(raw: &str) -> Result<SharePayload, IwutError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(IwutError::Parse {
            detail: "share input is empty".into(),
        });
    }
    if trimmed.len() > MAX_SCAN_TEXT_LENGTH {
        return Err(IwutError::Parse {
            detail: format!("share input exceeds {MAX_SCAN_TEXT_LENGTH} bytes"),
        });
    }

    let payload_text = extract_envelope_text(trimmed)?;
    if payload_text.len() > MAX_SCAN_TEXT_LENGTH {
        return Err(IwutError::Parse {
            detail: format!("share JSON exceeds {MAX_SCAN_TEXT_LENGTH} bytes"),
        });
    }

    check_json_depth(&payload_text, MAX_JSON_DEPTH)?;

    let root: Value = serde_json::from_str(&payload_text).map_err(|e| IwutError::Parse {
        detail: format!("invalid share JSON: {e}"),
    })?;
    let obj = root.as_object().ok_or_else(|| IwutError::Parse {
        detail: "share envelope must be a JSON object".into(),
    })?;

    if obj.get("app").and_then(Value::as_str) != Some(IWUT_SCAN_APP) {
        return Err(IwutError::Parse {
            detail: "unsupported share app".into(),
        });
    }
    if obj.get("version").and_then(Value::as_u64) != Some(u64::from(IWUT_SCAN_VERSION)) {
        return Err(IwutError::Parse {
            detail: "unsupported share version".into(),
        });
    }
    if obj.get("action").and_then(Value::as_str) != Some("import") {
        return Err(IwutError::Parse {
            detail: "unsupported share action".into(),
        });
    }

    let kind = obj
        .get("type")
        .and_then(Value::as_str)
        .ok_or_else(|| IwutError::Parse {
            detail: "missing share type".into(),
        })?;
    let payload = obj
        .get("payload")
        .and_then(Value::as_object)
        .ok_or_else(|| IwutError::Parse {
            detail: "missing share payload object".into(),
        })?;

    match kind {
        COURSE_SINGLE_TYPE => Ok(SharePayload::Course {
            data: parse_course_payload(payload)?,
        }),
        SCHEDULE_PALETTE_TYPE => Ok(SharePayload::Palette {
            data: parse_palette_payload(payload)?,
        }),
        other => Err(IwutError::Parse {
            detail: format!("unsupported share type '{other}'"),
        }),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use percent_encoding::{utf8_percent_encode, NON_ALPHANUMERIC};

    fn make_slot(room: &str, day: u8, s1: u8, s2: u8, w1: u8, w2: u8) -> CourseItem {
        CourseItem {
            name: "编译原理".into(),
            room: room.into(),
            teacher: "周老师".into(),
            day_of_week: day,
            section_start: s1,
            section_end: s2,
            week_start: w1,
            week_end: w2,
            start_time: None,
            end_time: None,
            time_mode: "sections".into(),
            note: Some("带笔记本".into()),
            seat: Some(8),
            source: "manual".into(),
        }
    }

    #[test]
    fn test_share_roundtrip_course_single_and_palette_under_1800_bytes() {
        let slots = vec![
            make_slot("鉴主302", 1, 1, 2, 1, 16),
            CourseItem {
                start_time: Some("14:00".into()),
                end_time: Some("15:35".into()),
                time_mode: "time".into(),
                note: None,
                seat: None,
                ..make_slot("西教201", 3, 8, 9, 2, 12)
            },
        ];

        let course_url = encode_course_share("编译原理", "周老师", &slots).expect("encode course");
        assert!(course_url.starts_with("iwut://share?data="));
        assert!(course_url.len() <= QR_SAFE_BYTE_LIMIT);

        match parse_share_envelope(&course_url).expect("parse course") {
            SharePayload::Course { data } => {
                assert_eq!(data.name, "编译原理");
                assert_eq!(data.teacher, "周老师");
                assert_eq!(data.slots.len(), 2);
                assert_eq!(data.slots[0].room, "鉴主302");
                assert_eq!(data.slots[0].note.as_deref(), Some("带笔记本"));
                assert_eq!(data.slots[0].seat, Some(8));
                assert_eq!(data.slots[1].time_mode.as_deref(), Some("time"));
                assert_eq!(data.slots[1].start_time.as_deref(), Some("14:00"));
                assert_eq!(data.slots[1].end_time.as_deref(), Some("15:35"));
            }
            other => panic!("expected Course payload, got {other:?}"),
        }

        let palette = SharedPalettePayload {
            name: "森林".into(),
            version: 1,
            colors: vec![
                "rgba(56,142,96,0.80)".into(),
                "#388E60".into(),
                "rgb(140, 155, 66)".into(),
            ],
            overrides: vec![PaletteColorOverride {
                course_name: "编译原理".into(),
                color: "#CC568E60".into(),
            }],
        };

        let palette_url = encode_palette_share(&palette).expect("encode palette");
        assert!(palette_url.starts_with("iwut://share?data="));
        assert!(palette_url.len() <= QR_SAFE_BYTE_LIMIT);

        match parse_share_envelope(&palette_url).expect("parse palette") {
            SharePayload::Palette { data } => assert_eq!(data, palette),
            other => panic!("expected Palette payload, got {other:?}"),
        }

        // Oversized course export (>1800 UTF-8 bytes) rejected
        let many_slots: Vec<CourseItem> = (1..=30)
            .map(|i| make_slot(&format!("南湖博学北楼非常长教室编号{i:02}"), 1, 1, 2, 1, 16))
            .collect();
        assert!(encode_course_share("超长课表分享测试课程名称", "测试老师姓名", &many_slots).is_err());
    }

    #[test]
    fn test_share_parser_accepts_braces_in_course_name_and_rejects_nesting_bomb_oversize_control_chars() {
        let brace_json = r#"{"app":"iwut","version":1,"action":"import","type":"course.single","payload":{"name":"C++ {STL} 专题","teacher":"陈老师","slots":[{"room":"南湖{A}101","day":2,"sectionStart":3,"sectionEnd":4,"weekStart":1,"weekEnd":8}]}}"#;

        // Raw JSON with literal braces inside string values
        match parse_share_envelope(brace_json).expect("braces in string must pass") {
            SharePayload::Course { data } => {
                assert_eq!(data.name, "C++ {STL} 专题");
                assert_eq!(data.slots[0].room, "南湖{A}101");
            }
            other => panic!("expected Course payload, got {other:?}"),
        }

        // iwut://share?data=...
        let enc_json = utf8_percent_encode(brace_json, NON_ALPHANUMERIC).to_string();
        let iwut_url = format!("iwut://share?data={enc_json}");
        assert!(matches!(
            parse_share_envelope(&iwut_url),
            Ok(SharePayload::Course { .. })
        ));

        // Web wrapper ?iwut=share?data=...
        let inner_target = format!("share?data={enc_json}");
        let enc_target = utf8_percent_encode(&inner_target, NON_ALPHANUMERIC).to_string();
        let web_url = format!("https://iwut.example.com/share?iwut={enc_target}");
        assert!(matches!(
            parse_share_envelope(&web_url),
            Ok(SharePayload::Course { .. })
        ));

        // Nesting bomb (7 levels > MAX_JSON_DEPTH 6)
        assert!(parse_share_envelope("[[[[[[[").is_err());
        assert!(parse_share_envelope(r#"{"a":{"b":{"c":{"d":{"e":{"f":{"g":1}}}}}}}"#).is_err());

        // Oversize input (> MAX_SCAN_TEXT_LENGTH 12000)
        let huge = format!("{}{}", "{", "a".repeat(MAX_SCAN_TEXT_LENGTH));
        assert!(parse_share_envelope(&huge).is_err());

        // Control character (\u0000) rejected
        let ctrl_json = r#"{"app":"iwut","version":1,"action":"import","type":"course.single","payload":{"name":"高数\u0000A","teacher":"张老师","slots":[{"room":"A101","day":1,"sectionStart":1,"sectionEnd":2,"weekStart":1,"weekEnd":16}]}}"#;
        assert!(parse_share_envelope(ctrl_json).is_err());

        // sectionStart > sectionEnd rejected
        let bad_section_json = r#"{"app":"iwut","version":1,"action":"import","type":"course.single","payload":{"name":"高数","teacher":"张老师","slots":[{"room":"A101","day":1,"sectionStart":4,"sectionEnd":2,"weekStart":1,"weekEnd":16}]}}"#;
        assert!(parse_share_envelope(bad_section_json).is_err());

        // Invalid timeMode / reversed time range rejected
        let bad_time_json = r#"{"app":"iwut","version":1,"action":"import","type":"course.single","payload":{"name":"高数","teacher":"张老师","slots":[{"room":"A101","day":1,"sectionStart":1,"sectionEnd":2,"weekStart":1,"weekEnd":16,"timeMode":"time","startTime":"10:00","endTime":"09:00"}]}}"#;
        assert!(parse_share_envelope(bad_time_json).is_err());
    }
}
