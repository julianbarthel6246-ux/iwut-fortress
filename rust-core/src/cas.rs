use std::sync::OnceLock;

use rand::{rngs::OsRng, RngCore};
use regex::Regex;
use reqwest::StatusCode;
use serde_json::Value;

use crate::crypto::{encrypt_cas_rsa, SecretCredentials};
use crate::models::{IwutError, MobileAccountOption};
use crate::tls::{
    ensure_allowed_whut_url, map_reqwest_error, resolve_and_upgrade_whut_redirect, send_whut_json,
    send_whut_request, TlsPolicyFailureSlot,
};

pub const CAS_RSA_URL: &str = "https://zhlgd.whut.edu.cn/tpass/rsa?skipWechat=true";
pub const CAS_LOGIN_BASE: &str = "https://zhlgd.whut.edu.cn/tpass/login";
pub const CAS_CODE_URL: &str = "https://zhlgd.whut.edu.cn/tpass/code";
pub const CAS_MOBILE_URL: &str = "https://zhlgd.whut.edu.cn/tpass/loginByMorE";

const SYNTHETIC_UA_JSON: &str = r#"{"ua":"","browser":{"name":"Chrome","version":"131.0.0.0","major":"131"},"engine":{"name":"Blink","version":"131.0.0.0"},"os":{"name":"Android","version":"15"},"device":{"type":"mobile"},"cpu":{}}"#;

static INPUT_TAG_RE: OnceLock<Regex> = OnceLock::new();
static HTML_ATTR_RE: OnceLock<Regex> = OnceLock::new();
static SMS_TAIL_PRIMARY_RE: OnceLock<Regex> = OnceLock::new();
static SMS_TAIL_FALLBACK_RE: OnceLock<Regex> = OnceLock::new();

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PendingSmsChallenge {
    pub login_url: String,
    pub sms_field_name: String,
    pub hidden_fields: Vec<(String, String)>,
    pub phone_tail: String,
    pub allow_root_404: bool,
}

#[derive(Debug, PartialEq, Eq)]
pub(crate) enum MobileLoginOutcome {
    Success { redirect_url: Option<String> },
    AccountSelectionRequired { accounts: Vec<MobileAccountOption> },
    Rejected { detail: Option<String> },
}

fn input_tag_re() -> &'static Regex {
    INPUT_TAG_RE.get_or_init(|| {
        Regex::new(r#"(?is)<input\s+(?:"[^"]*"|'[^']*'|[^>"'])*>"#).expect("valid input tag regex")
    })
}

fn attr_re() -> &'static Regex {
    HTML_ATTR_RE.get_or_init(|| {
        Regex::new(r#"(?is)[\s/]([a-zA-Z0-9_-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')"#)
            .expect("valid HTML attr regex")
    })
}

fn extract_attr_value<'a>(tag: &'a str, attr_name: &str) -> Option<&'a str> {
    attr_re().captures_iter(tag).find_map(|caps| {
        caps.get(1)
            .filter(|m| m.as_str().eq_ignore_ascii_case(attr_name))
            .and_then(|_| caps.get(2).or_else(|| caps.get(3)))
            .map(|m| m.as_str())
    })
}

pub(crate) fn extract_input_tag_by_attr<'a>(
    html: &'a str,
    attr_name: &str,
    attr_value: &str,
) -> Option<&'a str> {
    input_tag_re()
        .find_iter(html)
        .map(|m| m.as_str())
        .find(|tag| extract_attr_value(tag, attr_name) == Some(attr_value))
}

pub(crate) fn extract_hidden_inputs(html: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for mat in input_tag_re().find_iter(html) {
        let tag = mat.as_str();
        if !extract_attr_value(tag, "type").is_some_and(|k| k.eq_ignore_ascii_case("hidden")) {
            continue;
        }
        let Some(name) = extract_attr_value(tag, "name").filter(|n| !n.is_empty()) else {
            continue;
        };
        let value = extract_attr_value(tag, "value").unwrap_or_default();
        out.push((name.to_string(), value.to_string()));
    }
    out
}

