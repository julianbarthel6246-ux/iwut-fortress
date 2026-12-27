use std::sync::OnceLock;

use rand::{rngs::OsRng, RngCore};
use regex::Regex;
use reqwest::StatusCode;
use serde::Deserialize;
use serde_json::Value;

use crate::crypto::{encrypt_cas_rsa, SecretCredentials};
use crate::models::{IwutError, MobileAccountOption};
use crate::tls::{ensure_allowed_whut_url, map_reqwest_error, PinFailureSlot};

pub const CAS_RSA_URL: &str = "https://zhlgd.whut.edu.cn/tpass/rsa?skipWechat=true";
pub const CAS_LOGIN_BASE: &str = "https://zhlgd.whut.edu.cn/tpass/login";
pub const CAS_CODE_URL: &str = "https://zhlgd.whut.edu.cn/tpass/code";
pub const CAS_MOBILE_URL: &str = "https://zhlgd.whut.edu.cn/tpass/loginByMorE";

const SYNTHETIC_UA_JSON: &str = r#"{"ua":"","browser":{"name":"Chrome","version":"131.0.0.0","major":"131"},"engine":{"name":"Blink","version":"131.0.0.0"},"os":{"name":"Android","version":"15"},"device":{"type":"mobile"},"cpu":{}}"#;

static INPUT_TAG_RE: OnceLock<Regex> = OnceLock::new();
static SMS_TAIL_PRIMARY_RE: OnceLock<Regex> = OnceLock::new();
static SMS_TAIL_FALLBACK_RE: OnceLock<Regex> = OnceLock::new();

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PendingSmsChallenge {
    pub login_url: String,
    pub sms_field_name: String,
    pub hidden_fields: Vec<(String, String)>,
    pub phone_tail: String,
}

#[derive(Debug, PartialEq, Eq)]
pub(crate) enum MobileLoginOutcome {
    Success { redirect_url: Option<String> },
    AccountSelectionRequired { accounts: Vec<MobileAccountOption> },
    Rejected { detail: Option<String> },
}

#[derive(Deserialize)]
struct RsaResponse {
    #[serde(rename = "publicKey")]
    public_key: String,
}

fn input_tag_re() -> &'static Regex {
    INPUT_TAG_RE.get_or_init(|| {
        Regex::new(r#"(?is)<input\s+(?:"[^"]*"|'[^']*'|[^>"'])*>"#).expect("valid input tag regex")
    })
}

fn build_attr_regex(attr_name: &str) -> Option<Regex> {
    Regex::new(&format!(
        r#"(?is)[\s/]{}\s*=\s*(?:"([^"]*)"|'([^']*)')"#,
        regex::escape(attr_name)
    ))
    .ok()
}

fn capture_attr_value(attr_re: &Regex, tag: &str) -> Option<String> {
    let caps = attr_re.captures(tag)?;
    caps.get(1)
        .or_else(|| caps.get(2))
        .map(|m| m.as_str().to_string())
}

fn extract_attr_value(tag: &str, attr_name: &str) -> Option<String> {
    let attr_re = build_attr_regex(attr_name)?;
    capture_attr_value(&attr_re, tag)
}

pub(crate) fn extract_input_tag_by_attr(
    html: &str,
    attr_name: &str,
    attr_value: &str,
) -> Option<String> {
    let attr_re = build_attr_regex(attr_name)?;
    for mat in input_tag_re().find_iter(html) {
        let tag = mat.as_str();
        if let Some(val) = capture_attr_value(&attr_re, tag) {
            if val == attr_value {
                return Some(tag.to_string());
            }
        }
    }
    None
}

pub(crate) fn extract_hidden_inputs(html: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for mat in input_tag_re().find_iter(html) {
        let tag = mat.as_str();
        let Some(kind) = extract_attr_value(tag, "type") else {
            continue;
        };
        if !kind.eq_ignore_ascii_case("hidden") {
            continue;
        }
        let Some(name) = extract_attr_value(tag, "name") else {
            continue;
        };
        if name.is_empty() {
            continue;
        }
        let value = extract_attr_value(tag, "value").unwrap_or_default();
        out.push((name, value));
    }
    out
}

