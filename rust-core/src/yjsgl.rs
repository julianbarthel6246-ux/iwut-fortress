use std::collections::HashMap;
use std::fmt::Write as _;
use std::sync::OnceLock;

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use md5::{Digest, Md5};
use percent_encoding::percent_decode_str;
use regex::Regex;
use reqwest::cookie::CookieStore;
use serde_json::Value;

use crate::cas::{cas_login_for_service, PendingSmsChallenge};
use crate::crypto::SecretCredentials;
use crate::jwxt::{clean_str, parse_exam_time};
use crate::models::{CourseItem, ExamItem, IwutError, TermSchedule};
use crate::time::{epoch_ms_to_cst_ymd, MAX_SECTION, MAX_WEEK};
use crate::tls::{ensure_allowed_whut_url, map_reqwest_error, PinFailureSlot};

pub const MASTER_CAS_SERVICE: &str =
    "https://yjsgl.whut.edu.cn/cas/CasLogin.ashx?redirectUrl=";
pub const MASTER_AJAX_BASE: &str = "https://yjsgl.whut.edu.cn/Ajax.ashx";
const MASTER_ORIGIN: &str = "https://yjsgl.whut.edu.cn/";
const MASTER_MAIN_URL: &str = "https://yjsgl.whut.edu.cn/MainFrame.htm";
const MASTER_TIMETABLE_URI: &str =
    "TimeTableNewService/GetTimeTableByStudent/{Year}/{Term}/{XH}?IsConti={IsConti}";
const MASTER_EXAM_URI: &str =
    "ArrExamNewService/QueryStuExamList?GraduateID={GraduateID}&Year={Year}&Term={Term}";

const MASTER_WEEKDAY_FIELDS: [(&str, u8); 7] = [
    ("Monday", 1),
    ("Tuesday", 2),
    ("Wednesday", 3),
    ("Thursday", 4),
    ("Friday", 5),
    ("Saturday", 6),
    ("Sunday", 7),
];

static DOTNET_DATE_RE: OnceLock<Regex> = OnceLock::new();
static BLANK_LINE_RE: OnceLock<Regex> = OnceLock::new();
static DIGITS_RE: OnceLock<Regex> = OnceLock::new();
static WEEK_SPAN_RE: OnceLock<Regex> = OnceLock::new();

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct SignedAjaxRequest {
    pub url: String,
    pub encoded_params: Vec<(String, String)>,
}

/// Exact ECMAScript Annex B `escape()` (leaves `A-Za-z0-9@*_+-./` unescaped).
pub fn js_escape(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for unit in input.encode_utf16() {
        if unit <= 0x7F
            && matches!(
                unit as u8,
                b'A'..=b'Z'
                    | b'a'..=b'z'
                    | b'0'..=b'9'
                    | b'@'
                    | b'*'
                    | b'_'
                    | b'+'
                    | b'-'
                    | b'.'
                    | b'/'
            )
        {
            out.push(unit as u8 as char);
        } else if unit <= 0xFF {
            let _ = write!(out, "%{unit:02X}");
        } else {
            let _ = write!(out, "%u{unit:04X}");
        }
    }
    out
}

/// Exact ECMA-262 `encodeURI()` over UTF-8 bytes.
fn encode_uri_compat(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for &b in input.as_bytes() {
        if matches!(
            b,
            b'A'..=b'Z'
                | b'a'..=b'z'
                | b'0'..=b'9'
                | b';'
                | b','
                | b'/'
                | b'?'
                | b':'
                | b'@'
                | b'&'
                | b'='
                | b'+'
                | b'$'
                | b'-'
                | b'_'
                | b'.'
                | b'!'
                | b'~'
                | b'*'
                | b'\''
                | b'('
                | b')'
                | b'#'
        ) {
            out.push(b as char);
        } else {
            let _ = write!(out, "%{b:02X}");
        }
    }
    out
}

