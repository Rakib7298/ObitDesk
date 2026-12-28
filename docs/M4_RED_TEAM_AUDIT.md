# OrbitDesk M4 — Independent Security Red-Team Audit Report

- **Audit Date:** 2026-12-28
- **Auditor Role:** Independent Android Application Security Auditor (Red-Team Review)
- **Audit Scope:** OrbitDesk M4 Multi-Profile WebView Session Isolation (`:platform:webview`, `:core:database` v2, `:app` wiring/manifests/network/backup configs, Rust `orbit-diagnostics` redaction, JVM unit tests, and Android instrumentation tests)
- **Methodology:** Independent line-by-line source review, static lint XML inspection (`lint-results-debug.xml`), manifest & XML security audit, concurrency/lifecycle state-machine adversarial tracing, and verification of test coverage & runtime evidence. **Zero implementation files were modified during this audit.**

---

## Executive Summary & Release Decision

### **RELEASE DECISION: `FAIL`**

Although the M4 codebase establishes several sound architectural foundations — notably zero legacy `SharedPreferences` cookie fallback, zero global `WebStorage.deleteAllData()` switching, opaque profile handles (`odp_<32-hex>`), fail-closed TLS cancellation (`handler.cancel()`), and strict backup exclusion (`allowBackup="false"` + `data_extraction_rules.xml`) — **M4 FAILS independent security review** for two compounding reasons:

1. **Mandatory Gate Failure (`RT-001`, Critical):** **Zero instrumented on-device tests have been executed.** Every passing assertion is from JVM mocks (`FakeFeatureProbe`, `FakeProfileStoreGateway`, `RecordingSessionHostPort`). Moreover, the packaged instrumentation test (`MultiProfileWebViewInstrumentationTest`) uses cleartext `http://127.0.0.1` instead of controlled HTTPS, never tests `Secure` cookies, `Cache Storage`, `Service Workers`, or process death, and **completely bypasses `WebSessionManager` and `IsolatedWebViewHost`** by calling raw `WebView` + `WebViewCompat.setProfile` directly.
2. **Confirmed Code-Level Security, Concurrency, Lifecycle, and Residual-Storage Defects (`RT-002`–`RT-013`):** Independent source inspection uncovered **1 additional Critical defect** (`ProfileStore.getInstance()` called on `Dispatchers.IO`, violating `@UiThread` and breaking live capability detection), **7 High defects** (unsynchronized renderer crash callback leaving Room `ACTIVE` and dead-code `onRendererTerminated`; sensitive session profiles surviving account removal on `ON DELETE CASCADE` and busy-delete without pre-wipe; ownership validation permitting switches into `INITIALIZING`/`ERROR` profiles; runtime `reconcile()` corrupting live sessions and ignoring WebView provider upgrades; missing `shouldInterceptRequest` loopback SSRF protection & `WebChromeClient` hardening; caller-controlled `setWebContentsDebuggingEnabled` without release-build enforcement; Activity leak & missing lifecycle suspension), **3 Medium defects**, and **1 Low defect**.

### Finding Summary

| Severity | Count | Finding IDs |
| :--- | :---: | :--- |
| **Critical** | **2** | `RT-001`, `RT-002` |
| **High** | **7** | `RT-003`, `RT-004`, `RT-005`, `RT-006`, `RT-007`, `RT-008`, `RT-009` |
| **Medium** | **3** | `RT-010`, `RT-011`, `RT-012` |
| **Low** | **1** | `RT-013` |
| **Total** | **13** | **9 Release-Blocking (Critical + High), 4 Non-Blocking / Defense-in-Depth (Medium + Low)** |

---

## 1. Audit Target Coverage Matrix (All 16 Targets)

| # | Audit Target | Status | Findings / Verified Evidence |
| :---: | :--- | :---: | :--- |
| 1 | **Cross-account cookie exposure** | **UNVERIFIED ON DEVICE (BLOCKED)** | No shared `CookieManager.getInstance()` in code; `setAcceptThirdPartyCookies(webView, false)` set. However, **zero on-device Chromium verification** and `Secure` cookies untested (`RT-001`). |
| 2 | **Shared WebView profile reuse** | **PARTIAL FAIL** | `OpaqueProfileHandle` blocks `"Default"`, and `WebSessionManager` destroys old WebView before attach. However, `validateOwnership()` allows switching into `ERROR`/`INITIALIZING` rows (`RT-005`), and `IsolatedWebViewHost` lacks local `MULTI_PROFILE` guards (`RT-012`). |
| 3 | **LocalStorage leakage** | **UNVERIFIED ON DEVICE (BLOCKED)** | No global `WebStorage.deleteAllData()` switching; **zero live device execution** (`RT-001`). |
| 4 | **IndexedDB leakage** | **UNVERIFIED ON DEVICE (BLOCKED)** | Relies on Chromium profile partition; **zero live device execution** (`RT-001`). |
| 5 | **Cache & Service Worker leakage** | **FAIL** | Untested even in packaged instrumentation APK because `LocalIsolationTestServer` uses cleartext `http://` (`cacheStorageValue = null`, `serviceWorkerRegistered = false`) (`RT-001`). `WebView.clearCache` / `WebStorageCompat.deleteBrowsingData` never invoked on deletion (`RT-004`). |
| 6 | **Incorrect profile ownership mapping** | **PARTIAL FAIL** | Bidirectional lookup exists, but `validateOwnership()` permits `INITIALIZING`/`ERROR` states (`RT-005`), `getOrCreateForAccount()` silently recreates missing containers while keeping `isolationVerified = true` (`RT-005`), and `accountId` existence isn't pre-validated (`RT-013`). |
| 7 | **Race conditions during account switching** | **FAIL** | `switchToAccount` holds `operationMutex`, **but** `handleRendererCrashAsync`, `onSslRejected`, and `onPageLoaded` mutate `activeSession`, `lastErrorCode`, and `perfMetrics` **outside `operationMutex` without `@Volatile`** (`RT-003`, `RT-010`). Startup `initializeAndReconcile()` also races with early callers (`RT-012`). |
| 8 | **Activity recreation & process-death failures** | **FAIL** | `MainActivity` never suspends/detaches active WebViews on `onStop`/`onDestroy`; `IsolatedWebViewHost.boundContainer` strongly holds an Activity `ViewGroup` (memory leak) (`RT-009`). Process-death instrumentation test does not exist (`RT-001`). `lastIsolationVerifiedAtMs` is lost on restart (`RT-013`). |
| 9 | **Profile deletion & orphaned storage** | **FAIL** | `AccountDao.deleteById` triggers `ON DELETE CASCADE` on `session_profiles`, permanently orphaning live Chromium `ProfileStore` data on disk with no purge mechanism (`RT-004`). `deleteProfileForAccount` does not wipe profile cookies/storage prior to `deleteProfile()` (`RT-004`). |
| 10 | **Plaintext cookies/tokens in logs, DB, prefs, backups** | **PARTIAL FAIL** | Verified: zero plaintext cookies in Room/`SharedPreferences`; `allowBackup="false"` + `data_extraction_rules.xml` excludes all domains. **Defects:** `WebSessionAuditLogger.scrub()` leaks `#fragment` tokens and falls back to weak regex when Rust bridge unavailable; raw `profileHandle` leaked in exception/error strings (`RT-011`). |
| 11 | **Unsupported WebView feature fallback** | **PARTIAL FAIL** | Fail-closed logic exists in `WebSessionManager` (no shared-profile fallback). **Defects:** `ProfileStore.getInstance()` called on `Dispatchers.IO` causes false `INITIALIZATION_FAILED` on supported devices (`RT-002`); 19 Lint `RequiresFeature` warnings on unguarded call sites (`RT-012`). |
| 12 | **WebView provider upgrade compatibility** | **FAIL** | `WebSessionLifecycleReconciler` sets `providerChanged = true` in the return value, then **never updates `webview_provider_version`, never resets `isolation_verified`, and never logs an audit event** (`RT-006`). |
| 13 | **SSL validation bypass** | **PARTIAL PASS** | `SslFailClosedHandler.handleSslError` strictly calls `handler.cancel()` (zero `proceed()`). **Defect:** `onSslRejected` callback is unsynchronized, drops audit event, and skips diagnostics StateFlow update (`RT-010`). |
| 14 | **Unsafe navigation & external intent handling** | **FAIL** | Top-level `shouldOverrideUrlLoading` blocks dangerous schemes, **but** `shouldInterceptRequest` is not overridden (allowing `fetch("http://127.0.0.1:...")` SSRF permitted by `network_security_config.xml`), `WebNavigationGuard` permits `user:pass@host` userinfo, and no `WebChromeClient` denies geolocation/camera/mic/JS-dialog/window creation (`RT-007`). |
| 15 | **WebView debugging enabled in release builds** | **FAIL** | `StrictWebViewConfigurator.apply` passes caller-controlled `policy.allowDebugging` directly to process-global `WebView.setWebContentsDebuggingEnabled(...)` without checking `ApplicationInfo.FLAG_DEBUGGABLE` (`RT-008`). |
| 16 | **Sensitive state surviving account removal** | **FAIL** | Confirmed via `ON DELETE CASCADE` orphan path, un-wiped busy-delete failure path (`ERR_PROFILE_DELETE_BUSY`), and absence of quarantined-orphan purge (`RT-004`). |

