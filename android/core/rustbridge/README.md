# :core:rustbridge

## Responsibility
Typed Kotlin wrapper around the UniFFI-generated `uniffi.orbit_uniffi` bindings (`liborbit_uniffi.so`). Handles ABI/contract compatibility checks, safe native library loading, explicit error mapping, and diagnostic secret redaction without passing Android UI or Room handles into Rust.

## Public API
- `RustBridgeClient`
- `UniFfiRustBridgeClient`
- `RustBridgeState` (`Ready`, `ContractMismatch`, `Unavailable`)
- `EnginePingResult`

## Test Command
```bash
cd android && ./gradlew :core:rustbridge:test
```