/// Exact JS `decodeURI()`-compatible decoder: leaves percent-encoded URI-reserved
/// characters (`# $ & + , / : ; = ? @`) intact (case-insensitive hex).
fn decode_uri_compat(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                let decoded = (hi << 4) | lo;
                if matches!(
                    decoded,
                    b'#' | b'$' | b'&' | b'+' | b',' | b'/' | b':' | b';' | b'=' | b'?' | b'@'
                ) {
                    out.extend_from_slice(&bytes[i..i + 3]);
                } else {
                    out.push(decoded);
                }
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

/// Mirrors live `jQueryHelper.DataEncode`: skips empty or already-`encode_`-prefixed strings.
pub fn encode_yjs_param(value: &str) -> String {
    if value.is_empty() || value.starts_with("encode_") {
        return value.to_string();
    }
    let encoded = encode_uri_compat(value).replace('+', "%2B");
    format!("encode_{}", BASE64.encode(encoded.as_bytes()))
}

/// Mirrors live `Global.Common.GetPostUrl` + `Global.Common.DataSign` byte-for-byte.
pub fn build_signed_ajax_request(
    uri_template: &str,
    method: &str,
    csrf_cookie: &str,
    raw_params: &[(&str, &str)],
) -> SignedAjaxRequest {
    let csrf_decoded = decode_uri_compat(csrf_cookie);
    let cft = hex::encode(Md5::digest(csrf_decoded.as_bytes()));
    let escaped_template = js_escape(uri_template);
    let base_query = format!(
        "Y-UriTemplate={escaped_template}&Y-Method={method}&Y-menuid=&Y-cft={cft}"
    );

    // Match Global.Request.GetUrlQueryObject: URLSearchParams decode, then decodeURIComponent.
    let mut merged: HashMap<String, String> = url::form_urlencoded::parse(base_query.as_bytes())
        .map(|(k, v)| {
            let decoded = percent_decode_str(&v)
                .decode_utf8_lossy()
                .into_owned();
            (k.into_owned(), decoded)
        })
        .collect();
    for &(k, v) in raw_params {
        merged.insert(k.to_string(), v.to_string());
    }

    let mut sign_parts: Vec<String> = merged
        .into_values()
        .map(|val| {
            if val == "null" {
                return String::new();
            }
            let norm: String = val
                .to_ascii_lowercase()
                .chars()
                .filter(char::is_ascii_alphanumeric)
                .collect();
            if norm == "null" {
                String::new()
            } else {
                norm
            }
        })
        .collect();
    sign_parts.sort();
    let sign = hex::encode(Md5::digest(sign_parts.concat().as_bytes()));

    let encoded_params = raw_params
        .iter()
        .map(|&(k, v)| (k.to_string(), encode_yjs_param(v)))
        .collect();

    SignedAjaxRequest {
        url: format!("{MASTER_AJAX_BASE}?{base_query}&Y-sign={sign}"),
        encoded_params,
    }
}

pub fn parse_dotnet_date_cst(raw: &str) -> Option<String> {
    let re = DOTNET_DATE_RE.get_or_init(|| Regex::new(r"/Date\((\d+)").expect("dotnet date regex"));
    let caps = re.captures(raw)?;
    let ms: i64 = caps.get(1)?.as_str().parse().ok()?;
    Some(epoch_ms_to_cst_ymd(ms))
}

fn map_master_section(n: u32) -> Option<u8> {
    match n {
        1..=5 => Some(n as u8),
        6..=10 => Some((n + 2) as u8),
        11..=13 => Some((n + 3) as u8),
        _ => None,
    }
}

fn parse_section_list(text: &str) -> Vec<u8> {
    let re = DIGITS_RE.get_or_init(|| Regex::new(r"\d+").expect("digits regex"));
    re.find_iter(text)
        .filter_map(|m| m.as_str().parse::<u32>().ok().and_then(map_master_section))
        .collect()
}

fn parse_master_sections(section_text: &str, fallback: &str) -> Option<(u8, u8)> {
    let mut sections = parse_section_list(section_text);
    if sections.is_empty() {
        sections = parse_section_list(fallback);
    }
    let &first = sections.first()?;
    let &last = sections.last()?;
    if (1..=MAX_SECTION).contains(&first) && (first..=MAX_SECTION).contains(&last) {
        Some((first, last))
    } else {
        None
    }
}

fn parse_master_week_spans(week_text: &str) -> Vec<(u8, u8)> {
    let stripped = week_text
        .trim_start_matches("周次:")
        .trim_start_matches("周次：")
        .trim();
    let re = WEEK_SPAN_RE.get_or_init(|| {
        Regex::new(r"(\d+)(?:\s*-\s*(\d+))?(?:\s*[（(](单周|双周)[）)])?")
            .expect("week span regex")
    });
    let mut spans = Vec::new();
    for caps in re.captures_iter(stripped) {
        let Ok(ws) = caps[1].parse::<usize>() else {
            continue;
        };
        let we = caps
            .get(2)
            .and_then(|m| m.as_str().parse::<usize>().ok())
            .unwrap_or(ws);
        if !(1..=usize::from(MAX_WEEK)).contains(&ws) || !(ws..=usize::from(MAX_WEEK)).contains(&we) {
            continue;
        }
        match caps.get(3).map(|m| m.as_str()) {
            Some("单周") | Some("双周") => {
                let expected = usize::from(caps.get(3).map(|m| m.as_str()) == Some("单周"));
                for w in ws..=we {
                    if w % 2 == expected {
                        spans.push((w as u8, w as u8));
                    }
                }
            }
            _ => spans.push((ws as u8, we as u8)),
        }
    }
    spans
}

fn line_value<'a>(lines: &[&'a str], label: &str) -> &'a str {
    lines
        .iter()
        .find_map(|line| line.strip_prefix(label).map(str::trim))
        .unwrap_or("")
}