---

## 2. Adversarial Test Scenarios Trace (All 11 Mandatory Scenarios)

> All analysis conducted against source code, state machines, and synthetic test identities (`ACCOUNT_A`, `ACCOUNT_B`) on controlled local infrastructure. No real credentials or third-party accounts were accessed.

| # | Adversarial Scenario | Execution Mode | Result | Linked Findings |
| :---: | :--- | :--- | :---: | :--- |
| A1 | Attach `ACCOUNT_B` to `ACCOUNT_A`'s profile | Code trace + JVM test review | **Partially Blocked (JVM only)** — rejected when `expectedProfileHandle` mismatches or reverse Room lookup conflicts, **but** no end-to-end instrumented proof on real `WebSessionManager` + `IsolatedWebViewHost`. | `RT-001`, `RT-005` |
| A2 | Open `ACCOUNT_A` content while `ACCOUNT_B` is active | Code trace + JVM test review | **Unverified on Hardware** — `IsolatedWebViewHost` destroys previous WebView before attach, **but** runtime `reconcile()` can desync Room from active host (`RT-006`) and real Chromium isolation has never been executed (`RT-001`). | `RT-001`, `RT-006` |
| A3 | Switch accounts during active page navigation | Code trace | **Partial Pass / Defect** — `stopLoading()` + `destroy()` runs on Main under mutex, **but** pending `onPageFinished`/`onSslRejected` callbacks lack generation tokens and mutate manager fields without lock (`RT-010`). | `RT-010` |
| A4 | Trigger rapid repeated profile switches | Code trace + JVM test review | **JVM Pass / Hardware Unverified** — 50-switch JVM test passed on mock `RecordingSessionHostPort`; real Chromium WebView rapid teardown/creation latency and IPC locking untested (`RT-001`). | `RT-001`, `RT-003` |
| A5 | Terminate renderer during profile initialization / active session | Code trace | **FAIL** — `IsolatedWebViewHost.onRenderProcessGone` invokes `handleRendererCrashAsync` which **never calls `onRendererTerminated`**, leaves Room `profile_state = ACTIVE`, emits no audit event, and mutates `activeSession` unsynchronized (`RT-003`). | `RT-003` |
| A6 | Kill application during profile switching / initialization | Code trace | **PARTIAL FAIL** — Reconciler marks `INITIALIZING` as `ERROR`, **but** `validateOwnership()` still allows switching directly into `ERROR` rows (`RT-005`), and no real Android process-kill instrumentation test exists (`RT-001`). | `RT-001`, `RT-005`, `RT-012` |
| A7 | Delete account while its WebView is active | Code trace | **FAIL** — If invoked via `removeAccountProfile`, busy delete (`ERR_PROFILE_DELETE_BUSY`) leaves live cookies/storage intact (`RT-004`). If invoked via `AccountDao.deleteById`, `ON DELETE CASCADE` deletes metadata while active WebView & Chromium profile persist as a permanent orphan (`RT-004`). | `RT-004` |
| A8 | Restore an old / missing profile mapping | Code trace | **FAIL** — `getOrCreateForAccount()` silently recreates a missing `ProfileStore` directory under the old handle while returning `isolationVerified = true` and prior state instead of requiring recovery/reauth (`RT-005`). | `RT-005` |
| A9 | Trigger WebView provider capability failure / upgrade | Code trace | **FAIL** — `ProfileStore.getInstance()` runs on `Dispatchers.IO`, causing spurious `INITIALIZATION_FAILED` on real Android devices (`RT-002`). Provider version upgrade fails to invalidate `isolation_verified` or update Room (`RT-006`). | `RT-002`, `RT-006` |
| A10 | Access stale profile references after logout / Activity destroy | Code trace | **FAIL** — `IsolatedWebViewHost.boundContainer` retains a strong `ViewGroup` reference after Activity recreation/destroy, and `MainActivity` has no lifecycle disconnect hook (`RT-009`). | `RT-009` |
| A11 | Inspect all diagnostic outputs for secrets | Code trace | **FAIL** — `#access_token=...` URL fragments, non-header secrets under Rust-unavailable fallback, and raw unredacted `profileHandle` values in `ERR_PROFILE_BIND_MISMATCH` escape into diagnostics/Room (`RT-011`). | `RT-011` |

---

## 3. Detailed Security Findings (Full Evidence)

---

### RT-001 — Zero On-Device Instrumented Verification & Cleartext HTTP Test Bypassing Production Session Stack

- **Finding ID:** `RT-001`
- **Severity:** **Critical** (Automatic Release Blocker)
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/androidTest/java/com/orbitdesk/platform/webview/MultiProfileWebViewInstrumentationTest.kt` (lines `1–324`; specifically lines `130–204` bypassing `WebSessionManager`/`IsolatedWebViewHost`, line `186` setting `cacheStorageValue = null`, line `188` setting `serviceWorkerRegistered = false`, and lines `217–220` binding cleartext `http://127.0.0.1`)
  - `docs/M4_TEST_RESULTS.md` (lines `40–56`, confirming `connectedDebugAndroidTest` is `NOT YET EXECUTED`)
  - `docs/M4_RELEASE_GATE.md` (lines `14–16`, confirming live device tests are `PENDING`)
