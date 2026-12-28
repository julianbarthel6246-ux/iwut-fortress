use std::sync::{Arc, Mutex, OnceLock};

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use reqwest::redirect::Policy;
use reqwest::{Method, StatusCode};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::client::WebPkiServerVerifier;
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{
    CertificateError, ClientConfig, DigitallySignedStruct, Error as TlsError, RootCertStore,
    SignatureScheme,
};
use sha2::{Digest, Sha256};
use url::Url;
use x509_parser::prelude::FromDer;

use crate::models::IwutError;

static CRYPTO_PROVIDER_INIT: OnceLock<()> = OnceLock::new();

pub const WHUT_CA_SPKI_PINS: &[&str] = &[
    // DigiCert Basic OV G2 TLS CN RSA4096 SHA256 2022 CA1 (exp 2032-12-14), from cert_1.pem
    "2tJ8M/9cRsT1fURyr1gOdW2fbIxW49qcEvw7Zfco3hM=",
    // DigiCert Global Root G2 (exp 2038-01-15), verified against webpki_roots::TLS_SERVER_ROOTS
    "i7WTqTvh0OioIruIfFR4kMPnBqrS2rdiVPl/s2uC/CY=",
];
pub const WHUT_EXPECTED_ORG: &str = "武汉理工大学";

// `ring` is kept intentionally (instead of aws-lc-rs) for clean Android cross-compilation.
#[allow(deprecated)]
fn ring_crypto_provider() -> rustls::crypto::CryptoProvider {
    rustls::crypto::ring::default_provider()
}

