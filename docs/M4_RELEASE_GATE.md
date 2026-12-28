# OrbitDesk M4 — Release Gate Decision

- **Gate Evaluation Date:** 2026-12-28 (Post Red-Team Remediation & Live Physical Hardware Verification)
- **M4 Milestone Status:** **`M4 SUCCESSFUL`**
- **Independent Red-Team Re-Audit Verdict:** **`PASS WITH NON-BLOCKING FINDINGS`**

---

## 1. Gate Checklist Evaluation

| Mandatory M4 Criterion | Status | Evidence |
| :--- | :---: | :--- |
| Repository & AndroidX WebKit `1.18.0` API bytecode audit completed before coding | **PASS** | `docs/M4_SOURCE_AUDIT.md`, `docs/M4_API_COMPATIBILITY.md` (`javap` verified) |
| Runtime capability detection accurate, `@UiThread`-safe & fail-closed | **PASS (Device + JVM)** | `detectCalledFromDispatchersIoSucceedsOnMainThreadWithoutThreadViolation` passed live on Xiaomi `25053RT47C` (WebView `159.0.8154.107`) + 6-state JVM tests |
| No legacy `SharedPreferences` cookie fallback & no global `WebStorage.deleteAllData()` switching | **PASS** | Independent codebase audit confirmed zero legacy cookie fallbacks |
| Opaque profile handles (`odp_<32-hex>`), strict attachable-state allowlist & bidirectional Room ownership | **PASS (Device + JVM)** | `OpaqueProfileHandle`, `WebProfileManager`, `validateOwnership()`, `recoverAccountProfile()` |
| Serialized 10-step switching + synchronized renderer crash / SSL / page-load callbacks | **PASS (Device + JVM)** | `WebSessionManager` (`operationMutex` + `callbackScope` + `sessionGeneration`), 50-switch randomized test, 8-way concurrency test |
| Live physical-device controlled HTTPS isolation (`ACCOUNT_A` ↔ `ACCOUNT_B`) | **PASS (Hardware Verified)** | `MultiProfileWebViewInstrumentationTest` (`3/3 PASSED`, `59.9s`) on Xiaomi `25053RT47C`: zero leakage across Cookies, `HttpOnly`, `Secure; SameSite=Strict`, `localStorage`, `sessionStorage`, `IndexedDB`, `Cache Storage`, HTTP Cache, and Service Workers |
| Real OS process-death & cold-start physical profile deletion (`am force-stop`) | **PASS (Hardware Verified)** | `RealProcessDeathIsolationTest` (`2/2 stages PASSED`): `PROC_A` wiped immediately in-process & physically deleted from `ProfileStore` on Process #2 cold start (`retriedDeletes=1`, `procADeletedFromDisk=true`); `PROC_B` survived intact with zero leakage |
| Fail-closed TLS rejection & WebView hardening (SSRF `shouldInterceptRequest`, `HardenedWebChromeClient`, release-build debug lock) | **PASS (Device + JVM)** | `untrustedTlsCertificateIsRejectedFailClosedAndAudited` passed live + JVM SSRF/userinfo/backslash/release-debug tests |
| Redacted diagnostics (Rust + Kotlin parity incl. `#fragment`, inline KV, raw handles, `sanitizeErrorCode`) | **PASS** | Rust `16/16` + Kotlin regression tests + live `DiagnosticsScreen` |
| Android Lint static analysis | **PASS** | `0` errors across all modules; **0 errors, 0 warnings, 0 `RequiresFeature` issues** in `:platform:webview` |
| Physical-device latency & memory telemetry recorded | **PASS (Hardware Verified)** | `createMs=21ms`, `switchMs=46ms`, `loadMs=5ms`, `pssKb=100,523 KB (~98.2 MB)` on Xiaomi `25053RT47C` |

---

## 2. Non-Blocking Findings (Tracked Transparently)

1. **`database-debug-androidTest.apk` live install:** Blocked by HyperOS `"Install via USB"` dialog (`INSTALL_FAILED_USER_RESTRICTED`); Room v1/v2 exported schema contracts pass on JVM (`OrbitDatabaseSchemaContractTest`), and the signed APK is ready for on-device execution once approved.
2. **Legacy WebView (`< 119`) hardware spot-check:** Fail-closed paths are verified via JVM tests and call-site `WebViewFeature.isFeatureSupported` guards (`0` Lint issues); spot-checking on an actual WebView `< 119` device is recommended prior to public distribution.
3. **Documented Platform Realities:** Chromium `AwBrowserContextStore` defers physical deletion of an already-loaded profile directory until cold restart (mitigated by immediate in-process cookie/WebStorage/browsing-data wipe + `DELETING` lock + cold-start delete-first purge); `ProxyController` remains process-global (handled by Rust per-account proxy in M9); OS Autofill remains outside WebView sandbox.

---

## 3. Release Gate Decision

- **M4 Status:** **`M4 SUCCESSFUL`**
- **Red-Team Re-Audit Verdict:** **`PASS WITH NON-BLOCKING FINDINGS`**
- **Next Milestone Unblocked:** **M5 (Provider Adapter Engine & Official API Integration)** is cleared to begin.