- **Reproduction Procedure:**
  1. Inspect `docs/M4_TEST_RESULTS.md` and verify no device `connectedDebugAndroidTest` XML/log artifacts exist.
  2. Inspect `MultiProfileWebViewInstrumentationTest.kt` lines `125–205`: note it constructs raw `WebView(context)` and calls `WebViewCompat.setProfile(wv, handle)` directly instead of driving `WebSessionManager`, `IsolatedWebViewHost`, `WebProfileManager`, and `OrbitDatabase`.
  3. Inspect `LocalIsolationTestServer` at line `220`: `baseUrl` is `"http://127.0.0.1:${port}"` (cleartext HTTP).
- **Expected Behavior:**
  - Real instrumented Android tests MUST execute on physical hardware (Chromium WebView >= 119) against a controlled **local HTTPS** test server with a test-only trusted CA (`androidTest` `network_security_config.xml`).
  - The instrumented suite MUST drive the actual production classes (`OrbitDatabase` + `WebSessionManager` + `IsolatedWebViewHost` + `WebProfileManager` + `WebSessionLifecycleReconciler`) and assert zero cross-account leakage across Cookies, `HttpOnly` Cookies, `Secure` Cookies, `SameSite` Cookies, `localStorage`, `sessionStorage`, `IndexedDB`, `Cache Storage`, HTTP Cache, Service Workers (where supported), Activity recreation, process death, and profile deletion.
- **Actual Behavior:**
  - Zero instrumented tests have been run on any Android device or emulator.
  - Even if run as-is, `MultiProfileWebViewInstrumentationTest` does NOT test `WebSessionManager`, `IsolatedWebViewHost`, `StrictWebViewConfigurator`, `WebNavigationGuard`, `WebSessionLifecycleReconciler`, `Secure` cookies, `Cache Storage`, HTTP cache, Service Workers, Activity recreation (`ActivityScenario.recreate()`), or process death.
- **Security Impact:**
  - Any runtime integration failure in Chromium WebView multi-profile binding (such as `RT-002` below) or real storage leakage across `Secure` cookies, `Cache Storage`, HTTP cache, and Service Workers remains completely undetected. Approving M4 without real hardware verification violates the release gate mandate.
- **Recommended Remediation:**
  1. Replace `LocalIsolationTestServer` with a controlled local **HTTPS** server using an ephemeral test-only CA trusted solely inside `android/platform/webview/src/androidTest/res/xml/network_security_config.xml` (never in `src/main`).
  2. Expand `MultiProfileWebViewInstrumentationTest` to drive the real `OrbitDatabase` + `WebSessionManager` + `IsolatedWebViewHost` end-to-end across `ACCOUNT_A` and `ACCOUNT_B`.
  3. Add instrumented tests for `Secure` + `HttpOnly` + `SameSite` cookies, `localStorage`, `sessionStorage`, `IndexedDB`, `Cache Storage` (`caches.open`), HTTP cache (`ETag`/`Cache-Control`), Service Worker registration isolation, Activity recreation, simulated process death (fresh `WebSessionManager` + `reconcile()`), active-browsing deletion, and backup-exclusion verification.
  4. Execute `connectedDebugAndroidTest` on at least one physical ARM64 Android device with WebView >= 119 (and verify fail-closed behavior on an unsupported provider/stub) and archive exact test logs and latencies.
- **Automated Regression Test:**
  - `MultiProfileWebViewInstrumentationTest.endToEndProductionManagerIsolatesAllStorageCategoriesOverHttpsAndSurvivesReconcileAndDeletion` executed via `./gradlew :platform:webview:connectedDebugAndroidTest :core:database:connectedDebugAndroidTest` on a physical ARM64 Android device.

---

### RT-002 — `@UiThread` Contract Violation: `ProfileStore.getInstance()` Invoked on `Dispatchers.IO` During Capability Detection

- **Finding ID:** `RT-002`
- **Severity:** **Critical**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/capability/WebSessionCapability.kt` (lines `60–62` `verifyProfileStoreAccessible()`, lines `140–173` `evaluate()`)
  - `android/app/src/main/java/com/orbitdesk/app/OrbitDeskApplication.kt` (line `29` `appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)`, lines `107–109` calling `webSessionManager.initializeAndReconcile(forceRefreshCapability = true)`)
  - `android/app/src/main/java/com/orbitdesk/app/MainActivity.kt` (lines `70–78` calling `app.webSessionManager.initializeAndReconcile(forceRefreshCapability = true)` inside `withContext(Dispatchers.IO)`)
- **Reproduction Procedure:**
  1. Launch `OrbitDeskApplication` on a physical Android 15 device with Chromium WebView >= 119 (`MULTI_PROFILE` supported).
  2. `OrbitDeskApplication.onCreate()` launches a coroutine on `Dispatchers.IO` -> `WebSessionManager.initializeAndReconcile()` -> `AndroidWebViewCapabilityDetector.detect()` -> `AndroidWebKitFeatureProbe.verifyProfileStoreAccessible()` -> calls `ProfileStore.getInstance().allProfileNames` on an IO worker thread.
  3. Alternatively, open `DiagnosticsScreen` and tap `"Revalidate WebView Capability & Reconcile"`, which executes the exact same call inside `withContext(Dispatchers.IO)`.
- **Expected Behavior:**
  - All `androidx.webkit.ProfileStore` methods are strictly annotated `@UiThread` (as documented in `docs/M4_API_COMPATIBILITY.md:31`). Verification of `ProfileStore` accessibility MUST execute on `Dispatchers.Main` (Main Looper).
- **Actual Behavior:**
  - `ProfileStore.getInstance().allProfileNames` is invoked synchronously on `Dispatchers.IO` (background thread). On Chromium WebView, calling `ProfileStore` off the UI thread triggers a Chromium main-thread assertion / `RuntimeException`, which `evaluate()` catches at line `163` (`catch (t: Throwable)`) and maps to `WebCapabilityStatus.INITIALIZATION_FAILED` — or initializes WebView glue on the wrong thread.
- **Security Impact:**
  - **Runtime Denial-of-Service & Unverified Capability Detection:** Supported devices falsely report `INITIALIZATION_FAILED` and lock out isolated sessions, or suffer Chromium thread-safety corruption during WebView startup. Worse, this defect was masked by JVM mocks because `FakeFeatureProbe` has no Main-thread assertion.
- **Recommended Remediation:**
  1. Make `WebViewCapabilityDetector.detect` and `WebKitFeatureProbe.verifyProfileStoreAccessible()` `suspend` functions (or explicitly dispatch `ProfileStore` access to `Dispatchers.Main.immediate` / `Handler(Looper.getMainLooper())` with a strict timeout) so `ProfileStore.getInstance()` is ALWAYS invoked on Android's Main thread.
  2. Guard `AndroidWebKitFeatureProbe.verifyProfileStoreAccessible()` with `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` before touching `ProfileStore.getInstance()`.
- **Automated Regression Test:**
  - Instrumented test `CapabilityDetectorInstrumentationTest.detectCalledFromDispatchersIoSucceedsOnMainThreadWithoutThreadViolation` calling `detector.detect(forceRefresh = true)` from `withContext(Dispatchers.IO)` and asserting `status == WebCapabilityStatus.SUPPORTED` on a WebView >= 119 device.

---

### RT-003 — Unsynchronized Renderer Crash Callback Leaves Room `ACTIVE`, Drops Audit Event, and Leaves `onRendererTerminated` Dead Code

- **Finding ID:** `RT-003`
- **Severity:** **High**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/WebSessionManager.kt` (line `41` non-`@Volatile` `activeSession`, line `62` lock-free `activeSessionOrNull()`, lines `189–191` `onRendererCrash` callback calling `handleRendererCrashAsync`, lines `309–331` `onRendererTerminated` vs `handleRendererCrashAsync`)
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/IsolatedWebViewHost.kt` (lines `142–160` `onRenderProcessGone`)
- **Reproduction Procedure:**
  1. Activate `ACCOUNT_A` via `WebSessionManager.switchToAccount(...)`.
  2. Trigger a WebView renderer crash or OOM termination (`onRenderProcessGone` fires on the Main thread; testable via `chrome://crash` in controlled instrumentation or mock host firing `onRendererCrash`).
  3. Inspect `session_profiles` in Room, `audit_events` in Room, and `webSessionManager.diagnostics.value`.