fn ensure_crypto_provider() {
    CRYPTO_PROVIDER_INIT.get_or_init(|| {
        let _ = ring_crypto_provider().install_default();
    });
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TlsPolicyFailure {
    PinMismatch(String),
    DisallowedHost(String),
}

#[derive(Debug, Default)]
pub struct TlsPolicyFailureSlot(Mutex<Option<TlsPolicyFailure>>);

impl TlsPolicyFailureSlot {
    pub fn record_pin_mismatch(&self, host: String) {
        let mut guard = self.0.lock().unwrap_or_else(|e| e.into_inner());
        *guard = Some(TlsPolicyFailure::PinMismatch(host));
    }

    pub fn record_disallowed_host(&self, host: String) {
        let mut guard = self.0.lock().unwrap_or_else(|e| e.into_inner());
        *guard = Some(TlsPolicyFailure::DisallowedHost(host));
    }

    pub fn take(&self) -> Option<TlsPolicyFailure> {
        let mut guard = self.0.lock().unwrap_or_else(|e| e.into_inner());
        guard.take()
    }
}

pub fn is_allowed_whut_host(host: &str) -> bool {
    let lower = host.to_ascii_lowercase();
    lower == "whut.edu.cn" || lower.ends_with(".whut.edu.cn")
}

pub fn ensure_allowed_whut_url(raw_url: &str) -> Result<Url, IwutError> {
    let parsed = Url::parse(raw_url).map_err(|e| IwutError::Parse {
        detail: format!("invalid url: {e}"),
    })?;
    if parsed.scheme() != "https" {
        return Err(IwutError::DisallowedHost {
            host: parsed.as_str().to_string(),
        });
    }
    let host = parsed.host_str().unwrap_or_default();
    if is_allowed_whut_host(host) {
        Ok(parsed)
    } else {
        Err(IwutError::DisallowedHost {
            host: host.to_string(),
        })
    }
}

pub fn spki_sha256_b64(cert: &CertificateDer<'_>) -> Result<String, TlsError> {
    let (_, parsed) = x509_parser::certificate::X509Certificate::from_der(cert.as_ref())
        .map_err(|_| TlsError::InvalidCertificate(CertificateError::BadEncoding))?;
    Ok(BASE64.encode(Sha256::digest(parsed.public_key().raw)))
}

/// Computes the Base64 SHA-256 of a trust anchor's full DER `SubjectPublicKeyInfo`.
/// `rustls::pki_types::TrustAnchor` stores SPKI contents without the outer ASN.1 `SEQUENCE` header.
fn trust_anchor_spki_sha256_b64(ta: &rustls::pki_types::TrustAnchor<'_>) -> String {
    let inner = ta.subject_public_key_info.as_ref();
    let mut spki_der = Vec::with_capacity(4 + inner.len());
    spki_der.push(0x30);
    if inner.len() < 128 {
        spki_der.push(inner.len() as u8);
    } else if inner.len() < 256 {
        spki_der.push(0x81);
        spki_der.push(inner.len() as u8);
    } else {
        spki_der.push(0x82);
        spki_der.push((inner.len() >> 8) as u8);
        spki_der.push((inner.len() & 0xff) as u8);
    }
    spki_der.extend_from_slice(inner);
    BASE64.encode(Sha256::digest(&spki_der))
}

pub fn verify_ov_organization(
    end_entity: &CertificateDer<'_>,
    expected_org: &str,
) -> Result<(), TlsError> {
    let (_, parsed) = x509_parser::certificate::X509Certificate::from_der(end_entity.as_ref())
        .map_err(|_| TlsError::InvalidCertificate(CertificateError::BadEncoding))?;
    let matched = parsed
        .subject()
        .iter_organization()
        .any(|attr| attr.as_str().ok() == Some(expected_org));
    if matched {
        Ok(())
    } else {
        Err(TlsError::InvalidCertificate(
            CertificateError::ApplicationVerificationFailure,
        ))
    }
}

pub fn map_reqwest_error(
    err: reqwest::Error,
    policy_failure: &TlsPolicyFailureSlot,
    context: &str,
) -> IwutError {
    match policy_failure.take() {
        Some(TlsPolicyFailure::PinMismatch(host)) => IwutError::CertificatePinMismatch { host },
        Some(TlsPolicyFailure::DisallowedHost(host)) => IwutError::DisallowedHost { host },
        None => IwutError::Network {
            detail: format!("{context}: {err}"),
        },
    }
}

const MAX_REDIRECTS: usize = 10;

pub(crate) fn resolve_and_upgrade_whut_redirect(
    base: &Url,
    location: &str,
    policy_failure: &TlsPolicyFailureSlot,
) -> Result<Url, IwutError> {
    let trimmed = location.trim();
    if trimmed.is_empty() {
        return Err(IwutError::Parse {
            detail: "empty redirect location".into(),
        });
    }
    let mut next = base.join(trimmed).map_err(|e| IwutError::Parse {
        detail: format!("invalid redirect url: {e}"),
    })?;
    match next.scheme() {
        "https" | "http" => {}
        _ => {
            let bad = next.as_str().to_string();
            policy_failure.record_disallowed_host(bad.clone());
            return Err(IwutError::DisallowedHost { host: bad });
        }
    }
    let host = next.host_str().unwrap_or_default();
    if !is_allowed_whut_host(host) {
        policy_failure.record_disallowed_host(host.to_string());
        return Err(IwutError::DisallowedHost {
            host: host.to_string(),
        });
    }
    if next.scheme() == "http" {
        if next.port() == Some(80) {
            let _ = next.set_port(None);
        }
        if next.set_scheme("https").is_err() {
            let bad = next.as_str().to_string();
            policy_failure.record_disallowed_host(bad.clone());
            return Err(IwutError::DisallowedHost { host: bad });
        }
        if next.port() == Some(80) {
            let _ = next.set_port(None);
        }
    }
    Ok(next)
}

pub(crate) async fn send_whut_request_keep_pin(
    client: &reqwest::Client,
    initial: reqwest::RequestBuilder,
    policy_failure: &TlsPolicyFailureSlot,
    label: &str,
) -> Result<reqwest::Response, IwutError> {
    let initial_req = initial
        .build()
        .map_err(|e| map_reqwest_error(e, policy_failure, label))?;
    let accept_header = initial_req.headers().get(reqwest::header::ACCEPT).cloned();
    let mut method = initial_req.method().clone();
    let mut replay_req = if method != Method::GET && method != Method::HEAD {
        initial_req.try_clone()
    } else {
        None
    };
    let mut prev_host = initial_req.url().host_str().map(str::to_ascii_lowercase);

    let mut resp = client
        .execute(initial_req)
        .await
        .map_err(|e| map_reqwest_error(e, policy_failure, label))?;

    let mut hops: usize = 0;
    loop {
        let status = resp.status();
        if !matches!(
            status,
            StatusCode::MOVED_PERMANENTLY
                | StatusCode::FOUND
                | StatusCode::SEE_OTHER
                | StatusCode::TEMPORARY_REDIRECT
                | StatusCode::PERMANENT_REDIRECT
        ) {
            break;
        }
        let Some(location_header) = resp.headers().get(reqwest::header::LOCATION) else {
            break;
        };
        if hops >= MAX_REDIRECTS {
            return Err(IwutError::Network {
                detail: format!("{label}: too many redirects"),
            });
        }
        let location = std::str::from_utf8(location_header.as_bytes()).map_err(|_| {
            IwutError::Parse {
                detail: format!("{label}: non-UTF-8 redirect Location header"),
            }
        })?;
        let next_url = resolve_and_upgrade_whut_redirect(resp.url(), location, policy_failure)?;
        hops += 1;
        drop(resp);

        let preserve_non_get = matches!(
            status,
            StatusCode::TEMPORARY_REDIRECT | StatusCode::PERMANENT_REDIRECT
        ) && method != Method::GET
            && method != Method::HEAD;

        if preserve_non_get {
            let Some(mut next_req) = replay_req.as_ref().and_then(reqwest::Request::try_clone)
            else {
                return Err(IwutError::Network {
                    detail: format!("{label}: cannot replay {method} redirect"),
                });
            };
            let next_host = next_url.host_str().map(str::to_ascii_lowercase);
            if prev_host != next_host {
                next_req.headers_mut().remove(reqwest::header::AUTHORIZATION);
                next_req.headers_mut().remove(reqwest::header::COOKIE);
            }
            *next_req.url_mut() = next_url;
            prev_host = next_host;
            resp = client
                .execute(next_req)
                .await
                .map_err(|e| map_reqwest_error(e, policy_failure, label))?;
        } else {
            let next_method = if method == Method::HEAD && status != StatusCode::SEE_OTHER {
                Method::HEAD
            } else {
                Method::GET
            };
            method = next_method.clone();
            replay_req = None;
            prev_host = next_url.host_str().map(str::to_ascii_lowercase);
            let mut builder = client.request(next_method, next_url);
            if let Some(ref accept) = accept_header {
                builder = builder.header(reqwest::header::ACCEPT, accept.clone());
            }
            resp = builder
                .send()
                .await
                .map_err(|e| map_reqwest_error(e, policy_failure, label))?;
        }
    }

    ensure_allowed_whut_url(resp.url().as_str())?;
    Ok(resp)
}

pub(crate) async fn send_whut_request(
    client: &reqwest::Client,
    initial: reqwest::RequestBuilder,
    policy_failure: &TlsPolicyFailureSlot,
    label: &str,
) -> Result<reqwest::Response, IwutError> {
    policy_failure.take();
    send_whut_request_keep_pin(client, initial, policy_failure, label).await
}

pub(crate) async fn send_whut_json_keep_pin(
    client: &reqwest::Client,
    req: reqwest::RequestBuilder,
    policy_failure: &TlsPolicyFailureSlot,
    label: &str,
) -> Result<serde_json::Value, IwutError> {
    let resp = send_whut_request_keep_pin(client, req, policy_failure, label).await?;
    let status = resp.status();
    if !status.is_success() {
        return Err(IwutError::Network {
            detail: format!("{label} returned HTTP {status}"),
        });
    }
    let body = resp
        .text()
        .await
        .map_err(|e| map_reqwest_error(e, policy_failure, &format!("{label} read failed")))?;
    serde_json::from_str(&body).map_err(|e| IwutError::Parse {
        detail: format!("{label} JSON parse failed: {e}"),
    })
}

pub(crate) async fn send_whut_json(
    client: &reqwest::Client,
    req: reqwest::RequestBuilder,
    policy_failure: &TlsPolicyFailureSlot,
    label: &str,
) -> Result<serde_json::Value, IwutError> {
    policy_failure.take();
    send_whut_json_keep_pin(client, req, policy_failure, label).await
}

#[derive(Debug)]
struct WutPinnedVerifier {
    inner: Arc<WebPkiServerVerifier>,
    pinned_root_verifier: Option<Arc<WebPkiServerVerifier>>,
    strict_pinning: bool,
    pins: &'static [&'static str],
    expected_org: &'static str,
    policy_failure: Arc<TlsPolicyFailureSlot>,
}

