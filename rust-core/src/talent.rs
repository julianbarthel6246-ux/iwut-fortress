use percent_encoding::{utf8_percent_encode, NON_ALPHANUMERIC};
use serde_json::Value;

use crate::cas::{cas_login_for_service_opts, PendingSmsChallenge};
use crate::crypto::SecretCredentials;
use crate::models::{AcademicSystem, IwutError, StudentProfile};
use crate::tls::{ensure_allowed_whut_url, map_reqwest_error, PinFailureSlot};

pub const TALENT_ROOT_URL: &str = "https://talent.whut.edu.cn/";
const LOGIN_USER_URL: &str =
    "https://talent.whut.edu.cn/information-center/xd/user/getLoginUserNew/2";
const STUDENT_INFO_PREFIX: &str =
    "https://talent.whut.edu.cn/information-center/xd/user/findStudentInfoWechat/";
const COLLEGES_URL: &str = "https://talent.whut.edu.cn/information-center/xd/commons/getColleges";
const EDU_DICT_URL: &str = "https://talent.whut.edu.cn/information-center/xd/commons/getDictionByName/%E5%AD%A6%E7%94%9F%E7%B1%BB%E5%9E%8B";

fn value_to_trimmed_string(value: &Value) -> String {
    match value {
        Value::String(s) => s.trim().to_string(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

fn extract_verified_identity(login_json: &Value) -> Result<(String, String), IwutError> {
    if login_json.get("code").and_then(Value::as_i64) != Some(0) {
        return Err(IwutError::Parse {
            detail: "talent getLoginUserNew returned non-zero code".into(),
        });
    }
    let Some(data) = login_json.get("data").and_then(Value::as_object) else {
        return Err(IwutError::Parse {
            detail: "missing data object in getLoginUserNew".into(),
        });
    };
    let sn = data
        .get("sn")
        .map(value_to_trimmed_string)
        .unwrap_or_default();
    if sn.is_empty() {
        return Err(IwutError::Parse {
            detail: "missing student sn in getLoginUserNew".into(),
        });
    }
    let name = data
        .get("name")
        .map(value_to_trimmed_string)
        .unwrap_or_default();
    Ok((sn, name))
}

fn extract_dictionary(value: Option<&Value>) -> Option<&[Value]> {
    let val = value?;
    if let Some(obj) = val.as_object() {
        if let Some(code) = obj.get("code") {
            if code.as_i64() != Some(0) {
                return None;
            }
        }
        return obj.get("data").and_then(Value::as_array).map(Vec::as_slice);
    }
    val.as_array().map(Vec::as_slice)
}

fn pick_expand_field(group: Option<&Value>, field_code: &str) -> String {
    let Some(items) = group.and_then(Value::as_array) else {
        return String::new();
    };
    items
        .iter()
        .find(|item| item.get("fieldCode").and_then(Value::as_str) == Some(field_code))
        .and_then(|item| item.get("fieldValue"))
        .map(value_to_trimmed_string)
        .unwrap_or_default()
}

fn lookup_dict_name(rows: Option<&[Value]>, key: &str, code: &str) -> String {
    if code.is_empty() {
        return String::new();
    }
    let Some(rows) = rows else {
        return String::new();
    };
    rows.iter()
        .find(|row| {
            row.get(key)
                .map(value_to_trimmed_string)
                .as_deref()
                == Some(code)
        })
        .and_then(|row| row.get("name"))
        .map(value_to_trimmed_string)
        .unwrap_or_default()
}

fn classify_academic_system(edu_level: &str) -> AcademicSystem {
    let trimmed = edu_level.trim();
    if trimmed == "本科" {
        AcademicSystem::Bachelor
    } else if trimmed.contains('研') || trimmed.contains('硕') || trimmed.contains('博') {
        AcademicSystem::Master
    } else {
        AcademicSystem::Unknown
    }
}

pub fn parse_student_profile(
    login_json: &Value,
    student_json: Option<&Value>,
    colleges_json: Option<&Value>,
    edu_dict_json: Option<&Value>,
) -> Result<StudentProfile, IwutError> {
    let (student_id, name) = extract_verified_identity(login_json)?;
    let colleges_rows = extract_dictionary(colleges_json);
    let edu_rows = extract_dictionary(edu_dict_json);

    let mut card_id = String::new();
    let mut college = String::new();
    let mut edu_level = String::new();

    if let Some(stu) = student_json {
        let code_ok = stu.get("code").and_then(Value::as_i64) == Some(0);
        let status_ok = stu.get("status").and_then(Value::as_bool) != Some(false);
        if code_ok && status_ok {
            if let Some(expand_field) = stu
                .get("data")
                .and_then(|d| d.get("expandField"))
                .and_then(Value::as_object)
            {
                let basic = expand_field.get("基本信息");
                let roll = expand_field.get("学籍信息");
                card_id = pick_expand_field(basic, "card_no");
                let college_code = pick_expand_field(roll, "college_code");
                let education_code = pick_expand_field(roll, "education_code");
                college = lookup_dict_name(colleges_rows, "sn", &college_code);
                edu_level = lookup_dict_name(edu_rows, "code", &education_code);
            }
        }
    }

    let academic_system = classify_academic_system(&edu_level);
    Ok(StudentProfile {
        student_id,
        name,
        card_id,
        college,
        edu_level,
        academic_system,
    })
}

async fn get_optional_json(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    url: &str,
    label: &str,
) -> Result<Option<Value>, IwutError> {
    let resp = match client
        .get(url)
        .header("Accept", "application/json")
        .send()
        .await
    {
        Ok(r) => r,
        Err(e) => {
            let mapped = map_reqwest_error(e, pin_failure, label);
            return match mapped {
                IwutError::CertificatePinMismatch { .. } | IwutError::DisallowedHost { .. } => {
                    Err(mapped)
                }
                _ => Ok(None),
            };
        }
    };
    ensure_allowed_whut_url(resp.url().as_str())?;
    if !resp.status().is_success() {
        return Ok(None);
    }
    let body = match resp.text().await {
        Ok(t) => t,
        Err(e) => {
            let mapped = map_reqwest_error(e, pin_failure, label);
            return match mapped {
                IwutError::CertificatePinMismatch { .. } | IwutError::DisallowedHost { .. } => {
                    Err(mapped)
                }
                _ => Ok(None),
            };
        }
    };
    Ok(serde_json::from_str(&body).ok())
}

pub async fn fetch_student_profile(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    creds: &SecretCredentials,
    visitor_id: &str,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<StudentProfile, IwutError> {
    cas_login_for_service_opts(
        client,
        pin_failure,
        creds,
        visitor_id,
        TALENT_ROOT_URL,
        true,
        pending_sms,
    )
    .await?;

    pin_failure.take();
    let login_resp = client
        .get(LOGIN_USER_URL)
        .header("Accept", "application/json")
        .send()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "talent getLoginUserNew failed"))?;
    let login_status = login_resp.status();
    ensure_allowed_whut_url(login_resp.url().as_str())?;
    if !login_status.is_success() {
        return Err(IwutError::Network {
            detail: format!("talent getLoginUserNew returned HTTP {login_status}"),
        });
    }
    let login_body = login_resp
        .text()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "talent getLoginUserNew read failed"))?;
    let login_json: Value = serde_json::from_str(&login_body).map_err(|e| IwutError::Parse {
        detail: format!("talent getLoginUserNew JSON parse failed: {e}"),
    })?;
    let (sn, _) = extract_verified_identity(&login_json)?;

    let encoded_sn = utf8_percent_encode(&sn, NON_ALPHANUMERIC).to_string();
    let student_info_url = format!("{STUDENT_INFO_PREFIX}{encoded_sn}");

    // Clear once before concurrent requests so no branch wipes another branch's pin failure.
    pin_failure.take();
    let (student_res, colleges_res, edu_res) = tokio::join!(
        get_optional_json(
            client,
            pin_failure,
            &student_info_url,
            "findStudentInfoWechat",
        ),
        get_optional_json(client, pin_failure, COLLEGES_URL, "getColleges"),
        get_optional_json(client, pin_failure, EDU_DICT_URL, "getDictionByName"),
    );

    let student_json = student_res?;
    let colleges_json = colleges_res?;
    let edu_dict_json = edu_res?;

    parse_student_profile(
        &login_json,
        student_json.as_ref(),
        colleges_json.as_ref(),
        edu_dict_json.as_ref(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn test_parse_student_profile_bachelor_master_and_partial_expand_field_fallback() {
        let login_bachelor = json!({
            "code": 0,
            "data": { "sn": " 2023123456 ", "name": "张三" }
        });
        let student_bachelor = json!({
            "code": 0,
            "status": true,
            "data": {
                "expandField": {
                    "基本信息": [{ "fieldCode": "card_no", "fieldValue": "100200300" }],
                    "学籍信息": [
                        { "fieldCode": "college_code", "fieldValue": "CS" },
                        { "fieldCode": "education_code", "fieldValue": "BK" }
                    ]
                }
            }
        });
        let colleges = json!({
            "code": 0,
            "data": [{ "sn": "CS", "name": "计算机与人工智能学院" }]
        });
        let edu_dict = json!({
            "code": 0,
            "data": [
                { "code": "BK", "name": "本科" },
                { "code": "SS", "name": "硕士研究生" }
            ]
        });

        let bachelor = parse_student_profile(
            &login_bachelor,
            Some(&student_bachelor),
            Some(&colleges),
            Some(&edu_dict),
        )
        .expect("bachelor profile");
        assert_eq!(
            bachelor,
            StudentProfile {
                student_id: "2023123456".into(),
                name: "张三".into(),
                card_id: "100200300".into(),
                college: "计算机与人工智能学院".into(),
                edu_level: "本科".into(),
                academic_system: AcademicSystem::Bachelor,
            }
        );

        let login_master = json!({
            "code": 0,
            "data": { "sn": "2025654321", "name": "李四" }
        });
        let student_master = json!({
            "code": 0,
            "status": true,
            "data": {
                "expandField": {
                    "基本信息": [{ "fieldCode": "card_no", "fieldValue": "900800700" }],
                    "学籍信息": [
                        { "fieldCode": "college_code", "fieldValue": "CS" },
                        { "fieldCode": "education_code", "fieldValue": "SS" }
                    ]
                }
            }
        });
        let master = parse_student_profile(
            &login_master,
            Some(&student_master),
            Some(&colleges),
            Some(&edu_dict),
        )
        .expect("master profile");
        assert_eq!(master.academic_system, AcademicSystem::Master);
        assert_eq!(master.edu_level, "硕士研究生");

        let student_null_expand = json!({
            "code": 0,
            "status": true,
            "data": { "expandField": null }
        });
        let partial = parse_student_profile(
            &login_bachelor,
            Some(&student_null_expand),
            Some(&colleges),
            Some(&edu_dict),
        )
        .expect("partial fallback profile");
        assert_eq!(
            partial,
            StudentProfile {
                student_id: "2023123456".into(),
                name: "张三".into(),
                card_id: String::new(),
                college: String::new(),
                edu_level: String::new(),
                academic_system: AcademicSystem::Unknown,
            }
        );

        let bad_login = json!({ "code": 50005, "data": null });
        assert!(matches!(
            parse_student_profile(&bad_login, None, None, None),
            Err(IwutError::Parse { .. })
        ));
    }
}
