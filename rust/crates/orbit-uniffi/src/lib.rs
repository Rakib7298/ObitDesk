//! Versioned, panic-safe UniFFI contract bridging Kotlin Android with the OrbitDesk Rust core.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use thiserror::Error;

uniffi::setup_scaffolding!();

/// Engine version and ABI metadata exported across UniFFI.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OrbitEngineVersion {
    pub engine_version: String,
    pub contract_version: u32,
    pub target_arch: String,
    pub target_os: String,
}

impl From<orbit_domain::EngineVersionInfo> for OrbitEngineVersion {
    fn from(value: orbit_domain::EngineVersionInfo) -> Self {
        Self {
            engine_version: value.engine_version,
            contract_version: value.contract_version,
            target_arch: value.target_arch,
            target_os: value.target_os,
        }
    }
}

/// Deterministic ping payload proving round-trip FFI serialization and monotonic sequence tracking.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OrbitPingResponse {
    pub echoed_nonce: String,
    pub sequence: u64,
    pub engine_version: String,
    pub contract_version: u32,
}

/// Lockout status returned across UniFFI for PIN brute-force rate limiting.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct OrbitPinLockoutStatus {
    pub is_locked: bool,
    pub retry_after_ms: u64,
    pub next_lockout_duration_ms: u64,
}

/// Comparison input record crossing UniFFI for multi-account synthesis.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OrbitComparisonEntry {
    pub account_id: String,
    pub account_label: String,
    pub provider_key: String,
    pub response_text: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OrbitAccountComparisonInsight {
    pub account_id: String,
    pub account_label: String,
    pub word_count: u32,
    pub unique_terms: Vec<String>,
    pub missing_consensus_terms: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OrbitComparisonAnalysis {
    pub consensus_terms: Vec<String>,
    pub insights: Vec<OrbitAccountComparisonInsight>,
    pub consolidated_markdown: String,
}

/// Explicit typed error enum crossing the UniFFI boundary.
#[derive(Debug, Error, Clone, PartialEq, Eq, uniffi::Error)]
pub enum OrbitFfiError {
    #[error("UniFFI contract mismatch: expected v{expected}, engine is v{actual}")]
    ContractMismatch { expected: u32, actual: u32 },

    #[error("Invalid input: {detail}")]
    InvalidInput { detail: String },

    #[error("Cryptographic operation failed: {detail}")]
    CryptoError { detail: String },

    #[error("Internal engine error: {detail}")]
    Internal { detail: String },
}

impl From<orbit_domain::OrbitError> for OrbitFfiError {
    fn from(value: orbit_domain::OrbitError) -> Self {
        match value {
            orbit_domain::OrbitError::ContractMismatch { expected, actual } => {
                Self::ContractMismatch { expected, actual }
            }
            orbit_domain::OrbitError::InvalidInput { detail } => Self::InvalidInput { detail },
            orbit_domain::OrbitError::Internal { detail } => Self::Internal { detail },
        }
    }
}

impl From<orbit_vault_crypto::VaultCryptoError> for OrbitFfiError {
    fn from(value: orbit_vault_crypto::VaultCryptoError) -> Self {
        match value {
            orbit_vault_crypto::VaultCryptoError::InvalidPinFormat { .. }
            | orbit_vault_crypto::VaultCryptoError::InvalidKeyLength { .. } => Self::InvalidInput {
                detail: value.to_string(),
            },
            _ => Self::CryptoError {
                detail: value.to_string(),
            },
        }
    }
}

fn guard_ffi<T, F>(f: F) -> Result<T, OrbitFfiError>
where
    F: FnOnce() -> Result<T, OrbitFfiError>,
{
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(res) => res,
        Err(_) => Err(OrbitFfiError::Internal {
            detail: "Rust engine caught unexpected panic before crossing FFI".to_string(),
        }),
    }
}

/// Return current Rust engine version and target metadata.
#[uniffi::export]
pub fn engine_version_info() -> OrbitEngineVersion {
    orbit_domain::current_engine_version_info().into()
}

/// Verify that Kotlin and Rust agree on `UNIFFI_CONTRACT_VERSION`.
#[uniffi::export]
pub fn verify_bridge_compatibility(
    expected_contract_version: u32,
) -> Result<OrbitEngineVersion, OrbitFfiError> {
    guard_ffi(|| {
        orbit_domain::check_contract_compatibility(expected_contract_version)?;
        Ok(orbit_domain::current_engine_version_info().into())
    })
}