pub fn parse_master_course_rows(rows: &[Value]) -> Vec<CourseItem> {
    let blank_re = BLANK_LINE_RE.get_or_init(|| Regex::new(r"\n\s*\n").expect("blank line regex"));
    let mut courses = Vec::new();
    for row in rows {
        let fallback_sections = row["JieCi"].as_str().unwrap_or("");
        for &(field, day_of_week) in &MASTER_WEEKDAY_FIELDS {
            let Some(cell) = row[field].as_str().map(str::trim).filter(|s| !s.is_empty()) else {
                continue;
            };
            let normalized = cell.replace("\r\n", "\n").replace('\r', "\n");
            for block in blank_re.split(&normalized) {
                let lines: Vec<&str> = block
                    .lines()
                    .map(str::trim)
                    .filter(|l| !l.is_empty())
                    .collect();
                let Some(&name) = lines.first() else {
                    continue;
                };
                let teacher = if name.starts_with("[考试]") {
                    String::new()
                } else {
                    lines
                        .get(1)
                        .and_then(|l| l.split_whitespace().next())
                        .unwrap_or("")
                        .to_string()
                };
                let Some((section_start, section_end)) =
                    parse_master_sections(line_value(&lines, "节次:"), fallback_sections)
                else {
                    continue;
                };
                let weeks = parse_master_week_spans(line_value(&lines, "周次:"));
                if weeks.is_empty() {
                    continue;
                }
                let room = line_value(&lines, "地点:").to_string();
                for (week_start, week_end) in weeks {
                    courses.push(CourseItem {
                        name: name.to_string(),
                        room: room.clone(),
                        teacher: teacher.clone(),
                        day_of_week,
                        section_start,
                        section_end,
                        week_start,
                        week_end,
                        start_time: None,
                        end_time: None,
                        time_mode: "sections".into(),
                        note: None,
                        seat: None,
                        source: "imported".into(),
                    });
                }
            }
        }
    }
    courses.sort_by(|a, b| {
        (a.day_of_week, a.week_start, a.section_start, &a.name).cmp(&(
            b.day_of_week,
            b.week_start,
            b.section_start,
            &b.name,
        ))
    });
    courses
}

