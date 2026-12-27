use std::sync::OnceLock;

use regex::Regex;
use serde_json::{json, Value};
use zeroize::Zeroizing;

use crate::crypto::SecretCredentials;
use crate::models::{CourseItem, IwutError, LabCaptcha};

const LAB_API_BASE: &str = "https://syjx.whut.edu.cn/api/minipro";
const MAX_WEEK: i64 = 25;

static LAB_TIME_RE: OnceLock<Regex> = OnceLock::new();

pub async fn fetch_lab_captcha(client: &reqwest::Client) -> Result<LabCaptcha, IwutError> {
    let http_resp = client
        .get(format!("{LAB_API_BASE}/captcha"))
        .header("X-Requested-With", "XMLHttpRequest")
        .send()
        .await
        .map_err(|e| IwutError::Network { detail: e.to_string() })?;
    if !http_resp.status().is_success() {
        return Err(IwutError::Network {
            detail: format!("lab captcha HTTP {}", http_resp.status()),
        });
    }
    let resp: Value = http_resp
        .json()
        .await
        .map_err(|e| IwutError::Parse { detail: e.to_string() })?;

    if resp["code"].as_i64() != Some(200) {
        return Err(IwutError::Network {
            detail: resp["message"].as_str().unwrap_or("captcha failed").into(),
        });
    }

    Ok(LabCaptcha {
        key: resp["data"]["captcha_key"].as_str().unwrap_or_default().into(),
        image_data_uri: resp["data"]["captcha_image"].as_str().unwrap_or_default().into(),
    })
}

pub async fn fetch_lab_courses(
    client: &reqwest::Client,
    creds: &SecretCredentials,
    captcha_key: &str,
    captcha_code: &str,
    term_start_date: &str,
) -> Result<Vec<CourseItem>, IwutError> {
    let login_http = client
        .post(format!("{LAB_API_BASE}/login"))
        .header("X-Requested-With", "XMLHttpRequest")
        .json(&json!({
            "type": "student",
            "student_number": creds.username,
            "password": creds.password,
            "captcha": captcha_code,
            "captcha_key": captcha_key,
        }))
        .send()
        .await
        .map_err(|e| IwutError::Network { detail: e.to_string() })?;
    if !login_http.status().is_success() {
        return Err(IwutError::Network {
            detail: format!("lab login HTTP {}", login_http.status()),
        });
    }
    let login_resp: Value = login_http
        .json()
        .await
        .map_err(|e| IwutError::Parse { detail: e.to_string() })?;

    if login_resp["code"].as_i64() != Some(200) {
        return Err(IwutError::InvalidCredentials);
    }

    let raw_token = login_resp["data"]["access_token"]
        .as_str()
        .ok_or(IwutError::InvalidCredentials)?;
    // RAII Zeroizing ensures the Bearer token is overwritten even on early `?` returns
    let auth_header = Zeroizing::new(if raw_token.starts_with("Bearer ") {
        raw_token.to_string()
    } else {
        format!("Bearer {raw_token}")
    });

    let terms_resp: Value = client
        .post(format!("{LAB_API_BASE}/term_list"))
        .header("Authorization", auth_header.as_str())
        .json(&json!({}))
        .send()
        .await
        .map_err(|e| IwutError::Network { detail: e.to_string() })?
        .json()
        .await
        .map_err(|e| IwutError::Parse { detail: e.to_string() })?;

    let active_term_id = terms_resp["data"]
        .as_array()
        .and_then(|arr| arr.iter().find(|t| t["is_on"].as_i64() == Some(1)))
        .and_then(|t| t["id"].as_i64())
        .ok_or_else(|| IwutError::Parse {
            detail: "no active lab term".into(),
        })?;

    let projects_resp: Value = client
        .post(format!("{LAB_API_BASE}/student/experimental_projects_list"))
        .header("Authorization", auth_header.as_str())
        .json(&json!({ "term_id": active_term_id, "check_status": 0 }))
        .send()
        .await
        .map_err(|e| IwutError::Network { detail: e.to_string() })?
        .json()
        .await
        .map_err(|e| IwutError::Parse { detail: e.to_string() })?;

    let mut courses = Vec::new();
    if let Some(items) = projects_resp["data"].as_array() {
        for item in items {
            let class_time = item["class_time"].as_str().unwrap_or_default();
            let Some((week, day, section_start, section_end)) =
                parse_lab_class_time(class_time, term_start_date)
            else {
                continue;
            };

            let teachers = item["teacher_name"]
                .as_array()
                .map(|a| {
                    a.iter()
                        .filter_map(|v| v.as_str())
                        .collect::<Vec<_>>()
                        .join(", ")
                })
                .unwrap_or_default();
            let room = item["experimental_field_location"]
                .as_str()
                .filter(|s| !s.is_empty())
                .or_else(|| item["experimental_field_name"].as_str())
                .unwrap_or_default()
                .to_string();

            courses.push(CourseItem {
                name: item["project_name"]
                    .as_str()
                    .or_else(|| item["name"].as_str())
                    .unwrap_or_default()
                    .to_string(),
                room,
                teacher: teachers,
                day_of_week: day,
                section_start,
                section_end,
                week_start: week,
                week_end: week,
                start_time: None,
                end_time: None,
                time_mode: "sections".into(),
                note: None,
                seat: None,
                source: "lab".into(),
            });
        }
    }

    Ok(courses)
}

