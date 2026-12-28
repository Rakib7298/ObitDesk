# OrbitDesk 1.0 — M0 Reference Audit Summary

- **Reference Repository:** `https://github.com/shihabx01/museprime`
- **Pinned Tag:** `v0.9.13` (commit `9aa73108ede99d4987c0f0cefae4c97553b191a6`)
- **Audit Date:** 2026-12-27

## Key Verified Findings

1. **Provider Registration vs. Presets:** Only `muse` (`https://muse.ai/`) is registered in `src-tauri/src/providers.rs` (`builtin_provider_specs`). Upstream protocol modules (`protocol_hark.rs`, `protocol_cue.rs`, `protocol_xiaodou.rs`, `protocol_dot.rs`, `protocol_gemini.rs`) remain in-tree but unregistered; ChatGPT, Gemini, Claude, DeepSeek, Grok, Manus, and Perplexity are launched via `custom-*` web presets (`src/prime_hub.ts`).
2. **Broadcast & Compare Reality:** Only native protocol accounts dispatch automatically; `custom-*` web accounts copy prompts to clipboard and require manual paste/capture.
3. **Android Isolation & Proxy Gaps:**
   - `AccountSessionPlugin.kt` hardcodes `multiProfileSupported = true` and falls back to plaintext `SharedPreferences` (`LegacyCookieVault.kt`) + `WebStorage.deleteAllData()` when `WebViewFeature.MULTI_PROFILE` is absent. OrbitDesk removes this insecure fallback and restricts web-session support unless `MULTI_PROFILE` isolation is proven in M4.
   - `ProxyController` on Android is process-wide; OrbitDesk enforces true per-account proxy isolation in Rust HTTP adapters (`reqwest`) and strict single-session guards on WebView.
4. **VPN Scope:** MusePrime v0.9.13 has no Android `VpnService`; its `mobile-sing-box` library runs loopback proxies only. Full-device `VpnService` + pinned `sing-box` is net-new for OrbitDesk (M9).
5. **Security Upgrades:** OrbitDesk replaces plaintext SQLite secrets, unsalted 4-digit `localStorage` SHA-256 PINs, global cleartext HTTP (`maam_network_security_config.xml`), and default cookie exports with Keystore-backed AES-256-GCM vaulting, salted KDF + lockout + `BiometricPrompt`, loopback-only cleartext policy, and secrets-excluded-by-default backups.
6. **License Alignment:** Because pinned `sing-box` is `GPL-3.0-or-later`, OrbitDesk adopted `GPL-3.0-or-later` (see [ADR-0002](adr/ADR-0002-license-gpl3-singbox-compliance.md)).
7. **Versioning:** MusePrime manifests report `0.9.5` at tag `v0.9.13`. OrbitDesk enforces a single authoritative version in [version.properties](../version.properties) verified by `scripts/verify-versions.py`.
