# OrbitDesk M4 — Implementation Plan

- **Milestone:** M4 Multi-Profile WebView Session Isolation POC (Hard Release Gate)
- **Prerequisite Audits:** [M4_SOURCE_AUDIT.md](M4_SOURCE_AUDIT.md), [M4_API_COMPATIBILITY.md](M4_API_COMPATIBILITY.md)

## 1. Module & Package Architecture

Create dedicated Android library module `:platform:webview` (`android/platform/webview/`) with clean separation:

```text
android/platform/webview/
├── build.gradle.kts
├── README.md
└── src/
    ├── main/java/com/orbitdesk/platform/webview/
    │   ├── capability/   # WebViewCapabilityDetector, WebSessionCapability, CapabilityStatus
    │   ├── profile/      # OpaqueProfileHandleGenerator, WebProfileStoreGateway, WebProfileManager
    │   ├── session/      # WebSessionModels, WebSessionPolicy, WebSessionManager (serialized Mutex), IsolatedWebViewHost
    │   ├── lifecycle/    # WebSessionLifecycleReconciler, RendererCrashHandler
    │   ├── security/     # WebNavigationGuard, StrictWebViewConfigurator, SslFailClosedHandler
    │   ├── diagnostics/  # WebSessionDiagnosticEvent, WebSessionAuditLogger, WebSessionDiagnosticsSnapshot
    │   └── testing/      # IsolationTestContracts, IsolationMarkerPayload, IsolationVerificationRunner
    ├── test/java/com/orbitdesk/platform/webview/
    │   └── ...           # Deterministic JVM security & state-machine tests (fake ProfileStoreGateway, randomized switching, concurrency, ownership tampering, fail-closed capability, orphan recovery)
    └── androidTest/java/com/orbitdesk/platform/webview/
        └── ...           # Real AndroidX WebView MULTI_PROFILE instrumentation tests with local HTTPS test server (ACCOUNT_A vs ACCOUNT_B: Cookies, HttpOnly, Secure, SameSite, LocalStorage, SessionStorage, IndexedDB, Cache Storage, Service Worker, Activity recreation, process-death simulation, profile deletion)
```

## 2. Database Non-Destructive Schema Evolution (Room v1 → v2)

Extend `session_profiles` via an explicit, non-destructive `MIGRATION_1_2` (NEVER `fallbackToDestructiveMigration()`):
- Add columns to `session_profiles`:
  - `profile_state TEXT NOT NULL DEFAULT 'INITIALIZING'` (tracks `INITIALIZING`, `READY`, `ACTIVE`, `SUSPENDED`, `REAUTH_REQUIRED`, `ERROR`, `DELETING`, `DELETED`)
  - `webview_provider_version TEXT` (detects WebView provider updates across restarts!)
  - `last_error_code TEXT`
- Add DAO queries to `SessionProfileDao`:
  - `findByProfileHandle(handle: String)`
  - `findAll(): List<SessionProfileEntity>`
  - `observeAll(): Flow<List<SessionProfileEntity>>`
  - `updateProfileState(accountId, state, lastErrorCode, updatedAtMs)`
- Export Room schema `2.json` and add `OrbitDatabaseMigrationTest` validating `v1 → v2` non-destructive upgrade!

## 3. Core Security Invariants

1. **Opaque Profile Handles:** Format `odp_<32-hex-chars>` (random UUIDv4 without hyphens, prefixed `odp_`). Never embeds email, username, alias, provider name, or token. Explicitly rejects `Profile.DEFAULT_PROFILE_NAME` (`"Default"`).
2. **Strict Ownership Enforcement:** Every create, retrieve, activate, suspend, switch, and delete validates `(accountId -> profileHandle)` AND reverse `(profileHandle -> accountId)` against Room `session_profiles` inside a serialized `Mutex`. Any mismatch emits `PROFILE_OWNERSHIP_VALIDATION_FAILED`, aborts the operation, and fails closed.
3. **Fail-Closed Capability Detection:**
   - Checks `WebViewCompat.getCurrentWebViewPackage(context)`, parses Chromium major version, checks `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)`, verifies `ProfileStore.getInstance()` accessibility.
   - Revalidates whenever installed WebView package/version changes.
   - Maps truthfully to: `SUPPORTED`, `UNSUPPORTED`, `PROVIDER_OUTDATED`, `API_MISSING`, `INITIALIZATION_FAILED`, `UNKNOWN`.
   - If not `SUPPORTED`: Web Sessions stay strictly disabled; zero shared-profile or plaintext cookie fallback.