pub fn parse_master_exam_response(
    json: &Value,
    expected_id: &str,
    year: &str,
    term: &str,
) -> Result<Vec<ExamItem>, IwutError> {
    if json.get("ret").and_then(Value::as_i64) != Some(0)
        || json.get("errcode").and_then(Value::as_i64) != Some(0)
    {
        return Err(IwutError::Parse {
            detail: "master exam response returned non-zero status".into(),
        });
    }
    let data = json
        .get("data")
        .and_then(Value::as_object)
        .ok_or_else(|| IwutError::Parse {
            detail: "missing data object in master exam response".into(),
        })?;
    let items = data
        .get("items")
        .and_then(Value::as_array)
        .ok_or_else(|| IwutError::Parse {
            detail: "missing data.items array in master exam response".into(),
        })?;
    let count_matches = match data.get("count") {
        Some(Value::Number(n)) => n.as_u64() == Some(items.len() as u64),
        Some(Value::String(s)) => s.trim().parse::<usize>().ok() == Some(items.len()),
        _ => false,
    };
    if !count_matches {
        return Err(IwutError::Parse {
            detail: "master exam count mismatch".into(),
        });
    }

    let expected_id = expected_id.trim();
    let year = year.trim();
    let term = term.trim();
    let mut exams = Vec::with_capacity(items.len());
    for (idx, row) in items.iter().enumerate() {
        if !row.is_object() {
            return Err(IwutError::Parse {
                detail: "master exam item must be an object".into(),
            });
        }
        if clean_str(&row["GraduateID"]) != expected_id {
            return Err(IwutError::Parse {
                detail: "master exam GraduateID mismatch".into(),
            });
        }
        if clean_str(&row["Year"]) != year || clean_str(&row["Term"]) != term {
            return Err(IwutError::Parse {
                detail: "master exam year/term mismatch".into(),
            });
        }
        let time = parse_exam_time(&clean_str(&row["ExamTime"]), true);
        if time.start_at.is_empty() {
            return Err(IwutError::Parse {
                detail: "invalid master ExamTime".into(),
            });
        }
        let course_code = clean_str(&row["CourseID"]);
        let course_name = clean_str(&row["CourseName"]);
        if course_code.is_empty() && course_name.is_empty() {
            return Err(IwutError::Parse {
                detail: "master exam item missing CourseID and CourseName".into(),
            });
        }
        let classroom = clean_str(&row["ClassRoomName"]);
        let location = if classroom.is_empty() {
            clean_str(&row["BuildingName"])
        } else {
            classroom
        };
        let idx_str = idx.to_string();
        let id = [course_code.as_str(), course_name.as_str(), idx_str.as_str()]
            .into_iter()
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join("-");
        exams.push(ExamItem {
            id,
            course_name,
            course_code,
            sequence: String::new(),
            raw_status: String::new(),
            date: time.date,
            start_time: time.start_time,
            end_time: time.end_time,
            start_at: time.start_at,
            end_at: time.end_at,
            location,
            seat: String::new(),
            teacher: clean_str(&row["TeacherName"]),
            description: clean_str(&row["Comment"]),
            arranged: true,
        });
    }
    exams.sort_by(|a, b| a.start_at.cmp(&b.start_at));
    Ok(exams)
}

