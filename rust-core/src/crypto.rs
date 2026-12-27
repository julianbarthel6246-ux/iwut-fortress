use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use pkcs8::DecodePublicKey;
use rand::rngs::OsRng;
use rsa::{Pkcs1v15Encrypt, RsaPublicKey};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::models::IwutError;

#[derive(Zeroize, ZeroizeOnDrop)]
pub struct SecretCredentials {
    pub username: String,
    pub password: String,
}

impl SecretCredentials {
    pub fn new(username: String, password: String) -> Self {
        Self { username, password }
    }
}

/// Encrypts a field with the WUT CAS RSA public key using RSAES-PKCS1-v1_5,
/// returning a `Zeroizing<String>` that overwrites its buffer on drop.
pub fn encrypt_cas_rsa(
    plaintext: &str,
    public_key_b64: &str,
) -> Result<Zeroizing<String>, IwutError> {
    let compact: String = public_key_b64.chars().filter(|c| !c.is_whitespace()).collect();
    let der = BASE64
        .decode(compact.as_bytes())
        .map_err(|e| IwutError::Crypto {
            detail: format!("invalid RSA public key base64: {e}"),
        })?;

    let pub_key = RsaPublicKey::from_public_key_der(&der).map_err(|e| IwutError::Crypto {
        detail: format!("invalid DER SubjectPublicKeyInfo: {e}"),
    })?;

    let mut rng = OsRng;
    let mut encrypted = pub_key
        .encrypt(&mut rng, Pkcs1v15Encrypt, plaintext.as_bytes())
        .map_err(|e| IwutError::Crypto {
            detail: format!("RSA encryption failed: {e}"),
        })?;

    let encoded = Zeroizing::new(BASE64.encode(&encrypted));
    encrypted.zeroize();
    Ok(encoded)
}
