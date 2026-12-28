//! Authenticated encryption (AES-256-GCM), salted Argon2id PIN verification, and
//! deterministic brute-force lockout policy for the OrbitDesk local vault.

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use argon2::password_hash::rand_core::OsRng as ArgonOsRng;
use argon2::password_hash::{PasswordHash, PasswordHasher, PasswordVerifier, SaltString};
use argon2::{Algorithm, Argon2, Params, Version};
use rand::RngCore;
use thiserror::Error;
use zeroize::Zeroizing;

/// Envelope header prepended to all vault ciphertexts (`OV1` + version byte 0x01).
const VAULT_ENVELOPE_MAGIC: &[u8; 4] = b"OV1\x01";
const NONCE_LEN: usize = 12;
const KEY_LEN: usize = 32;

/// Minimum and maximum allowed PIN lengths (digits only).
pub const MIN_PIN_LEN: usize = 4;
pub const MAX_PIN_LEN: usize = 12;

#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum VaultCryptoError {
    #[error("Invalid key length: expected 32 bytes, got {actual}")]
    InvalidKeyLength { actual: usize },

    #[error("Invalid PIN format: must be {min}..={max} ASCII digits")]
    InvalidPinFormat { min: usize, max: usize },

    #[error("Malformed vault ciphertext envelope")]
    MalformedEnvelope,

    #[error("Authenticated decryption failed (wrong key, tampered ciphertext, or AAD mismatch)")]
    AuthenticationFailed,

    #[error("Password hashing error: {detail}")]
    KdfFailed { detail: String },
}

/// Deterministic lockout evaluation result for PIN rate limiting.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PinLockoutDecision {
    pub is_locked: bool,
    pub retry_after_ms: u64,
    pub next_lockout_duration_ms: u64,
}

/// Validate PIN format (4..=12 numeric ASCII digits).
pub fn validate_pin_format(pin: &str) -> Result<(), VaultCryptoError> {
    let len = pin.len();
    if !(MIN_PIN_LEN..=MAX_PIN_LEN).contains(&len) || !pin.bytes().all(|b| b.is_ascii_digit()) {
        return Err(VaultCryptoError::InvalidPinFormat {
            min: MIN_PIN_LEN,
            max: MAX_PIN_LEN,
        });
    }
    Ok(())
}

fn build_argon2() -> Result<Argon2<'static>, VaultCryptoError> {
    // Mobile-tuned Argon2id parameters (19 MiB RAM, 2 iterations, 1 lane — OWASP minimum floor).
    let params =
        Params::new(19 * 1024, 2, 1, Some(32)).map_err(|e| VaultCryptoError::KdfFailed {
            detail: e.to_string(),
        })?;
    Ok(Argon2::new(Algorithm::Argon2id, Version::V0x13, params))
}

/// Derive a salted Argon2id PHC verifier string for a numeric PIN.
pub fn hash_pin_salted(pin: &str) -> Result<String, VaultCryptoError> {
    validate_pin_format(pin)?;
    let pin_buf = Zeroizing::new(pin.as_bytes().to_vec());
    let salt = SaltString::generate(&mut ArgonOsRng);
    let argon2 = build_argon2()?;
    let hash = argon2
        .hash_password(&pin_buf, &salt)
        .map_err(|e| VaultCryptoError::KdfFailed {
            detail: e.to_string(),
        })?;
    Ok(hash.to_string())
}

/// Verify a candidate PIN against a stored Argon2id PHC verifier string in constant time.
pub fn verify_pin_salted(pin: &str, phc_hash: &str) -> Result<bool, VaultCryptoError> {
    validate_pin_format(pin)?;
    let parsed = PasswordHash::new(phc_hash).map_err(|e| VaultCryptoError::KdfFailed {
        detail: e.to_string(),
    })?;
    let pin_buf = Zeroizing::new(pin.as_bytes().to_vec());
    let argon2 = build_argon2()?;
    Ok(argon2.verify_password(&pin_buf, &parsed).is_ok())
}

/// Compute exponential lockout duration (ms) for the given consecutive failed attempt count.
/// - 0..=4 failures: 0 ms (allowed)
/// - 5..=6 failures: 30 seconds
/// - 7..=8 failures: 2 minutes
/// - 9 failures: 5 minutes
/// - 10+ failures: 15 minutes
pub fn lockout_duration_for_failures(failed_attempts: u32) -> u64 {
    match failed_attempts {
        0..=4 => 0,
        5..=6 => 30_000,
        7..=8 => 120_000,
        9 => 300_000,
        _ => 900_000,
    }
}

/// Evaluate whether a PIN verification attempt is currently locked out at `now_epoch_ms`.
pub fn evaluate_pin_lockout(
    failed_attempts: u32,
    now_epoch_ms: u64,
    locked_until_ms: u64,
) -> PinLockoutDecision {
    let retry_after_ms = locked_until_ms.saturating_sub(now_epoch_ms);
    let next_lockout_duration_ms = lockout_duration_for_failures(failed_attempts.saturating_add(1));
    PinLockoutDecision {
        is_locked: retry_after_ms > 0,
        retry_after_ms,
        next_lockout_duration_ms,
    }
}

