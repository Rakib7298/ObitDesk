# orbit-uniffi

## Responsibility
Versioned, panic-safe UniFFI (`0.28.3`) contract exporting the OrbitDesk Rust core to Kotlin/Android (`liborbit_uniffi.so`) and providing the deterministic `uniffi-bindgen` CLI binary.

## Public API
- `engine_version_info() -> OrbitEngineVersion`
- `verify_bridge_compatibility(expected_contract_version: u32) -> Result<OrbitEngineVersion, OrbitFfiError>`
- `redact_diagnostic_text(raw_text: String) -> String`
- `OrbitEngine::new(expected_contract_version: u32)`
- `OrbitEngine::version_info()`
- `OrbitEngine::ping(nonce: String)`
- `OrbitEngine::redact_text(raw_text: String)`

## Test Command
```bash
cd rust && cargo test -p orbit-uniffi
```
