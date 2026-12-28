# OrbitDesk M4 — Verification & Test Results

- **Date:** 2026-12-28 (Post Red-Team Remediation + Live Physical Hardware Execution via Shizuku)
- **Build Environment:** OpenJDK 17, Gradle `8.11.1`, AGP `8.7.3`, Kotlin `2.1.0`, AndroidX WebKit `1.18.0`
- **Physical Test Hardware:** **Xiaomi `25053RT47C`**, **Android 17 (SDK 37, `arm64-v8a`)**, WebView Provider: **`com.google.android.webview` `159.0.8154.107`** (`versionCode=815410703`)

---

## 1. Executed Automated Test Suites

### A. Version Consistency (`scripts/verify-versions.py`)
- **Result:** `1/1 PASSED` (`version=1.0.0`, `versionCode=10000`, `uniffiContract=1`)

### B. Rust Workspace (`cargo fmt --check`, `cargo clippy --all-targets -- -D warnings`, `cargo test`)
- **Result:** **16 passed, 0 failed, 0 warnings** (rebuilt `liborbit_uniffi.so` for `arm64-v8a`)
  - `orbit-domain`: 2 passed
  - `orbit-diagnostics`: 4 passed (includes `redacts_url_fragments_queries_and_inline_kv_secrets`)
  - `orbit-vault-crypto`: 4 passed
  - `orbit-uniffi`: 6 passed

### C. Android JVM Unit & Security Regression Tests (`testDebugUnitTest`)
- **Result:** **29 passed, 0 failed, 0 skipped**

| Module | Test Suite | Passed | Failed |
| :--- | :--- | :---: | :---: |
| `:platform:webview` | `WebSessionIsolationSecurityTest` (covers `RT-002`–`RT-013`) | **16** | 0 |
| `:app` | `OrbitDestinationTest` | **3** | 0 |
| `:core:security` | `OrbitSecurityTest` | **3** | 0 |
| `:core:database` | `OrbitDatabaseSchemaContractTest` | **2** | 0 |
| `:core:design` | `OrbitThemeTokensTest` | **2** | 0 |
| `:core:rustbridge` | `OrbitRustBridgeTest` | **2** | 0 |
| `:core:common` | `OrbitVersionMetadataTest` | **1** | 0 |

### D. Android Static Analysis (`lintDebug`)
- **Result:** **0 errors** across `:core:database`, `:platform:webview`, and `:app`.
- **`:platform:webview:lintDebug`:** **0 errors, 0 warnings, 0 `RequiresFeature` issues** (`lint-results-debug.xml` empty).

### E. Live Physical-Device Instrumented Tests (`am instrument` via Shizuku on Xiaomi `25053RT47C`)

#### 1. `MultiProfileWebViewInstrumentationTest` — **`OK (3 tests)` in `59.929s`**
Driving real `OrbitDatabase` + `WebSessionManager` + `IsolatedWebViewHost` + `WebProfileManager` + `WebSessionLifecycleReconciler` + `AndroidWebViewCapabilityDetector` over controlled local **HTTPS** (`androidTest`-only Test CA):
- `endToEndProductionManagerIsolatesAllStorageCategoriesOverHttpsAndSurvivesProcessRestartAndDeletion` — **PASSED**
  - Verified ZERO cross-account leakage across: **Standard Cookies**, **`HttpOnly` Cookies** (server-echoed), **`Secure; SameSite=Strict` Cookies**, **`localStorage`**, **`sessionStorage`**, **`IndexedDB`**, **`Cache Storage` (`window.caches`)**, **HTTP Cache (`httpCacheA=true`, `httpCacheB=true`)**, and **Service Workers (`swA=true`, `swB=true`)**.
  - Verified active-browsing deletion of `ACCOUNT_A` immediately destroys WebView, wipes cookies/storage, locks `DELETING` against re-attachment, and keeps `ACCOUNT_B` 100% intact.
- `untrustedTlsCertificateIsRejectedFailClosedAndAudited` — **PASSED**
  - Verified untrusted self-signed HTTPS port is rejected fail-closed (`handler.cancel()`) and recorded as `ERR_SSL_REJECTED_*`.
- `detectCalledFromDispatchersIoSucceedsOnMainThreadWithoutThreadViolation` — **PASSED**
  - Verified `RT-002` fix: invoking `detector.detect(forceRefresh = true)` from `Dispatchers.IO` safely dispatches `ProfileStore` access to `@UiThread` and returns `SUPPORTED`.