impl WutPinnedVerifier {
    fn new(
        strict_pinning: bool,
        pins: &'static [&'static str],
        expected_org: &'static str,
        policy_failure: Arc<TlsPolicyFailureSlot>,
    ) -> Result<Self, IwutError> {
        let mut root_store = RootCertStore::empty();
        root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
        Self::from_root_store(root_store, strict_pinning, pins, expected_org, policy_failure)
    }

    fn from_root_store(
        root_store: RootCertStore,
        strict_pinning: bool,
        pins: &'static [&'static str],
        expected_org: &'static str,
        policy_failure: Arc<TlsPolicyFailureSlot>,
    ) -> Result<Self, IwutError> {
        ensure_crypto_provider();
        let provider = Arc::new(ring_crypto_provider());
        let inner = WebPkiServerVerifier::builder_with_provider(
            Arc::new(root_store),
            Arc::clone(&provider),
        )
        .build()
        .map_err(|e| IwutError::Crypto {
            detail: format!("failed to build WebPKI verifier: {e}"),
        })?;

        let mut pinned_roots = RootCertStore::empty();
        pinned_roots.extend(
            webpki_roots::TLS_SERVER_ROOTS
                .iter()
                .filter(|ta| {
                    let hash = trust_anchor_spki_sha256_b64(ta);
                    pins.contains(&hash.as_str())
                })
                .cloned(),
        );
        let pinned_root_verifier = if pinned_roots.is_empty() {
            None
        } else {
            Some(
                WebPkiServerVerifier::builder_with_provider(Arc::new(pinned_roots), provider)
                    .build()
                    .map_err(|e| IwutError::Crypto {
                        detail: format!("failed to build pinned-root WebPKI verifier: {e}"),
                    })?,
            )
        };

        Ok(Self {
            inner,
            pinned_root_verifier,
            strict_pinning,
            pins,
            expected_org,
            policy_failure,
        })
    }

    fn verify_chained_to_pinned_cert(
        cert: &CertificateDer<'_>,
        end_entity: &CertificateDer<'_>,
        intermediates: &[CertificateDer<'_>],
        server_name: &ServerName<'_>,
        ocsp_response: &[u8],
        now: UnixTime,
    ) -> bool {
        let mut store = RootCertStore::empty();
        if store.add(cert.clone()).is_err() {
            return false;
        }
        let Ok(verifier) = WebPkiServerVerifier::builder_with_provider(
            Arc::new(store),
            Arc::new(ring_crypto_provider()),
        )
        .build() else {
            return false;
        };
        verifier
            .verify_server_cert(end_entity, intermediates, server_name, ocsp_response, now)
            .is_ok()
    }

    fn verify_pins_and_org(
        &self,
        host: &str,
        end_entity: &CertificateDer<'_>,
        intermediates: &[CertificateDer<'_>],
        server_name: &ServerName<'_>,
        ocsp_response: &[u8],
        now: UnixTime,
    ) -> Result<(), TlsError> {
        if verify_ov_organization(end_entity, self.expected_org).is_err() {
            self.policy_failure.record_pin_mismatch(host.to_string());
            return Err(TlsError::InvalidCertificate(
                CertificateError::ApplicationVerificationFailure,
            ));
        }

        let chained_to_pinned_root = self.pinned_root_verifier.as_ref().is_some_and(|rv| {
            rv.verify_server_cert(end_entity, intermediates, server_name, ocsp_response, now)
                .is_ok()
        });

        let leaf_spki_matched = spki_sha256_b64(end_entity)
            .map(|spki| self.pins.contains(&spki.as_str()))
            .unwrap_or(false);

        let chained_to_pinned_intermediate =
            !chained_to_pinned_root && !leaf_spki_matched && intermediates.iter().any(|cert| {
                spki_sha256_b64(cert)
                    .map(|spki| self.pins.contains(&spki.as_str()))
                    .unwrap_or(false)
                    && Self::verify_chained_to_pinned_cert(
                        cert,
                        end_entity,
                        intermediates,
                        server_name,
                        ocsp_response,
                        now,
                    )
            });

        if !(chained_to_pinned_root || leaf_spki_matched || chained_to_pinned_intermediate) {
            self.policy_failure.record_pin_mismatch(host.to_string());
            return Err(TlsError::InvalidCertificate(
                CertificateError::ApplicationVerificationFailure,
            ));
        }
        Ok(())
    }
}

impl ServerCertVerifier for WutPinnedVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        intermediates: &[CertificateDer<'_>],
        server_name: &ServerName<'_>,
        ocsp_response: &[u8],
        now: UnixTime,
    ) -> Result<ServerCertVerified, TlsError> {
        let host = match server_name {
            ServerName::DnsName(dns) => dns.as_ref().to_ascii_lowercase(),
            _ => return Err(TlsError::InvalidCertificate(CertificateError::NotValidForName)),
        };

        if !is_allowed_whut_host(&host) {
            self.policy_failure.record_disallowed_host(host);
            return Err(TlsError::InvalidCertificate(CertificateError::NotValidForName));
        }

        let verified = self.inner.verify_server_cert(
            end_entity,
            intermediates,
            server_name,
            ocsp_response,
            now,
        )?;
        if self.strict_pinning {
            self.verify_pins_and_org(&host, end_entity, intermediates, server_name, ocsp_response, now)?;
        }
        Ok(verified)
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        self.inner.verify_tls12_signature(message, cert, dss)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        self.inner.verify_tls13_signature(message, cert, dss)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.inner.supported_verify_schemes()
    }
}

pub fn build_wut_http_client_with_jar(
    strict_pinning: bool,
    policy_failure: Arc<TlsPolicyFailureSlot>,
) -> Result<(reqwest::Client, Arc<reqwest::cookie::Jar>), IwutError> {
    let verifier = Arc::new(WutPinnedVerifier::new(
        strict_pinning,
        WHUT_CA_SPKI_PINS,
        WHUT_EXPECTED_ORG,
        policy_failure,
    )?);
    let provider = Arc::new(ring_crypto_provider());
    let tls_config = ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|e| IwutError::Crypto {
            detail: format!("failed to configure TLS protocol versions: {e}"),
        })?
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_no_client_auth();

    let jar = Arc::new(reqwest::cookie::Jar::default());
    let client = reqwest::Client::builder()
        .use_preconfigured_tls(tls_config)
        .https_only(true)
        .no_proxy()
        .redirect(Policy::none())
        .cookie_provider(Arc::clone(&jar))
        .timeout(std::time::Duration::from_secs(20))
        .user_agent(
            "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        .build()
        .map_err(|e| IwutError::Network {
            detail: format!("failed to construct HTTP client: {e}"),
        })?;
    Ok((client, jar))
}

#[cfg(test)]
mod tests {
    use super::*;