- **Expected Behavior:**
  - `onRenderProcessGone` MUST transition through the serialized `operationMutex` path (`onRendererTerminated`), set `session_profiles.profile_state = ERROR` with `ERR_RENDERER_CRASHED` / `ERR_RENDERER_KILLED_OOM`, emit `SESSION_SWITCH_FAILED`, and update `_diagnostics` `StateFlow` immediately.
- **Actual Behavior:**
  - `WebSessionManager.kt:189–191` routes `onRendererCrash` to `handleRendererCrashAsync` (lines `326–331`), which mutates `activeSession` and `lastErrorCode` **without acquiring `operationMutex`**, never calls `onRendererTerminated`, never updates Room (leaving `session_profiles.profile_state == "ACTIVE"`), never writes an audit event, and never emits an updated `_diagnostics` snapshot.
  - Because `activeSession` is not `@Volatile` and mutated outside `operationMutex`, concurrent `switchToAccount` / `activeSessionOrNull()` calls observe torn/stale state (data race).
  - The unit test `rendererTerminationTransitionsActiveProfileToSafeErrorState` (`WebSessionIsolationSecurityTest.kt:398–410`) manually invoked `manager.onRendererTerminated(...)` directly, completely hiding the fact that `IsolatedWebViewHost` never invokes it!
- **Security Impact:**
  - Race condition during active browsing/switching after renderer crashes; persistent Room state falsely claims `ACCOUNT_A` is `ACTIVE` and healthy (`HEALTHY`), preventing recovery UI and audit trail recording.
- **Recommended Remediation:**
  1. Inject a dedicated `CoroutineScope` (e.g., `SupervisorJob() + Dispatchers.Default`) into `WebSessionManager` and launch `onRendererTerminated(accountId, crashedHandle, didCrash)` inside `onRendererCrash`, deleting `handleRendererCrashAsync`.
  2. Mark `activeSession` as `@Volatile` (or expose read-only `StateFlow<ActiveWebSession?>`) and verify session generation/instance identity inside `onRendererTerminated` so a delayed crash callback from an old WebView cannot clear a newly switched account's `activeSession`.
- **Automated Regression Test:**
  - JVM test `rendererCrashCallbackFromHostTransitionsRoomToErrorEmitsAuditAndUpdatesDiagnostics` where `RecordingSessionHostPort` invokes the captured `onRendererCrash` lambda (instead of calling `onRendererTerminated` directly) and asserts Room `ERROR`, audit event `SESSION_SWITCH_FAILED`, and `diagnostics.value.lastErrorCode == "ERR_RENDERER_CRASHED"`.

---

### RT-004 — Sensitive Session Storage Survives Account Removal (`ON DELETE CASCADE` Orphaning & Missing Pre-Deletion Storage Wipe)

- **Finding ID:** `RT-004`
- **Severity:** **High**
- **Exact Affected File & Code Location:**
  - `android/core/database/src/main/java/com/orbitdesk/core/database/entity/OrbitEntities.kt` (lines `80–86` `ForeignKey.CASCADE` from `accounts` -> `session_profiles`)
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/profile/WebProfileManager.kt` (lines `83–94` `AndroidProfileStoreGateway.deleteProfile`, lines `258–281` `deleteProfileForAccount`)
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/lifecycle/WebSessionLifecycleReconciler.kt` (lines `49–58` orphan detection without cleanup/purge)
- **Reproduction Procedure:**
  1. **Path A (Direct Account Removal):** Create `ACCOUNT_A` in `accounts`, create and populate its WebView profile with cookies/LocalStorage/IndexedDB, then delete `ACCOUNT_A` via `AccountDao.deleteById("ACCOUNT_A")`. Room's `ON DELETE CASCADE` immediately deletes the `session_profiles` row, leaving `odp_<hex>` inside Chromium `ProfileStore` on disk forever. Subsequent `reconcile()` runs only log a warning and never delete the orphan's cookies or directory.
  2. **Path B (Busy Delete):** Call `webSessionManager.removeAccountProfile("ACCOUNT_A")` when `ProfileStore.deleteProfile(handle)` returns `false` (e.g., Chromium IPC still holding a file handle immediately after `WebView.destroy()`). `deleteProfileForAccount` exits with `ERR_PROFILE_DELETE_BUSY` without ever clearing profile-scoped cookies or `WebStorage`.
- **Expected Behavior:**
  - Account removal MUST destroy any active WebView, wipe all profile-scoped cookies (`profile.cookieManager.removeAllCookies` + `flush()`), `profile.webStorage.deleteAllData()`, `WebStorageCompat.deleteBrowsingData` (when `DELETE_BROWSING_DATA` supported), and `profile.geolocationPermissions.clearAll()` **before** calling `ProfileStore.deleteProfile(handle)`.
  - Quarantined orphaned profiles matching `odp_<32-hex>` (never `"Default"`) MUST be scrubbed and purged via an explicit safe cleanup workflow (e.g., during cold-start reconciliation when zero WebViews are attached), and `AccountRepository` deletion MUST orchestrate `removeAccountProfile` before removing the `accounts` row (or change FK to `RESTRICT` to prevent uncoordinated cascade orphaning).
- **Actual Behavior:**
  - `AndroidProfileStoreGateway.deleteProfile()` calls `store.deleteProfile(handle)` directly with zero prior cookie/storage clearing.
  - Orphaned Chromium profile directories containing prior account cookies, tokens, LocalStorage, and IndexedDB persist indefinitely on disk with no purge mechanism.