fn read_csrf_cookie(jar: &reqwest::cookie::Jar) -> Result<String, IwutError> {
    let url = ensure_allowed_whut_url(MASTER_ORIGIN)?;
    let header = jar.cookies(&url).ok_or_else(|| IwutError::Parse {
        detail: "missing yjsgl cookies after CAS login".into(),
    })?;
    let raw = header.to_str().map_err(|_| IwutError::Parse {
        detail: "invalid yjsgl cookie header".into(),
    })?;
    for pair in raw.split(';') {
        if let Some(val) = pair.trim().strip_prefix("z-oauth-csrftoken=") {
            if !val.is_empty() {
                return Ok(val.to_string());
            }
        }
    }
    Err(IwutError::Parse {
        detail: "missing z-oauth-csrftoken cookie".into(),
    })
}

async fn ensure_master_session(
    client: &reqwest::Client,
    jar: &reqwest::cookie::Jar,
    pin_failure: &PinFailureSlot,
    creds: &SecretCredentials,
    visitor_id: &str,
    expected_student_id: Option<&str>,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<(String, String, String, String, String), IwutError> {
    cas_login_for_service(
        client,
        pin_failure,
        creds,
        visitor_id,
        MASTER_CAS_SERVICE,
        pending_sms,
    )
    .await?;

    let csrf = match read_csrf_cookie(jar) {
        Ok(c) => c,
        Err(_) => {
            pin_failure.take();
            let resp = client
                .get(MASTER_MAIN_URL)
                .send()
                .await
                .map_err(|e| map_reqwest_error(e, pin_failure, "yjsgl MainFrame.htm"))?;
            ensure_allowed_whut_url(resp.url().as_str())?;
            if !resp.status().is_success() {
                return Err(IwutError::Network {
                    detail: format!("yjsgl MainFrame.htm returned HTTP {}", resp.status()),
                });
            }
            read_csrf_cookie(jar)?
        }
    };

    let info_json = yjs_ajax(
        client,
        pin_failure,
        "UserService/GetUniversityInfo",
        "GET",
        &csrf,
        &[],
    )
    .await?;
    if info_json.get("ret").and_then(Value::as_i64) != Some(0) {
        return Err(IwutError::Parse {
            detail: "GetUniversityInfo returned non-zero ret".into(),
        });
    }
    let info = &info_json["data"];
    let year = clean_str(&info["CurrentYear"]);
    let term = clean_str(&info["CurrentTerm"]);
    let term_start = parse_dotnet_date_cst(info["CurrentTermFrom"].as_str().unwrap_or_default())
        .unwrap_or_default();
    if year.is_empty() || term.is_empty() {
        return Err(IwutError::Parse {
            detail: "missing CurrentYear or CurrentTerm in GetUniversityInfo".into(),
        });
    }

    let user_json = yjs_ajax(
        client,
        pin_failure,
        "UserService/getLoggedInUser",
        "POST",
        &csrf,
        &[],
    )
    .await?;
    if user_json.get("ret").and_then(Value::as_i64) != Some(0) {
        return Err(IwutError::Parse {
            detail: "getLoggedInUser returned non-zero ret".into(),
        });
    }
    let student_id = clean_str(&user_json["data"]["UserID"]);
    if student_id.is_empty() {
        return Err(IwutError::Parse {
            detail: "missing UserID in getLoggedInUser".into(),
        });
    }
    if let Some(exp) = expected_student_id.map(str::trim).filter(|s| !s.is_empty()) {
        if student_id != exp {
            return Err(IwutError::Parse {
                detail: "session student_id mismatch".into(),
            });
        }
    }

    Ok((csrf, student_id, year, term, term_start))
}

async fn yjs_ajax(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    uri_template: &str,
    method: &str,
    csrf_cookie: &str,
    raw_params: &[(&str, &str)],
) -> Result<Value, IwutError> {
    let signed = build_signed_ajax_request(uri_template, method, csrf_cookie, raw_params);
    ensure_allowed_whut_url(&signed.url)?;

    let builder = match method {
        "POST" => client.post(&signed.url).form(&signed.encoded_params),
        _ => client.get(&signed.url).query(&signed.encoded_params),
    }
    .header("X-Requested-With", "XMLHttpRequest")
    .header("Accept", "application/json")
    .header("Referer", MASTER_MAIN_URL);

    pin_failure.take();
    let resp = builder
        .send()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, uri_template))?;
    ensure_allowed_whut_url(resp.url().as_str())?;
    let status = resp.status();
    if !status.is_success() {
        return Err(IwutError::Network {
            detail: format!("{uri_template} returned HTTP {status}"),
        });
    }
    let body = resp
        .text()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, &format!("{uri_template} read failed")))?;
    serde_json::from_str(&body).map_err(|e| IwutError::Parse {
        detail: format!("{uri_template} JSON parse failed: {e}"),
    })
}

