# orbit-domain

## Responsibility
Shared domain models, version constants (`ENGINE_VERSION`, `UNIFFI_CONTRACT_VERSION`), provider availability states, and explicit typed FFI errors (`OrbitError`) used by all OrbitDesk Rust crates and exported to Kotlin via UniFFI.

## Public API
- `UNIFFI_CONTRACT_VERSION: u32`
- `ENGINE_VERSION: &str`
- `EngineVersionInfo`
- `ProviderAvailability`
- `OrbitError`
- `current_engine_version_info()`
- `check_contract_compatibility(expected_contract_version: u32)`

## Test Command
```bash
cd rust && cargo test -p orbit-domain
```
