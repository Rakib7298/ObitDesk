# :core:security

## Responsibility
Android Keystore-backed AES-256-GCM cipher (`OrbitKeystoreCipher`), atomic file-backed encrypted secret vault (`OrbitSecretVault`), and salted Argon2id PIN lock manager with exponential brute-force lockout (`OrbitPinLockManager`).

## Security Contract
- Zero raw API keys, cookies, proxy passwords, VPN secrets, or PINs stored in Room, DataStore, or logs.
- Explicit `KeystoreInvalidatedException` handling on biometric/lockscreen key invalidation.

## Test Command
```bash
cd android && ./gradlew :core:security:test :core:security:lint
```