pub(crate) fn extract_hidden_input(html: &str, field_name: &str) -> Option<String> {
    let tag = extract_input_tag_by_attr(html, "name", field_name)?;
    extract_attr_value(tag, "value").map(str::to_string)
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

pub(crate) fn detect_sms_challenge(
    html: &str,
    login_url: &str,
    allow_root_404: bool,
) -> Option<PendingSmsChallenge> {
    let pm1_tag = extract_input_tag_by_attr(html, "id", "PM1")?;
    let sms_field_name = extract_attr_value(pm1_tag, "name")
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("PM1")
        .to_string();
    let hidden_fields = extract_hidden_inputs(html);
    let phone_tail = extract_sms_tail(html);
    Some(PendingSmsChallenge {
        login_url: login_url.to_string(),
        sms_field_name,
        hidden_fields,
        phone_tail,
        allow_root_404,
    })
}

pub(crate) fn is_wrong_password_html(html: &str) -> bool {
    html.contains("密码错误") || html.to_ascii_lowercase().contains("incorrect password")
}

fn is_recoverable_root_404(url: &reqwest::Url, status: StatusCode, allow_root_404: bool) -> bool {
    let path = url.path();
    allow_root_404
        && status == StatusCode::NOT_FOUND
        && url.scheme() == "https"
        && url
            .host_str()
            .is_some_and(|h| h.eq_ignore_ascii_case("talent.whut.edu.cn"))
        && url.username().is_empty()
        && url.password().is_none()
        && (path == "/" || path.is_empty() || path == "/index.html")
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

pub(crate) fn value_to_trimmed_string(value: &Value) -> String {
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

pub(crate) fn parse_mobile_login_response(
    data: &Value,
    policy_failure: &TlsPolicyFailureSlot,
) -> Result<MobileLoginOutcome, IwutError> {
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

    let redirect_url = match data
        .get("redirectUrl")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        Some(raw_url) => {
            let base = reqwest::Url::parse(CAS_MOBILE_URL).expect("valid CAS_MOBILE_URL");
            let upgraded = resolve_and_upgrade_whut_redirect(&base, raw_url, policy_failure)?;
            Some(upgraded.into())
        }
        None => None,
    };

    Ok(MobileLoginOutcome::Success { redirect_url })
}

fn evaluate_cas_init_response(
    init_url: &reqwest::Url,
    init_status: StatusCode,
    allow_root_404: bool,
    has_creds: bool,
) -> Result<bool, IwutError> {
    ensure_allowed_whut_url(init_url.as_str())?;
    if !init_url.as_str().starts_with(CAS_LOGIN_BASE) {
        if init_status.is_success() || is_recoverable_root_404(init_url, init_status, allow_root_404)
        {
            return Ok(true);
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
    if !has_creds {
        return Err(IwutError::InvalidCredentials);
    }
    Ok(false)
}

fn check_send_mobile_sms_response(data: &Value) -> Result<(), IwutError> {
    if result_flag(data) != Some(true) {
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

fn validate_mobile_redirect_response(
    follow_url: &reqwest::Url,
    follow_status: StatusCode,
    allow_root_404: bool,
) -> Result<(), IwutError> {
    ensure_allowed_whut_url(follow_url.as_str())?;
    if follow_url.as_str().starts_with(CAS_LOGIN_BASE) {
        return Err(IwutError::InvalidCredentials);
    }
    if !follow_status.is_success()
        && !is_recoverable_root_404(follow_url, follow_status, allow_root_404)
    {
        return Err(IwutError::Network {
            detail: format!("CAS mobile redirect returned HTTP {follow_status}"),
        });
    }
    Ok(())
}

async fn handle_cas_post_response(
    resp: reqwest::Response,
    policy_failure: &TlsPolicyFailureSlot,
    allow_root_404: bool,
    pending_sms: &mut Option<PendingSmsChallenge>,
    check_wrong_password: bool,
    label: &str,
) -> Result<(), IwutError> {
    let status = resp.status();
    let final_url = resp.url().clone();
    ensure_allowed_whut_url(final_url.as_str())?;

    if final_url.as_str().starts_with(CAS_LOGIN_BASE) {
        if !status.is_success() {
            return Err(IwutError::Network {
                detail: format!("{label} returned HTTP {status}"),
            });
        }
        let body = resp.text().await.map_err(|e| {
            map_reqwest_error(e, policy_failure, &format!("{label} response read failed"))
        })?;
        if check_wrong_password && is_wrong_password_html(&body) {
            return Err(IwutError::InvalidCredentials);
        }
        if let Some(challenge) = detect_sms_challenge(&body, final_url.as_str(), allow_root_404) {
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
            detail: format!("{label} redirect returned HTTP {status}"),
        })
    }
}

pub async fn cas_login_for_service(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
    creds: Option<&SecretCredentials>,
    visitor_id: &str,
    target_service_url: &str,
    pending_sms: &mut Option<PendingSmsChallenge>,
) -> Result<(), IwutError> {
    cas_login_for_service_opts(
        client,
        policy_failure,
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
    policy_failure: &TlsPolicyFailureSlot,
    creds: Option<&SecretCredentials>,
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
    let init_resp =
        send_whut_request(client, client.get(&login_url), policy_failure, "CAS GET").await?;
    let init_status = init_resp.status();
    let init_url = init_resp.url().clone();

    if evaluate_cas_init_response(&init_url, init_status, allow_root_404, creds.is_some())? {
        return Ok(());
    }
    let creds = creds.ok_or(IwutError::InvalidCredentials)?;

    let login_html = init_resp
        .text()
        .await
        .map_err(|e| map_reqwest_error(e, policy_failure, "CAS body read failed"))?;
    let lt = extract_hidden_input(&login_html, "lt").unwrap_or_default();
    let execution = extract_hidden_input(&login_html, "execution").unwrap_or_else(|| "e1s1".into());
    let event_id = extract_hidden_input(&login_html, "_eventId").unwrap_or_else(|| "submit".into());

    // 2. Fetch ephemeral RSA public key from CAS.
    let rsa_json =
        send_whut_json(client, client.post(CAS_RSA_URL), policy_failure, "CAS RSA").await?;
    let public_key = rsa_json["publicKey"]
        .as_str()
        .ok_or_else(|| IwutError::Parse {
            detail: "CAS RSA JSON missing publicKey".into(),
        })?;

    // 3. Encrypt strictly per live login_whut.js: ul, pl RSA-encrypted; rsa left empty.
    let ul = encrypt_cas_rsa(&creds.username, public_key)?;
    let pl = encrypt_cas_rsa(&creds.password, public_key)?;

    // 4. Submit encrypted login form and follow CAS ticket redirect into target WUT service.
    let resp = send_whut_request(
        client,
        client.post(&login_url).form(&[
            ("rsa", ""),
            ("ul", ul.as_str()),
            ("pl", pl.as_str()),
            ("lt", lt.as_str()),
            ("execution", execution.as_str()),
            ("_eventId", event_id.as_str()),
            ("visitorId", visitor_id),
            ("ua", SYNTHETIC_UA_JSON),
        ]),
        policy_failure,
        "CAS POST",
    )
    .await?;

    handle_cas_post_response(
        resp,
        policy_failure,
        allow_root_404,
        pending_sms,
        true,
        "CAS login",
    )
    .await
}

pub async fn cas_submit_sms_code(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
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

    let mut form = challenge.hidden_fields.clone();
    if !form.iter().any(|(k, _)| k == "_eventId") {
        form.push(("_eventId".into(), "submit".into()));
    }
    upsert_form_field(&mut form, &challenge.sms_field_name, code.trim());

    let effective_allow_404 = allow_root_404 || challenge.allow_root_404;

    let resp = match send_whut_request(
        client,
        client.post(&challenge.login_url).form(&form),
        policy_failure,
        "CAS SMS POST",
    )
    .await
    {
        Ok(resp) => resp,
        Err(err) => {
            if matches!(err, IwutError::Network { .. }) {
                *pending_sms = Some(challenge);
            }
            return Err(err);
        }
    };

    handle_cas_post_response(
        resp,
        policy_failure,
        effective_allow_404,
        pending_sms,
        false,
        "CAS SMS",
    )
    .await
}

pub async fn cas_fetch_mobile_captcha(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
) -> Result<Vec<u8>, IwutError> {
    let resp = send_whut_request(
        client,
        client.get(CAS_CODE_URL),
        policy_failure,
        "CAS captcha GET",
    )
    .await?;
    let status = resp.status();
    if !status.is_success() {
        return Err(IwutError::Network {
            detail: format!("CAS captcha returned HTTP {status}"),
        });
    }
    let bytes = resp
        .bytes()
        .await
        .map_err(|e| map_reqwest_error(e, policy_failure, "CAS captcha read failed"))?;
    Ok(bytes.to_vec())
}

pub async fn cas_send_mobile_sms(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
    mobile: &str,
    captcha: &str,
) -> Result<(), IwutError> {
    let random = random_param();
    let data = send_whut_json(
        client,
        client.post(CAS_MOBILE_URL).form(&[
            ("method", "sendMobileCode"),
            ("sendConfirm", captcha.trim()),
            ("mobile", mobile.trim()),
            ("random", random.as_str()),
        ]),
        policy_failure,
        "CAS sendMobileCode",
    )
    .await?;
    check_send_mobile_sms_response(&data)
}

pub async fn cas_login_mobile(
    client: &reqwest::Client,
    policy_failure: &TlsPolicyFailureSlot,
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

    let data = send_whut_json(
        client,
        client.post(CAS_MOBILE_URL).form(&form),
        policy_failure,
        "CAS mobile login",
    )
    .await?;
    match parse_mobile_login_response(&data, policy_failure)? {
        MobileLoginOutcome::AccountSelectionRequired { accounts } => {
            Err(IwutError::MobileAccountSelectionRequired { accounts })
        }
        MobileLoginOutcome::Rejected { .. } => Err(IwutError::InvalidCredentials),
        MobileLoginOutcome::Success {
            redirect_url: Some(redirect_url),
        } => {
            let follow_resp = send_whut_request(
                client,
                client.get(&redirect_url),
                policy_failure,
                "CAS mobile redirect",
            )
            .await?;
            let follow_status = follow_resp.status();
            let follow_url = follow_resp.url().clone();
            validate_mobile_redirect_response(&follow_url, follow_status, allow_root_404)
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
            extract_input_tag_by_attr(multiline, "name", "execution").map(|s| s.contains("e2s3")),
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
            true,
        )
        .expect("should detect #PM1 SMS challenge");
        assert_eq!(
            challenge.login_url,
            "https://zhlgd.whut.edu.cn/tpass/login?service=https%3A%2F%2Ftalent.whut.edu.cn%2F"
        );
        assert_eq!(challenge.sms_field_name, "phoneCode");
        assert_eq!(challenge.phone_tail, "8899");
        assert!(challenge.allow_root_404);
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
        let fallback =
            detect_sms_challenge(fallback_html, "https://zhlgd.whut.edu.cn/tpass/login", false)
                .expect("should detect fallback #PM1 challenge");
        assert_eq!(fallback.sms_field_name, "PM1");
        assert_eq!(fallback.phone_tail, "4321");
        assert!(!fallback.allow_root_404);

        assert!(detect_sms_challenge(r#"<input id="un" name="un">"#, CAS_LOGIN_BASE, false).is_none());
    }

    #[tokio::test]
    async fn test_cas_submit_sms_without_pending_challenge_returns_parse_error() {
        let client = reqwest::Client::new();
        let policy_failure = TlsPolicyFailureSlot::default();
        let mut pending = None;
        let err = cas_submit_sms_code(&client, &policy_failure, "123456", false, &mut pending)
            .await
            .expect_err("must return Parse error when no pending SMS challenge exists");
        assert!(
            matches!(err, IwutError::Parse { ref detail } if detail.contains("no pending SMS challenge")),
            "expected Parse error, got {err:?}"
        );
        assert!(pending.is_none());
    }

    #[tokio::test]
    async fn test_cas_submit_sms_restores_challenge_on_transient_send_error() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
            .await
            .expect("bind loopback");
        let addr = listener.local_addr().expect("local addr");
        let accept_task = tokio::spawn(async move {
            let _ = listener.accept().await;
        });

        let client = reqwest::Client::builder()
            .resolve("zhlgd.whut.edu.cn", addr)
            .build()
            .expect("build client");
        let policy_failure = TlsPolicyFailureSlot::default();
        let challenge = PendingSmsChallenge {
            login_url: format!("https://zhlgd.whut.edu.cn:{}/tpass/login", addr.port()),
            sms_field_name: "PM1".into(),
            hidden_fields: vec![("lt".into(), "LT-1".into())],
            phone_tail: "8899".into(),
            allow_root_404: true,
        };
        let mut pending = Some(challenge.clone());

        let err = cas_submit_sms_code(&client, &policy_failure, "123456", false, &mut pending)
            .await
            .expect_err("must fail when peer immediately closes socket");
        let _ = accept_task.await;
        assert!(
            matches!(err, IwutError::Network { .. }),
            "expected Network error, got {err:?}"
        );
        assert_eq!(pending, Some(challenge));
    }

    #[test]
    fn test_cas_cookie_session_reuse_and_mobile_hardening() {
        let talent_root = reqwest::Url::parse("https://talent.whut.edu.cn/").expect("url");
        let cas_login = reqwest::Url::parse("https://zhlgd.whut.edu.cn/tpass/login?service=x").expect("url");
        let jwxt_home = reqwest::Url::parse("https://jwxt.whut.edu.cn/jwapp/sys/homeapp/index.do").expect("url");

        // Valid CASTGC redirect succeeds without credentials (including talent root 404).
        assert!(
            evaluate_cas_init_response(&talent_root, StatusCode::NOT_FOUND, true, false).unwrap()
        );
        assert!(evaluate_cas_init_response(&jwxt_home, StatusCode::OK, false, false).unwrap());
        // Staying on CAS login without credentials returns InvalidCredentials.
        assert!(matches!(
            evaluate_cas_init_response(&cas_login, StatusCode::OK, false, false),
            Err(IwutError::InvalidCredentials)
        ));
        // Staying on CAS login with credentials proceeds to form login.
        assert!(!evaluate_cas_init_response(&cas_login, StatusCode::OK, false, true).unwrap());

        // cas_send_mobile_sms requires result == true.
        assert!(check_send_mobile_sms_response(&json!({"result": true})).is_ok());
        assert!(check_send_mobile_sms_response(&json!({"result": "true"})).is_ok());
        assert!(matches!(
            check_send_mobile_sms_response(&json!({"result": false, "error": "图形验证码错误"})),
            Err(IwutError::Network { ref detail }) if detail == "图形验证码错误"
        ));
        assert!(matches!(
            check_send_mobile_sms_response(&json!({})),
            Err(IwutError::Network { .. })
        ));

        // cas_login_mobile rejects redirects that land back on CAS_LOGIN_BASE.
        assert!(matches!(
            validate_mobile_redirect_response(&cas_login, StatusCode::OK, false),
            Err(IwutError::InvalidCredentials)
        ));
        assert!(validate_mobile_redirect_response(&talent_root, StatusCode::NOT_FOUND, true).is_ok());
        assert!(validate_mobile_redirect_response(&jwxt_home, StatusCode::OK, false).is_ok());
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
        let slot = TlsPolicyFailureSlot::default();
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
            parse_mobile_login_response(&numberlist, &slot).expect("numberlist parse"),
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
            parse_mobile_login_response(&rejected, &slot).expect("rejected parse"),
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
            parse_mobile_login_response(&redirect_ok, &slot).expect("redirect parse"),
            MobileLoginOutcome::Success {
                redirect_url: Some("https://talent.whut.edu.cn/?ticket=ST-123".into()),
            }
        );

        let redirect_http_whut = json!({
            "result": "true",
            "numberlist": [],
            "redirectUrl": "http://talent.whut.edu.cn/index.html"
        });
        assert_eq!(
            parse_mobile_login_response(&redirect_http_whut, &slot)
                .expect("http whut redirect should upgrade to https"),
            MobileLoginOutcome::Success {
                redirect_url: Some("https://talent.whut.edu.cn/index.html".into()),
            }
        );

        let redirect_evil = json!({
            "result": "true",
            "redirectUrl": "https://evil.example.com/steal"
        });
        assert!(matches!(
            parse_mobile_login_response(&redirect_evil, &slot),
            Err(IwutError::DisallowedHost { .. })
        ));

        let redirect_http_evil = json!({
            "result": "true",
            "redirectUrl": "http://evil.example.com/steal"
        });
        assert!(matches!(
            parse_mobile_login_response(&redirect_http_evil, &slot),
            Err(IwutError::DisallowedHost { .. })
        ));
    }

    #[test]
    fn test_is_recoverable_root_404_talent_index_html_and_boundaries() {
        let talent_root = reqwest::Url::parse("https://talent.whut.edu.cn/").expect("url");
        let talent_index =
            reqwest::Url::parse("https://talent.whut.edu.cn/index.html").expect("url");
        let talent_other =
            reqwest::Url::parse("https://talent.whut.edu.cn/other.html").expect("url");
        let talent_query =
            reqwest::Url::parse("https://talent.whut.edu.cn/index.html?ticket=ST-1").expect("url");
        let jwxt_index = reqwest::Url::parse("https://jwxt.whut.edu.cn/index.html").expect("url");
        let jwxt_root = reqwest::Url::parse("https://jwxt.whut.edu.cn/").expect("url");

        assert!(is_recoverable_root_404(
            &talent_root,
            StatusCode::NOT_FOUND,
            true
        ));
        assert!(is_recoverable_root_404(
            &talent_index,
            StatusCode::NOT_FOUND,
            true
        ));
        assert!(!is_recoverable_root_404(
            &talent_index,
            StatusCode::NOT_FOUND,
            false
        ));
        assert!(!is_recoverable_root_404(
            &talent_index,
            StatusCode::INTERNAL_SERVER_ERROR,
            true
        ));
        assert!(!is_recoverable_root_404(
            &talent_other,
            StatusCode::NOT_FOUND,
            true
        ));
        assert!(!is_recoverable_root_404(
            &talent_query,
            StatusCode::NOT_FOUND,
            true
        ));
        assert!(!is_recoverable_root_404(
            &jwxt_index,
            StatusCode::NOT_FOUND,
            true
        ));
        assert!(!is_recoverable_root_404(
            &jwxt_root,
            StatusCode::NOT_FOUND,
            true
        ));
    }
}