4. **10-Step Serialized Account Switching:**
   1. Validate destination account & capability (`SUPPORTED`).
   2. Validate profile ownership in Room + `ProfileStore`.
   3. Suspend current active WebView session (`onPause`, stop loading).
   4. Detach & `destroy()` previous WebView (clearing history & releasing Activity/Context refs).
   5. Clear active profile-bound references.
   6. Resolve destination `Profile` from `ProfileStore` (never creating silently if ownership conflict).
   7. Create clean `WebView` with hardened `StrictWebViewConfigurator` (`allowFileAccess=false`, `allowContentAccess=false`, `allowFileAccessFromFileURLs=false`, `saveFormData=false`, `setWebContentsDebuggingEnabled(false)` in release, strict `SslErrorHandler.cancel()`, HTTPS-only `WebNavigationGuard`) and call `WebViewCompat.setProfile(webView, handle)`.
   8. Assert `WebViewCompat.getProfile(webView).name == handle` (abort & destroy if mismatch!).
   9. Load destination URL ONLY AFTER profile verification passes.
   10. Persist `ACTIVE` state & emit redacted `SESSION_SWITCH_COMPLETED`.
5. **Orphan & Crash Reconciliation:**
   - On startup (and after WebView provider update or force-stop): compares Room `session_profiles` against `ProfileStore.getAllProfileNames()`.
   - Any `DELETING` profile is retried for deletion; any `INITIALIZING` interrupted profile is moved to `ERROR` (safe recovery); any `ProfileStore` handle missing from Room (orphan) is flagged and NEVER reassigned to any account!
6. **Redacted Observability & Diagnostics UI:**
   - All 11 required events logged through `RustBridgeClient.redactDiagnosticText(...)` into Room `audit_events` (redacting account/profile IDs to short opaque prefixes like `acc_…a1b2` / `odp_…9f0e`, zero cookies/tokens/URLs with query params).
   - Expose live M4 WebView Session Isolation section inside `DiagnosticsScreen` + dedicated Session Isolation POC verification panel showing multi-profile support status, WebView provider version, redacted active account/profile, session health, last successful isolation verification, and last error code.

## 4. Verification & Release Gate Plan

1. **JVM Unit & Security Contract Tests (`:platform:webview:testDebugUnitTest`):**
   - Capability detection matrix (`SUPPORTED`, `UNSUPPORTED`, `PROVIDER_OUTDATED`, `API_MISSING`, `INITIALIZATION_FAILED`, `UNKNOWN`).
   - Opaque profile handle validation (rejects emails, tokens, `"Default"`).
   - Ownership tampering & cross-account attachment rejection.
   - Serialized 10-step switching, rapid randomized switching (50+ iterations), concurrent init race prevention, account removal during active browsing.
   - Crash/orphan reconciliation (`INITIALIZING` recovery, `DELETING` retry, orphan never reassigned).
   - Strict navigation guard (blocks `file://`, `javascript:`, `http://` non-loopback, untrusted origins) & SSL error fail-closed (`cancel()`).
   - Redacted diagnostics assertion (zero raw secret/cookie leakage in all 11 events).
   - Room `MIGRATION_1_2` non-destructive schema verification.
2. **Real AndroidX WebView Instrumentation Tests (`:platform:webview:connectedDebugAndroidTest` / `assembleDebugAndroidTest`):**
   - Local HTTPS test server (`127.0.0.1`) with two identities `ACCOUNT_A` & `ACCOUNT_B` and random per-run markers for Cookies, `HttpOnly` Cookies, `Secure`/`SameSite`, `localStorage`, `sessionStorage`, `IndexedDB`, `Cache Storage`, and Service Worker check.
   - Full A→B→A switching, Activity recreation, process-death/re-init reconciliation, profile A deletion verifying B stays intact, and latency/memory measurements.
3. **Honest Release Gate Evaluation:**
   - Produce `docs/M4_SESSION_ARCHITECTURE.md`, `docs/M4_SECURITY_TEST_PLAN.md`, `docs/M4_TEST_RESULTS.md`, and `docs/M4_RELEASE_GATE.md`.
   - Report truthful status (`M4 SUCCESSFUL`, `M4 PARTIALLY COMPLETE`, or `M4 BLOCKED`) strictly based on verified evidence — if physical-device instrumentation cannot be executed directly via `adb` in this shell without user-authorized `adb`, document that clearly and honestly in the gate decision!