fn label_to_section(label: &str) -> Option<u8> {
    let trimmed = label.trim();
    if let Some(inner) = trimmed.strip_prefix('第').and_then(|s| s.strip_suffix('节')) {
        let n: u8 = inner.parse().ok()?;
        return match n {
            1..=5 => Some(n),
            6..=10 => Some(n + 2),
            11..=13 => Some(n + 3),
            _ => None,
        };
    }
    if let Some(rest) = trimmed.strip_prefix("中课") {
        return Some(if rest == "2" { 7 } else { 6 });
    }
    if trimmed.starts_with("晚课") {
        return Some(13);
    }
    None
}

fn parse_ymd_days(date: &str) -> Option<i64> {
    let date_only = date.split_whitespace().next()?;
    let mut parts = date_only.split('-');
    let y: i64 = parts.next()?.parse().ok()?;
    let m: i64 = parts.next()?.parse().ok()?;
    let d: i64 = parts.next()?.parse().ok()?;
    if !(1..=12).contains(&m) || !(1..=31).contains(&d) {
        return None;
    }
    let y_adj = if m <= 2 { y - 1 } else { y };
    let era = if y_adj >= 0 { y_adj } else { y_adj - 399 } / 400;
    let yoe = y_adj - era * 400;
    let mp = if m > 2 { m - 3 } else { m + 9 };
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    Some(era * 146097 + doe - 719468)
}

fn parse_lab_class_time(class_time: &str, term_start_date: &str) -> Option<(u8, u8, u8, u8)> {
    let re = LAB_TIME_RE
        .get_or_init(|| Regex::new(r"^(\d{4}-\d{1,2}-\d{1,2})\s+([^(]+)\(").expect("regex"));
    let caps = re.captures(class_time.trim())?;
    let date_days = parse_ymd_days(caps.get(1)?.as_str())?;
    let term_days = parse_ymd_days(term_start_date)?;
    let diff = date_days - term_days;
    if diff < 0 {
        return None;
    }
    let week = diff / 7 + 1;
    if !(1..=MAX_WEEK).contains(&week) {
        return None;
    }
    let day = ((date_days + 3).rem_euclid(7) + 1) as u8;
    let labels: Vec<&str> = caps.get(2)?.as_str().trim().split('-').collect();
    let start = label_to_section(labels.first()?)?;
    let end = label_to_section(labels.last()?)?;
    if end < start {
        return None;
    }
    Some((week as u8, day, start, end))
}