/// Scrub secrets (API keys, Bearer tokens, cookies, proxy credentials) from diagnostic text.
#[uniffi::export]
pub fn redact_diagnostic_text(raw_text: String) -> String {
    match catch_unwind(AssertUnwindSafe(|| {
        orbit_diagnostics::redact_secrets(&raw_text)
    })) {
        Ok(scrubbed) => scrubbed,
        Err(_) => "[REDACTED_ON_ERROR]".to_string(),
    }
}

/// Derive a salted Argon2id PHC verifier string for a numeric PIN (4..=12 digits).
#[uniffi::export]
pub fn hash_pin_salted(pin: String) -> Result<String, OrbitFfiError> {
    guard_ffi(|| Ok(orbit_vault_crypto::hash_pin_salted(&pin)?))
}

/// Verify a numeric PIN against a stored Argon2id PHC verifier string.
#[uniffi::export]
pub fn verify_pin_salted(pin: String, phc_hash: String) -> Result<bool, OrbitFfiError> {
    guard_ffi(|| Ok(orbit_vault_crypto::verify_pin_salted(&pin, &phc_hash)?))
}

/// Evaluate deterministic PIN brute-force lockout timing.
#[uniffi::export]
pub fn evaluate_pin_lockout(
    failed_attempts: u32,
    now_epoch_ms: u64,
    locked_until_ms: u64,
) -> OrbitPinLockoutStatus {
    let decision =
        orbit_vault_crypto::evaluate_pin_lockout(failed_attempts, now_epoch_ms, locked_until_ms);
    OrbitPinLockoutStatus {
        is_locked: decision.is_locked,
        retry_after_ms: decision.retry_after_ms,
        next_lockout_duration_ms: decision.next_lockout_duration_ms,
    }
}

/// Encrypt vault bytes with AES-256-GCM and AAD domain separation.
#[uniffi::export]
pub fn encrypt_vault_payload(
    key: Vec<u8>,
    plaintext: Vec<u8>,
    aad: Vec<u8>,
) -> Result<Vec<u8>, OrbitFfiError> {
    guard_ffi(|| {
        Ok(orbit_vault_crypto::encrypt_vault_payload(
            &key, &plaintext, &aad,
        )?)
    })
}

/// Decrypt an authenticated AES-256-GCM vault envelope.
#[uniffi::export]
pub fn decrypt_vault_payload(
    key: Vec<u8>,
    envelope: Vec<u8>,
    aad: Vec<u8>,
) -> Result<Vec<u8>, OrbitFfiError> {
    guard_ffi(|| {
        Ok(orbit_vault_crypto::decrypt_vault_payload(
            &key, &envelope, &aad,
        )?)
    })
}

/// Compute bounded exponential backoff with jitter for parallel AI execution retries.
#[uniffi::export]
pub fn compute_backoff_delay_ms(
    attempt: u32,
    base_delay_ms: u64,
    max_delay_ms: u64,
    retry_after_ms: Option<u64>,
    jitter_seed: u64,
) -> u64 {
    orbit_execution::compute_backoff_delay_ms(
        attempt,
        base_delay_ms,
        max_delay_ms,
        retry_after_ms,
        jitter_seed,
    )
}

/// Compute a canonical duplicate-request idempotency key for multi-account AI dispatch.
#[uniffi::export]
pub fn compute_request_idempotency_key(
    prompt: String,
    account_ids: Vec<String>,
    file_fingerprint: Option<String>,
) -> String {
    orbit_execution::compute_request_idempotency_key(
        &prompt,
        &account_ids,
        file_fingerprint.as_deref(),
    )
}

/// Analyze multiple AI account responses for shared themes, unique points, and missing coverage.
#[uniffi::export]
pub fn analyze_response_comparison(entries: Vec<OrbitComparisonEntry>) -> OrbitComparisonAnalysis {
    let inputs: Vec<orbit_execution::ComparisonEntryInput> = entries
        .into_iter()
        .map(|e| orbit_execution::ComparisonEntryInput {
            account_id: e.account_id,
            account_label: e.account_label,
            provider_key: e.provider_key,
            response_text: e.response_text,
        })
        .collect();
    let res = orbit_execution::analyze_response_comparison(&inputs);
    OrbitComparisonAnalysis {
        consensus_terms: res.consensus_terms,
        insights: res
            .insights
            .into_iter()
            .map(|i| OrbitAccountComparisonInsight {
                account_id: i.account_id,
                account_label: i.account_label,
                word_count: i.word_count,
                unique_terms: i.unique_terms,
                missing_consensus_terms: i.missing_consensus_terms,
            })
            .collect(),
        consolidated_markdown: res.consolidated_markdown,
    }
}