pub async fn fetch_master_schedule(
    client: &reqwest::Client,
    jar: &reqwest::cookie::Jar,
    pin_failure: &PinFailureSlot,
    creds: &SecretCredentials,
    visitor_id: &str,
    expected_student_id: Option<&str>,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<TermSchedule, IwutError> {
    let (csrf, student_id, year, term, term_start_date) = ensure_master_session(
        client,
        jar,
        pin_failure,
        creds,
        visitor_id,
        expected_student_id,
        pending_sms,
    )
    .await?;

    let rows_json = yjs_ajax(
        client,
        pin_failure,
        MASTER_TIMETABLE_URI,
        "GET",
        &csrf,
        &[
            ("XH", student_id.as_str()),
            ("Year", year.as_str()),
            ("Term", term.as_str()),
            ("IsConti", "0"),
        ],
    )
    .await?;
    let rows = rows_json.as_array().ok_or_else(|| IwutError::Parse {
        detail: "expected array from GetTimeTableByStudent".into(),
    })?;

    Ok(TermSchedule {
        student_id,
        term_code: format!("{year}-{term}"),
        term_start_date,
        courses: parse_master_course_rows(rows),
    })
}

pub async fn fetch_master_exams(
    client: &reqwest::Client,
    jar: &reqwest::cookie::Jar,
    pin_failure: &PinFailureSlot,
    creds: &SecretCredentials,
    visitor_id: &str,
    expected_student_id: Option<&str>,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<Vec<ExamItem>, IwutError> {
    let (csrf, student_id, year, term, _) = ensure_master_session(
        client,
        jar,
        pin_failure,
        creds,
        visitor_id,
        expected_student_id,
        pending_sms,
    )
    .await?;

    let resp = yjs_ajax(
        client,
        pin_failure,
        MASTER_EXAM_URI,
        "GET",
        &csrf,
        &[
            ("GraduateID", student_id.as_str()),
            ("Year", year.as_str()),
            ("Term", term.as_str()),
        ],
    )
    .await?;

    parse_master_exam_response(&resp, &student_id, &year, &term)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn test_yjsgl_ajax_signing_and_encode_matches_live_global_js() {
        assert_eq!(
            js_escape("中文+a_b@c*d-e.f/g?h=1"),
            "%u4E2D%u6587+a_b@c*d-e.f/g%3Fh%3D1"
        );
        assert_eq!(encode_yjs_param("2025-2026"), "encode_MjAyNS0yMDI2");
        assert_eq!(encode_yjs_param("a+b/c"), "encode_YSUyQmIvYw==");
        assert_eq!(
            encode_yjs_param("武汉+1"),
            "encode_JUU2JUFEJUE2JUU2JUIxJTg5JTJCMQ=="
        );
        assert_eq!(encode_yjs_param(""), "");
        assert_eq!(encode_yjs_param("encode_ABC"), "encode_ABC");

        let req1 = build_signed_ajax_request(
            "TimeTableNewService/GetTimeTableByStudent/{Year}/{Term}/{XH}?IsConti={IsConti}",
            "GET",
            "csrf%20Token-XYZ",
            &[
                ("XH", "2025001234"),
                ("Year", "2025-2026"),
                ("Term", "2"),
                ("IsConti", "0"),
            ],
        );
        assert_eq!(
            req1.url,
            "https://yjsgl.whut.edu.cn/Ajax.ashx?Y-UriTemplate=TimeTableNewService/GetTimeTableByStudent/%7BYear%7D/%7BTerm%7D/%7BXH%7D%3FIsConti%3D%7BIsConti%7D&Y-Method=GET&Y-menuid=&Y-cft=ea46b01da17644056d0e53ef6542a152&Y-sign=752cdfab7bde98f711259512c15acb79"
        );
        assert_eq!(
            req1.encoded_params,
            vec![
                ("XH".into(), "encode_MjAyNTAwMTIzNA==".into()),
                ("Year".into(), "encode_MjAyNS0yMDI2".into()),
                ("Term".into(), "encode_Mg==".into()),
                ("IsConti".into(), "encode_MA==".into()),
            ]
        );

        let req2 = build_signed_ajax_request(
            "UserService/getLoggedInUser",
            "POST",
            "deadbeef",
            &[("note", "null"), ("opt", "A+B 测试")],
        );
        assert_eq!(
            req2.url,
            "https://yjsgl.whut.edu.cn/Ajax.ashx?Y-UriTemplate=UserService/getLoggedInUser&Y-Method=POST&Y-menuid=&Y-cft=4f41243847da693a4f356c0486114bc6&Y-sign=2591ae1f0b6c5df5020bd36b3c7d3204"
        );

        // decodeURI semantics: URI-reserved percent escapes stay literal in Y-cft
        let reserved_csrf = "tok%2Bval%2Fend%3D1%23%24%26%2C%3A%3B%3F%40%2b";
        let expected_cft = hex::encode(Md5::digest(reserved_csrf.as_bytes()));
        let req3 = build_signed_ajax_request(
            "UserService/getLoggedInUser",
            "POST",
            reserved_csrf,
            &[],
        );
        assert!(
            req3.url.contains(&format!("&Y-cft={expected_cft}&")),
            "expected Y-cft={expected_cft} in {}",
            req3.url
        );
    }

    #[test]
    fn test_yjsgl_date_ms_utc8_conversion_does_not_shift_day() {
        assert_eq!(
            parse_dotnet_date_cst("/Date(1772380800000)/"),
            Some("2026-03-02".into())
        );
        assert_eq!(
            parse_dotnet_date_cst("/Date(1772380799999)/"),
            Some("2026-03-01".into())
        );
        assert_eq!(
            parse_dotnet_date_cst("/Date(1772380800000+0800)/"),
            Some("2026-03-02".into())
        );
        assert_eq!(parse_dotnet_date_cst("invalid"), None);
    }

    #[test]
    fn test_master_course_parser_13_to_16_mapping_odd_even_weeks_and_exam_prefix() {
        let rows = vec![json!({
            "JieCi": "11-13",
            "Monday": "机器学习\n陈教授 博导\n节次: 6-10\n周次: 1-4(单周),6（双周）,9\n地点: 西院教一201\n\n[考试]算法分析\n监考老师\n节次: 11-13\n周次: 18\n地点: 鉴主101",
            "Wednesday": "自然语言处理\n刘老师\n周次: 2-5\n地点: 东院502"
        })];

        let courses = parse_master_course_rows(&rows);
        assert_eq!(courses.len(), 6);

        // Monday week 1 (odd of 1-4): sections 6-10 -> 8-12
        assert_eq!(courses[0].name, "机器学习");
        assert_eq!(courses[0].teacher, "陈教授");
        assert_eq!(courses[0].room, "西院教一201");
        assert_eq!(courses[0].day_of_week, 1);
        assert_eq!(courses[0].section_start, 8);
        assert_eq!(courses[0].section_end, 12);
        assert_eq!(courses[0].week_start, 1);
        assert_eq!(courses[0].week_end, 1);
        assert_eq!(courses[0].source, "imported");
        assert_eq!(courses[0].time_mode, "sections");

        // Monday week 3 (odd of 1-4)
        assert_eq!(courses[1].week_start, 3);
        assert_eq!(courses[1].week_end, 3);
        // Monday week 6 (even of 6)
        assert_eq!(courses[2].week_start, 6);
        assert_eq!(courses[2].week_end, 6);
        // Monday week 9
        assert_eq!(courses[3].week_start, 9);
        assert_eq!(courses[3].week_end, 9);
        // Monday week 18 exam block: clears teacher, 11-13 -> 14-16
        assert_eq!(courses[4].name, "[考试]算法分析");
        assert_eq!(courses[4].teacher, "");
        assert_eq!(courses[4].section_start, 14);
        assert_eq!(courses[4].section_end, 16);
        assert_eq!(courses[4].week_start, 18);
        assert_eq!(courses[4].room, "鉴主101");
        // Wednesday fallback to row.JieCi "11-13" -> 14-16
        assert_eq!(courses[5].name, "自然语言处理");
        assert_eq!(courses[5].day_of_week, 3);
        assert_eq!(courses[5].section_start, 14);
        assert_eq!(courses[5].section_end, 16);
        assert_eq!(courses[5].week_start, 2);
        assert_eq!(courses[5].week_end, 5);
    }

    #[test]
    fn test_master_exam_parser_validates_id_term_count_and_strict_date() {
        let valid = json!({
            "ret": 0,
            "errcode": 0,
            "data": {
                "count": "2",
                "items": [
                    {
                        "GraduateID": "2025001",
                        "Year": "2025-2026",
                        "Term": "2",
                        "CourseID": "G02",
                        "CourseName": "随机过程",
                        "TeacherName": "赵教授",
                        "ExamTime": "2026-06-20 14:00-16:00",
                        "ClassRoomName": "",
                        "BuildingName": "鉴主楼",
                        "Comment": "开卷"
                    },
                    {
                        "GraduateID": "2025001",
                        "Year": "2025-2026",
                        "Term": "2",
                        "CourseID": "G01",
                        "CourseName": "矩阵论",
                        "TeacherName": "孙教授",
                        "ExamTime": "2026-06-18 9:00-11:00",
                        "ClassRoomName": "西教102",
                        "BuildingName": "西教",
                        "Comment": "闭卷"
                    }
                ]
            }
        });
        let exams = parse_master_exam_response(&valid, "2025001", "2025-2026", "2")
            .expect("valid master exams");
        assert_eq!(exams.len(), 2);
        assert_eq!(exams[0].course_code, "G01");
        assert_eq!(exams[0].start_at, "2026-06-18T09:00:00+08:00");
        assert_eq!(exams[0].location, "西教102");
        assert!(exams[0].arranged);
        assert_eq!(exams[1].course_code, "G02");
        assert_eq!(exams[1].location, "鉴主楼");
        assert_eq!(exams[1].description, "开卷");

        let mut bad_count = valid.clone();
        bad_count["data"]["count"] = json!(99);
        assert!(parse_master_exam_response(&bad_count, "2025001", "2025-2026", "2").is_err());

        assert!(parse_master_exam_response(&valid, "9999999", "2025-2026", "2").is_err());
        assert!(parse_master_exam_response(&valid, "2025001", "2025-2026", "1").is_err());

        let mut bad_date = valid.clone();
        bad_date["data"]["items"][0]["ExamTime"] = json!("2026-02-31 14:00-16:00");
        assert!(parse_master_exam_response(&bad_date, "2025001", "2025-2026", "2").is_err());

        let mut bad_ret = valid;
        bad_ret["ret"] = json!(1);
        assert!(parse_master_exam_response(&bad_ret, "2025001", "2025-2026", "2").is_err());
    }
}
