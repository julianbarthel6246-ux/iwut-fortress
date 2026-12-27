use std::sync::OnceLock;

use regex::Regex;
use serde::Deserialize;
use zeroize::Zeroizing;

use crate::crypto::{encrypt_cas_rsa, SecretCredentials};
use crate::models::IwutError;
use crate::tls::ensure_allowed_whut_url;

const CAS_RSA_URL: &str = "https://zhlgd.whut.edu.cn/tpass/rsa";
const CAS_LOGIN_BASE: &str = "https://zhlgd.whut.edu.cn/tpass/login";

static INPUT_TAG_RE: OnceLock<Regex> = OnceLock::new();
static VALUE_ATTR_RE: OnceLock<Regex> = OnceLock::new();
static SMS_TAIL_RE: OnceLock<Regex> = OnceLock::new();

#[derive(Deserialize)]
struct RsaResponse {
    #[serde(rename = "publicKey")]
    public_key: String,
}

pub async fn cas_login_for_service(
    client: &reqwest::Client,
    creds: &SecretCredentials,
    target_service_url: &str,
) -> Result<(), IwutError> {
    ensure_allowed_whut_url(target_service_url)?;

    let encoded_service = url::form_urlencoded::byte_serialize(target_service_url.as_bytes())
        .collect::<String>();
    let login_url = format!("{CAS_LOGIN_BASE}?service={encoded_service}");

    // 1. Load CAS login page; if session is already valid, CAS redirects straight to target service
    let init_resp = client
        .get(&login_url)
        .send()
        .await
        .map_err(|e| IwutError::Network {
            detail: format!("CAS GET failed: {e}"),
        })?;
    if !init_resp.status().is_success() {
        return Err(IwutError::Network {
            detail: format!("CAS GET returned HTTP {}", init_resp.status()),
        });
    }
    if !init_resp.url().as_str().starts_with(CAS_LOGIN_BASE) {
        ensure_allowed_whut_url(init_resp.url().as_str())?;
        return Ok(());
    }
    let login_html = init_resp.text().await.map_err(|e| IwutError::Network {
        detail: format!("CAS body read failed: {e}"),
    })?;

    let lt = extract_hidden_input(&login_html, "lt").unwrap_or_default();
    let execution = extract_hidden_input(&login_html, "execution").unwrap_or_else(|| "e1s1".into());

    // 2. Fetch ephemeral RSA public key from CAS
    let rsa_http = client
        .post(CAS_RSA_URL)
        .send()
        .await
        .map_err(|e| IwutError::Network {
            detail: format!("CAS RSA fetch failed: {e}"),
        })?;
    if !rsa_http.status().is_success() {
        return Err(IwutError::Network {
            detail: format!("CAS RSA returned HTTP {}", rsa_http.status()),
        });
    }
    let rsa_resp: RsaResponse = rsa_http.json().await.map_err(|e| IwutError::Parse {
        detail: format!("CAS RSA JSON parse failed: {e}"),
    })?;

    // 3. Encrypt credentials with RAII Zeroizing<String> (zeroized even on early `?` returns)
    let rsa_combined = Zeroizing::new(format!("{}{}{}", creds.username, creds.password, lt));
    let ul = encrypt_cas_rsa(&creds.username, &rsa_resp.public_key)?;
    let pl = encrypt_cas_rsa(&creds.password, &rsa_resp.public_key)?;
    let rsa_field = encrypt_cas_rsa(&rsa_combined, &rsa_resp.public_key)?;

    // 4. Submit encrypted form and follow CAS ticket redirect into target WUT service
    let resp = client
        .post(&login_url)
        .form(&[
            ("rsa", rsa_field.as_str()),
            ("ul", ul.as_str()),
            ("pl", pl.as_str()),
            ("lt", lt.as_str()),
            ("execution", execution.as_str()),
            ("_eventId", "submit"),
        ])
        .send()
        .await
        .map_err(|e| IwutError::Network {
            detail: format!("CAS POST failed: {e}"),
        })?;

    let status = resp.status();
    let final_url = resp.url().as_str().to_string();
    ensure_allowed_whut_url(&final_url)?;
    let body = resp.text().await.map_err(|e| IwutError::Network {
        detail: format!("CAS response read failed: {e}"),
    })?;

    if !status.is_success() {
        return Err(IwutError::Network {
            detail: format!("CAS login returned HTTP {status}"),
        });
    }

    if final_url.starts_with(CAS_LOGIN_BASE) {
        if body.contains("密码错误") || body.contains("Incorrect Password") {
            return Err(IwutError::InvalidCredentials);
        }
        if body.contains("id=\"PM1\"") || body.contains("id='PM1'") {
            let tail = extract_sms_tail(&body);
            return Err(IwutError::SmsVerificationRequired { phone_tail: tail });
        }
        return Err(IwutError::InvalidCredentials);
    }

    Ok(())
}

fn extract_hidden_input(html: &str, field_name: &str) -> Option<String> {
    let tag_re = INPUT_TAG_RE.get_or_init(|| Regex::new(r"(?is)<input[^>]*>").expect("regex"));
    let val_re = VALUE_ATTR_RE
        .get_or_init(|| Regex::new(r#"(?i)value\s*=\s*["']([^"']*)["']"#).expect("regex"));
    let name_re = Regex::new(&format!(
        r#"(?i)name\s*=\s*["']{}["']"#,
        regex::escape(field_name)
    ))
    .ok()?;

    for tag in tag_re.find_iter(html) {
        let s = tag.as_str();
        if name_re.is_match(s) {
            if let Some(cap) = val_re.captures(s) {
                return cap.get(1).map(|m| m.as_str().to_string());
            }
        }
    }
    None
}

fn extract_sms_tail(html: &str) -> String {
    let re = SMS_TAIL_RE.get_or_init(|| Regex::new(r"尾号为?\s*(\d{3,4})").expect("regex"));
    re.captures(html)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string())
        .unwrap_or_default()
}