    const WHUT_LEAF_PEM: &str = "\
-----BEGIN CERTIFICATE-----
MIIHmjCCBYKgAwIBAgIQBXIU22Ie+8gBAcyTdbNH5DANBgkqhkiG9w0BAQsFADBk
MQswCQYDVQQGEwJVUzEXMBUGA1UEChMORGlnaUNlcnQsIEluYy4xPDA6BgNVBAMT
M0RpZ2lDZXJ0IEJhc2ljIE9WIEcyIFRMUyBDTiBSU0E0MDk2IFNIQTI1NiAyMDIy
IENBMTAeFw0yNjEyMjIwMDAwMDBaFw0yNzA3MDgyMzU5NTlaMG4xCzAJBgNVBAYT
AkNOMRIwEAYDVQQIDAnmuZbljJfnnIExEjAQBgNVBAcMCeatpuaxieW4gjEbMBkG
A1UECgwS5q2m5rGJ55CG5bel5aSn5a2mMRowGAYDVQQDExF6aGxnZC53aHV0LmVk
dS5jbjCCASIwDQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBAM1xu8zRU4Hi8wVM
/oOL6dbbJhk2CHBYewQsjpnb8ooyzyhw1ZezNwgCgTdamwyPM8KnvANH2taY1Pa3
oapUdDN2CPIJNSsxX48xwOLaQZ6fcoViOXTxavsLEK7S5M/GD0KUVIzm44ha9S9r
6PBqz2MYQcjyi6Y2s2IH1gJS0T2mxf3k0jeevQioKt6ZZNfi6t96yLgAVGs2QgLk
SjeGxFIsFaf163Djxxfw9Y88mvv/6t+TiTGQLReAfZg7UpwqhKaGt1gjTxrrSCzA
8QCYC0jcJ9m2OP96q+/fmEa0x4o3GvZsDdX9J1jdWugyF9p+W58AQW/XuLWbBN3O
t1iu3LsCAwEAAaOCAzwwggM4MB8GA1UdIwQYMBaAFKlIy6jYwieMMy/aZu4b3cDD
ywdDMB0GA1UdDgQWBBQmt5v4u5l95voELpohbT9xQ8jT9zAcBgNVHREEFTATghF6
aGxnZC53aHV0LmVkdS5jbjA+BgNVHSAENzA1MDMGBmeBDAECAjApMCcGCCsGAQUF
BwIBFhtodHRwOi8vd3d3LmRpZ2ljZXJ0LmNvbS9DUFMwDgYDVR0PAQH/BAQDAgWg
MBMGA1UdJQQMMAoGCCsGAQUFBwMBMFgGA1UdHwRRME8wTaBLoEmGR2h0dHA6Ly9j
cmwuZGlnaWNlcnQuY24vRGlnaUNlcnRCYXNpY09WRzJUTFNDTlJTQTQwOTZTSEEy
NTYyMDIyQ0ExLTcuY3JsMIGKBggrBgEFBQcBAQR+MHwwIwYIKwYBBQUHMAGGF2h0
dHA6Ly9vY3NwLmRpZ2ljZXJ0LmNuMFUGCCsGAQUFBzAChklodHRwOi8vY2FjZXJ0
cy5kaWdpY2VydC5jbi9EaWdpQ2VydEJhc2ljT1ZHMlRMU0NOUlNBNDA5NlNIQTI1
NjIwMjJDQTEuY3J0MAwGA1UdEwEB/wQCMAAwggF8BgorBgEEAdZ5AgQCBIIBbASC
AWgBZgB3AExj3JjlnB2riPYeij3ero+rRKM3e1+blMP7oZz8wb4mAAABoptHnmsA
AAQDAEgwRgIhAPWm74u4zwb9TjL7lWnwinnhfUIknnsCjRqp5RHfvNMWAiEAsiin
w3sKM4XcJC6oCq9fYszvM76cm3y4mw3yv+npUEQAdAA3qgfMIW8ubZGccJ0k2Pcx
sA8rFHxiHMCRpfoahNgW3QAAAaKbR56dAAAEAwBFMEMCIG9NYmkRSNyiDSCldMa+
zc9DaxQMsfeiJZjoW1wu2KMMAh8p2aE5EBxf6CKDniU6OlKySRhDVloWty6li+6b
TN26AHUAH7D4qS2K3aEhd2wF4qouFbrLxitlOTaVV2qqtS4R0R0AAAGim0eeqwAA
BAMARjBEAiBa1DhlQZLtFuwCE5M9LsITVhbNgxm+dLTTkf0j5xzKEwIgMrsr2/2W
jv8AEJJqGTrb6IKqgHduTQuPZeY5fk00ZOMwDQYJKoZIhvcNAQELBQADggIBAHXy
HmIqWM8GC9wEZuv1MSS5k73cAbqMgbHLCTog6mXYhcKyih9EfDOsJ0jIBt3Rk4bl
ixTFiuYBm1SrCbHJhvV+9QixmUDuEwjjg3ApefjO+YcJWrPJj4Z/knbQro4Elf8G
0uAakb4wtp8rKvhdzrZ7c70glp+YxHf6kWwx6qU5nCfpCDMoMGC6NLRY4TgQYlah
AzgsRjCt0XBB5IFWJe5z94kz/ukgWREVKTa70L5AJFHmod1ASaVDgghXiFN25yXJ
2RQiN1ZJvukCqm9+ZmYu6Q6DZTlFEU0tuEXSDL8gIeO5DdjPfTxOWIofQhoIEupw
SDyGnA8id5dS9xba4/EReVihNTVLM0qp76dM3nmQIsGzuTeo9OuE4PCeoneoaxNn
BcgfDCUQyFbPmTCVr28cVACmL5YoKEwr1trnT7+1vozc6LihLuU5tO2X4jIPJCbj
fTQefVNKHDti7NGzqE4pH0eA+vBVV3Oi5V+xUf9rIMtZw21QzEGFYScTE9zYSbBQ
/rzx8EF7S2Ceg6KQQ31QHBd1pR7ISpj9BluHLsqZ+pIFwtwza8bu819/CAHKDDb9
HtqoVufIXltGtg1eIoVIiz22V97oUDmgGnH59h+4czZxt516nYMgPk0LtybWmsbL
RxBm6hOTV/xLnADdiFUJFgZvEdZraqRALdvisN4F
-----END CERTIFICATE-----";

