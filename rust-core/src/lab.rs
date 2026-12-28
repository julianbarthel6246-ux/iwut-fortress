use std::sync::OnceLock;

use regex::Regex;
use serde_json::{json, Value};
use zeroize::Zeroizing;

use crate::crypto::SecretCredentials;
use crate::models::{CourseItem, IwutError, LabCaptcha};
use crate::time::{
    map_13_to_16_section, parse_hhmm_minutes, parse_ymd_days, section_range_from_time_range,
    MAX_WEEK,
};
use crate::tls::{send_whut_json, TlsPolicyFailureSlot};

const LAB_API_BASE: &str = "https://syjx.whut.edu.cn/api/minipro";

static LAB_TIME_RE: OnceLock<Regex> = OnceLock::new();

fn check_lab_response(
    mut resp: Value,
    label: &str,
    invalid_creds_on_reject: bool,
) -> Result<Value, IwutError> {
    if resp["status"].as_str() != Some("success") || resp["code"].as_i64() != Some(200) {
        let message = resp["message"]
            .as_str()
            .map(str::trim)
            .filter(|s| !s.is_empty());
        if invalid_creds_on_reject {
            if let Some(msg) = message {
                if msg.contains("验证码") || msg.to_ascii_lowercase().contains("captcha") {
                    return Err(IwutError::Parse {
                        detail: msg.to_string(),
                    });
                }
            }
            return Err(IwutError::InvalidCredentials);
        }
        return Err(IwutError::Network {
            detail: message.unwrap_or(label).to_string(),
        });
    }
    Ok(resp["data"].take())
}

async fn lab_request(
    client: &reqwest::Client,
    req: reqwest::RequestBuilder,
    policy_failure: &TlsPolicyFailureSlot,
    label: &str,
    invalid_creds_on_reject: bool,
) -> Result<Value, IwutError> {
    let resp = send_whut_json(
        client,
        req.header("X-Requested-With", "XMLHttpRequest"),
        policy_failure,
        label,
    )
    .await?;
    check_lab_response(resp, label, invalid_creds_on_reject)
}

pub async fn fetch_lab_captcha(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
) -> Result<LabCaptcha, IwutError> {
    let data = lab_request(
        client,
        client.get(format!("{LAB_API_BASE}/captcha")),
        policy_failure,
        "lab captcha",
        false,
    )
    .await?;
    Ok(LabCaptcha {
        key: data["captcha_key"].as_str().unwrap_or_default().into(),
        image_data_uri: data["captcha_image"].as_str().unwrap_or_default().into(),
    })
}

pub async fn fetch_lab_courses(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
    creds: &SecretCredentials,
    captcha_key: &str,
    captcha_code: &str,
    term_start_date: &str,
) -> Result<Vec<CourseItem>, IwutError> {
    let login_data = lab_request(
        client,
        client.post(format!("{LAB_API_BASE}/login")).json(&json!({
            "type": "student",
            "student_number": creds.username,
            "password": creds.password,
            "captcha": captcha_code,
            "captcha_key": captcha_key,
        })),
        policy_failure,
        "lab login",
        true,
    )
    .await?;

    let raw_token = login_data["access_token"]
        .as_str()
        .filter(|s| !s.is_empty())
        .ok_or(IwutError::InvalidCredentials)?;
    let auth_header = Zeroizing::new(if raw_token.starts_with("Bearer ") {
        raw_token.to_string()
    } else {
        format!("Bearer {raw_token}")
    });

    let terms_data = lab_request(
        client,
        client
            .post(format!("{LAB_API_BASE}/term_list"))
            .header("Authorization", auth_header.as_str())
            .json(&json!({})),
        policy_failure,
        "lab term_list",
        false,
    )
    .await?;

    let active_term_id = terms_data
        .as_array()
        .and_then(|arr| arr.iter().find(|t| t["is_on"].as_i64() == Some(1)))
        .and_then(|t| t["id"].as_i64())
        .ok_or_else(|| IwutError::Parse {
            detail: "no active lab term".into(),
        })?;

    let projects_data = lab_request(
        client,
        client
            .post(format!("{LAB_API_BASE}/student/experimental_projects_list"))
            .header("Authorization", auth_header.as_str())
            .json(&json!({ "term_id": active_term_id, "check_status": 0 })),
        policy_failure,
        "lab experimental_projects_list",
        false,
    )
    .await?;

    let items = projects_data.as_array().map(Vec::as_slice).unwrap_or(&[]);
    Ok(parse_lab_projects(items, term_start_date))
}