pub(crate) fn extract_hidden_input(html: &str, field_name: &str) -> Option<String> {
    let tag = extract_input_tag_by_attr(html, "name", field_name)?;
    extract_attr_value(&tag, "value")
}

fn extract_sms_tail(html: &str) -> String {
    let primary = SMS_TAIL_PRIMARY_RE
        .get_or_init(|| Regex::new(r"尾号为?\s*(\d{3,4})").expect("valid sms tail regex"));
    if let Some(tail) = primary
        .captures(html)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string())
    {
        return tail;
    }

    let fallback = SMS_TAIL_FALLBACK_RE.get_or_init(|| {
        Regex::new(r"(?is)(?:手机|短信|尾号|发送|验证|phone|sms|mobile).{0,40}?\b(\d{4})\b")
            .expect("valid sms fallback regex")
    });
    fallback
        .captures(html)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string())
        .unwrap_or_default()
}

pub(crate) fn detect_sms_challenge(html: &str, login_url: &str) -> Option<PendingSmsChallenge> {
    let pm1_tag = extract_input_tag_by_attr(html, "id", "PM1")?;
    let sms_field_name = extract_attr_value(&pm1_tag, "name")
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "PM1".into());
    let hidden_fields = extract_hidden_inputs(html);
    let phone_tail = extract_sms_tail(html);
    Some(PendingSmsChallenge {
        login_url: login_url.to_string(),
        sms_field_name,
        hidden_fields,
        phone_tail,
    })
}

pub(crate) fn is_wrong_password_html(html: &str) -> bool {
    html.contains("密码错误") || html.to_ascii_lowercase().contains("incorrect password")
}

fn is_recoverable_root_404(url: &reqwest::Url, status: StatusCode, allow_root_404: bool) -> bool {
    allow_root_404
        && status == StatusCode::NOT_FOUND
        && url.scheme() == "https"
        && url.username().is_empty()
        && url.password().is_none()
        && url.path() == "/"
        && url.query().is_none()
}

fn upsert_form_field(form: &mut Vec<(String, String)>, key: &str, value: &str) {
    form.retain(|(k, _)| k != key);
    form.push((key.to_string(), value.to_string()));
}

fn random_param() -> String {
    let r = (OsRng.next_u64() as f64) / (u64::MAX as f64);
    format!("{r:.16}")
}

