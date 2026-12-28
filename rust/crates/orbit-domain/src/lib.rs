//! Core domain models, version constants, and typed errors shared across OrbitDesk Rust crates.

use serde::{Deserialize, Serialize};
use thiserror::Error;

/// Single authoritative UniFFI contract version shared with Kotlin (`version.properties`).
pub const UNIFFI_CONTRACT_VERSION: u32 = 1;

/// Authoritative engine version stamped from `Cargo.toml` (`version.properties`).
pub const ENGINE_VERSION: &str = env!("CARGO_PKG_VERSION");

/// Metadata returned across the FFI boundary to verify engine and ABI compatibility.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct EngineVersionInfo {
    pub engine_version: String,
    pub contract_version: u32,
    pub target_arch: String,
    pub target_os: String,
}

/// Truthful availability states for provider catalog entries (never fake "connected").
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ProviderAvailability {
    Available,
    Experimental,
    OfficialApiOnly,
    WebSessionSupported,
    Unsupported,
    TemporarilyUnavailable,
}

/// Typed, panic-free error surface mapped cleanly across the UniFFI boundary.
#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum OrbitError {
    #[error("UniFFI contract mismatch: expected v{expected}, engine is v{actual}")]
    ContractMismatch { expected: u32, actual: u32 },

    #[error("Invalid input: {detail}")]
    InvalidInput { detail: String },

    #[error("Internal engine error: {detail}")]
    Internal { detail: String },
}

/// Build the runtime [`EngineVersionInfo`] for the compiled target.
pub fn current_engine_version_info() -> EngineVersionInfo {
    EngineVersionInfo {
        engine_version: ENGINE_VERSION.to_string(),
        contract_version: UNIFFI_CONTRACT_VERSION,
        target_arch: std::env::consts::ARCH.to_string(),
        target_os: std::env::consts::OS.to_string(),
    }
}

/// Validate that the Kotlin caller expects the same UniFFI contract version as the Rust engine.
pub fn check_contract_compatibility(expected_contract_version: u32) -> Result<(), OrbitError> {
    if expected_contract_version == UNIFFI_CONTRACT_VERSION {
        Ok(())
    } else {
        Err(OrbitError::ContractMismatch {
            expected: expected_contract_version,
            actual: UNIFFI_CONTRACT_VERSION,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn engine_version_matches_workspace() {
        let info = current_engine_version_info();
        assert_eq!(info.engine_version, "1.0.0");
        assert_eq!(info.contract_version, UNIFFI_CONTRACT_VERSION);
        assert!(!info.target_arch.is_empty());
        assert!(!info.target_os.is_empty());
    }

    #[test]
    fn contract_compatibility_rejects_mismatch() {
        assert!(check_contract_compatibility(UNIFFI_CONTRACT_VERSION).is_ok());
        let err = check_contract_compatibility(UNIFFI_CONTRACT_VERSION + 1).unwrap_err();
        assert_eq!(
            err,
            OrbitError::ContractMismatch {
                expected: UNIFFI_CONTRACT_VERSION + 1,
                actual: UNIFFI_CONTRACT_VERSION,
            }
        );
    }
}