pub fn parse_lab_projects(projects: &[Value], term_start_date: &str) -> Vec<CourseItem> {
    let mut courses = Vec::new();
    for item in projects {
        let name = item["name"].as_str().unwrap_or_default().trim();
        if name.is_empty() {
            continue;
        }
        let class_time = item["class_time"].as_str().unwrap_or_default();
        let Some((week, day_of_week, section_start, section_end, start_time, end_time)) =
            parse_lab_class_time(class_time, term_start_date)
        else {
            continue;
        };

        let teacher = match &item["teacher_name"] {
            Value::Array(arr) => arr
                .iter()
                .filter_map(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .collect::<Vec<_>>()
                .join("、"),
            Value::String(s) => s.trim().to_string(),
            _ => String::new(),
        };
        let room = item["experimental_field_location"]
            .as_str()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .or_else(|| item["experimental_field_name"].as_str().map(str::trim))
            .unwrap_or_default()
            .to_string();
        let note = item["project_name"]
            .as_str()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let seat = item["seat_number"]
            .as_i64()
            .and_then(|v| i32::try_from(v).ok());

        courses.push(CourseItem {
            name: name.to_string(),
            room,
            teacher,
            day_of_week,
            section_start,
            section_end,
            week_start: week,
            week_end: week,
            start_time: Some(start_time),
            end_time: Some(end_time),
            time_mode: "sections".into(),
            note,
            seat,
            source: "lab".into(),
        });
    }
    courses
}

fn label_to_section(label: &str) -> Option<u8> {
    let trimmed = label.trim();
    if let Some(inner) = trimmed.strip_prefix('第').and_then(|s| s.strip_suffix('节')) {
        return inner.parse::<u8>().ok().and_then(map_13_to_16_section);
    }
    if let Some(rest) = trimmed.strip_prefix("中课") {
        if rest.is_empty() || (rest.len() == 1 && rest.bytes().all(|b| b.is_ascii_digit())) {
            return Some(if rest == "2" { 7 } else { 6 });
        }
    }
    if let Some(rest) = trimmed.strip_prefix("晚课") {
        if rest.is_empty() || (rest.len() == 1 && rest.bytes().all(|b| b.is_ascii_digit())) {
            return Some(13);
        }
    }
    None
}

fn parse_lab_class_time(
    class_time: &str,
    term_start_date: &str,
) -> Option<(u8, u8, u8, u8, String, String)> {
    let re = LAB_TIME_RE.get_or_init(|| {
        Regex::new(r"^(\d{4}-\d{1,2}-\d{1,2})\s+(.*?)\((\d{1,2}:\d{2})-(\d{1,2}:\d{2})\)")
            .expect("valid lab time regex")
    });
    let caps = re.captures(class_time.trim())?;
    let date_days = parse_ymd_days(caps.get(1)?.as_str())?;
    let term_days = parse_ymd_days(term_start_date)?;
    let diff = date_days - term_days;
    if diff < 0 {
        return None;
    }
    let week = diff / 7 + 1;
    if !(1..=i64::from(MAX_WEEK)).contains(&week) {
        return None;
    }
    let day = ((date_days + 3).rem_euclid(7) + 1) as u8;
    let start_min = parse_hhmm_minutes(&caps[3])?;
    let end_min = parse_hhmm_minutes(&caps[4])?;
    if end_min <= start_min {
        return None;
    }

    let labels: Vec<&str> = caps.get(2)?.as_str().trim().split('-').collect();
    let label_range = match (labels.first(), labels.last()) {
        (Some(&s), Some(&e)) => match (label_to_section(s), label_to_section(e)) {
            (Some(ss), Some(se)) if se >= ss => Some((ss, se)),
            _ => None,
        },
        _ => None,
    };
    let (section_start, section_end) =
        label_range.or_else(|| section_range_from_time_range(start_min, end_min))?;

    Some((
        week as u8,
        day,
        section_start,
        section_end,
        format!("{:02}:{:02}", start_min / 60, start_min % 60),
        format!("{:02}:{:02}", end_min / 60, end_min % 60),
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn test_lab_parser_maps_course_name_project_note_seat_and_time_range_fallback() {
        let projects = vec![
            json!({
                "name": "大学物理实验",
                "project_name": "迈克尔逊干涉仪",
                "seat_number": 12,
                "teacher_name": ["张老师", "李老师"],
                "experimental_field_location": "理学院301",
                "experimental_field_name": "光学实验室",
                "class_time": "2026-03-05 第6节-第9节(14:00-17:30)"
            }),
            json!({
                "name": "电路实验",
                "project_name": "自由设计",
                "seat_number": null,
                "teacher_name": "王老师",
                "experimental_field_location": "",
                "experimental_field_name": "电工电子中心",
                "class_time": "2026-03-09 自由实验(8:00-10:40)"
            }),
            json!({
                "name": "无效日期实验",
                "project_name": "越界日期",
                "class_time": "2026-02-31 第1节-第2节(08:00-09:35)"
            }),
            json!({
                "name": "   ",
                "project_name": "无课程名",
                "class_time": "2026-03-05 第1节-第2节(08:00-09:35)"
            }),
        ];

        let courses = parse_lab_projects(&projects, "2026-03-02");
        assert_eq!(courses.len(), 2);
        assert_eq!(
            courses[0],
            CourseItem {
                name: "大学物理实验".into(),
                room: "理学院301".into(),
                teacher: "张老师、李老师".into(),
                day_of_week: 4,
                section_start: 8,
                section_end: 11,
                week_start: 1,
                week_end: 1,
                start_time: Some("14:00".into()),
                end_time: Some("17:30".into()),
                time_mode: "sections".into(),
                note: Some("迈克尔逊干涉仪".into()),
                seat: Some(12),
                source: "lab".into(),
            }
        );
        assert_eq!(courses[1].name, "电路实验");
        assert_eq!(courses[1].note.as_deref(), Some("自由设计"));
        assert_eq!(courses[1].seat, None);
        assert_eq!(courses[1].teacher, "王老师");
        assert_eq!(courses[1].room, "电工电子中心");
        assert_eq!(courses[1].week_start, 2);
        assert_eq!(courses[1].day_of_week, 1);
        assert_eq!(courses[1].section_start, 1);
        assert_eq!(courses[1].section_end, 3);
        assert_eq!(courses[1].start_time.as_deref(), Some("08:00"));
        assert_eq!(courses[1].end_time.as_deref(), Some("10:40"));
    }

    #[test]
    fn test_lab_login_captcha_error_clarity_and_inverted_time_rejection() {
        let captcha_cn = json!({ "status": "error", "code": 400, "message": "验证码错误" });
        assert!(matches!(
            check_lab_response(captcha_cn, "lab login", true),
            Err(IwutError::Parse { ref detail }) if detail == "验证码错误"
        ));

        let captcha_en = json!({ "status": "error", "code": 400, "message": "Invalid Captcha" });
        assert!(matches!(
            check_lab_response(captcha_en, "lab login", true),
            Err(IwutError::Parse { ref detail }) if detail == "Invalid Captcha"
        ));

        let bad_pw = json!({ "status": "error", "code": 401, "message": "用户名或密码错误" });
        assert!(matches!(
            check_lab_response(bad_pw, "lab login", true),
            Err(IwutError::InvalidCredentials)
        ));

        // Inverted or zero-duration times must be rejected even when section labels are valid.
        assert_eq!(
            parse_lab_class_time("2026-03-05 第6节-第9节(17:30-14:00)", "2026-03-02"),
            None
        );
        assert_eq!(
            parse_lab_class_time("2026-03-05 第6节-第9节(14:00-14:00)", "2026-03-02"),
            None
        );
    }
}
