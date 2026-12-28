# orbit-vault-crypto

## Responsibility
Authenticated encryption (AES-256-GCM with fresh random 96-bit nonces and AAD domain separation), Argon2id salted PIN hashing/verification, and deterministic brute-force lockout policy.

## Public API
- `hash_pin_salted(pin: &str) -> Result<String, VaultCryptoError>`
- `verify_pin_salted(pin: &str, phc_hash: &str) -> Result<bool, VaultCryptoError>`
- `lockout_duration_for_failures(failed_attempts: u32) -> u64`
- `evaluate_pin_lockout(failed_attempts: u32, now_epoch_ms: u64, locked_until_ms: u64) -> PinLockoutDecision`
- `encrypt_vault_payload(key: &[u8], plaintext: &[u8], aad: &[u8]) -> Result<Vec<u8>, VaultCryptoError>`
- `decrypt_vault_payload(key: &[u8], envelope: &[u8], aad: &[u8]) -> Result<Vec<u8>, VaultCryptoError>`

## Test Command
```bash
cd rust && cargo test -p orbit-vault-crypto
```