/// Primary stateful handle to the OrbitDesk Rust engine owned by the Android Application layer.
#[derive(Debug, uniffi::Object)]
pub struct OrbitEngine {
    ping_seq: AtomicU64,
}

#[uniffi::export]
impl OrbitEngine {
    /// Create a new engine instance after verifying UniFFI contract compatibility.
    #[uniffi::constructor]
    pub fn new(expected_contract_version: u32) -> Result<Arc<Self>, OrbitFfiError> {
        guard_ffi(|| {
            orbit_domain::check_contract_compatibility(expected_contract_version)?;
            Ok(Arc::new(Self {
                ping_seq: AtomicU64::new(0),
            }))
        })
    }

    /// Fetch engine version and target metadata.
    pub fn version_info(&self) -> OrbitEngineVersion {
        orbit_domain::current_engine_version_info().into()
    }

    /// Execute a deterministic FFI round-trip ping with monotonic sequence counter.
    pub fn ping(&self, nonce: String) -> Result<OrbitPingResponse, OrbitFfiError> {
        guard_ffi(|| {
            let trimmed = nonce.trim();
            if trimmed.is_empty() || trimmed.len() > 128 {
                return Err(OrbitFfiError::InvalidInput {
                    detail: "Ping nonce must be between 1 and 128 characters".to_string(),
                });
            }
            let seq = self.ping_seq.fetch_add(1, Ordering::SeqCst) + 1;
            let info = orbit_domain::current_engine_version_info();
            Ok(OrbitPingResponse {
                echoed_nonce: trimmed.to_string(),
                sequence: seq,
                engine_version: info.engine_version,
                contract_version: info.contract_version,
            })
        })
    }

    /// Scrub secrets from diagnostic text via the engine handle.
    pub fn redact_text(&self, raw_text: String) -> String {
        redact_diagnostic_text(raw_text)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn verify_bridge_compatibility_succeeds_for_matching_contract() {
        let info = verify_bridge_compatibility(orbit_domain::UNIFFI_CONTRACT_VERSION)
            .expect("matching contract should succeed");
        assert_eq!(info.engine_version, "1.0.0");
        assert_eq!(info.contract_version, 1);
    }

    #[test]
    fn verify_bridge_compatibility_fails_on_mismatch() {
        let err = verify_bridge_compatibility(999).unwrap_err();
        assert_eq!(
            err,
            OrbitFfiError::ContractMismatch {
                expected: 999,
                actual: 1,
            }
        );
    }

    #[test]
    fn engine_ping_increments_sequence_and_validates_nonce() {
        let engine = OrbitEngine::new(1).expect("engine init");
        let first = engine.ping("hello-orbit".to_string()).expect("first ping");
        assert_eq!(first.echoed_nonce, "hello-orbit");
        assert_eq!(first.sequence, 1);

        let second = engine.ping("second-ping".to_string()).expect("second ping");
        assert_eq!(second.sequence, 2);

        let invalid = engine.ping("   ".to_string()).unwrap_err();
        assert!(matches!(invalid, OrbitFfiError::InvalidInput { .. }));
    }

    #[test]
    fn guard_ffi_catches_panic_without_unwinding() {
        let err = guard_ffi::<(), _>(|| panic!("simulated panic")).unwrap_err();
        assert!(matches!(err, OrbitFfiError::Internal { .. }));
    }

    #[test]
    fn redaction_works_over_ffi_surface() {
        let scrubbed = redact_diagnostic_text(
            "Proxy http://user:topsecret@127.0.0.1:1080 with sk-proj-1234567890abcdef".to_string(),
        );
        assert!(!scrubbed.contains("topsecret"));
        assert!(!scrubbed.contains("sk-proj-1234567890abcdef"));
    }

    #[test]
    fn pin_and_vault_crypto_roundtrip_over_ffi_surface() {
        let phc = hash_pin_salted("4826".to_string()).expect("pin hash");
        assert!(verify_pin_salted("4826".to_string(), phc.clone()).expect("verify ok"));
        assert!(!verify_pin_salted("9999".to_string(), phc).expect("verify mismatch"));

        let key = vec![7u8; 32];
        let sealed = encrypt_vault_payload(key.clone(), b"secret".to_vec(), b"aad".to_vec())
            .expect("encrypt");
        let plain = decrypt_vault_payload(key, sealed, b"aad".to_vec()).expect("decrypt");
        assert_eq!(plain, b"secret");
    }
}
