use std::sync::{Arc, OnceLock};

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use reqwest::redirect::Policy;
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::client::WebPkiServerVerifier;
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{ClientConfig, DigitallySignedStruct, Error as TlsError, RootCertStore, SignatureScheme};
use sha2::{Digest, Sha256};
use url::Url;
use x509_parser::prelude::FromDer;

use crate::models::IwutError;

static CRYPTO_PROVIDER_INIT: OnceLock<()> = OnceLock::new();

const PINNED_SPKI_SHA256: &[(&str, &[&str])] = &[
    ("zhlgd.whut.edu.cn", &[]),
    ("jwxt.whut.edu.cn", &[]),
    ("syjx.whut.edu.cn", &[]),
];

fn ensure_crypto_provider() {
    CRYPTO_PROVIDER_INIT.get_or_init(|| {
        let _ = rustls::crypto::ring::default_provider().install_default();
    });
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

#[derive(Debug)]
struct WutPinnedVerifier {
    inner: Arc<WebPkiServerVerifier>,
}

impl WutPinnedVerifier {
    fn new() -> Result<Self, IwutError> {
        ensure_crypto_provider();
        let mut root_store = RootCertStore::empty();
        root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
        let inner = WebPkiServerVerifier::builder(Arc::new(root_store))
            .build()
            .map_err(|e| IwutError::Crypto {
                detail: format!("failed to build WebPKI verifier: {e}"),
            })?;
        Ok(Self { inner })
    }

    fn check_spki_pin(host: &str, cert: &CertificateDer<'_>) -> Result<(), TlsError> {
        let Some((_, pins)) = PINNED_SPKI_SHA256
            .iter()
            .find(|(pinned_host, _)| pinned_host.eq_ignore_ascii_case(host))
        else {
            return Ok(());
        };
        if pins.is_empty() {
            return Ok(());
        }

        let (_, parsed) = x509_parser::certificate::X509Certificate::from_der(cert.as_ref())
            .map_err(|_| TlsError::InvalidCertificate(rustls::CertificateError::BadEncoding))?;
        let spki_raw = parsed.public_key().raw;
        let digest = Sha256::digest(spki_raw);
        let b64 = BASE64.encode(digest);

        if pins.iter().any(|expected| *expected == b64) {
            Ok(())
        } else {
            Err(TlsError::InvalidCertificate(
                rustls::CertificateError::ApplicationVerificationFailure,
            ))
        }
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
            _ => {
                return Err(TlsError::InvalidCertificate(
                    rustls::CertificateError::NotValidForName,
                ))
            }
        };

        if !is_allowed_whut_host(&host) {
            return Err(TlsError::InvalidCertificate(
                rustls::CertificateError::NotValidForName,
            ));
        }

        let verified = self.inner.verify_server_cert(
            end_entity,
            intermediates,
            server_name,
            ocsp_response,
            now,
        )?;
        Self::check_spki_pin(&host, end_entity)?;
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

pub fn build_wut_http_client() -> Result<reqwest::Client, IwutError> {
    let verifier = Arc::new(WutPinnedVerifier::new()?);
    let tls_config = ClientConfig::builder()
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_no_client_auth();

    let redirect_policy = Policy::custom(|attempt| {
        if attempt.previous().len() >= 10 {
            return attempt.error("too many redirects");
        }
        let next = attempt.url();
        if next.scheme() != "https" {
            return attempt.error("blocked non-HTTPS redirect");
        }
        let host = next.host_str().unwrap_or_default();
        if !is_allowed_whut_host(host) {
            return attempt.error("blocked off-domain redirect");
        }
        attempt.follow()
    });

    reqwest::Client::builder()
        .use_preconfigured_tls(tls_config)
        .redirect(redirect_policy)
        .cookie_store(true)
        .timeout(std::time::Duration::from_secs(20))
        .user_agent(
            "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        .build()
        .map_err(|e| IwutError::Network {
            detail: format!("failed to construct HTTP client: {e}"),
        })
}
