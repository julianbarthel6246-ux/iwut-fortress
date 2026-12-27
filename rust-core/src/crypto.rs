use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use pkcs8::DecodePublicKey;
use rand::{rngs::OsRng, RngCore};
use rsa::{Pkcs1v15Encrypt, RsaPublicKey};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::models::IwutError;

#[derive(Zeroize, ZeroizeOnDrop)]
pub struct SecretCredentials {
    pub username: String,
    pub password: String,
}

impl SecretCredentials {
    pub fn from_bytes(username: Vec<u8>, mut password: Vec<u8>) -> Result<Self, IwutError> {
        let mut username = match String::from_utf8(username) {
            Ok(u) => u,
            Err(e) => {
                let mut raw = e.into_bytes();
                raw.zeroize();
                password.zeroize();
                return Err(IwutError::Crypto {
                    detail: "username is not valid UTF-8".into(),
                });
            }
        };
        let password = match String::from_utf8(password) {
            Ok(p) => p,
            Err(e) => {
                username.zeroize();
                let mut raw = e.into_bytes();
                raw.zeroize();
                return Err(IwutError::Crypto {
                    detail: "password is not valid UTF-8".into(),
                });
            }
        };
        Ok(Self { username, password })
    }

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
    let compact: String = public_key_b64
        .chars()
        .filter(|c| !c.is_whitespace())
        .collect();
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

pub fn generate_synthetic_visitor_id() -> String {
    let mut bytes = [0u8; 16];
    OsRng.fill_bytes(&mut bytes);
    hex::encode(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use pkcs8::EncodePublicKey;
    use rsa::RsaPrivateKey;

    #[test]
    fn test_secret_credentials_rejects_invalid_utf8() {
        let err = SecretCredentials::from_bytes(vec![0xff, 0xfe], b"secret".to_vec());
        assert!(matches!(err, Err(IwutError::Crypto { .. })));

        let err_pw = SecretCredentials::from_bytes(b"20230001".to_vec(), vec![0x80, 0x81]);
        assert!(matches!(err_pw, Err(IwutError::Crypto { .. })));

        let ok = SecretCredentials::from_bytes(b"20230001".to_vec(), b"p@ssw0rd".to_vec())
            .expect("valid UTF-8 bytes should succeed");
        assert_eq!(ok.username, "20230001");
        assert_eq!(ok.password, "p@ssw0rd");
    }

    #[test]
    fn test_encrypt_cas_rsa_roundtrip_with_ephemeral_key() {
        let mut rng = OsRng;
        let priv_key = RsaPrivateKey::new(&mut rng, 1024).expect("ephemeral RSA keygen");
        let spki_der = priv_key
            .to_public_key()
            .to_public_key_der()
            .expect("encode SPKI DER");
        let pub_b64 = BASE64.encode(spki_der.as_bytes());

        let ct_b64 = encrypt_cas_rsa("wut-secret-123", &pub_b64).expect("encrypt");
        let ct = BASE64.decode(ct_b64.as_bytes()).expect("decode ciphertext");
        let decrypted = priv_key
            .decrypt(Pkcs1v15Encrypt, &ct)
            .expect("decrypt ciphertext");
        assert_eq!(decrypted, b"wut-secret-123");
    }

    #[test]
    fn test_synthetic_visitor_id_is_32_hex_chars() {
        let id1 = generate_synthetic_visitor_id();
        let id2 = generate_synthetic_visitor_id();
        assert_eq!(id1.len(), 32);
        assert!(id1
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)));
        assert_eq!(id2.len(), 32);
        assert_ne!(id1, id2);
    }
}