    const WHUT_INTERMEDIATE_PEM: &str = "\
-----BEGIN CERTIFICATE-----
MIIFzzCCBLegAwIBAgIQAjYYVzknV8fORjNsvEfNojANBgkqhkiG9w0BAQsFADBh
MQswCQYDVQQGEwJVUzEVMBMGA1UEChMMRGlnaUNlcnQgSW5jMRkwFwYDVQQLExB3
d3cuZGlnaWNlcnQuY29tMSAwHgYDVQQDExdEaWdpQ2VydCBHbG9iYWwgUm9vdCBH
MjAeFw0yMjEyMTUwMDAwMDBaFw0zMjEyMTQyMzU5NTlaMGQxCzAJBgNVBAYTAlVT
MRcwFQYDVQQKEw5EaWdpQ2VydCwgSW5jLjE8MDoGA1UEAxMzRGlnaUNlcnQgQmFz
aWMgT1YgRzIgVExTIENOIFJTQTQwOTYgU0hBMjU2IDIwMjIgQ0ExMIICIjANBgkq
hkiG9w0BAQEFAAOCAg8AMIICCgKCAgEAw8FFRmjJU2+0h9xSiBMtZfCuToihHrSN
xN3xKE/ZBk6FABHdQIxh4gBLGd8EsmOTSVAJaZBlZmzPcsVQlI4Y4UcTG40ChuXV
aXPNvBVB4MIcl+Dtc1HbZT8Z+J9Uz0LuoVuzeYM2zXVZZov27RQp+Xck1Y6Q8uqx
J8KAMOcQd0VDHSBezxi8WUfp0XJYz7K0RIlCCDOahxAkX0oAVcGoV7p76eOyYGMN
SLflu0u+cXYM1fezNLYNaJ4DHddf8rWiM0sbX8fc08+7ureYQ3ha2sohYMSRsO7X
nc7qqquqiC8a+5kanpgrcL9utZg0eWkL183A3/INnuS7NUhMUH8pKyRLT2hLmC5F
WOjms80A+oWTg+7bupexsZMZ5nKr1/1ojVyEDVt6xcSEfVsiwUaDzwwmDG029Tmd
pRvixOb819tliHdKarquOzb1juGMJGTWZDMIlDeDFFP0fsW7KcykbFi83Pu7GORU
BZ+9Y5Ctd+althC6ofcQDFfpPy9dcnNWVutTOF4Vd37BjXaMD4FZaKqXlGpymp9G
L7WZXxAEhaFVgcyy2XjIqi3EV24T2yq9QndGEPytKDXIUca5iwkB1JQoqkewmN1R
2gvgxLg1fsUpCp388Nb+2BU/w06dVBfMT+8mhJVzxBF9MLzGJQDM6Ol+tubddXIl
oTA1JOE3ty0CAwEAAaOCAX4wggF6MBIGA1UdEwEB/wQIMAYBAf8CAQAwHQYDVR0O
BBYEFKlIy6jYwieMMy/aZu4b3cDDywdDMB8GA1UdIwQYMBaAFE4iVCAYlebjbuYP
+vq5Eu0GF485MA4GA1UdDwEB/wQEAwIBhjAdBgNVHSUEFjAUBggrBgEFBQcDAQYI
KwYBBQUHAwIwdAYIKwYBBQUHAQEEaDBmMCMGCCsGAQUFBzABhhdodHRwOi8vb2Nz
cC5kaWdpY2VydC5jbjA/BggrBgEFBQcwAoYzaHR0cDovL2NhY2VydHMuZGlnaWNl
cnQuY24vRGlnaUNlcnRHbG9iYWxSb290RzIuY3J0MEAGA1UdHwQ5MDcwNaAzoDGG
L2h0dHA6Ly9jcmwuZGlnaWNlcnQuY24vRGlnaUNlcnRHbG9iYWxSb290RzIuY3Js
MD0GA1UdIAQ2MDQwCwYJYIZIAYb9bAIBMAcGBWeBDAEBMAgGBmeBDAECATAIBgZn
gQwBAgIwCAYGZ4EMAQIDMA0GCSqGSIb3DQEBCwUAA4IBAQCIXpce2HNRZ0LGsMRC
4stXPPB1rKiCXrwInyW5P8iVKPdo2hH6UYb+TBNK1Ei/XI1AZWn/8S4ShZGEUiN0
NO8nUzQkFWByD83sLuS9VhjWaA1OfrHPmv+N0/xd5dkNOwoXAtxBPPiTUfOLb4CO
l5LfUNLRXzwci3hTt3WSjSPtImWWNSw1n/WF9M+/bmJC72w/13L0sKLRVdewDfZ7
o8YIunhdgCYrzKVD3GkgWOFh3PstvQk5/wIPq+HzCCeknr44olCCgqcmJe6ec/xt
lPy0JJaUBkxUEzYa4bErvvYeA7OgGmgbfJ/i8Mwpvo2Vk+/3Pw4O+Aol/XtSNkhw
RnIx
-----END CERTIFICATE-----";