#### 2. `RealProcessDeathIsolationTest` (True 2-Process `am force-stop`) — **`OK (2/2 stages)`**
- **Process #1 (`stage1_seedAccountsAndMarkAccountADeleting`)** — **PASSED (`21.652s`)**: Seeded `PROC_A` & `PROC_B` over controlled HTTPS (`https://127.0.0.1:18443`), deleted active `PROC_A` (wiping live cookies/storage & marking `DELETING`), flushed `PROC_B`.
- **OS Kill:** `am force-stop com.orbitdesk.platform.webview.test` (real Android process termination).
- **Process #2 (`stage2_coldRestartReconcilesDeletesAFromProfileStoreAndPreservesB`)** — **PASSED (`10.554s`)**:
  - `orbit_m4_procdeath=STAGE2_PASS retriedDeletes=1 purgedOrphans=0 procADeletedFromDisk=true procBIntactAfterRealProcessDeath=true httpCacheB=true cacheStorageAfterSigkill=false swB=true`
  - Confirmed `PROC_A` was **physically removed from Chromium `ProfileStore.allProfileNames` and Room** on cold start without loading it into memory (`retriedDeletes=1`).
  - Confirmed `PROC_B` survived real OS process kill with **Standard Cookies, `HttpOnly` Cookies, `Secure; SameSite=Strict` Cookies, `localStorage`, `IndexedDB`, HTTP Cache, and Service Worker** intact and **zero foreign markers**.

#### 3. `:core:database` Instrumented Suite (`database-debug-androidTest.apk`)
- **Status:** Blocked by HyperOS `"Install via USB"` user-restriction popup (`INSTALL_FAILED_USER_RESTRICTED: Install canceled by user`) for the new test package `com.orbitdesk.core.database.test`. APK is compiled, signed, and verified; Room v1/v2 exported schema contract tests pass on JVM (`OrbitDatabaseSchemaContractTest`).

---

## 2. Device & WebView Provider Test Matrix

| Target Device / Runtime | WebView Provider | Execution Status | Evidence |
| :--- | :--- | :---: | :--- |
| Host JVM Security & Regression Harness | Fake `WebKitFeatureProbe` + `FakeProfileStoreGateway` | **PASSED (16/16)** | All `RT-002`–`RT-013` regression assertions |
| **Physical Xiaomi `25053RT47C` (Android 17, SDK 37, `arm64-v8a`)** | **`com.google.android.webview` `159.0.8154.107`** | **PASSED (5/5 WebView tests across 2 OS processes)** | `MultiProfileWebViewInstrumentationTest` (`3/3`) + `RealProcessDeathIsolationTest` (`2/2` with real `am force-stop`) |
| Legacy Device (WebView `< 119` / No `MULTI_PROFILE`) | N/A (not on hand) | **Verified in JVM Harness (Physical Device Pending)** | Fail-closed `PROVIDER_OUTDATED` / `UNSUPPORTED` proven in JVM tests + local `WebViewFeature.isFeatureSupported` guards |

---

## 3. Physical-Device Performance & Memory Telemetry (`Xiaomi 25053RT47C`)

Measured live via `OrbitM4Bench` (`Debug.MemoryInfo` + `WebSessionPerfMetrics`) on Chromium WebView `159.0.8154.107`:

| Metric | Measured Hardware Value |
| :--- | :--- |
| **Profile Creation Latency (`lastProfileCreateMs`)** | **`21 ms`** |
| **Full 10-Step Account Switch Latency (`lastSwitchMs`)** | **`46 ms`** |
| **Controlled HTTPS Initial Page Load (`lastPageLoadMs`)** | **`5 ms`** |
| **Total Multi-Profile Process PSS Memory (`totalPss`)** | **`100,523 KB` (`~98.2 MB`)** |
| **HTTP Cache Isolation Verified (`A` & `B`)** | **`true` / `true`** |
| **Service Worker Isolation Verified (`A` & `B`)** | **`true` / `true`** |
| **In-Process `deleteProfile` Behavior (Chromium 159)** | Deferred until cold-start (`inProcessDeleteDeferred=true`), immediately wiped in-process + physically deleted on Process #2 cold start (`retriedDeletes=1`, `procADeletedFromDisk=true`) |

---

## 4. Verified & Signed APKs (`apksigner verify` PASSED)

| Artifact | SHA-256 |
| :--- | :--- |
| `android/app/build/outputs/apk/debug/app-debug.apk` | `760b752c0518cb9f69e2f43f0f6209604bd5743166a78562d978d2941f7aeaa5` |
| `android/platform/webview/build/outputs/apk/androidTest/debug/webview-debug-androidTest.apk` | `aa0db6daa545813f44db67b3d682d7167fa9a1e95d0622f890d0c2ce79353869` |
| `android/core/database/build/outputs/apk/androidTest/debug/database-debug-androidTest.apk` | `f7165a4c5ac6a2c1096ff9724eb7903c09eafb231f6ebc4affec2a69ff10cd71` |
