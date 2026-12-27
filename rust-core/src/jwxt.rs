use std::sync::OnceLock;

use regex::Regex;
use serde_json::Value;

use crate::cas::cas_login_for_service;
use crate::crypto::{generate_synthetic_visitor_id, SecretCredentials};
use crate::models::{CourseItem, ExamItem, GradeItem, IwutError, TermSchedule};
use crate::tls::PinFailureSlot;

const BACHELOR_HOME_SERVICE: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/homeapp/index.do?forceCas=1";
const GRADE_SERVICE: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/cjcx/*default/index.do?forceCas=1";
const EXAM_SERVICE: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/wdkwapp/*default/index.do?forceCas=1";
const MAX_GRADE_PAGES: usize = 50;

static WEEK_MASK_RE: OnceLock<Regex> = OnceLock::new();

async fn send_json(req: reqwest::RequestBuilder, label: &str) -> Result<Value, IwutError> {
    let resp = req.send().await.map_err(|e| IwutError::Network {
        detail: format!("{label} failed: {e}"),
    })?;
    if !resp.status().is_success() {
        return Err(IwutError::Network {
            detail: format!("{label} returned HTTP {}", resp.status()),
        });
    }
    resp.json().await.map_err(|e| IwutError::Parse {
        detail: format!("{label} JSON parse failed: {e}"),
    })
}

pub async fn fetch_bachelor_schedule(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    creds: &SecretCredentials,
) -> Result<TermSchedule, IwutError> {
    let visitor_id = generate_synthetic_visitor_id();
    let mut pending_sms = None;
    cas_login_for_service(
        client,
        pin_failure,
        creds,
        &visitor_id,
        BACHELOR_HOME_SERVICE,
        &mut pending_sms,
    )
    .await?;

    let role_resp = client
        .post("https://jwxt.whut.edu.cn/jwapp/sys/homeapp/api/home/changeAppRole.do?appRole=ef212c48c8f84be79acbd9d81b090f51")
        .header("Content-Type", "application/x-www-form-urlencoded")
        .send()
        .await
        .map_err(|e| IwutError::Network { detail: format!("changeAppRole failed: {e}") })?;
    if !role_resp.status().is_success() {
        return Err(IwutError::Network {
            detail: format!("changeAppRole returned HTTP {}", role_resp.status()),
        });
    }

    let user_json = send_json(
        client
            .get("https://jwxt.whut.edu.cn/jwapp/sys/homeapp/api/home/currentUser.do")
            .header("Fetch-Api", "true"),
        "currentUser.do",
    )
    .await?;

    let datas = &user_json["datas"];
    let student_id = datas["userId"].as_str().unwrap_or_default().trim().to_string();
    let term_code = datas["welcomeInfo"]["xnxqdm"]
        .as_str()
        .unwrap_or_default()
        .trim()
        .to_string();

    if student_id.is_empty() || term_code.is_empty() {
        return Err(IwutError::Parse {
            detail: "missing userId or xnxqdm in currentUser.do".into(),
        });
    }

    let kcb_json = send_json(
        client
            .post("https://jwxt.whut.edu.cn/jwapp/sys/kcbcxby/modules/xskcb/cxxskcb.do")
            .header("X-Requested-With", "XMLHttpRequest")
            .form(&[("XH", student_id.as_str()), ("XNXQDM", term_code.as_str())]),
        "cxxskcb.do",
    )
    .await?;

    let rows = kcb_json["datas"]["cxxskcb"]["rows"]
        .as_array()
        .ok_or_else(|| IwutError::Parse {
            detail: "missing cxxskcb.rows".into(),
        })?;

    let week_re = WEEK_MASK_RE.get_or_init(|| Regex::new("1+").expect("valid static regex"));
    let mut courses = Vec::new();
    for row in rows {
        let mask = row["SKZC"].as_str().unwrap_or_default();
        for mat in week_re.find_iter(mask) {
            courses.push(CourseItem {
                name: clean_str(&row["KCM"]),
                room: clean_str(&row["JASMC"]),
                teacher: clean_str(&row["SKJS"]),
                day_of_week: parse_u8(&row["SKXQ"]),
                section_start: parse_u8(&row["KSJC"]),
                section_end: parse_u8(&row["JSJC"]),
                week_start: (mat.start() + 1) as u8,
                week_end: mat.end() as u8,
                start_time: None,
                end_time: None,
                time_mode: "sections".into(),
                note: None,
                seat: None,
                source: "bachelor".into(),
            });
        }
    }

    let term_start_date = fetch_term_start_date(client, &term_code)
        .await
        .unwrap_or_default();

    Ok(TermSchedule {
        student_id,
        term_code,
        term_start_date,
        courses,
    })
}

async fn fetch_term_start_date(client: &reqwest::Client, term_code: &str) -> Option<String> {
    let parts: Vec<&str> = term_code.split('-').collect();
    if parts.len() < 3 {
        return None;
    }
    let xn = format!("{}-{}", parts[0], parts[1]);
    let xq = parts[2];
    let resp = send_json(
        client
            .post("https://jwxt.whut.edu.cn/jwapp/sys/kcbcxby/modules/xskcb/cxxljc.do")
            .header("X-Requested-With", "XMLHttpRequest")
            .form(&[("XN", xn.as_str()), ("XQ", xq)]),
        "cxxljc.do",
    )
    .await
    .ok()?;
    let raw = resp["datas"]["cxxljc"]["rows"][0]["XQKSRQ"].as_str()?;
    Some(raw.split_whitespace().next().unwrap_or_default().to_string())
}

pub async fn fetch_bachelor_grades(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    creds: &SecretCredentials,
) -> Result<Vec<GradeItem>, IwutError> {
    let visitor_id = generate_synthetic_visitor_id();
    let mut pending_sms = None;
    cas_login_for_service(
        client,
        pin_failure,
        creds,
        &visitor_id,
        GRADE_SERVICE,
        &mut pending_sms,
    )
    .await?;

    let query_setting = r#"[{"name":"SFYX","caption":"是否有效","linkOpt":"AND","builderList":"cbl_m_List","builder":"m_value_equal","value":"1","value_display":"是"},{"name":"SHOWMAXCJ","caption":"显示最高成绩","linkOpt":"AND","builderList":"cbl_String","builder":"equal","value":0,"value_display":"否"}]"#;

    let mut page_number: usize = 1;
    let mut fetched_raw_count: usize = 0;
    let mut results = Vec::new();
    let mut total_size: usize = usize::MAX;

    while fetched_raw_count < total_size && page_number <= MAX_GRADE_PAGES {
        let page_str = page_number.to_string();
        let json = send_json(
            client
                .post("https://jwxt.whut.edu.cn/jwapp/sys/cjcx/modules/cjcx/xscjcx.do")
                .header("X-Requested-With", "XMLHttpRequest")
                .form(&[
                    ("querySetting", query_setting),
                    ("*json", "1"),
                    ("*order", "-XNXQDM,-KCH,-KXH"),
                    ("pageSize", "100"),
                    ("pageNumber", page_str.as_str()),
                ]),
            "xscjcx.do",
        )
        .await?;

        let page = &json["datas"]["xscjcx"];
        let rows = page["rows"].as_array().ok_or_else(|| IwutError::Parse {
            detail: "missing xscjcx.rows".into(),
        })?;
        total_size = page["totalSize"].as_u64().unwrap_or(rows.len() as u64) as usize;
        if rows.is_empty() {
            break;
        }
        fetched_raw_count += rows.len();

        for row in rows {
            let term = clean_str(&row["XNXQDM_DISPLAY"]);
            let course_name = clean_str(&row["KCM"]);
            let course_code = clean_str(&row["XSKCH"]);
            let retake_label = clean_str(&row["CXCKDM_DISPLAY"]);
            if term.is_empty() || (course_name.is_empty() && course_code.is_empty()) {
                continue;
            }
            let id = format!(
                "{}|{}|{}",
                term,
                if course_code.is_empty() { &course_name } else { &course_code },
                retake_label
            );
            results.push(GradeItem {
                id,
                term,
                course_name,
                course_code,
                course_nature: clean_str(&row["KCXZDM_DISPLAY"]),
                total_score: clean_str(&row["ZCJ"]),
                credits: clean_str(&row["XF"]),
                grade_point: None,
                retake_label,
            });
        }

        page_number += 1;
    }

    Ok(results)
}

pub async fn fetch_bachelor_exams(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    creds: &SecretCredentials,
    term_code: &str,
) -> Result<Vec<ExamItem>, IwutError> {
    let visitor_id = generate_synthetic_visitor_id();
    let mut pending_sms = None;
    cas_login_for_service(
        client,
        pin_failure,
        creds,
        &visitor_id,
        EXAM_SERVICE,
        &mut pending_sms,
    )
    .await?;

    let json = send_json(
        client
            .post("https://jwxt.whut.edu.cn/jwapp/sys/wdkwapp/api/wdks/queryMyExamArrangeMent.do")
            .header("X-Requested-With", "XMLHttpRequest")
            .form(&[("XNXQDM", term_code)]),
        "queryMyExamArrangeMent.do",
    )
    .await?;

    let mut exams = Vec::new();
    for (field, arranged) in [("arranged", true), ("notArranged", false)] {
        if let Some(arr) = json[field].as_array() {
            for row in arr {
                let course_name = clean_str(&row["KCM"]);
                let course_code = clean_str(&row["KCH"]);
                if course_name.is_empty() && course_code.is_empty() {
                    continue;
                }
                exams.push(ExamItem {
                    id: String::new(),
                    course_name,
                    course_code,
                    sequence: String::new(),
                    raw_status: String::new(),
                    date: String::new(),
                    start_time: String::new(),
                    end_time: String::new(),
                    start_at: String::new(),
                    end_at: String::new(),
                    location: clean_str(&row["JASMC"]),
                    seat: clean_str(&row["ZWH"]),
                    teacher: String::new(),
                    description: clean_str(&row["KSSJMS"]),
                    arranged,
                });
            }
        }
    }

    Ok(exams)
}

fn clean_str(v: &Value) -> String {
    match v {
        Value::String(s) => {
            let t = s.trim();
            if t == "null" || t == "-" { String::new() } else { t.to_string() }
        }
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

fn parse_u8(v: &Value) -> u8 {
    match v {
        Value::Number(n) => n.as_u64().unwrap_or(0) as u8,
        Value::String(s) => s.trim().parse::<u8>().unwrap_or(0),
        _ => 0,
    }
}