- **Security Impact:**
  - **Sensitive State Surviving Account Removal (Audit Target #9 & #16):** Logged-out or deleted accounts leave live authentication cookies, session tokens, LocalStorage, and IndexedDB persisted on app-private storage indefinitely.
- **Recommended Remediation:**
  1. Add `clearProfileData(handle)` to `WebProfileStoreGateway`: open `ProfileStore.getInstance().getProfile(handle)`, clear `cookieManager.removeAllCookies` + `flush()`, `webStorage.deleteAllData()`, `WebStorageCompat.deleteBrowsingData` (if supported), `httpCache.clear()` (if `HTTP_CACHE_MANAGER` supported), and `geolocationPermissions.clearAll()` BEFORE calling `deleteProfile(handle)`.
  2. In `WebSessionLifecycleReconciler.reconcile()` during cold startup (when no WebView is active), scrub and purge any `odp_<32-hex>` orphan handles not present in Room (logging `PROFILE_DELETED` + orphan cleanup count) rather than retaining dead credentials on disk forever.
  3. Enforce `ForeignKey.RESTRICT` (or a dedicated transactional `AccountDeletionCoordinator`) so an account row cannot be cascade-deleted while its `session_profiles` / `ProfileStore` container is still alive.
- **Automated Regression Test:**
  - JVM + instrumented tests:
    - `busyDeleteStillWipesProfileCookiesAndStorageBeforeReturningRetryableError`
    - `coldStartReconcilerWipesAndPurgesOrphanedOdpProfilesWithoutTouchingActiveAccountsOrDefaultProfile`

---

### RT-005 — State Machine Bypass: `validateOwnership()` Allows Switching Into `INITIALIZING`/`ERROR` Profiles & Silent Container Recreation Preserves `isolationVerified = true`

- **Finding ID:** `RT-005`
- **Severity:** **High**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/profile/WebProfileManager.kt` (lines `129–147` `getOrCreateForAccount` missing-store recreation, lines `200–228` `validateOwnership`)
- **Reproduction Procedure:**
  1. Simulate process death during initialization (or missing Chromium profile store directory). Run `WebSessionLifecycleReconciler.reconcile()`. The reconciler correctly transitions `ACCOUNT_A` to `profileState = ERROR` (`ERR_INTERRUPTED_INITIALIZATION` or `ERR_PROFILE_MISSING_FROM_STORE`).
  2. Call `webSessionManager.switchToAccount("ACCOUNT_A", "https://muse.ai/", policy)`.
  3. `validateOwnership()` checks only `DELETING` and `DELETED` (lines `221–225`), so it returns `OwnershipValidationResult.Valid(...)` for an `ERROR` or `INITIALIZING` profile and proceeds to attach and load it!
  4. Separately, call `ensureProfileForAccount("ACCOUNT_A", ...)` after `ACCOUNT_A`'s `ProfileStore` directory was wiped: `getOrCreateForAccount()` silently recreates an empty profile container (line `132`) and returns `existing.toDomain()` (line `146`) STILL carrying `isolationVerified = true`, old `lastVerifiedAtMs`, and unchanged `profileState = ERROR`!
- **Expected Behavior:**
  - `validateOwnership()` MUST allow switching ONLY when `profileState` is in `{READY, SUSPENDED, ACTIVE}` (explicitly rejecting `INITIALIZING`, `ERROR`, `REAUTH_REQUIRED`, `DELETING`, `DELETED`, `UNAVAILABLE`) AND verifying `storeGateway.profileExists(byAccount.profileHandle)` is `true`.
  - When a previously existing `ProfileStore` container is missing, recovery MUST be explicit: reset `isolationVerified = false`, `lastVerifiedAtMs = null`, transition to `REAUTH_REQUIRED` (or `READY` after explicit recovery), and log an audit event rather than silently returning stale `isolationVerified = true` metadata.
- **Actual Behavior:**
  - Corrupted, uninitialized, or missing-store profiles can be switched into directly without recovery, and recreated empty profiles retain false `isolationVerified = true` badges.
- **Security Impact:**
  - Compromises fail-closed recovery guarantees (Section 10 of M4 spec): interrupted or corrupted profile states silently re-enter active browsing instead of remaining quarantined in a safe recovery state.
- **Recommended Remediation:**
  1. Restrict `validateOwnership()` to an explicit allowlist of attachable states (`READY`, `SUSPENDED`, `ACTIVE`) and require `storeGateway.profileExists(byAccount.profileHandle)` to return `true`; deny `INITIALIZING`, `ERROR`, `REAUTH_REQUIRED`, `DELETING`, `DELETED`, and missing-store rows with distinct error codes (`ERR_PROFILE_RECOVERY_REQUIRED`, `ERR_PROFILE_MISSING_FROM_STORE`).
  2. Add an explicit `recoverProfileForAccount(accountId)` operation that resets `isolationVerified = false`, `lastVerifiedAtMs = null`, recreates or replaces the opaque profile handle cleanly, transitions to `REAUTH_REQUIRED` / `READY`, and emits an audit event.
- **Automated Regression Test:**
  - `switchToAccountDeniesProfilesInInitializingErrorOrMissingStoreStateUntilExplicitRecovery`
  - `missingStoreRecreationResetsIsolationVerifiedFlagAndRequiresReauth`

---

### RT-006 — Runtime `reconcile()` Corrupts Live Active Session State & Ignores WebView Provider Upgrades

- **Finding ID:** `RT-006`
- **Severity:** **High**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/lifecycle/WebSessionLifecycleReconciler.kt` (lines `67–72` `providerChanged` check, lines `118–137` unconditional `ACTIVE -> SUSPENDED` transition)
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/WebSessionManager.kt` (lines `47–57` `initializeAndReconcile`)
  - `android/app/src/main/java/com/orbitdesk/app/MainActivity.kt` (lines `70–78` Diagnostics "Revalidate WebView Capability & Reconcile" button)
- **Reproduction Procedure:**
  1. **Live State Corruption:** Activate `ACCOUNT_A` (`activeSession` is live in memory, `IsolatedWebViewHost` is attached, Room `profile_state = ACTIVE`). Tap `"Revalidate WebView Capability & Reconcile"` in `DiagnosticsScreen` (which invokes `initializeAndReconcile(forceRefreshCapability = true)`). `reconcile()` unconditionally sets `ACCOUNT_A`'s Room `profile_state = SUSPENDED` while `activeSession` and `IsolatedWebViewHost` remain live!
  2. **Provider Upgrade Blindness:** Seed a Room `session_profiles` row with `webviewProviderVersion = "130.0.0.0"` and `isolationVerified = true`. Upgrade WebView provider to `"132.0.6834.163"` and call `initializeAndReconcile()`. `report.providerChanged` is `true`, **but** Room still stores `webviewProviderVersion = "130.0.0.0"` and `isolationVerified = true`, and zero audit events are emitted.
- **Expected Behavior:**
  - `reconcile()` MUST accept the currently live `activeProfileHandle: String?` (if any) and NEVER downgrade a currently attached live session to `SUSPENDED`.
  - When a WebView provider version change is detected, `reconcile()` MUST update `webview_provider_version`, reset `isolation_verified = false` (requiring re-verification on the new Chromium build), and emit a redacted audit event.
- **Actual Behavior:**
  - Runtime revalidation desynchronizes Room metadata from live WebView state, and WebView provider upgrades leave stale verification claims permanently intact.
- **Security Impact:**
  - Metadata/runtime split-brain during active browsing; post-upgrade Chromium regressions are masked by stale `isolation_verified = true` records from an older WebView binary.
- **Recommended Remediation:**
  1. Pass `liveActiveProfileHandle = activeSession?.profileHandle` into `reconciler.reconcile(capability, liveActiveProfileHandle)` and preserve `ACTIVE` only for the matching live handle while suspending stale `ACTIVE` rows from dead processes.
  2. On `providerChanged`, update `webview_provider_version = capability.providerVersionName`, reset `isolation_verified = false`, and record an audit event.
- **Automated Regression Test:**
  - `runtimeReconcilePreservesLiveActiveSessionWhileSuspendingStaleRows`
  - `webViewProviderUpgradeUpdatesStoredVersionAndInvalidatesStaleIsolationVerification`

---

### RT-007 — Missing Subresource (`shouldInterceptRequest`) SSRF Guard, Missing `WebChromeClient` Hardening & URL UserInfo Gap

- **Finding ID:** `RT-007`
- **Severity:** **High**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/IsolatedWebViewHost.kt` (lines `129–161` `WebViewClient` without `shouldInterceptRequest`; zero `WebChromeClient` installed)
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/security/WebSessionSecurity.kt` (lines `46–85` `WebNavigationGuard.evaluate`)
  - `android/app/src/main/res/xml/network_security_config.xml` (lines `5–8` globally permitting cleartext HTTP to `127.0.0.1` and `localhost`)
- **Reproduction Procedure:**
  1. Load an allowed HTTPS page inside `IsolatedWebViewHost`.
  2. From JavaScript on that page, execute `fetch("http://127.0.0.1:8080/internal-endpoint")` or embed `<iframe src="http://127.0.0.1:1080/">` or `<img src="file:///...">`. Because `shouldInterceptRequest` is NOT overridden and `network_security_config.xml` permits cleartext `127.0.0.1`/`localhost` in release builds, subresource requests bypass `shouldOverrideUrlLoading` entirely.
  3. Trigger `navigator.geolocation.getCurrentPosition(...)`, `navigator.mediaDevices.getUserMedia(...)`, or `window.open(...)` / `alert(...)`: no hardened `WebChromeClient` is attached to explicitly deny permissions or suppress untrusted prompts.
  4. Pass `"https://user:secret@muse.ai/chat"` to `WebNavigationGuard.evaluate(...)`: `java.net.URI` parses `host = "muse.ai"` and allows it despite `parsed.rawUserInfo != null`.
- **Expected Behavior:**
  - `WebNavigationGuard` MUST reject any URL containing `userInfo` (`@`), backslashes (`\`), control characters, or non-standard ports outside explicit allowlist policy.
  - `IsolatedWebViewHost` MUST override `shouldInterceptRequest` to fail-closed block subresource requests targeting loopback (`127.0.0.1`, `localhost`, `::1`, `0.0.0.0`), link-local/RFC1918 private IPs, and forbidden schemes (`file://`, `content://`, `intent://`) unless explicitly in loopback test mode.
  - `IsolatedWebViewHost` MUST attach a hardened `WebChromeClient` that explicitly denies `onGeolocationPermissionsShowPrompt` (unless `policy.allowGeolocation`), denies `onPermissionRequest` (camera/mic/DRM), blocks `onCreateWindow`, and safely handles JS dialogs.
- **Actual Behavior:**
  - Subresource requests to `http://127.0.0.1:<port>` are unguarded inside WebView despite global loopback cleartext permission in `network_security_config.xml`; URL userinfo is permitted; `WebChromeClient` is absent.
- **Security Impact:**
  - **WebView-to-Localhost SSRF:** Compromised or malicious third-party scripts rendered in a WebView session can probe or interact with OrbitDesk's future local Rust proxy/bridge sockets on `127.0.0.1`. Uncontrolled permission prompts weaken least-privilege isolation.
- **Recommended Remediation:**
  1. Harden `WebNavigationGuard.evaluate`: reject `rawUserInfo != null`, `\`, whitespace/control chars, and non-HTTPS schemes cleanly.
  2. Override `WebViewClient.shouldInterceptRequest` in `IsolatedWebViewHost` to return an empty `403 Forbidden` `WebResourceResponse` for any subresource targeting loopback/private IPs (`127.0.0.0/8`, `localhost`, `::1`, `10.0.0.0/8`, `169.254.0.0/16`, `192.168.0.0/16`) or forbidden schemes when not in explicit loopback test mode.
  3. Attach a dedicated `HardenedWebChromeClient` denying geolocation, WebRTC/camera/mic `PermissionRequest`, and `onCreateWindow` by default.
- **Automated Regression Test:**
  - `navigationGuardRejectsUserInfoBackslashesAndLoopbackSubresourcesInProductionPolicy`
  - Instrumented test verifying `fetch("http://127.0.0.1:<port>/probe")` from a non-loopback origin is blocked with `403` by `shouldInterceptRequest`.

---

### RT-008 — `WebView.setWebContentsDebuggingEnabled` Controlled by Caller Flag Without Release-Build Enforcement

- **Finding ID:** `RT-008`
- **Severity:** **High**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/security/WebSessionSecurity.kt` (line `19` `val allowDebugging: Boolean = false`, line `105` `WebView.setWebContentsDebuggingEnabled(policy.allowDebugging)`)
- **Reproduction Procedure:**
  1. In a release APK (`FLAG_DEBUGGABLE == 0`), construct `WebSessionPolicy(allowedHttpsHosts = setOf("muse.ai"), allowDebugging = true)` and pass it to `StrictWebViewConfigurator.apply(webView, policy)`.
  2. `StrictWebViewConfigurator.apply` calls `WebView.setWebContentsDebuggingEnabled(true)` unconditionally, enabling Chrome DevTools remote inspection across **all** WebViews in the process (because `setWebContentsDebuggingEnabled` is process-global).
- **Expected Behavior:**
  - Release builds (`(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0`) MUST unconditionally force `WebView.setWebContentsDebuggingEnabled(false)` regardless of caller `policy.allowDebugging`.
- **Actual Behavior:**
  - Release enforcement relies purely on caller discipline (`WebSessionPolicy.strictProduction`). A single caller constructing `WebSessionPolicy(..., allowDebugging = true)` exposes every isolated WebView profile's DOM, cookies, LocalStorage, and IndexedDB over ADB DevTools in release builds.
- **Security Impact:**
  - Accidental enablement of WebView remote debugging in production builds (Audit Target #15), breaking profile confidentiality across all accounts.
- **Recommended Remediation:**
  - Compute `val isAppDebuggable = (webView.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0` inside `StrictWebViewConfigurator.apply` and strictly enforce `WebView.setWebContentsDebuggingEnabled(isAppDebuggable && policy.allowDebugging)`.
- **Automated Regression Test:**
  - `strictConfiguratorForcesWebContentsDebuggingFalseWhenAppIsNotDebuggableEvenIfPolicyRequestsTrue`

---

### RT-009 — Missing Activity Lifecycle Suspension Hook & Strong `boundContainer` Reference Causing Activity Leak

- **Finding ID:** `RT-009`
- **Severity:** **High**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/IsolatedWebViewHost.kt` (line `33` `private var boundContainer: ViewGroup? = null`, lines `39–50` `bindContainer()`, lines `165–174` attaching `webView` to `boundContainer`)
  - `android/app/src/main/java/com/orbitdesk/app/MainActivity.kt` (lines `26–112` — zero `DefaultLifecycleObserver` / `onStop` / `onDestroy` hooks calling `webSessionManager.suspendActiveSession()` or `bindContainer(null)`)
- **Reproduction Procedure:**
  1. Bind an Activity-hosted `FrameLayout` via `IsolatedWebViewHost.bindContainer(container)` and start a WebView session.
  2. Rotate the device (Activity recreation) or background/finish `MainActivity`.
  3. Because `IsolatedWebViewHost` lives inside Application-scoped `OrbitDeskApplication.webSessionManager` and `MainActivity` never unbinds the container or suspends the session, `boundContainer` retains a strong reference to the destroyed `Activity`'s `ViewGroup` (and the WebView remains attached to a dead window).
- **Expected Behavior:**
  - `boundContainer` MUST be held via `WeakReference<ViewGroup>` (and cleared on detach).
  - `MainActivity` MUST register a `LifecycleEventObserver` (`ON_STOP` -> suspend/pause active session; `ON_DESTROY` -> `unbindContainer()` + detach WebView cleanly when finishing or recreating).
- **Actual Behavior:**
  - `IsolatedWebViewHost` stores a strong `ViewGroup?` reference in a process-lifetime singleton, and `MainActivity` never coordinates Activity lifecycle transitions with `WebSessionManager`.
- **Security Impact:**
  - Activity memory leak on every configuration change, plus active WebView sessions remain un-suspended when the app moves to background or locks behind the PIN/biometric vault.
- **Recommended Remediation:**
  1. Change `boundContainer` in `IsolatedWebViewHost` to `WeakReference<ViewGroup>?` and add explicit `unbindContainer(container: ViewGroup)` that removes the WebView from the parent without leaking the Activity.
  2. Wire a `DefaultLifecycleObserver` in `MainActivity.onCreate()` to call `webSessionManager.suspendActiveSession()` on `onStop` (or pause/detach appropriately) and unbind the container in `onDestroy`.
- **Automated Regression Test:**
  - Instrumented `ActivityScenario.recreate()` test confirming active WebView is cleanly detached/suspended on recreate and zero stale `Activity` container reference remains retained.

---

### RT-010 — Unsynchronized `onSslRejected` & `onPageLoaded` Callbacks Drop Audit Events and Corrupt Latency Telemetry

- **Finding ID:** `RT-010`
- **Severity:** **Medium**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/WebSessionManager.kt` (lines `192–197`)
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/IsolatedWebViewHost.kt` (line `127` `loadStartedAt`, lines `136–140` `onPageFinished`)
- **Reproduction Procedure:**
  1. Trigger an SSL error on an active WebView: `SslFailClosedHandler` cancels the request and invokes `onSslRejected(sslErrorCode)`.
  2. Inspect `audit_events` and `webSessionManager.diagnostics.value`: no audit event is written and `_diagnostics` is not refreshed until some unrelated later operation runs.
  3. Navigate to a second page inside the same active WebView 10 seconds later: `onPageFinished` computes `System.currentTimeMillis() - loadStartedAt` using the initial attach timestamp from line `127`, reporting `>10000ms` instead of actual page load time.
- **Expected Behavior:**
  - `onSslRejected` MUST synchronize under `operationMutex`, record a redacted security audit event (`SESSION_SWITCH_FAILED` / SSL rejection), and publish updated `_diagnostics`.
  - `loadStartedAt` MUST reset on `onPageStarted`, and `onPageLoaded` MUST update `perfMetrics` and `_diagnostics` safely under `operationMutex`.
- **Actual Behavior:**
  - Both callbacks mutate `WebSessionManager` fields from the Main thread without `operationMutex`, skip `_diagnostics` updates, and omit SSL rejection audit records.
- **Security Impact:**
  - Silenced TLS MITM/certificate rejection audit logs (reduced incident visibility) and data races on manager state.
- **Recommended Remediation:**
  - Route `onSslRejected` and `onPageLoaded` through `WebSessionManager`'s coroutine scope under `operationMutex`, emitting an audit event on TLS rejection and resetting `loadStartedAt` inside `WebViewClient.onPageStarted`.
- **Automated Regression Test:**
  - `sslRejectionCallbackPersistsRedactedAuditEventAndUpdatesDiagnosticsStateFlow`

---

### RT-011 — Incomplete Secret Redaction (`#fragment` Tokens, Rust-Unavailable Fallback) & Raw `profileHandle` Exposure in Error Strings

- **Finding ID:** `RT-011`
- **Severity:** **Medium**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/diagnostics/WebSessionDiagnostics.kt` (lines `116–130` `scrub()`)
  - `rust/crates/orbit-diagnostics/src/lib.rs` (lines `51–118`)
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/IsolatedWebViewHost.kt` (line `119`)
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/WebSessionManager.kt` (lines `200–206`)
- **Reproduction Procedure:**
  1. Pass `"Redirect failed https://muse.ai/callback#access_token=eyJhbGciOi...&id_token=secret"` into `WebSessionAuditLogger.record(...)`. Neither Rust `redact_secrets` nor Kotlin `scrub()` strips URL `#fragment` payloads -> full OAuth access token is persisted into Room `audit_events` and shown in diagnostics!
  2. When `rustBridge` is unavailable (`null` or returns `[BRIDGE_UNAVAILABLE_REDACTED]`), pass `"x-api-key: sk-proj-1234567890abcdef123456 socks5://user:pass@127.0.0.1:1080"` -> Kotlin fallback `scrub()` leaves `x-api-key`, `sk-proj-...`, and `user:pass@` **completely unredacted**.
  3. Trigger `ERR_PROFILE_BIND_MISMATCH` at `IsolatedWebViewHost.kt:119`: the exception message embeds raw full `profileHandle` and `attachedProfile.name`, which `WebSessionManager.kt:200–206` stores directly in `last_error_code` and `audit_events`.
- **Expected Behavior:**
  - URL `?query` AND `#fragment` payloads, `x-api-key`, `proxy-authorization`, `sk-*`/`AIza*`/`xai-*`/`pplx-*` tokens, `user:pass@` URL credentials, and inline `token=`/`session=`/`sid=`/`password=` pairs MUST be scrubbed in BOTH Rust and Kotlin defense-in-depth layers.
  - Exception messages and `last_error_code` MUST contain only static error codes (e.g., `ERR_PROFILE_BIND_MISMATCH`), never raw profile handles or URLs.
- **Actual Behavior:**
  - OAuth `#access_token` fragments, fallback API keys/proxy passwords, and raw profile handles can leak into `audit_events` and `last_error_code`.
- **Security Impact:**
  - Token/credential leakage into persistent local audit logs and UI diagnostics (Audit Target #10).
- **Recommended Remediation:**
  1. Strip `#[^\s]+` fragments in both `rust/crates/orbit-diagnostics/src/lib.rs` and `WebSessionDiagnostics.kt:scrub()`.
  2. Mirror all Rust redaction patterns (`user:pass@`, `x-api-key`, `proxy-authorization`, `sk-*`/`AIza*`/`xai-*`/`pplx-*`, inline `token=`/`cookie=`/`sid=`/`password=`) in Kotlin `scrub()` so fallback mode never downgrades redaction.
  3. Replace dynamic handle interpolation in `IsolatedWebViewHost.kt:119` with static code `"ERR_PROFILE_BIND_MISMATCH"` and sanitize `lastErrorCode` to an allowlisted `^[A-Z0-9_]{3,64}$` code pattern.
- **Automated Regression Test:**
  - `auditLoggerRedactsUrlFragmentsApiKeysProxyCredsAndHandlesEvenWhenRustBridgeUnavailable`

---

### RT-012 — Startup Reconciliation Race & 19 Unguarded `MULTI_PROFILE` Call-Site Lint Warnings

- **Finding ID:** `RT-012`
- **Severity:** **Medium**
- **Exact Affected File & Code Location:**
  - `android/app/src/main/java/com/orbitdesk/app/OrbitDeskApplication.kt` (lines `107–109` fire-and-forget `appScope.launch { webSessionManager.initializeAndReconcile(...) }`)
  - `android/platform/webview/build/reports/lint-results-debug.xml` (19 `RequiresFeature` warnings across `IsolatedWebViewHost.kt:114–125, 181`, `WebProfileManager.kt:63–90`, and `WebSessionCapability.kt:61`)
- **Reproduction Procedure:**
  1. Cold-launch `OrbitDeskApplication` and immediately invoke `webSessionManager.switchToAccount(...)` from UI/deep-link before the background `appScope.launch` coroutine acquires `operationMutex`: `switchToAccount` runs **before** startup reconciliation cleans up `INITIALIZING`/`DELETING`/orphan states.
  2. Call `IsolatedWebViewHost.attachProfileAndLoad(...)` or `AndroidProfileStoreGateway.getOrCreateProfile(...)` directly on a device without `MULTI_PROFILE`: no local `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` check guards those entry points (confirmed by 19 Android Lint `RequiresFeature` warnings).
- **Expected Behavior:**
  - `WebSessionManager` MUST gate mutating operations (`ensureProfileForAccount`, `switchToAccount`, `removeAccountProfile`) behind an automatic one-time cold-start reconciliation barrier so no operation can ever outrun reconciliation.
  - Every `ProfileStore` and `WebViewCompat.setProfile`/`getProfile` boundary MUST locally assert `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` (fail-closed defense-in-depth, zero `RequiresFeature` warnings).
- **Actual Behavior:**
  - Cold-start reconciliation races against early callers, and lower-level gateways rely solely on upstream callers having checked capability.
- **Security Impact:**
  - Startup race window before crash/deletion reconciliation completes; fragile single-layer capability enforcement.
- **Recommended Remediation:**
  1. Track `private var startupReconciled = false` inside `WebSessionManager` (under `operationMutex`) and auto-run startup reconciliation before the first `ensureProfileForAccount`/`switchToAccount`/`removeAccountProfile` call if not yet reconciled.
  2. Add explicit `if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))` fail-closed guards at the start of `IsolatedWebViewHost.attachProfileAndLoad`, `AndroidProfileStoreGateway` methods, and `AndroidWebKitFeatureProbe.verifyProfileStoreAccessible`.
- **Automated Regression Test:**
  - `firstSwitchOrEnsureAutoReconcilesBeforeAttachingEvenIfStartupJobHasNotRun`
  - `./gradlew :platform:webview:lintDebug` asserting `0` `RequiresFeature` warnings.

---

### RT-013 — `lastIsolationVerifiedAtMs` Lost Across Process Death & Missing Account Existence Check

- **Finding ID:** `RT-013`
- **Severity:** **Low**
- **Exact Affected File & Code Location:**
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/session/WebSessionManager.kt` (line `43` in-memory-only `lastIsolationVerifiedAtMs`, lines `333–358` `refreshSnapshotLocked`)
  - `android/platform/webview/src/main/java/com/orbitdesk/platform/webview/profile/WebProfileManager.kt` (lines `150–175` `upsert(initRecord)` without verifying `accountId` exists in `accounts`)
- **Reproduction Procedure:**
  1. Call `recordIsolationVerificationResult(listOf("ACCOUNT_A"), passed = true, ...)` -> Room persists `last_verified_at_ms`.
  2. Kill and restart the app process -> `refreshSnapshotLocked` reads `sessionProfileDao.findAll()` but never hydrates `lastIsolationVerifiedAtMs` from `profiles.mapNotNull { it.lastVerifiedAtMs }.maxOrNull()`, so `DiagnosticsScreen` always displays `Last Verified: not yet`.
  3. Call `ensureProfileForAccount("non-existent-account-id", ...)` against real Room (`PRAGMA foreign_keys = ON`): throws raw `SQLiteConstraintException` instead of a controlled domain error (`ERR_ACCOUNT_NOT_FOUND`).
- **Expected Behavior:**
  - `refreshSnapshotLocked` derives `lastIsolationVerifiedAtMs` from persisted Room rows if in-memory value is null.
  - `WebProfileManager` verifies `accountDao.findById(accountId) != null` before generating handles or writing Room rows.
- **Actual Behavior:**
  - Verification timestamp disappears from diagnostics after every app restart; invalid account IDs surface raw SQLite FK exceptions.
- **Security Impact:**
  - Misleading operational diagnostics after process restart and unclean error handling for invalid account IDs.
- **Recommended Remediation:**
  1. Hydrate `lastIsolationVerifiedAtMs = lastIsolationVerifiedAtMs ?: profiles.mapNotNull { it.lastVerifiedAtMs }.maxOrNull()` inside `refreshSnapshotLocked`.
  2. Inject `AccountDao` (or an `AccountExistenceVerifier`) into `WebProfileManager` to validate `accountId` before profile creation.
- **Automated Regression Test:**
  - `diagnosticsHydratesLastIsolationVerifiedTimestampFromRoomAfterProcessRestart`
  - `ensureProfileForUnknownAccountFailsCleanlyWithAccountNotFoundError`

---

## 4. Independent Challenge of Developer Claims (`M4_RELEASE_GATE.md` & `M4_TEST_RESULTS.md`)

| Developer Claim | Independent Audit Verification |
| :--- | :--- |
| *"Runtime capability detection accurate & fail-closed — PASS (JVM)"* | **DISPROVED FOR REAL ANDROID HARDWARE (`RT-002`):** `ProfileStore.getInstance().allProfileNames` is invoked on `Dispatchers.IO`, violating `@UiThread` and risking `INITIALIZATION_FAILED` on supported Android devices. |
| *"Strict 10-step serialized account switching — PASS (JVM)"* | **PARTIALLY DISPROVED (`RT-003`, `RT-006`, `RT-010`):** Async callbacks (`onRendererCrash`, `onSslRejected`, `onPageLoaded`) bypass `operationMutex`, `onRendererTerminated` is dead code in production, and runtime `reconcile()` corrupts active sessions. |
| *"Redacted diagnostics (all 11 events, zero cookies/tokens/query strings) — PASS"* | **DISPROVED (`RT-011`):** `#fragment` OAuth tokens pass through unredacted, Rust-unavailable fallback misses API keys & proxy credentials, and `ERR_PROFILE_BIND_MISMATCH` exposes raw handles. |
| *"Zero legacy cookie fallback & zero plaintext cookie storage — PASS"* | **CONFIRMED:** Independent codebase grep verified zero `CookieManager.getInstance()`, zero global `WebStorage.deleteAllData()`, zero cookie `SharedPreferences`, and proper `allowBackup="false"` + `data_extraction_rules.xml`. |
| *"Current Verdict: `M4 PARTIALLY COMPLETE`"* | **OVERRIDDEN TO `FAIL`:** Independent red-team standards require **`FAIL`** when zero on-device instrumentation exists (`RT-001`) and 9 Critical/High code defects remain open. |

---

## 5. Final Release Decision & Promotion Gate

- **Final Audit Verdict:** **`FAIL`**
- **Mandatory Promotion Criteria to Re-Audit for `PASS`:**
  1. Remediate all **9 Critical/High findings (`RT-001`–`RT-009`)** and address **Medium/Low findings (`RT-010`–`RT-013`)** in a separate, explicitly tracked **M4 Remediation Stage** (tracked in `docs/M4_REMEDIATION_TRACKER.md`).
  2. Add all specified automated JVM & instrumented regression tests.
  3. Execute `connectedDebugAndroidTest` on a physical ARM64 Android device (Chromium WebView >= 119) over **controlled local HTTPS** driving the real `WebSessionManager` + `IsolatedWebViewHost` + `OrbitDatabase` stack, verifying zero cross-account leakage across Cookies, `HttpOnly`, `Secure`, `SameSite`, `localStorage`, `sessionStorage`, `IndexedDB`, `Cache Storage`, HTTP Cache, Service Workers (or documented OEM limitation with live evidence), Activity recreation, process death, and account deletion.
  4. Verify `0` Android Lint errors AND `0` `RequiresFeature` warnings in `:platform:webview`.
  5. Conduct an independent M4 Re-Audit verifying all remediation commits and physical device test artifacts.
