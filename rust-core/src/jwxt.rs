use std::sync::OnceLock;

use percent_encoding::utf8_percent_encode;
use regex::Regex;
use serde_json::Value;

use crate::cas::{cas_login_for_service, PendingSmsChallenge};
use crate::crypto::SecretCredentials;
use crate::models::{CourseItem, ExamItem, GradeItem, IwutError, TermSchedule};
use crate::share::URI_COMPONENT_ENCODE_SET;
use crate::time::{is_valid_ymd, parse_hhmm_minutes, MAX_SECTION, MAX_WEEK};
use crate::tls::{send_whut_json, send_whut_request, TlsPolicyFailureSlot};

const BACHELOR_HOME_SERVICE: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/homeapp/index.do?forceCas=1";
const GRADE_SERVICE: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/cjcx/*default/index.do?forceCas=1";
const EXAM_SERVICE: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/wdkwapp/*default/index.do?forceCas=1";
const EXAM_REFERER_URL: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/wdkwapp/*default/index.do";
const CHANGE_ROLE_URL: &str = "https://jwxt.whut.edu.cn/jwapp/sys/homeapp/api/home/changeAppRole.do?appRole=ef212c48c8f84be79acbd9d81b090f51";
const CURRENT_USER_URL: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/homeapp/api/home/currentUser.do";
const COURSE_LIST_URL: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/kcbcxby/modules/xskcb/cxxskcb.do";
const TERM_START_URL: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/kcbcxby/modules/xskcb/cxxljc.do";
const GRADE_LIST_URL: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/cjcx/modules/cjcx/xscjcx.do";
const EXAM_LIST_URL: &str =
    "https://jwxt.whut.edu.cn/jwapp/sys/wdkwapp/api/wdks/queryMyExamArrangeMent.do";
const MAX_GRADE_PAGES: usize = 50;

static WEEK_MASK_RE: OnceLock<Regex> = OnceLock::new();
static CN_EXAM_TIME_RE: OnceLock<Regex> = OnceLock::new();
static ISO_EXAM_TIME_RE: OnceLock<Regex> = OnceLock::new();

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ParsedExamTime {
    pub date: String,
    pub start_time: String,
    pub end_time: String,
    pub start_at: String,
    pub end_at: String,
}

pub fn parse_exam_time(raw: &str, strict_calendar: bool) -> ParsedExamTime {
    let text = raw.trim();
    if text.is_empty() || text == "null" || text == "-" {
        return ParsedExamTime::default();
    }
    let cn_re = CN_EXAM_TIME_RE.get_or_init(|| {
        Regex::new(r"^(\d{4})年(\d{1,2})月(\d{1,2})日\s+(\d{1,2}:\d{2})-(\d{1,2}:\d{2})")
            .expect("valid CN exam time regex")
    });
    let iso_re = ISO_EXAM_TIME_RE.get_or_init(|| {
        Regex::new(r"^(\d{4})-(\d{1,2})-(\d{1,2})(?:\[[^\]]+\])?\s+(\d{1,2}:\d{2})-(\d{1,2}:\d{2})")
            .expect("valid ISO exam time regex")
    });
    let Some(caps) = cn_re.captures(text).or_else(|| iso_re.captures(text)) else {
        return ParsedExamTime::default();
    };
    let (Ok(year), Ok(month), Ok(day)) = (
        caps[1].parse::<i32>(),
        caps[2].parse::<u32>(),
        caps[3].parse::<u32>(),
    ) else {
        return ParsedExamTime::default();
    };
    if !is_valid_ymd(year, month, day) {
        return ParsedExamTime::default();
    }
    let (Some(start_min), Some(end_min)) =
        (parse_hhmm_minutes(&caps[4]), parse_hhmm_minutes(&caps[5]))
    else {
        return ParsedExamTime::default();
    };
    if strict_calendar && (caps.get(0).map(|m| m.as_str()) != Some(text) || start_min >= end_min) {
        return ParsedExamTime::default();
    }
    let date = format!("{year:04}-{month:02}-{day:02}");
    let start_time = format!("{:02}:{:02}", start_min / 60, start_min % 60);
    let end_time = format!("{:02}:{:02}", end_min / 60, end_min % 60);
    ParsedExamTime {
        start_at: format!("{date}T{start_time}:00+08:00"),
        end_at: format!("{date}T{end_time}:00+08:00"),
        date,
        start_time,
        end_time,
    }
}

pub fn parse_bachelor_course_rows(rows: &[Value]) -> Vec<CourseItem> {
    let week_re = WEEK_MASK_RE.get_or_init(|| Regex::new("1+").expect("valid week mask regex"));
    let mut courses = Vec::new();
    for row in rows {
        let name = clean_str(&row["KCM"]);
        let day_of_week = parse_u8(&row["SKXQ"]);
        let section_start = parse_u8(&row["KSJC"]);
        let section_end = parse_u8(&row["JSJC"]);
        if name.is_empty()
            || !(1..=7).contains(&day_of_week)
            || !(1..=MAX_SECTION).contains(&section_start)
            || !(section_start..=MAX_SECTION).contains(&section_end)
        {
            continue;
        }
        let room = clean_str(&row["JASMC"]);
        let teacher = clean_str(&row["SKJS"]);
        let mask = row["SKZC"].as_str().unwrap_or_default();
        for mat in week_re.find_iter(mask) {
            let ws = mat.start() + 1;
            let we = mat.end();
            if !(1..=usize::from(MAX_WEEK)).contains(&ws)
                || !(ws..=usize::from(MAX_WEEK)).contains(&we)
            {
                continue;
            }
            courses.push(CourseItem {
                name: name.clone(),
                room: room.clone(),
                teacher: teacher.clone(),
                day_of_week,
                section_start,
                section_end,
                week_start: ws as u8,
                week_end: we as u8,
                start_time: None,
                end_time: None,
                time_mode: "sections".into(),
                note: None,
                seat: None,
                source: "imported".into(),
            });
        }
    }
    courses
}

pub fn parse_bachelor_grade_rows(rows: &[Value]) -> Vec<GradeItem> {
    let mut results = Vec::new();
    for row in rows {
        let term = clean_str(&row["XNXQDM_DISPLAY"]);
        let course_name = clean_str(&row["KCM"]);
        let course_code = clean_str(&row["XSKCH"]);
        if term.is_empty() || (course_name.is_empty() && course_code.is_empty()) {
            continue;
        }
        let retake_label = clean_str(&row["CXCKDM_DISPLAY"]);
        let key = if course_code.is_empty() {
            course_name.as_str()
        } else {
            course_code.as_str()
        };
        let id = [term.as_str(), key, retake_label.as_str()]
            .into_iter()
            .map(|part| utf8_percent_encode(part, URI_COMPONENT_ENCODE_SET).to_string())
            .collect::<Vec<_>>()
            .join("|");
        results.push(GradeItem {
            id,
            term,
            course_name,
            course_code,
            course_nature: clean_str(&row["KCXZDM_DISPLAY"]),
            total_score: clean_str(&row["ZCJ"]),
            credits: clean_str(&row["XF"]),
            grade_point: parse_opt_f64(&row["JD"]),
            retake_label,
        });
    }
    results
}

fn extract_bachelor_exam_container(json: &Value) -> Option<&Value> {
    if json.is_object() && (json.get("arranged").is_some() || json.get("notArranged").is_some()) {
        return Some(json);
    }
    for root_key in ["datas", "data"] {
        if let Some(root) = json.get(root_key).and_then(Value::as_object) {
            if let Some(nested) = root.get("queryMyExamArrangeMent") {
                if nested.is_object() {
                    return Some(nested);
                }
            }
            if root.contains_key("arranged") || root.contains_key("notArranged") {
                return json.get(root_key);
            }
        }
    }
    None
}

fn extract_exam_array(container: &Value, key: &str) -> Result<Option<Vec<Value>>, IwutError> {
    match container.get(key) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Array(arr)) => Ok(Some(arr.clone())),
        Some(Value::String(s)) => {
            let trimmed = s.trim();
            if trimmed.is_empty() {
                return Ok(None);
            }
            match serde_json::from_str::<Value>(trimmed) {
                Ok(Value::Array(arr)) => Ok(Some(arr)),
                _ => Err(IwutError::Parse {
                    detail: format!("invalid {key} string array in exam response"),
                }),
            }
        }
        Some(_) => Err(IwutError::Parse {
            detail: format!("invalid {key} field in exam response"),
        }),
    }
}

fn parse_bachelor_exam_row_time(row: &Value) -> ParsedExamTime {
    let summary_time = parse_exam_time(&clean_str(&row["KSSJMS"]), false);
    if !summary_time.date.is_empty() {
        return summary_time;
    }
    let ksrq = clean_str(&row["KSRQ"]).replace('.', "-");
    if ksrq.is_empty() {
        return ParsedExamTime::default();
    }
    let kssj = clean_str(&row["KSSJ"]);
    let jssj = clean_str(&row["JSSJ"]);
    let combined = if kssj.contains('-') {
        format!("{ksrq} {kssj}")
    } else if !kssj.is_empty() && !jssj.is_empty() {
        format!("{ksrq} {kssj}-{jssj}")
    } else {
        return ParsedExamTime::default();
    };
    parse_exam_time(&combined, false)
}

pub fn parse_bachelor_exam_response(json: &Value) -> Result<Vec<ExamItem>, IwutError> {
    if let Some(code_val) = json.get("code") {
        let code_str = match code_val {
            Value::String(s) => s.trim().to_string(),
            Value::Number(n) => n.to_string(),
            _ => String::new(),
        };
        if !code_str.is_empty() && !matches!(code_str.as_str(), "0" | "200") {
            let msg = clean_str(&json["msg"]);
            let message = if msg.is_empty() {
                clean_str(&json["message"])
            } else {
                msg
            };
            let detail = if message.is_empty() {
                format!("exam response returned error code {code_str}")
            } else {
                message
            };
            return Err(IwutError::Parse { detail });
        }
    }

    let container = extract_bachelor_exam_container(json).ok_or_else(|| IwutError::Parse {
        detail: "missing arranged array in exam response".into(),
    })?;
    let arranged_opt = extract_exam_array(container, "arranged")?;
    let not_arranged_opt = extract_exam_array(container, "notArranged")?;
    if arranged_opt.is_none() && not_arranged_opt.is_none() {
        return Err(IwutError::Parse {
            detail: "missing arranged array in exam response".into(),
        });
    }
    let arranged = arranged_opt.unwrap_or_default();
    let not_arranged = not_arranged_opt.unwrap_or_default();

    let mut arranged_exams = Vec::with_capacity(arranged.len() + not_arranged.len());
    for (idx, row) in arranged.iter().enumerate() {
        let (course_code, course_name) = require_bachelor_exam_row(row)?;
        let sequence = clean_str(&row["KXH"]);
        let idx_str = idx.to_string();
        let id = format!(
            "arr-{}",
            [
                course_code.as_str(),
                sequence.as_str(),
                course_name.as_str(),
                idx_str.as_str(),
            ]
            .into_iter()
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join("-")
        );
        let time = parse_bachelor_exam_row_time(row);
        let location = [row.get("JASMC"), row.get("KSDD"), row.get("JXDD")]
            .into_iter()
            .flatten()
            .map(clean_str)
            .find(|s| !s.is_empty())
            .unwrap_or_default();
        let description = [row.get("KSSM"), row.get("KSLXDM_DISPLAY")]
            .into_iter()
            .flatten()
            .map(clean_str)
            .find(|s| !s.is_empty())
            .unwrap_or_default();
        arranged_exams.push(ExamItem {
            id,
            course_name,
            course_code,
            sequence,
            raw_status: clean_str(&row["KSZT"]),
            date: time.date,
            start_time: time.start_time,
            end_time: time.end_time,
            start_at: time.start_at,
            end_at: time.end_at,
            location,
            seat: clean_str(&row["ZWH"]),
            teacher: clean_str(&row["SKJS"]),
            description,
            arranged: true,
        });
    }
    arranged_exams.sort_by(|a, b| match (a.start_at.is_empty(), b.start_at.is_empty()) {
        (true, true) => std::cmp::Ordering::Equal,
        (true, false) => std::cmp::Ordering::Greater,
        (false, true) => std::cmp::Ordering::Less,
        (false, false) => a.start_at.cmp(&b.start_at),
    });

    for (idx, row) in not_arranged.iter().enumerate() {
        let (course_code, course_name) = require_bachelor_exam_row(row)?;
        let idx_str = idx.to_string();
        let id = format!(
            "unarr-{}",
            [course_code.as_str(), course_name.as_str(), idx_str.as_str()]
                .into_iter()
                .filter(|s| !s.is_empty())
                .collect::<Vec<_>>()
                .join("-")
        );
        arranged_exams.push(ExamItem {
            id,
            course_name,
            course_code,
            sequence: String::new(),
            raw_status: String::new(),
            date: String::new(),
            start_time: String::new(),
            end_time: String::new(),
            start_at: String::new(),
            end_at: String::new(),
            location: String::new(),
            seat: String::new(),
            teacher: clean_str(&row["SKJS"]),
            description: String::new(),
            arranged: false,
        });
    }
    Ok(arranged_exams)
}

fn require_bachelor_exam_row(row: &Value) -> Result<(String, String), IwutError> {
    if !row.is_object() {
        return Err(IwutError::Parse {
            detail: "bachelor exam row must be an object".into(),
        });
    }
    let course_code = [row.get("KCH"), row.get("KCDM")]
        .into_iter()
        .flatten()
        .map(clean_str)
        .find(|s| !s.is_empty())
        .unwrap_or_default();
    let course_name = [row.get("KCM"), row.get("KCMC")]
        .into_iter()
        .flatten()
        .map(clean_str)
        .find(|s| !s.is_empty())
        .unwrap_or_default();
    if course_code.is_empty() && course_name.is_empty() {
        return Err(IwutError::Parse {
            detail: "bachelor exam row missing KCH and KCM".into(),
        });
    }
    Ok((course_code, course_name))
}

fn parse_current_user_json(user_json: &Value) -> (String, String) {
    let datas = &user_json["datas"];
    (
        clean_str(&datas["userId"]),
        clean_str(&datas["welcomeInfo"]["xnxqdm"]),
    )
}

async fn fetch_current_user(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
) -> Result<(String, String), IwutError> {
    let user_json = send_whut_json(
        client,
        client.get(CURRENT_USER_URL).header("Fetch-Api", "true"),
        policy_failure,
        "currentUser.do",
    )
    .await?;
    Ok(parse_current_user_json(&user_json))
}

async fn fetch_bachelor_home_user(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
    creds: Option<&SecretCredentials>,
    visitor_id: &str,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<(String, String), IwutError> {
    cas_login_for_service(
        client,
        policy_failure,
        creds,
        visitor_id,
        BACHELOR_HOME_SERVICE,
        pending_sms,
    )
    .await?;

    let role_resp = send_whut_request(
        client,
        client
            .post(CHANGE_ROLE_URL)
            .header("Content-Type", "application/x-www-form-urlencoded"),
        policy_failure,
        "changeAppRole.do",
    )
    .await?;
    if !role_resp.status().is_success() {
        return Err(IwutError::Network {
            detail: format!("changeAppRole.do returned HTTP {}", role_resp.status()),
        });
    }

    let (student_id, term_code) = fetch_current_user(client, policy_failure).await?;
    if student_id.is_empty() || term_code.is_empty() {
        return Err(IwutError::Parse {
            detail: "missing userId or xnxqdm in currentUser.do".into(),
        });
    }
    Ok((student_id, term_code))
}

pub(crate) fn verify_expected_student_id(
    student_id: &str,
    expected_student_id: Option<&str>,
) -> Result<(), IwutError> {
    if let Some(exp) = expected_student_id.map(str::trim).filter(|s| !s.is_empty()) {
        if student_id != exp {
            return Err(IwutError::Parse {
                detail: "session student_id mismatch".into(),
            });
        }
    }
    Ok(())
}

pub async fn fetch_bachelor_schedule(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
    creds: Option<&SecretCredentials>,
    visitor_id: &str,
    expected_student_id: Option<&str>,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<TermSchedule, IwutError> {
    let (student_id, term_code) = fetch_bachelor_home_user(
        client,
        policy_failure,
        creds,
        visitor_id,
        pending_sms,
    )
    .await?;
    verify_expected_student_id(&student_id, expected_student_id)?;

    let kcb_json = send_whut_json(
        client,
        client
            .post(COURSE_LIST_URL)
            .header("X-Requested-With", "XMLHttpRequest")
            .form(&[("XH", student_id.as_str()), ("XNXQDM", term_code.as_str())]),
        policy_failure,
        "cxxskcb.do",
    )
    .await?;

    let rows = kcb_json["datas"]["cxxskcb"]["rows"]
        .as_array()
        .ok_or_else(|| IwutError::Parse {
            detail: "missing cxxskcb.rows".into(),
        })?;
    let courses = parse_bachelor_course_rows(rows);
    let term_start_date = fetch_term_start_date(client, policy_failure, &term_code).await?;

    Ok(TermSchedule {
        student_id,
        term_code,
        term_start_date,
        courses,
    })
}

async fn fetch_term_start_date(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
    term_code: &str,
) -> Result<String, IwutError> {
    let parts: Vec<&str> = term_code.split('-').collect();
    if parts.len() < 3 {
        return Ok(String::new());
    }
    let xn = format!("{}-{}", parts[0], parts[1]);
    let xq = parts[2];
    match send_whut_json(
        client,
        client
            .post(TERM_START_URL)
            .header("X-Requested-With", "XMLHttpRequest")
            .form(&[("XN", xn.as_str()), ("XQ", xq)]),
        policy_failure,
        "cxxljc.do",
    )
    .await
    {
        Ok(resp) => Ok(resp["datas"]["cxxljc"]["rows"][0]["XQKSRQ"]
            .as_str()
            .and_then(|s| s.split_whitespace().next())
            .unwrap_or_default()
            .to_string()),
        Err(err @ IwutError::CertificatePinMismatch { .. })
        | Err(err @ IwutError::DisallowedHost { .. }) => Err(err),
        Err(_) => Ok(String::new()),
    }
}

pub async fn fetch_bachelor_grades(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
    creds: Option<&SecretCredentials>,
    visitor_id: &str,
    expected_student_id: Option<&str>,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<Vec<GradeItem>, IwutError> {
    cas_login_for_service(
        client,
        policy_failure,
        creds,
        visitor_id,
        GRADE_SERVICE,
        pending_sms,
    )
    .await?;

    if expected_student_id.is_some_and(|s| !s.trim().is_empty()) {
        let (student_id, _) = fetch_current_user(client, policy_failure).await?;
        verify_expected_student_id(&student_id, expected_student_id)?;
    }

    let query_setting = r#"[{"name":"SFYX","caption":"是否有效","linkOpt":"AND","builderList":"cbl_m_List","builder":"m_value_equal","value":"1","value_display":"是"},{"name":"SHOWMAXCJ","caption":"显示最高成绩","linkOpt":"AND","builderList":"cbl_String","builder":"equal","value":0,"value_display":"否"}]"#;

    let mut page_number: usize = 1;
    let mut raw_rows: Vec<Value> = Vec::new();
    let mut total_size: Option<usize> = None;
    let mut max_pages: usize = MAX_GRADE_PAGES;

    while page_number <= max_pages {
        let page_str = page_number.to_string();
        let mut json = send_whut_json(
            client,
            client
                .post(GRADE_LIST_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .form(&[
                    ("querySetting", query_setting),
                    ("*json", "1"),
                    ("*order", "-XNXQDM,-KCH,-KXH"),
                    ("pageSize", "100"),
                    ("pageNumber", page_str.as_str()),
                ]),
            policy_failure,
            "xscjcx.do",
        )
        .await?;

        let page = &mut json["datas"]["xscjcx"];
        let page_meta = total_size
            .is_none()
            .then(|| (parse_usize(&page["totalSize"]), parse_usize(&page["pageSize"])));
        let rows = page["rows"].as_array_mut().ok_or_else(|| IwutError::Parse {
            detail: "missing xscjcx.rows".into(),
        })?;
        if let Some((total_opt, page_size_opt)) = page_meta {
            let total = total_opt.unwrap_or(rows.len());
            let page_size = page_size_opt.filter(|&v| v > 0).unwrap_or(100);
            total_size = Some(total);
            max_pages = total.div_ceil(page_size).clamp(1, MAX_GRADE_PAGES);
        }
        if rows.is_empty() {
            break;
        }
        raw_rows.append(rows);
        if raw_rows.len() >= total_size.unwrap_or(0) {
            break;
        }
        page_number += 1;
    }

    if raw_rows.len() < total_size.unwrap_or(0) {
        return Err(IwutError::Parse {
            detail: "incomplete grade response".into(),
        });
    }

    Ok(parse_bachelor_grade_rows(&raw_rows))
}

async fn resolve_exam_term<F, Fut>(
    term_code: &str,
    fetch_current_term: F,
) -> Result<String, IwutError>
where
    F: FnOnce() -> Fut,
    Fut: std::future::Future<Output = Result<String, IwutError>>,
{
    let trimmed = term_code.trim();
    if trimmed.is_empty() {
        let current = fetch_current_term().await?;
        if current.is_empty() {
            return Err(IwutError::Parse {
                detail: "missing xnxqdm in currentUser.do".into(),
            });
        }
        Ok(current)
    } else {
        Ok(trimmed.to_string())
    }
}

pub async fn fetch_bachelor_exams(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
    creds: Option<&SecretCredentials>,
    visitor_id: &str,
    term_code: &str,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<Vec<ExamItem>, IwutError> {
    let resolved_term = resolve_exam_term(term_code, || async {
        let (_, current_term) = fetch_bachelor_home_user(
            client,
            policy_failure,
            creds,
            visitor_id,
            pending_sms,
        )
        .await?;
        Ok(current_term)
    })
    .await?;

    cas_login_for_service(
        client,
        policy_failure,
        creds,
        visitor_id,
        EXAM_SERVICE,
        pending_sms,
    )
    .await?;

    let json = send_whut_json(
        client,
        client
            .post(EXAM_LIST_URL)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", EXAM_REFERER_URL)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .form(&[("XNXQDM", resolved_term.as_str())]),
        policy_failure,
        "queryMyExamArrangeMent.do",
    )
    .await?;

    parse_bachelor_exam_response(&json)
}

pub(crate) fn clean_str(v: &Value) -> String {
    match v {
        Value::String(s) => {
            let t = s.trim();
            if t == "null" || t == "-" {
                String::new()
            } else {
                t.to_string()
            }
        }
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

fn parse_u8(v: &Value) -> u8 {
    match v {
        Value::Number(n) => n.as_u64().and_then(|u| u8::try_from(u).ok()).unwrap_or(0),
        Value::String(s) => s.trim().parse::<u8>().unwrap_or(0),
        _ => 0,
    }
}

fn parse_usize(v: &Value) -> Option<usize> {
    match v {
        Value::Number(n) => n.as_u64().and_then(|u| usize::try_from(u).ok()),
        Value::String(s) => s.trim().parse::<usize>().ok(),
        _ => None,
    }
}

fn parse_opt_f64(v: &Value) -> Option<f64> {
    let parsed = match v {
        Value::Number(n) => n.as_f64(),
        Value::String(s) => {
            let t = s.trim();
            if t.is_empty() || t == "null" || t == "-" {
                None
            } else {
                t.parse::<f64>().ok()
            }
        }
        _ => None,
    };
    parsed.filter(|f| f.is_finite())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn test_jwxt_skzc_bitmask_splits_non_contiguous_weeks_and_validates_bounds() {
        let rows = vec![
            json!({
                "KCM": "高等数学A",
                "JASMC": "鉴二-301",
                "SKJS": "张老师",
                "SKXQ": "1",
                "KSJC": "1",
                "JSJC": "2",
                "SKZC": "10110"
            }),
            json!({
                "KCM": "越界星期",
                "JASMC": "A101",
                "SKJS": "李老师",
                "SKXQ": 8,
                "KSJC": 1,
                "JSJC": 2,
                "SKZC": "1"
            }),
            json!({
                "KCM": "越界节次",
                "JASMC": "A102",
                "SKJS": "王老师",
                "SKXQ": 2,
                "KSJC": 15,
                "JSJC": 17,
                "SKZC": "1"
            }),
            json!({
                "KCM": "起止倒置",
                "JASMC": "A103",
                "SKJS": "赵老师",
                "SKXQ": 2,
                "KSJC": 4,
                "JSJC": 3,
                "SKZC": "1"
            }),
            json!({
                "KCM": "越界周次",
                "JASMC": "A104",
                "SKJS": "钱老师",
                "SKXQ": 3,
                "KSJC": 1,
                "JSJC": 2,
                "SKZC": format!("{}1", "0".repeat(25))
            }),
            json!({
                "KCM": "   ",
                "JASMC": "A105",
                "SKJS": "孙老师",
                "SKXQ": 1,
                "KSJC": 1,
                "JSJC": 2,
                "SKZC": "1"
            }),
            json!({
                "KCM": "整数溢出防护",
                "JASMC": "A106",
                "SKJS": "周老师",
                "SKXQ": 257,
                "KSJC": 1,
                "JSJC": 2,
                "SKZC": "1"
            }),
        ];

        let courses = parse_bachelor_course_rows(&rows);
        assert_eq!(courses.len(), 2);
        assert_eq!(
            courses[0],
            CourseItem {
                name: "高等数学A".into(),
                room: "鉴二-301".into(),
                teacher: "张老师".into(),
                day_of_week: 1,
                section_start: 1,
                section_end: 2,
                week_start: 1,
                week_end: 1,
                start_time: None,
                end_time: None,
                time_mode: "sections".into(),
                note: None,
                seat: None,
                source: "imported".into(),
            }
        );
        assert_eq!(courses[1].week_start, 3);
        assert_eq!(courses[1].week_end, 4);
    }

    #[test]
    fn test_jwxt_exam_time_parser_supports_cn_and_iso_and_rejects_invalid_feb_31() {
        assert_eq!(
            parse_exam_time("2026年6月5日 9:00-11:00", true),
            ParsedExamTime {
                date: "2026-06-05".into(),
                start_time: "09:00".into(),
                end_time: "11:00".into(),
                start_at: "2026-06-05T09:00:00+08:00".into(),
                end_at: "2026-06-05T11:00:00+08:00".into(),
            }
        );
        assert_eq!(
            parse_exam_time("2026-6-15[星期一] 14:30-16:30", true),
            ParsedExamTime {
                date: "2026-06-15".into(),
                start_time: "14:30".into(),
                end_time: "16:30".into(),
                start_at: "2026-06-15T14:30:00+08:00".into(),
                end_at: "2026-06-15T16:30:00+08:00".into(),
            }
        );
        assert_eq!(
            parse_exam_time("2026-06-15 9:00-11:00 闭卷", false).start_at,
            "2026-06-15T09:00:00+08:00"
        );
        assert_eq!(
            parse_exam_time("2026-06-15 9:00-11:00 闭卷", true),
            ParsedExamTime::default()
        );
        assert_eq!(
            parse_exam_time("2026-02-31 09:00-11:00", false),
            ParsedExamTime::default()
        );
        assert_eq!(
            parse_exam_time("2026-02-31 09:00-11:00", true),
            ParsedExamTime::default()
        );
        assert_eq!(
            parse_exam_time("2026-06-15 11:00-09:00", true),
            ParsedExamTime::default()
        );
    }

    #[test]
    fn test_jwxt_grade_parser_extracts_jd_and_percent_encoded_id() {
        let rows = vec![
            json!({
                "XNXQDM_DISPLAY": "2025-2026-1",
                "KCM": "数据结构与算法",
                "XSKCH": "CS 101/A",
                "KCXZDM_DISPLAY": "必修",
                "ZCJ": "92",
                "XF": "4.0",
                "JD": "4.2",
                "CXCKDM_DISPLAY": "初修"
            }),
            json!({
                "XNXQDM_DISPLAY": "2025-2026-2",
                "KCM": "离散数学",
                "XSKCH": "",
                "KCXZDM_DISPLAY": "选修",
                "ZCJ": "85",
                "XF": "3",
                "JD": 3.5,
                "CXCKDM_DISPLAY": "null"
            }),
            json!({
                "XNXQDM_DISPLAY": "2025-2026-2",
                "KCM": "体育",
                "XSKCH": "PE101",
                "KCXZDM_DISPLAY": "必修",
                "ZCJ": "合格",
                "XF": "1",
                "JD": "-",
                "CXCKDM_DISPLAY": ""
            }),
            json!({
                "XNXQDM_DISPLAY": "",
                "KCM": "无效行",
                "XSKCH": "BAD"
            }),
        ];

        let grades = parse_bachelor_grade_rows(&rows);
        assert_eq!(grades.len(), 3);
        assert_eq!(
            grades[0].id,
            "2025-2026-1|CS%20101%2FA|%E5%88%9D%E4%BF%AE"
        );
        assert_eq!(grades[0].grade_point, Some(4.2));
        assert_eq!(
            grades[1].id,
            "2025-2026-2|%E7%A6%BB%E6%95%A3%E6%95%B0%E5%AD%A6|"
        );
        assert_eq!(grades[1].grade_point, Some(3.5));
        assert_eq!(grades[2].grade_point, None);
    }

    #[test]
    fn test_bachelor_exam_ids_do_not_collide_between_arranged_and_unarranged() {
        let resp = json!({
            "arranged": [
                {
                    "KCH": "CS101",
                    "KCM": "操作系统",
                    "KXH": "",
                    "KSZT": "正常",
                    "KSSJMS": "2026-06-20 09:00-11:00",
                    "JASMC": "鉴主101",
                    "ZWH": "12",
                    "SKJS": "张老师",
                    "KSSM": "闭卷"
                }
            ],
            "notArranged": [
                {
                    "KCH": "CS101",
                    "KCM": "操作系统",
                    "SKJS": "张老师"
                }
            ]
        });

        let exams = parse_bachelor_exam_response(&resp).expect("parse bachelor exams");
        assert_eq!(exams.len(), 2);
        assert!(exams[0].arranged);
        assert!(!exams[1].arranged);
        assert_eq!(exams[0].id, "arr-CS101-操作系统-0");
        assert_eq!(exams[1].id, "unarr-CS101-操作系统-0");
        assert_ne!(exams[0].id, exams[1].id);
    }

    #[tokio::test]
    async fn test_bachelor_exam_term_resolution_auto_fetches_when_blank() {
        let user_json = json!({
            "datas": {
                "userId": "2023123456",
                "welcomeInfo": { "xnxqdm": "2025-2026-2" }
            }
        });
        assert_eq!(
            parse_current_user_json(&user_json),
            ("2023123456".into(), "2025-2026-2".into())
        );

        let auto_term = resolve_exam_term("   ", || async { Ok("2025-2026-2".into()) })
            .await
            .expect("blank term should auto-resolve");
        assert_eq!(auto_term, "2025-2026-2");

        let explicit_term = resolve_exam_term(" 2025-2026-1 ", || async {
            panic!("explicit term must not fetch current term")
        })
        .await
        .expect("explicit term should be trimmed and reused");
        assert_eq!(explicit_term, "2025-2026-1");

        let empty_resolved = resolve_exam_term("", || async { Ok(String::new()) }).await;
        assert!(matches!(empty_resolved, Err(IwutError::Parse { .. })));
    }

    #[test]
    fn test_bachelor_exam_parser_handles_emap_envelopes_and_fallbacks() {
        // 1. Live EMAP nested envelope: datas.queryMyExamArrangeMent
        let emap = json!({
            "code": "0",
            "datas": {
                "queryMyExamArrangeMent": {
                    "arranged": [
                        {
                            "KCH": "MATH101",
                            "KCM": "高等数学",
                            "KSRQ": "2026.01.12",
                            "KSSJ": "09:00",
                            "JSSJ": "11:00",
                            "KSDD": "鉴二-204",
                            "ZWH": "18",
                            "KSLXDM_DISPLAY": "期末闭卷"
                        }
                    ],
                    "notArranged": [
                        {
                            "KCDM": "PE102",
                            "KCMC": "大学体育",
                            "SKJS": "李老师"
                        }
                    ]
                }
            }
        });
        let parsed = parse_bachelor_exam_response(&emap).expect("parse EMAP envelope");
        assert_eq!(parsed.len(), 2);
        assert_eq!(parsed[0].course_name, "高等数学");
        assert_eq!(parsed[0].date, "2026-01-12");
        assert_eq!(parsed[0].start_time, "09:00");
        assert_eq!(parsed[0].end_time, "11:00");
        assert_eq!(parsed[0].location, "鉴二-204");
        assert_eq!(parsed[0].description, "期末闭卷");
        assert_eq!(parsed[1].course_code, "PE102");
        assert_eq!(parsed[1].course_name, "大学体育");
        assert!(!parsed[1].arranged);

        // 2. Direct datas / data envelope and omitted or null notArranged
        let direct_datas = json!({
            "datas": {
                "arranged": [{ "KCH": "CS201", "KCM": "编译原理", "KSSJMS": "2026-06-22 14:00-16:00" }],
                "notArranged": null
            }
        });
        assert_eq!(
            parse_bachelor_exam_response(&direct_datas)
                .expect("direct datas envelope")
                .len(),
            1
        );

        let direct_data = json!({
            "data": {
                "arranged": [{ "KCH": "CS202", "KCM": "数据库" }]
            }
        });
        assert_eq!(
            parse_bachelor_exam_response(&direct_data)
                .expect("direct data envelope")
                .len(),
            1
        );

        // 3. Stringified JSON array inside arranged
        let stringified = json!({
            "datas": {
                "queryMyExamArrangeMent": {
                    "arranged": "[{\"KCH\":\"CS203\",\"KCM\":\"网络\",\"KSRQ\":\"2026-06-25\",\"KSSJ\":\"08:30-10:30\"}]"
                }
            }
        });
        let s_parsed = parse_bachelor_exam_response(&stringified).expect("stringified array");
        assert_eq!(s_parsed[0].start_time, "08:30");
        assert_eq!(s_parsed[0].end_time, "10:30");

        // 4. Non-zero code and empty object are rejected cleanly
        let err_code = json!({ "code": "500", "msg": "会话已过期" });
        assert!(matches!(
            parse_bachelor_exam_response(&err_code),
            Err(IwutError::Parse { detail }) if detail.contains("会话已过期")
        ));
        assert!(matches!(
            parse_bachelor_exam_response(&json!({})),
            Err(IwutError::Parse { .. })
        ));
    }
}
