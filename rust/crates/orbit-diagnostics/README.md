# orbit-diagnostics

## Responsibility
Centralized secret redaction and safe diagnostic text formatting across OrbitDesk Rust crates. Strips API keys, Bearer tokens, cookies, and proxy credentials before logs leave the core engine.

## Public API
- `redact_secrets(input: &str) -> String`

## Test Command
```bash
cd rust && cargo test -p orbit-diagnostics
```