    fn decode_pem_der(pem: &str) -> CertificateDer<'static> {
        let b64: String = pem
            .lines()
            .filter(|l| !l.trim().starts_with("-----"))
            .collect();
        CertificateDer::from(BASE64.decode(b64.as_bytes()).expect("valid PEM base64"))
    }

    #[test]
    fn test_allowed_whut_hosts_and_https_only_urls() {
        assert!(is_allowed_whut_host("whut.edu.cn"));
        assert!(is_allowed_whut_host("zhlgd.whut.edu.cn"));
        assert!(is_allowed_whut_host("YJSGL.WHUT.EDU.CN"));
        assert!(!is_allowed_whut_host("whut.edu.cn.evil.com"));
        assert!(!is_allowed_whut_host("evilwhut.edu.cn"));
        assert!(!is_allowed_whut_host("tokenteam.net"));
        assert!(!is_allowed_whut_host(""));

        assert!(ensure_allowed_whut_url("https://zhlgd.whut.edu.cn/tpass/login").is_ok());
        assert!(ensure_allowed_whut_url("https://YJSGL.WHUT.EDU.CN/").is_ok());
        assert!(matches!(
            ensure_allowed_whut_url("http://zhlgd.whut.edu.cn"),
            Err(IwutError::DisallowedHost { .. })
        ));
        assert!(matches!(
            ensure_allowed_whut_url("https://whut.edu.cn.evil.com/"),
            Err(IwutError::DisallowedHost { .. })
        ));
        assert!(matches!(
            ensure_allowed_whut_url("https://tokenteam.net/api"),
            Err(IwutError::DisallowedHost { .. })
        ));
    }

    #[test]
    fn test_spki_pin_and_ov_org_verify_real_whut_certs_and_propagate_pin_mismatch() {
        let leaf = decode_pem_der(WHUT_LEAF_PEM);
        let intermediate = decode_pem_der(WHUT_INTERMEDIATE_PEM);

        let intermediate_pin = spki_sha256_b64(&intermediate).expect("intermediate SPKI hash");
        let digicert_g2 = webpki_roots::TLS_SERVER_ROOTS
            .iter()
            .find(|ta| {
                let name = String::from_utf8_lossy(ta.subject.as_ref());
                name.contains("DigiCert Global Root G2")
            })
            .expect("DigiCert Global Root G2 present in webpki_roots");
        let root_pin = trust_anchor_spki_sha256_b64(digicert_g2);

        assert!(
            verify_ov_organization(&leaf, WHUT_EXPECTED_ORG).is_ok(),
            "leaf OV organization must match 武汉理工大学"
        );
        assert!(
            verify_ov_organization(&leaf, "Wrong Org").is_err(),
            "wrong OV organization must fail"
        );

        assert!(
            WHUT_CA_SPKI_PINS.contains(&intermediate_pin.as_str()),
            "cert_1 SPKI SHA-256 ({intermediate_pin}) must be in WHUT_CA_SPKI_PINS"
        );
        assert!(
            WHUT_CA_SPKI_PINS.contains(&root_pin.as_str()),
            "DigiCert Global Root G2 SPKI SHA-256 ({root_pin}) must be in WHUT_CA_SPKI_PINS"
        );

        let server_name = ServerName::try_from("zhlgd.whut.edu.cn").expect("valid DNS name");
        let now = UnixTime::since_unix_epoch(std::time::Duration::from_secs(1_799_971_200));

        let slot = Arc::new(TlsPolicyFailureSlot::default());
        let ok_verifier = WutPinnedVerifier::new(
            true,
            WHUT_CA_SPKI_PINS,
            WHUT_EXPECTED_ORG,
            Arc::clone(&slot),
        )
        .expect("build ok verifier");
        ok_verifier
            .verify_pins_and_org(
                "zhlgd.whut.edu.cn",
                &leaf,
                std::slice::from_ref(&intermediate),
                &server_name,
                &[],
                now,
            )
            .expect("real WHUT chain must satisfy pins and OV org");
        assert_eq!(slot.take(), None);

        let bad_verifier = WutPinnedVerifier::new(
            true,
            &["AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="],
            WHUT_EXPECTED_ORG,
            Arc::clone(&slot),
        )
        .expect("build bad verifier");
        assert!(bad_verifier
            .verify_pins_and_org(
                "zhlgd.whut.edu.cn",
                &leaf,
                std::slice::from_ref(&intermediate),
                &server_name,
                &[],
                now,
            )
            .is_err());
        assert_eq!(
            slot.take(),
            Some(TlsPolicyFailure::PinMismatch("zhlgd.whut.edu.cn".into()))
        );

        // Re-record and verify map_reqwest_error yields CertificatePinMismatch
        slot.record_pin_mismatch("jwxt.whut.edu.cn".into());
        let client = build_wut_http_client_with_jar(true, Arc::clone(&slot))
            .expect("build client")
            .0;
        let rt = tokio::runtime::Builder::new_current_thread()
            .build()
            .expect("runtime");
        let req_err = rt
            .block_on(client.get("http://zhlgd.whut.edu.cn").send())
            .expect_err("http URL must fail with https_only");
        let mapped = map_reqwest_error(req_err, &slot, "test");
        assert!(
            matches!(mapped, IwutError::CertificatePinMismatch { ref host } if host == "jwxt.whut.edu.cn"),
            "expected CertificatePinMismatch, got {mapped:?}"
        );
    }

    #[test]
    fn test_verify_server_cert_end_to_end_pinned_root_and_org_failures() {
        let leaf = decode_pem_der(WHUT_LEAF_PEM);
        let intermediate = decode_pem_der(WHUT_INTERMEDIATE_PEM);
        let intermediates = std::slice::from_ref(&intermediate);
        let server_name = ServerName::try_from("zhlgd.whut.edu.cn").expect("valid DNS name");
        // 2027-01-15T00:00:00Z, inside cert_0 validity (2026-12-22..2027-07-08)
        let now = UnixTime::since_unix_epoch(std::time::Duration::from_secs(1_799_971_200));
        assert_eq!(
            crate::time::epoch_ms_to_cst_ymd(1_799_971_200 * 1_000),
            "2027-01-15"
        );

        let slot = Arc::new(TlsPolicyFailureSlot::default());

        // 1. Default dual pins (no root sent in intermediates)
        let default_verifier = WutPinnedVerifier::new(
            true,
            WHUT_CA_SPKI_PINS,
            WHUT_EXPECTED_ORG,
            Arc::clone(&slot),
        )
        .expect("build default verifier");
        assert!(default_verifier
            .verify_server_cert(&leaf, intermediates, &server_name, &[], now)
            .is_ok());
        assert_eq!(slot.take(), None);

        // 2. Intermediate pin only (no root sent)
        let intermediate_only_verifier = WutPinnedVerifier::new(
            true,
            &["2tJ8M/9cRsT1fURyr1gOdW2fbIxW49qcEvw7Zfco3hM="],
            WHUT_EXPECTED_ORG,
            Arc::clone(&slot),
        )
        .expect("build intermediate-only verifier");
        assert!(intermediate_only_verifier
            .verify_server_cert(&leaf, intermediates, &server_name, &[], now)
            .is_ok());
        assert_eq!(slot.take(), None);

        // 3. DigiCert Global Root G2 pin ONLY (simulates rotated intermediate; no root sent)
        let root_only_verifier = WutPinnedVerifier::new(
            true,
            &["i7WTqTvh0OioIruIfFR4kMPnBqrS2rdiVPl/s2uC/CY="],
            WHUT_EXPECTED_ORG,
            Arc::clone(&slot),
        )
        .expect("build root-only verifier");
        assert!(
            root_only_verifier
                .verify_server_cert(&leaf, intermediates, &server_name, &[], now)
                .is_ok(),
            "root-pin-only verifier must accept valid chain rooted at DigiCert Global Root G2 even when root cert is omitted"
        );
        assert_eq!(slot.take(), None);

        // 4. Non-pinned dummy pin must fail and record host
        let bad_pin_verifier = WutPinnedVerifier::new(
            true,
            &["AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="],
            WHUT_EXPECTED_ORG,
            Arc::clone(&slot),
        )
        .expect("build bad-pin verifier");
        assert!(matches!(
            bad_pin_verifier.verify_server_cert(&leaf, intermediates, &server_name, &[], now),
            Err(TlsError::InvalidCertificate(
                CertificateError::ApplicationVerificationFailure
            ))
        ));
        assert_eq!(
            slot.take(),
            Some(TlsPolicyFailure::PinMismatch("zhlgd.whut.edu.cn".into()))
        );

        // 5. Valid pins with wrong expected OV org must fail and record host
        let bad_org_verifier =
            WutPinnedVerifier::new(true, WHUT_CA_SPKI_PINS, "Wrong Org", Arc::clone(&slot))
                .expect("build bad-org verifier");
        assert!(matches!(
            bad_org_verifier.verify_server_cert(&leaf, intermediates, &server_name, &[], now),
            Err(TlsError::InvalidCertificate(
                CertificateError::ApplicationVerificationFailure
            ))
        ));
        assert_eq!(
            slot.take(),
            Some(TlsPolicyFailure::PinMismatch("zhlgd.whut.edu.cn".into()))
        );
    }

    fn der_tlv(tag: u8, body: &[u8]) -> Vec<u8> {
        let mut out = Vec::with_capacity(4 + body.len());
        out.push(tag);
        if body.len() < 128 {
            out.push(body.len() as u8);
        } else if body.len() < 256 {
            out.push(0x81);
            out.push(body.len() as u8);
        } else {
            out.push(0x82);
            out.push((body.len() >> 8) as u8);
            out.push((body.len() & 0xff) as u8);
        }
        out.extend_from_slice(body);
        out
    }

    fn der_seq(parts: &[&[u8]]) -> Vec<u8> {
        let body: Vec<u8> = parts.iter().flat_map(|p| p.iter().copied()).collect();
        der_tlv(0x30, &body)
    }

    fn der_name(org: &str, cn: &str) -> Vec<u8> {
        let rdn_o = der_tlv(
            0x31,
            &der_seq(&[&[0x06, 0x03, 0x55, 0x04, 0x0a], &der_tlv(0x0c, org.as_bytes())]),
        );
        let rdn_cn = der_tlv(
            0x31,
            &der_seq(&[&[0x06, 0x03, 0x55, 0x04, 0x03], &der_tlv(0x0c, cn.as_bytes())]),
        );
        der_seq(&[&rdn_o, &rdn_cn])
    }

    fn build_test_rsa_cert(
        serial: u8,
        issuer_der: &[u8],
        subject_der: &[u8],
        subject_key: &rsa::RsaPrivateKey,
        signer_key: &rsa::RsaPrivateKey,
        is_ca: bool,
        dns_san: Option<&str>,
    ) -> CertificateDer<'static> {
        use pkcs8::EncodePublicKey;
        use rsa::pkcs1v15::SigningKey;
        use rsa::signature::{SignatureEncoding, Signer};

        const SHA256_RSA_ALG: &[u8] = &[
            0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x0b, 0x05,
            0x00,
        ];
        let version = [0xa0, 0x03, 0x02, 0x01, 0x02];
        let serial_der = der_tlv(0x02, &[serial]);
        let validity = der_seq(&[
            &der_tlv(0x17, b"260101000000Z"),
            &der_tlv(0x17, b"280101000000Z"),
        ]);
        let spki = subject_key
            .to_public_key()
            .to_public_key_der()
            .expect("encode test SPKI DER");

        let mut ext_entries = Vec::new();
        if is_ca {
            let bc_val = der_tlv(0x04, &der_seq(&[&[0x01, 0x01, 0xff]]));
            ext_entries.push(der_seq(&[
                &[0x06, 0x03, 0x55, 0x1d, 0x13],
                &[0x01, 0x01, 0xff],
                &bc_val,
            ]));
            let ku_val = der_tlv(0x04, &[0x03, 0x02, 0x01, 0x06]);
            ext_entries.push(der_seq(&[
                &[0x06, 0x03, 0x55, 0x1d, 0x0f],
                &[0x01, 0x01, 0xff],
                &ku_val,
            ]));
        } else {
            let bc_val = der_tlv(0x04, &der_seq(&[]));
            ext_entries.push(der_seq(&[
                &[0x06, 0x03, 0x55, 0x1d, 0x13],
                &[0x01, 0x01, 0xff],
                &bc_val,
            ]));
            let eku_val = der_tlv(
                0x04,
                &der_seq(&[&[0x06, 0x08, 0x2b, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01]]),
            );
            ext_entries.push(der_seq(&[&[0x06, 0x03, 0x55, 0x1d, 0x25], &eku_val]));
        }
        if let Some(dns) = dns_san {
            let san_val = der_tlv(0x04, &der_seq(&[&der_tlv(0x82, dns.as_bytes())]));
            ext_entries.push(der_seq(&[&[0x06, 0x03, 0x55, 0x1d, 0x11], &san_val]));
        }
        let ext_refs: Vec<&[u8]> = ext_entries.iter().map(Vec::as_slice).collect();
        let exts = der_tlv(0xa3, &der_seq(&ext_refs));

        let tbs = der_seq(&[
            &version,
            &serial_der,
            SHA256_RSA_ALG,
            issuer_der,
            &validity,
            subject_der,
            spki.as_bytes(),
            &exts,
        ]);

        let sig = SigningKey::<Sha256>::new(signer_key.clone()).sign(&tbs);
        let mut sig_bits = Vec::with_capacity(1 + sig.to_bytes().len());
        sig_bits.push(0x00);
        sig_bits.extend_from_slice(sig.to_bytes().as_ref());
        let sig_der = der_tlv(0x03, &sig_bits);

        CertificateDer::from(der_seq(&[&tbs, SHA256_RSA_ALG, &sig_der]))
    }

    #[test]
    fn test_unchained_intermediate_injection_is_rejected() {
        let mut rng = rand::rngs::OsRng;
        let rogue_root_key = rsa::RsaPrivateKey::new(&mut rng, 2048).expect("rogue root key");
        let rogue_inter_key = rsa::RsaPrivateKey::new(&mut rng, 2048).expect("rogue inter key");
        let rogue_leaf_key = rsa::RsaPrivateKey::new(&mut rng, 2048).expect("rogue leaf key");

        let root_name = der_name("Rogue WebPKI Root", "Rogue Root CA");
        let inter_name = der_name("Rogue WebPKI Intermediate", "Rogue Issuing CA");
        let leaf_name = der_name(WHUT_EXPECTED_ORG, "zhlgd.whut.edu.cn");

        let rogue_root = build_test_rsa_cert(
            1,
            &root_name,
            &root_name,
            &rogue_root_key,
            &rogue_root_key,
            true,
            None,
        );
        let rogue_inter = build_test_rsa_cert(
            2,
            &root_name,
            &inter_name,
            &rogue_inter_key,
            &rogue_root_key,
            true,
            None,
        );
        let rogue_leaf = build_test_rsa_cert(
            3,
            &inter_name,
            &leaf_name,
            &rogue_leaf_key,
            &rogue_inter_key,
            false,
            Some("zhlgd.whut.edu.cn"),
        );
        let real_whut_intermediate = decode_pem_der(WHUT_INTERMEDIATE_PEM);

        assert!(verify_ov_organization(&rogue_leaf, WHUT_EXPECTED_ORG).is_ok());

        let mut roots_with_rogue = RootCertStore::empty();
        roots_with_rogue.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
        roots_with_rogue
            .add(rogue_root.clone())
            .expect("add rogue root to inner store");

        let server_name = ServerName::try_from("zhlgd.whut.edu.cn").expect("valid DNS name");
        let now = UnixTime::since_unix_epoch(std::time::Duration::from_secs(1_799_971_200));
        let injected_intermediates = [rogue_inter, real_whut_intermediate];

        // Non-strict verifier accepts the rogue CA chain (confirming inner WebPKI validation succeeds).
        let non_strict_slot = Arc::new(TlsPolicyFailureSlot::default());
        let non_strict_verifier = WutPinnedVerifier::from_root_store(
            roots_with_rogue.clone(),
            false,
            WHUT_CA_SPKI_PINS,
            WHUT_EXPECTED_ORG,
            Arc::clone(&non_strict_slot),
        )
        .expect("build non-strict verifier");
        assert!(non_strict_verifier
            .verify_server_cert(&rogue_leaf, &injected_intermediates, &server_name, &[], now)
            .is_ok());
        assert_eq!(non_strict_slot.take(), None);

        // Strict verifier with default dual pins MUST reject unchained WHUT intermediate injection.
        let strict_slot = Arc::new(TlsPolicyFailureSlot::default());
        let strict_verifier = WutPinnedVerifier::from_root_store(
            roots_with_rogue.clone(),
            true,
            WHUT_CA_SPKI_PINS,
            WHUT_EXPECTED_ORG,
            Arc::clone(&strict_slot),
        )
        .expect("build strict verifier");
        assert!(matches!(
            strict_verifier.verify_server_cert(
                &rogue_leaf,
                &injected_intermediates,
                &server_name,
                &[],
                now,
            ),
            Err(TlsError::InvalidCertificate(
                CertificateError::ApplicationVerificationFailure
            ))
        ));
        assert_eq!(
            strict_slot.take(),
            Some(TlsPolicyFailure::PinMismatch("zhlgd.whut.edu.cn".into()))
        );

        // Even with intermediate-only pin, unchained WHUT intermediate injection MUST be rejected.
        let inter_only_verifier = WutPinnedVerifier::from_root_store(
            roots_with_rogue,
            true,
            &["2tJ8M/9cRsT1fURyr1gOdW2fbIxW49qcEvw7Zfco3hM="],
            WHUT_EXPECTED_ORG,
            Arc::clone(&strict_slot),
        )
        .expect("build inter-only verifier");
        assert!(matches!(
            inter_only_verifier.verify_server_cert(
                &rogue_leaf,
                &injected_intermediates,
                &server_name,
                &[],
                now,
            ),
            Err(TlsError::InvalidCertificate(
                CertificateError::ApplicationVerificationFailure
            ))
        ));
        assert_eq!(
            strict_slot.take(),
            Some(TlsPolicyFailure::PinMismatch("zhlgd.whut.edu.cn".into()))
        );
    }

    #[test]
    fn test_redirect_policy_records_disallowed_host_and_maps_error() {
        let slot = Arc::new(TlsPolicyFailureSlot::default());
        let base = Url::parse("https://talent.whut.edu.cn/?ticket=ST-1").expect("url");

        let allowed = resolve_and_upgrade_whut_redirect(&base, "https://jwxt.whut.edu.cn/jwapp", &slot)
            .expect("https whut host must be allowed");
        assert_eq!(allowed.as_str(), "https://jwxt.whut.edu.cn/jwapp");
        assert_eq!(slot.take(), None);

        let rt = tokio::runtime::Builder::new_current_thread()
            .build()
            .expect("runtime");
        let client = build_wut_http_client_with_jar(true, Arc::clone(&slot))
            .expect("build client")
            .0;

        let off_domain =
            resolve_and_upgrade_whut_redirect(&base, "https://evil.example.com/steal", &slot);
        assert!(matches!(
            off_domain,
            Err(IwutError::DisallowedHost { ref host }) if host == "evil.example.com"
        ));
        let req_err = rt
            .block_on(client.get("http://zhlgd.whut.edu.cn").send())
            .expect_err("http URL must fail");
        assert!(matches!(
            map_reqwest_error(req_err, &slot, "redirect"),
            IwutError::DisallowedHost { ref host } if host == "evil.example.com"
        ));

        let http_off_domain =
            resolve_and_upgrade_whut_redirect(&base, "http://evil.example.com/index.html", &slot);
        assert!(matches!(
            http_off_domain,
            Err(IwutError::DisallowedHost { ref host }) if host == "evil.example.com"
        ));
        assert_eq!(
            slot.take(),
            Some(TlsPolicyFailure::DisallowedHost("evil.example.com".into()))
        );

        let js_scheme = resolve_and_upgrade_whut_redirect(&base, "javascript:alert(1)", &slot);
        assert!(matches!(
            js_scheme,
            Err(IwutError::DisallowedHost { ref host }) if host == "javascript:alert(1)"
        ));
        let req_err2 = rt
            .block_on(client.get("http://zhlgd.whut.edu.cn").send())
            .expect_err("http URL must fail");
        assert!(matches!(
            map_reqwest_error(req_err2, &slot, "redirect"),
            IwutError::DisallowedHost { ref host } if host == "javascript:alert(1)"
        ));
    }

    #[test]
    fn test_resolve_and_upgrade_whut_redirect_upgrades_same_domain_http_and_relative() {
        let slot = TlsPolicyFailureSlot::default();
        let base = Url::parse("https://talent.whut.edu.cn/?ticket=ST-1").expect("url");

        let upgraded = resolve_and_upgrade_whut_redirect(
            &base,
            "http://talent.whut.edu.cn/index.html",
            &slot,
        )
        .expect("http talent redirect must upgrade to https");
        assert_eq!(upgraded.as_str(), "https://talent.whut.edu.cn/index.html");
        assert_eq!(slot.take(), None);

        let upgraded_port80 = resolve_and_upgrade_whut_redirect(
            &base,
            "http://talent.whut.edu.cn:80/index.html?a=1",
            &slot,
        )
        .expect("http:80 talent redirect must upgrade to https without :80");
        assert_eq!(
            upgraded_port80.as_str(),
            "https://talent.whut.edu.cn/index.html?a=1"
        );
        assert_eq!(slot.take(), None);

        let relative = resolve_and_upgrade_whut_redirect(&base, "/index.html", &slot)
            .expect("relative redirect must resolve on https");
        assert_eq!(relative.as_str(), "https://talent.whut.edu.cn/index.html");
        assert_eq!(slot.take(), None);

        for rejected in [
            "http://evil.example.com/index.html",
            "https://evil.example.com/",
            "javascript:alert(1)",
            "data:text/html,hi",
            "file:///etc/passwd",
        ] {
            assert!(
                matches!(
                    resolve_and_upgrade_whut_redirect(&base, rejected, &slot),
                    Err(IwutError::DisallowedHost { .. })
                ),
                "expected DisallowedHost for {rejected}"
            );
            assert!(slot.take().is_some());
        }
    }
}