/// Encrypt `plaintext` with AES-256-GCM using a 32-byte key, fresh random 96-bit nonce, and `aad`.
/// Output format: `[4B magic "OV1\x01"][12B nonce][ciphertext + 16B GCM tag]`.
pub fn encrypt_vault_payload(
    key: &[u8],
    plaintext: &[u8],
    aad: &[u8],
) -> Result<Vec<u8>, VaultCryptoError> {
    if key.len() != KEY_LEN {
        return Err(VaultCryptoError::InvalidKeyLength { actual: key.len() });
    }
    let key_buf = Zeroizing::new(key.to_vec());
    let cipher = Aes256Gcm::new_from_slice(&key_buf)
        .map_err(|_| VaultCryptoError::InvalidKeyLength { actual: key.len() })?;

    let mut nonce_bytes = [0u8; NONCE_LEN];
    rand::rngs::OsRng.fill_bytes(&mut nonce_bytes);
    let nonce = Nonce::from_slice(&nonce_bytes);

    let ciphertext = cipher
        .encrypt(
            nonce,
            Payload {
                msg: plaintext,
                aad,
            },
        )
        .map_err(|_| VaultCryptoError::AuthenticationFailed)?;

    let mut envelope =
        Vec::with_capacity(VAULT_ENVELOPE_MAGIC.len() + NONCE_LEN + ciphertext.len());
    envelope.extend_from_slice(VAULT_ENVELOPE_MAGIC);
    envelope.extend_from_slice(&nonce_bytes);
    envelope.extend_from_slice(&ciphertext);
    Ok(envelope)
}

/// Decrypt an `OV1\x01` AES-256-GCM vault envelope and verify its tag and `aad`.
pub fn decrypt_vault_payload(
    key: &[u8],
    envelope: &[u8],
    aad: &[u8],
) -> Result<Vec<u8>, VaultCryptoError> {
    if key.len() != KEY_LEN {
        return Err(VaultCryptoError::InvalidKeyLength { actual: key.len() });
    }
    let header_len = VAULT_ENVELOPE_MAGIC.len() + NONCE_LEN;
    if envelope.len() <= header_len || &envelope[..4] != VAULT_ENVELOPE_MAGIC {
        return Err(VaultCryptoError::MalformedEnvelope);
    }

    let key_buf = Zeroizing::new(key.to_vec());
    let cipher = Aes256Gcm::new_from_slice(&key_buf)
        .map_err(|_| VaultCryptoError::InvalidKeyLength { actual: key.len() })?;

    let nonce = Nonce::from_slice(&envelope[4..header_len]);
    let ciphertext = &envelope[header_len..];

    cipher
        .decrypt(
            nonce,
            Payload {
                msg: ciphertext,
                aad,
            },
        )
        .map_err(|_| VaultCryptoError::AuthenticationFailed)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn argon2id_pin_hash_is_salted_and_verifies() {
        let h1 = hash_pin_salted("2580").expect("hash 1");
        let h2 = hash_pin_salted("2580").expect("hash 2");
        assert_ne!(h1, h2, "identical PINs must have distinct random salts");
        assert!(h1.starts_with("$argon2id$"));
        assert!(verify_pin_salted("2580", &h1).expect("verify ok"));
        assert!(!verify_pin_salted("0000", &h1).expect("wrong pin false"));
    }

    #[test]
    fn pin_validation_rejects_short_or_non_digit() {
        assert!(matches!(
            hash_pin_salted("123"),
            Err(VaultCryptoError::InvalidPinFormat { .. })
        ));
        assert!(matches!(
            hash_pin_salted("12ab"),
            Err(VaultCryptoError::InvalidPinFormat { .. })
        ));
    }

    #[test]
    fn lockout_escalates_deterministically() {
        assert_eq!(lockout_duration_for_failures(4), 0);
        assert_eq!(lockout_duration_for_failures(5), 30_000);
        assert_eq!(lockout_duration_for_failures(7), 120_000);
        assert_eq!(lockout_duration_for_failures(10), 900_000);

        let locked = evaluate_pin_lockout(5, 1_000, 31_000);
        assert!(locked.is_locked);
        assert_eq!(locked.retry_after_ms, 30_000);

        let expired = evaluate_pin_lockout(5, 32_000, 31_000);
        assert!(!expired.is_locked);
        assert_eq!(expired.retry_after_ms, 0);
    }

    #[test]
    fn aes_gcm_roundtrip_and_tamper_detection() {
        let key = [0x42u8; 32];
        let aad = b"orbitdesk:secret:account-123";
        let secret = b"sk-proj-super-secret-api-key";

        let sealed1 = encrypt_vault_payload(&key, secret, aad).expect("encrypt 1");
        let sealed2 = encrypt_vault_payload(&key, secret, aad).expect("encrypt 2");
        assert_ne!(
            sealed1, sealed2,
            "fresh random nonces must produce distinct ciphertexts"
        );

        let plain = decrypt_vault_payload(&key, &sealed1, aad).expect("decrypt ok");
        assert_eq!(plain, secret);

        // Wrong AAD must fail authentication
        assert_eq!(
            decrypt_vault_payload(&key, &sealed1, b"wrong-aad").unwrap_err(),
            VaultCryptoError::AuthenticationFailed
        );

        // Tampered byte must fail authentication
        let mut tampered = sealed1.clone();
        let last = tampered.len() - 1;
        tampered[last] ^= 0xFF;
        assert_eq!(
            decrypt_vault_payload(&key, &tampered, aad).unwrap_err(),
            VaultCryptoError::AuthenticationFailed
        );
    }
}
