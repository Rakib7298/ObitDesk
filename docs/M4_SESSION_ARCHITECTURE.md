# OrbitDesk M4 — Multi-Profile WebView Session Isolation Architecture

- **Module:** `:platform:webview` (`android/platform/webview/`)
- **AndroidX WebKit Dependency:** `androidx.webkit:webkit:1.18.0` (Apache-2.0)
- **Database Schema:** Room `OrbitDatabase` v2 (`MIGRATION_1_2`, non-destructive)

## 1. Layered Security Architecture

```mermaid
flowchart TD
    UI["Compose UI & DiagnosticsScreen"] --> MGR["WebSessionManager (Mutex-Serialized)"]
    MGR --> CAP["AndroidWebViewCapabilityDetector<br/>(Fail-Closed Gate: MULTI_PROFILE + Chromium >= 119)"]
    MGR --> PM["WebProfileManager<br/>(Opaque Handles odp_<32hex>, Bidirectional Ownership)"]
    MGR --> REC["WebSessionLifecycleReconciler<br/>(Crash / Force-Stop / Provider Update / Orphan Quarantine)"]
    MGR --> HOST["IsolatedWebViewHost<br/>(MutableContextWrapper, StrictWebViewConfigurator,<br/>WebNavigationGuard, SslFailClosedHandler)"]
    MGR --> LOG["WebSessionAuditLogger<br/>(11 Redacted Events -> Rust orbit-diagnostics -> Room audit_events)"]
    PM --> DB["Room session_profiles (v2)"]
    PM --> STORE["AndroidX ProfileStore (Main Thread)"]
    HOST --> WV["WebViewCompat.setProfile -> getProfile Verify -> loadUrl"]
```

## 2. Fail-Closed Guarantees

1. **Capability Gate (`capability/WebSessionCapability.kt`):**
   - Evaluates `WebViewCompat.getCurrentLoadedWebViewPackage()` / `getCurrentWebViewPackage(context)`, checks Chromium major version (`>= 119`), checks `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)`, and verifies `ProfileStore.getInstance()` is callable.
   - Revalidates automatically whenever the installed WebView package or version changes.
   - Maps truthfully to `SUPPORTED`, `UNSUPPORTED`, `PROVIDER_OUTDATED`, `API_MISSING`, `INITIALIZATION_FAILED`, or `UNKNOWN`.
   - When not `SUPPORTED`: Web Sessions are disabled; Official APIs remain usable; **zero shared-profile fallback, zero `LegacyCookieVault`, zero `WebStorage.deleteAllData()` switching hack**.
2. **Opaque Profile Identity (`profile/WebProfileManager.kt`):**
   - Profile handles follow `odp_<32-hex-chars>` (UUIDv4 hex).
   - Explicitly rejects `Profile.DEFAULT_PROFILE_NAME` (`"Default"`), emails, usernames, or tokens.
   - Every operation verifies forward (`accountId -> handle`) AND reverse (`handle -> accountId`) ownership in Room `session_profiles`.
3. **10-Step Serialized Account Switching (`session/WebSessionManager.kt`):**
   - All session mutations run under a single `Mutex`.
   - Previous WebView is suspended (`onPause`, `stopLoading`, `clearHistory`), detached from its container, and `destroy()`-ed BEFORE creating the destination WebView.
   - Destination WebView binds `WebViewCompat.setProfile(webView, handle)` on a fresh `WebView` BEFORE any navigation, asserts `WebViewCompat.getProfile(webView).name == handle`, enforces `WebNavigationGuard` & `StrictWebViewConfigurator` & `SslFailClosedHandler`, and ONLY THEN calls `loadUrl`.
4. **Crash, Force-Stop, Reboot & Orphan Reconciliation (`lifecycle/WebSessionLifecycleReconciler.kt`):**
   - `INITIALIZING` left behind after crash -> moved to `ERROR` (`ERR_INTERRUPTED_INITIALIZATION`).
   - `DELETING` left behind -> retried against `ProfileStore.deleteProfile`; metadata deleted only after `ProfileStore` confirms removal.
   - `ACTIVE` after process death -> moved safely to `SUSPENDED` (or `ERROR` if missing from `ProfileStore`).
   - Any `ProfileStore` handle absent from Room -> quarantined as an orphan and **NEVER reassigned** to another account.
5. **Hardened WebView & TLS (`security/WebSessionSecurity.kt`):**
   - `allowFileAccess = false`, `allowContentAccess = false`, `allowFileAccessFromFileURLs = false`, `allowUniversalAccessFromFileURLs = false`, `saveFormData = false`, `javaScriptCanOpenWindowsAutomatically = false`, `setSupportMultipleWindows(false)`, `mixedContentMode = MIXED_CONTENT_NEVER_ALLOW`, `safeBrowsingEnabled = true`, third-party cookies disabled (`setAcceptThirdPartyCookies(wv, false)`).
   - `SslFailClosedHandler` ALWAYS calls `handler.cancel()` — never auto-proceeds.
   - `WebNavigationGuard` blocks `file://`, `content://`, `javascript:`, `data:`, `intent:`, `blob:`, non-loopback `http://`, and unlisted external hosts.
   - `IsolatedWebViewHost` wraps `applicationContext` (`MutableContextWrapper`) so `Activity` instances are never leaked across configuration changes.
6. **Redacted Observability (`diagnostics/WebSessionDiagnostics.kt`):**
   - Emits all 11 mandatory events (`PROFILE_CREATED`, `PROFILE_INITIALIZATION_FAILED`, `PROFILE_ACTIVATED`, `PROFILE_SUSPENDED`, `PROFILE_DELETED`, `PROFILE_OWNERSHIP_VALIDATION_FAILED`, `SESSION_SWITCH_STARTED`, `SESSION_SWITCH_COMPLETED`, `SESSION_SWITCH_FAILED`, `CAPABILITY_UNAVAILABLE`, `ISOLATION_TEST_FAILED`).
   - All identifiers are redacted (`odp_1234…abcd`); all summaries pass through Rust `orbit-diagnostics` redaction plus defense-in-depth scrubbing of `Cookie:`, `Authorization:`, `Bearer`, and URL query strings.
