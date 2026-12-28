# OrbitDesk 1.0

**OrbitDesk** is an independent, local-first, multi-account AI workspace for Android built with a **hybrid Kotlin (Jetpack Compose, Material 3) + Rust (UniFFI)** architecture.

- **License:** GNU General Public License v3.0 or later (`GPL-3.0-or-later`) — see [LICENSE](LICENSE) and [ADR-0002](docs/adr/ADR-0002-license-gpl3-singbox-compliance.md).
- **Authoritative Version Source:** [version.properties](version.properties) (`1.0.0`).
- **Primary Target ABI:** `arm64-v8a` (Android 7.0+ / API 24+, 16KB page-size aligned native libraries).

## Architecture Overview

| Layer | Technology | Responsibilities |
| :--- | :--- | :--- |
| **Android UI & Platform** (`android/`) | Kotlin, Jetpack Compose, Material 3, Room, Android Keystore, BiometricPrompt, WebView `MULTI_PROFILE`, `VpnService` | Activity lifecycle, adaptive dark/light UI, navigation, persistence, Keystore vault, WebView isolation, notifications, SAF, permissions |
| **Shared Core Engine** (`rust/`) | Rust 2021, UniFFI (`0.28.3`) | Domain models, capability registry, provider adapters, streaming normalization, Broadcast/Compare state machines, proxy coordination, secret redaction & diagnostics |
| **Native VPN Core** (M9) | Pinned `sing-box` (GPL-3.0-or-later) | Full-device VPN tunnel integration via Android `VpnService` |

## Current Milestone Status

- [x] **M0 Audit:** Complete reference inspection (`museprime` `v0.9.13`), source evidence matrix, security/isolation/license audits.
- [x] **M1 Foundation:** Consistent versioning (`1.0.0`), Gradle/Compose app shell, Rust workspace (`orbit-domain`, `orbit-diagnostics`, `orbit-uniffi`), 16KB-aligned `arm64-v8a` UniFFI contract v1, CI pipeline, verified debug APK.
- [x] **M2 Design System:** Carbon Dark & Creamy Blue Light tokens, 23 reusable Compose components, adaptive BottomBar/NavigationRail, 20 navigable screens, Compose previews, accessibility & UI tests.
- [x] **M3 Data & Security:** Exact 14 Room entities with exported schema (`1.json`), foreign keys & indexes, `orbit-vault-crypto` (AES-256-GCM + salted Argon2id PIN + exponential lockout), Android Keystore vault (`:core:security`), Class 3 `BiometricPrompt` (`:platform:biometrics`), live Privacy Vault & persisted `app_settings`.
- [~] **M4 Session Isolation POC (`M4 PARTIALLY COMPLETE`):** Fail-closed `:platform:webview` module (`androidx.webkit:1.18.0`), opaque profile ownership, 10-step serialized switching, non-destructive Room `MIGRATION_1_2`, 11 redacted audit events, 12/12 JVM security tests + packaged `webview-debug-androidTest.apk` (`5.2 MB`). Pending live physical-device instrumentation execution before enabling web-session providers.

## Verification Commands

```bash
# 1. Verify single authoritative version across repo
python3 scripts/verify-versions.py

# 2. Rust quality gates
cd rust
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace

# 3. Build ARM64 Rust library + UniFFI Kotlin bindings
./scripts/build-rust-android.sh

# 4. Android verification
cd android
./gradlew test lint assembleDebug
```