fn value_to_trimmed_string(value: &Value) -> String {
    match value {
        Value::String(s) => s.trim().to_string(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

fn result_flag(data: &Value) -> Option<bool> {
    match data.get("result") {
        Some(Value::Bool(b)) => Some(*b),
        Some(Value::String(s)) if s.eq_ignore_ascii_case("true") => Some(true),
        Some(Value::String(s)) if s.eq_ignore_ascii_case("false") => Some(false),
        _ => None,
    }
}

pub(crate) fn parse_mobile_login_response(data: &Value) -> Result<MobileLoginOutcome, IwutError> {
    let result = result_flag(data);
    if result == Some(true) {
        if let Some(list) = data.get("numberlist").and_then(Value::as_array) {
            if !list.is_empty() {
                let accounts = list
                    .iter()
                    .map(|item| MobileAccountOption {
                        id_number: value_to_trimmed_string(&item["ID_NUMBER"]),
                        role_name: value_to_trimmed_string(&item["CODENAME"]),
                        unit_name: value_to_trimmed_string(&item["UNIT_NAME"]),
                    })
                    .collect();
                return Ok(MobileLoginOutcome::AccountSelectionRequired { accounts });
            }
        }
    }

    if result == Some(false) {
        let detail = data
            .get("error")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        return Ok(MobileLoginOutcome::Rejected { detail });
    }

    let redirect_url = data
        .get("redirectUrl")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    if let Some(ref url) = redirect_url {
        ensure_allowed_whut_url(url)?;
    }

    Ok(MobileLoginOutcome::Success { redirect_url })
}

async fn read_json_value(
    resp: reqwest::Response,
    pin_failure: &PinFailureSlot,
    label: &str,
) -> Result<Value, IwutError> {
    let body = resp
        .text()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, &format!("{label} body read failed")))?;
    serde_json::from_str(&body).map_err(|e| IwutError::Parse {
        detail: format!("{label} JSON parse failed: {e}"),
    })
}

pub async fn cas_login_for_service(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    creds: &SecretCredentials,
    visitor_id: &str,
    target_service_url: &str,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<(), IwutError> {
    cas_login_for_service_opts(
        client,
        pin_failure,
        creds,
        visitor_id,
        target_service_url,
        false,
        pending_sms,
    )
    .await
}

pub async fn cas_login_for_service_opts(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    creds: &SecretCredentials,
    visitor_id: &str,
    target_service_url: &str,
    allow_root_404: bool,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<(), IwutError> {
    ensure_allowed_whut_url(target_service_url)?;
    *pending_sms = None;

    let encoded_service = url::form_urlencoded::byte_serialize(target_service_url.as_bytes())
        .collect::<String>();
    let login_url = format!("{CAS_LOGIN_BASE}?service={encoded_service}");

    // 1. Load CAS login page; if TGT session is already valid, CAS redirects straight to service.
    pin_failure.take();
    let init_resp = client
        .get(&login_url)
        .send()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS GET failed"))?;
    let init_status = init_resp.status();
    let init_url = init_resp.url().clone();
    ensure_allowed_whut_url(init_url.as_str())?;

    if !init_url.as_str().starts_with(CAS_LOGIN_BASE) {
        if init_status.is_success() || is_recoverable_root_404(&init_url, init_status, allow_root_404)
        {
            return Ok(());
        }
        return Err(IwutError::Network {
            detail: format!("CAS redirect returned HTTP {init_status}"),
        });
    }
    if !init_status.is_success() {
        return Err(IwutError::Network {
            detail: format!("CAS GET returned HTTP {init_status}"),
        });
    }

    let login_html = init_resp
        .text()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS body read failed"))?;
    let lt = extract_hidden_input(&login_html, "lt").unwrap_or_default();
    let execution = extract_hidden_input(&login_html, "execution").unwrap_or_else(|| "e1s1".into());
    let event_id = extract_hidden_input(&login_html, "_eventId").unwrap_or_else(|| "submit".into());

    // 2. Fetch ephemeral RSA public key from CAS.
    pin_failure.take();
    let rsa_http = client
        .post(CAS_RSA_URL)
        .send()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS RSA fetch failed"))?;
    ensure_allowed_whut_url(rsa_http.url().as_str())?;
    if !rsa_http.status().is_success() {
        return Err(IwutError::Network {
            detail: format!("CAS RSA returned HTTP {}", rsa_http.status()),
        });
    }
    let rsa_text = rsa_http
        .text()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS RSA body read failed"))?;
    let rsa_resp: RsaResponse = serde_json::from_str(&rsa_text).map_err(|e| IwutError::Parse {
        detail: format!("CAS RSA JSON parse failed: {e}"),
    })?;

    // 3. Encrypt strictly per live login_whut.js: ul, pl RSA-encrypted; rsa left empty.
    let ul = encrypt_cas_rsa(&creds.username, &rsa_resp.public_key)?;
    let pl = encrypt_cas_rsa(&creds.password, &rsa_resp.public_key)?;

    // 4. Submit encrypted login form and follow CAS ticket redirect into target WUT service.
    pin_failure.take();
    let resp = client
        .post(&login_url)
        .form(&[
            ("rsa", ""),
            ("ul", ul.as_str()),
            ("pl", pl.as_str()),
            ("lt", lt.as_str()),
            ("execution", execution.as_str()),
            ("_eventId", event_id.as_str()),
            ("visitorId", visitor_id),
            ("ua", SYNTHETIC_UA_JSON),
        ])
        .send()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS POST failed"))?;

    let status = resp.status();
    let final_url = resp.url().clone();
    ensure_allowed_whut_url(final_url.as_str())?;

    if final_url.as_str().starts_with(CAS_LOGIN_BASE) {
        let body = resp
            .text()
            .await
            .map_err(|e| map_reqwest_error(e, pin_failure, "CAS response read failed"))?;
        if !status.is_success() {
            return Err(IwutError::Network {
                detail: format!("CAS login returned HTTP {status}"),
            });
        }
        if is_wrong_password_html(&body) {
            return Err(IwutError::InvalidCredentials);
        }
        if let Some(challenge) = detect_sms_challenge(&body, final_url.as_str()) {
            let phone_tail = challenge.phone_tail.clone();
            *pending_sms = Some(challenge);
            return Err(IwutError::SmsVerificationRequired { phone_tail });
        }
        return Err(IwutError::InvalidCredentials);
    }

    if status.is_success() || is_recoverable_root_404(&final_url, status, allow_root_404) {
        Ok(())
    } else {
        Err(IwutError::Network {
            detail: format!("CAS login redirect returned HTTP {status}"),
        })
    }
}

pub async fn cas_submit_sms_code(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    code: &str,
    allow_root_404: bool,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<(), IwutError> {
    let Some(challenge) = pending_sms.take() else {
        return Err(IwutError::Parse {
            detail: "no pending SMS challenge".into(),
        });
    };
    ensure_allowed_whut_url(&challenge.login_url)?;

    let mut form = challenge.hidden_fields;
    if !form.iter().any(|(k, _)| k == "_eventId") {
        form.push(("_eventId".into(), "submit".into()));
    }
    upsert_form_field(&mut form, &challenge.sms_field_name, code.trim());

    pin_failure.take();
    let resp = client
        .post(&challenge.login_url)
        .form(&form)
        .send()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS SMS POST failed"))?;

    let status = resp.status();
    let final_url = resp.url().clone();
    ensure_allowed_whut_url(final_url.as_str())?;

    if final_url.as_str().starts_with(CAS_LOGIN_BASE) {
        let body = resp
            .text()
            .await
            .map_err(|e| map_reqwest_error(e, pin_failure, "CAS SMS response read failed"))?;
        if !status.is_success() {
            return Err(IwutError::Network {
                detail: format!("CAS SMS returned HTTP {status}"),
            });
        }
        if let Some(next_challenge) = detect_sms_challenge(&body, final_url.as_str()) {
            let phone_tail = next_challenge.phone_tail.clone();
            *pending_sms = Some(next_challenge);
            return Err(IwutError::SmsVerificationRequired { phone_tail });
        }
        return Err(IwutError::InvalidCredentials);
    }

    if status.is_success() || is_recoverable_root_404(&final_url, status, allow_root_404) {
        Ok(())
    } else {
        Err(IwutError::Network {
            detail: format!("CAS SMS redirect returned HTTP {status}"),
        })
    }
}

pub async fn cas_fetch_mobile_captcha(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
) -> Result<Vec<u8>, IwutError> {
    pin_failure.take();
    let resp = client
        .get(CAS_CODE_URL)
        .send()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS captcha GET failed"))?;
    let status = resp.status();
    ensure_allowed_whut_url(resp.url().as_str())?;
    if !status.is_success() {
        return Err(IwutError::Network {
            detail: format!("CAS captcha returned HTTP {status}"),
        });
    }
    let bytes = resp
        .bytes()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS captcha read failed"))?;
    Ok(bytes.to_vec())
}

pub async fn cas_send_mobile_sms(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    mobile: &str,
    captcha: &str,
) -> Result<(), IwutError> {
    let random = random_param();
    pin_failure.take();
    let resp = client
        .post(CAS_MOBILE_URL)
        .form(&[
            ("method", "sendMobileCode"),
            ("sendConfirm", captcha.trim()),
            ("mobile", mobile.trim()),
            ("random", random.as_str()),
        ])
        .send()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS sendMobileCode failed"))?;
    let status = resp.status();
    ensure_allowed_whut_url(resp.url().as_str())?;
    if !status.is_success() {
        return Err(IwutError::Network {
            detail: format!("CAS sendMobileCode returned HTTP {status}"),
        });
    }
    let data = read_json_value(resp, pin_failure, "CAS sendMobileCode").await?;
    if result_flag(&data) == Some(false) {
        let detail = data
            .get("error")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("sendMobileCode rejected");
        return Err(IwutError::Network {
            detail: detail.to_string(),
        });
    }
    Ok(())
}

pub async fn cas_login_mobile(
    client: &reqwest::Client,
    pin_failure: &PinFailureSlot,
    mobile: &str,
    code: &str,
    service_url: &str,
    account: Option<&str>,
    allow_root_404: bool,
) -> Result<(), IwutError> {
    ensure_allowed_whut_url(service_url)?;
    let random = random_param();
    let mut form = vec![
        ("method", "login"),
        ("mobile", mobile.trim()),
        ("mobileCode", code.trim()),
        ("random", random.as_str()),
        ("service", service_url),
    ];
    if let Some(acc) = account {
        form.push(("account", acc));
    }

    pin_failure.take();
    let resp = client
        .post(CAS_MOBILE_URL)
        .form(&form)
        .send()
        .await
        .map_err(|e| map_reqwest_error(e, pin_failure, "CAS mobile login failed"))?;
    let status = resp.status();
    ensure_allowed_whut_url(resp.url().as_str())?;
    if !status.is_success() {
        return Err(IwutError::Network {
            detail: format!("CAS mobile login returned HTTP {status}"),
        });
    }

    let data = read_json_value(resp, pin_failure, "CAS mobile login").await?;
    match parse_mobile_login_response(&data)? {
        MobileLoginOutcome::AccountSelectionRequired { accounts } => {
            Err(IwutError::MobileAccountSelectionRequired { accounts })
        }
        MobileLoginOutcome::Rejected { .. } => Err(IwutError::InvalidCredentials),
        MobileLoginOutcome::Success {
            redirect_url: Some(redirect_url),
        } => {
            ensure_allowed_whut_url(&redirect_url)?;
            pin_failure.take();
            let follow_resp = client
                .get(&redirect_url)
                .send()
                .await
                .map_err(|e| map_reqwest_error(e, pin_failure, "CAS mobile redirect failed"))?;
            let follow_status = follow_resp.status();
            let follow_url = follow_resp.url().clone();
            ensure_allowed_whut_url(follow_url.as_str())?;
            if !follow_status.is_success()
                && !is_recoverable_root_404(&follow_url, follow_status, allow_root_404)
            {
                return Err(IwutError::Network {
                    detail: format!("CAS mobile redirect returned HTTP {follow_status}"),
                });
            }
            Ok(())
        }
        MobileLoginOutcome::Success { redirect_url: None } => Err(IwutError::InvalidCredentials),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn test_extract_login_form_handles_multiline_single_quotes_and_real_cas_html() {
        let multiline = r#"
            <form method="post" action="/tpass/login">
                <input
                    id='lt'
                    name='lt'
                    value='LT-999'>
                <INPUT VALUE="e2s3" NAME="execution" TYPE="HIDDEN" />
                <input
                    type='hidden'
                    value='submit'
                    name='_eventId'
                />
                <input type="text" data-name="lt" name="username" value="ignore-me" />
            </form>
        "#;
        assert_eq!(extract_hidden_input(multiline, "lt").as_deref(), Some("LT-999"));
        assert_eq!(
            extract_hidden_input(multiline, "execution").as_deref(),
            Some("e2s3")
        );
        assert_eq!(
            extract_hidden_input(multiline, "_eventId").as_deref(),
            Some("submit")
        );
        assert_eq!(
            extract_input_tag_by_attr(multiline, "name", "execution")
                .as_deref()
                .map(|s| s.contains("e2s3")),
            Some(true)
        );

        let real_cas_snippet = "\
<form id=\"loginForm\" style=\"height: 100%;\" action=\"/tpass/login\" method=\"post\">\n\
    <input type=\"hidden\" id=\"ua\" name=\"ua\"/>\n\
\t<input type=\"hidden\" id=\"visitorId\" name=\"visitorId\"/>\n\
    <input type=\"hidden\" id=\"rsa\" name=\"rsa\"/>\n\
    <input type=\"hidden\" id=\"ul\" name=\"ul\"/>\n\
    <input type=\"hidden\" id=\"pl\" name=\"pl\"/>\n\
    <input type=\"hidden\" id=\"lt\" name=\"lt\" value=\"LT-4001007-ayzhDyEHTbyfRlfiFMxxGbcMw0D0E9-tpass\"/>\n\
    <input type=\"hidden\" name=\"execution\" value=\"e1s1\"/>\n\
    <input type=\"hidden\" name=\"_eventId\" value=\"submit\"/>\n\
    <input type=\"hidden\" id=\"not_exit_number\" value=\"\"/>\n\
    <input type=\"hidden\" id=\"service_id\" value=\"\"/>\n\
</form>";
        assert_eq!(
            extract_hidden_input(real_cas_snippet, "lt").as_deref(),
            Some("LT-4001007-ayzhDyEHTbyfRlfiFMxxGbcMw0D0E9-tpass")
        );
        assert_eq!(
            extract_hidden_input(real_cas_snippet, "execution").as_deref(),
            Some("e1s1")
        );
        let hidden = extract_hidden_inputs(real_cas_snippet);
        assert_eq!(
            hidden,
            vec![
                ("ua".into(), String::new()),
                ("visitorId".into(), String::new()),
                ("rsa".into(), String::new()),
                ("ul".into(), String::new()),
                ("pl".into(), String::new()),
                (
                    "lt".into(),
                    "LT-4001007-ayzhDyEHTbyfRlfiFMxxGbcMw0D0E9-tpass".into()
                ),
                ("execution".into(), "e1s1".into()),
                ("_eventId".into(), "submit".into()),
            ]
        );
    }

    #[test]
    fn test_detect_pm1_sms_challenge_extracts_dynamic_name_hidden_fields_and_phone_tail() {
        let html = r#"
            <html><body>
            <form id="smsForm" action="/tpass/login" method="post">
                <p>验证码已发送至尾号为 8899 的手机，请注意查收。</p>
                <input
                    class="code"
                    name="phoneCode"
                    id='PM1'
                    type="text"
                />
                <input type="hidden" name="lt" value="LT-SMS-1" />
                <input name="execution" type="hidden" value="e1s2" />
                <input type="hidden" name="_eventId" value="submit" />
                <input type="hidden" name="flowKey" value="fk-42" />
            </form>
            </body></html>
        "#;
        let challenge = detect_sms_challenge(
            html,
            "https://zhlgd.whut.edu.cn/tpass/login?service=https%3A%2F%2Ftalent.whut.edu.cn%2F",
        )
        .expect("should detect #PM1 SMS challenge");
        assert_eq!(
            challenge.login_url,
            "https://zhlgd.whut.edu.cn/tpass/login?service=https%3A%2F%2Ftalent.whut.edu.cn%2F"
        );
        assert_eq!(challenge.sms_field_name, "phoneCode");
        assert_eq!(challenge.phone_tail, "8899");
        assert_eq!(
            challenge.hidden_fields,
            vec![
                ("lt".into(), "LT-SMS-1".into()),
                ("execution".into(), "e1s2".into()),
                ("_eventId".into(), "submit".into()),
                ("flowKey".into(), "fk-42".into()),
            ]
        );

        let fallback_html = r#"<input id="PM1" type="text"><p>短信已发送至 138****4321</p>"#;
        let fallback = detect_sms_challenge(fallback_html, "https://zhlgd.whut.edu.cn/tpass/login")
            .expect("should detect fallback #PM1 challenge");
        assert_eq!(fallback.sms_field_name, "PM1");
        assert_eq!(fallback.phone_tail, "4321");

        assert!(detect_sms_challenge(r#"<input id="un" name="un">"#, CAS_LOGIN_BASE).is_none());
    }

    #[tokio::test]
    async fn test_cas_submit_sms_without_pending_challenge_returns_parse_error() {
        let client = reqwest::Client::new();
        let pin_failure = PinFailureSlot::default();
        let mut pending = None;
        let err = cas_submit_sms_code(&client, &pin_failure, "123456", false, &mut pending)
            .await
            .expect_err("must return Parse error when no pending SMS challenge exists");
        assert!(
            matches!(err, IwutError::Parse { ref detail } if detail.contains("no pending SMS challenge")),
            "expected Parse error, got {err:?}"
        );
        assert!(pending.is_none());
    }

    #[test]
    fn test_cas_detects_chinese_and_english_wrong_password() {
        assert!(is_wrong_password_html(
            r#"<span id="errormsghide">用户名或密码错误</span>"#
        ));
        assert!(is_wrong_password_html(
            r#"<span id="errormsghide">Incorrect Password!</span>"#
        ));
        assert!(is_wrong_password_html(
            r#"<span id="errormsghide">incorrect password</span>"#
        ));
        assert!(!is_wrong_password_html(
            r#"<span id="errormsghide">请输入验证码</span>"#
        ));
    }

    #[test]
    fn test_parse_mobile_login_response_handles_numberlist_error_and_redirect() {
        let numberlist = json!({
            "result": "true",
            "numberlist": [
                {
                    "ID_NUMBER": "20230001",
                    "CODENAME": "本科生",
                    "UNIT_NAME": "计算机学院"
                },
                {
                    "ID_NUMBER": "20260002",
                    "CODENAME": "教工",
                    "UNIT_NAME": "信息中心"
                }
            ]
        });
        assert_eq!(
            parse_mobile_login_response(&numberlist).expect("numberlist parse"),
            MobileLoginOutcome::AccountSelectionRequired {
                accounts: vec![
                    MobileAccountOption {
                        id_number: "20230001".into(),
                        role_name: "本科生".into(),
                        unit_name: "计算机学院".into(),
                    },
                    MobileAccountOption {
                        id_number: "20260002".into(),
                        role_name: "教工".into(),
                        unit_name: "信息中心".into(),
                    },
                ],
            }
        );

        let rejected = json!({
            "result": "false",
            "error": "动态验证码错误"
        });
        assert_eq!(
            parse_mobile_login_response(&rejected).expect("rejected parse"),
            MobileLoginOutcome::Rejected {
                detail: Some("动态验证码错误".into()),
            }
        );

        let redirect_ok = json!({
            "result": "true",
            "numberlist": [],
            "redirectUrl": "https://talent.whut.edu.cn/?ticket=ST-123"
        });
        assert_eq!(
            parse_mobile_login_response(&redirect_ok).expect("redirect parse"),
            MobileLoginOutcome::Success {
                redirect_url: Some("https://talent.whut.edu.cn/?ticket=ST-123".into()),
            }
        );

        let redirect_evil = json!({
            "result": "true",
            "redirectUrl": "https://evil.example.com/steal"
        });
        assert!(matches!(
            parse_mobile_login_response(&redirect_evil),
            Err(IwutError::DisallowedHost { .. })
        ));
    }
}
